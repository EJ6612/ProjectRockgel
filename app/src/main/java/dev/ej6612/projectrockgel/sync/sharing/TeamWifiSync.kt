// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.sharing

import android.content.Context
import dev.ej6612.projectrockgel.sync.LanTransport
import dev.ej6612.projectrockgel.sync.group.GroupClient
import dev.ej6612.projectrockgel.sync.group.PlanData
import dev.ej6612.projectrockgel.sync.group.Role
import dev.ej6612.projectrockgel.sync.group.WifiExchange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

/** What a team Wi-Fi sync is doing, for the Sync screen. */
sealed interface TeamWifiStatus {
    data object Idle : TeamWifiStatus

    /**
     * Looking for the team's phones on this Wi-Fi until [endsAt]; [synced]
     * are the names done so far. [offline]: started by Sync now, because the
     * server couldn't be reached.
     */
    data class Searching(val endsAt: Long, val synced: List<String>, val applied: Int, val offline: Boolean) : TeamWifiStatus

    /**
     * Finished.
     *
     * @property synced the names of the members synced with.
     * @property applied how many items changed on this phone.
     * @property updateNeeded a member's phone speaks a newer Wi-Fi sync: "Update Rockgel on both phones".
     * @property movedEpoch this phone got a new group secret it had missed (R13.5c).
     */
    data class Done(
        val synced: List<String>,
        val applied: Int,
        val updateNeeded: Boolean,
        val movedEpoch: Boolean,
        val offline: Boolean
    ) : TeamWifiStatus

    data class Failed(val message: String) : TeamWifiStatus
}

/**
 * Wi-Fi sync with the phones of the wedding team (docs/sync-protocol.md,
 * "Wi-Fi sync", SRS R13), with no pairing: every member's phone already
 * has the team's keys. For a server-first team it is the way to sync where
 * the server can't be reached, such as a venue with no signal (R13.3b).
 *
 * A run announces this phone and looks for the others for up to 60
 * seconds, only after the user asked for it (R13.3a), and syncs once with
 * each member it finds that is also syncing (R13.3c). It ends early once
 * it has synced with every other device in the roster.
 *
 * @param client the team's client, or null if this phone has no team.
 */
class TeamWifiSync(
    context: Context,
    private val scope: CoroutineScope,
    private val plan: PlanData,
    private val client: () -> GroupClient?
) {
    private val appContext = context.applicationContext

    private val _status = MutableStateFlow<TeamWifiStatus>(TeamWifiStatus.Idle)
    val status: StateFlow<TeamWifiStatus> = _status.asStateFlow()

    private var run: Job? = null

    val isRunning: Boolean get() = run?.isActive == true

    /** Starts a run, unless one is under way. [onFinished] is called after it, with what it did. */
    @Synchronized
    fun start(offline: Boolean = false, onFinished: suspend (TeamWifiStatus) -> Unit = {}) {
        if (isRunning) return
        run = scope.launch {
            val result = try {
                runOnce(offline)
            } catch (e: CancellationException) {
                _status.value = TeamWifiStatus.Idle
                throw e
            } catch (e: Exception) {
                TeamWifiStatus.Failed("Couldn't sync over Wi-Fi. Check that Wi-Fi is on, then try again.")
            }
            _status.value = result
            onFinished(result)
        }
    }

    /** Stops a run under way. */
    @Synchronized
    fun stop() {
        run?.cancel()
        run = null
        _status.value = TeamWifiStatus.Idle
    }

    fun dismiss() {
        if (!isRunning) _status.value = TeamWifiStatus.Idle
    }

    private suspend fun runOnce(offline: Boolean): TeamWifiStatus = withContext(Dispatchers.IO) {
        val team = client() ?: return@withContext TeamWifiStatus.Failed("Join a wedding team to sync over Wi-Fi.")
        // This phone's changes travel as envelopes too, and a snapshot is ready for a member away a long time.
        team.prepareWifi(plan)
        team.prepareWifiSnapshot(plan)
        val keys = team.wifiKeys() ?: return@withContext TeamWifiStatus.Failed(
            "Wi-Fi sync starts once your wedding plan has arrived on this phone."
        )
        Run(team, keys, offline).go()
    }

    // One run: looks for the team's phones until every other device has synced, or the minute is up.
    private inner class Run(
        private val team: GroupClient,
        @Volatile private var keys: GroupClient.WifiKeys,
        private val offline: Boolean
    ) {
        private val endsAt = System.currentTimeMillis() + SEARCH_MS
        private val synced = ConcurrentHashMap<String, String>() // device id → member name
        // Phones that answered (synced, refused or behind): not tried again in this run (R13.6b).
        private val done = ConcurrentHashMap.newKeySet<InetAddress>()
        private val connections = Semaphore(MAX_CONNECTIONS)
        private val lock = Mutex()
        private var applied = 0
        private var updateNeeded = false
        private var movedEpoch = false
        private lateinit var transport: LanTransport

        // Every device of the other members who sync over Wi-Fi.
        private fun otherDevices(): Set<String> = team.state.roster
            .filter { it.role != Role.Vendor }
            .flatMap { member -> member.devices.map { it.id } }
            .filter { it != team.state.deviceId }
            .toSet()

        suspend fun go(): TeamWifiStatus = coroutineScope {
            _status.value = TeamWifiStatus.Searching(endsAt, emptyList(), 0, offline)
            transport = LanTransport(
                context = appContext,
                serviceType = LanTransport.SYNC_SERVICE,
                onIncoming = { socket ->
                    // On the transport's own thread, one per connection.
                    runBlocking {
                        val current = keys
                        val outcome = try {
                            WifiExchange(team).asServer(socket, current.key, current.announce)
                        } catch (e: IOException) {
                            WifiExchange.Outcome.Refused
                        }
                        finish(outcome, socket.inetAddress)
                    }
                },
                onFound = { attributes, address -> launch { connect(attributes, address) } },
                // Each other phone connects at most once at a time.
                maxIncoming = otherDevices().size.coerceAtLeast(1) + 1
            )
            try {
                transport.start(mapOf(ATTR_TAG to keys.announce))
                withTimeoutOrNull(endsAt - System.currentTimeMillis()) {
                    while (!synced.keys.containsAll(otherDevices())) delay(POLL_MS)
                }
            } finally {
                transport.stop()
                coroutineContext.cancelChildren()
            }
            TeamWifiStatus.Done(synced.values.distinct(), applied, updateNeeded, movedEpoch, offline)
        }

        // Applies one connection's outcome.
        private suspend fun finish(outcome: WifiExchange.Outcome, host: InetAddress) = lock.withLock {
            done += host
            val result = team.finishWifi(outcome, plan)
            applied += result.applied
            when (outcome) {
                is WifiExchange.Outcome.Synced -> synced[outcome.device] = outcome.name.ifBlank { outcome.member.name }
                is WifiExchange.Outcome.UpdateNeeded -> updateNeeded = true
                else -> Unit
            }
            if (result.movedEpoch) {
                // A new group secret: announce and look with the new epoch's tags for the rest of the minute.
                movedEpoch = true
                team.prepareWifi(plan)
                team.prepareWifiSnapshot(plan)
                team.wifiKeys()?.let { next ->
                    keys = next
                    transport.start(mapOf(ATTR_TAG to next.announce))
                }
                done.clear()
            }
            _status.update {
                if (it is TeamWifiStatus.Searching) it.copy(synced = synced.values.distinct(), applied = applied) else it
            }
        }

        // Connects to a phone that announced a tag this phone looks for.
        private suspend fun connect(attributes: Map<String, String>, address: InetSocketAddress) {
            val tag = attributes[ATTR_TAG] ?: return
            val host = address.address
            if (host in done) return
            // Both phones may find each other. The one with the larger
            // instance gives the other a moment to connect first, so usually
            // only one connection is made (R13.3c).
            val theirs = attributes[LanTransport.ATTR_INSTANCE].orEmpty()
            if (transport.instanceId > theirs) delay(YIELD_MS)
            connections.withPermit {
                while (System.currentTimeMillis() < endsAt && host !in done) {
                    val key = keys.lookFor[tag] ?: return
                    val socket = try {
                        transport.connect(address)
                    } catch (e: IOException) {
                        delay(RETRY_MS) // doesn't answer (yet): try again every 2 seconds
                        continue
                    }
                    val outcome = try {
                        WifiExchange(team).asClient(socket, key, tag)
                    } catch (e: IOException) {
                        // It answered but broke off or failed a check: not tried again in this run (R13.6b).
                        WifiExchange.Outcome.Refused
                    } finally {
                        runCatching { socket.close() }
                    }
                    finish(outcome, host)
                }
            }
        }
    }

    companion object {
        /** The TXT attribute holding the tag a phone announces. */
        const val ATTR_TAG = "t"
        /** How long a run looks for the team's phones (R13.3a). */
        const val SEARCH_MS = 60_000L
        private const val MAX_CONNECTIONS = 8 // R13.3c
        private const val RETRY_MS = 2_000L
        private const val YIELD_MS = 3_000L
        private const val POLL_MS = 500L
    }
}
