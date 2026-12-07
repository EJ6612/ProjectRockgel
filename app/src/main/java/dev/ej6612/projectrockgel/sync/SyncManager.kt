package dev.ej6612.projectrockgel.sync

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import dev.ej6612.projectrockgel.backup.BackupCrypto
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/** What partner sync is doing, for the Partner sync screen. */
enum class SyncPhase {
    /** Not paired, or the app is in the background. */
    Off,
    /** No permission to use the local network (Android 17+). */
    NeedsPermission,
    /** Looking for the partner's phone on this Wi-Fi network. */
    Searching,
    Syncing,
    /** The last sync worked; changes keep syncing while both apps are open. */
    Connected,
    /** The last attempt failed; see [SyncStatus.problem]. */
    Failed
}

data class SyncStatus(val phase: SyncPhase = SyncPhase.Off, val problem: String? = null)

/** Where pairing is up to, for the Partner sync screen. */
sealed interface PairingState {
    data object Idle : PairingState

    /** Looking for another phone on the pairing screen, on this Wi-Fi. */
    data object Searching : PairingState

    /** Both phones show [code]; the user says whether they match. */
    data class Compare(val code: String, val partnerName: String) : PairingState

    /** This user said the codes match; waiting for the partner to say so too. */
    data class WaitingForPartner(val partnerName: String) : PairingState

    data class Paired(val partnerName: String) : PairingState

    data class Failed(val message: String) : PairingState
}

/**
 * Runs partner sync while the app is open: finds the partner's phone on the
 * same Wi-Fi, syncs when it is found, and again a moment after anything
 * changes on either phone.
 *
 * Only runs while the app is on screen (MainActivity calls [onAppVisible]
 * and [onAppHidden]), because Android limits what apps do on the network
 * in the background. Both phones need the app open to sync.
 */
class SyncManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val database = AppDatabase.getInstance(appContext)
    private val preferences = UserPreferencesRepository.getInstance(appContext)
    private val engine = SyncEngine(database, preferences)
    private val pairingStore = SyncPairingStore(appContext)
    private val session = SyncSession(engine, pairingStore, deviceName())
    private val transport = LanTransport(appContext, LanTransport.SYNC_SERVICE, ::handleIncoming, ::handleSyncFound)
    private val pairingTransport =
        LanTransport(appContext, LanTransport.PAIRING_SERVICE, ::handlePairingIncoming, ::handlePairingFound)

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    /** The pairing, or null if not paired. */
    val pairing: StateFlow<SyncPairing?> = pairingStore.pairing

    private val _pairingState = MutableStateFlow<PairingState>(PairingState.Idle)
    val pairingState: StateFlow<PairingState> = _pairingState.asStateFlow()

    // Only one pairing conversation at a time.
    private val pairingBusy = AtomicBoolean(false)
    // Completed when the user answers whether the codes match.
    @Volatile private var userAnswer: CompletableDeferred<Boolean>? = null

    // Used from several threads (network callbacks, incoming connections).
    @Volatile private var visible = false
    @Volatile private var partnerAddress: InetSocketAddress? = null
    // The pair's master key while looking for the partner, to check the
    // discovery tags other phones announce.
    @Volatile private var masterKey: ByteArray? = null
    // Announces a new discovery tag every hour.
    private var tagJob: Job? = null
    private var watchJob: Job? = null

    // What this phone had sent at the end of the last sync, so a sync is only
    // started again when something here has changed since.
    @Volatile private var lastSyncedSeq = -1L
    @Volatile private var lastSyncedProfileTime = -1L

    /** True if this app may use the local network (asked for on Android 17+). */
    fun hasNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT < ANDROID_17 ||
                ContextCompat.checkSelfPermission(appContext, LOCAL_NETWORK_PERMISSION) ==
                PackageManager.PERMISSION_GRANTED

    fun onAppVisible() {
        visible = true
        restart()
    }

    fun onAppHidden() {
        visible = false
        cancelPairing()
        restart()
    }

    /**
     * Starts looking for the partner's phone to pair with. Both partners
     * open the pairing screen on the same Wi-Fi; the phones find each other
     * and show a comparison code.
     */
    fun startPairing() {
        if (!hasNetworkPermission()) return
        _pairingState.value = PairingState.Searching
        try {
            pairingTransport.stop() // a fresh announcement, so the other phone sees it again
            pairingTransport.start(emptyMap())
        } catch (e: IOException) {
            _pairingState.value = PairingState.Failed("Couldn't use the network.")
        }
    }

    /** The user's answer: do both phones show the same code? */
    fun answerComparison(match: Boolean) {
        userAnswer?.complete(match)
    }

    /** Stops pairing. */
    fun cancelPairing() {
        pairingTransport.stop()
        userAnswer?.complete(false)
        if (_pairingState.value !is PairingState.Paired) _pairingState.value = PairingState.Idle
    }

    /** Call once the screen has shown the result of pairing. */
    fun pairingResultShown() {
        _pairingState.value = PairingState.Idle
    }

    fun unpair() {
        pairingStore.unpair()
        resetProgress()
        restart()
    }

    /** Syncs now if the partner has been found; otherwise looks again. */
    fun syncNow() {
        val address = partnerAddress
        if (address != null) scope.launch { syncWith(address) } else restart(force = true)
    }

    /** Starts or stops looking for the partner to match the current state. */
    @Synchronized
    private fun restart(force: Boolean = false) {
        val pairing = pairingStore.pairing.value
        if (!visible || pairing == null) {
            transport.stop()
            watchJob?.cancel()
            watchJob = null
            tagJob?.cancel()
            tagJob = null
            partnerAddress = null
            _status.value = SyncStatus(SyncPhase.Off)
            return
        }
        if (!hasNetworkPermission()) {
            transport.stop()
            _status.value = SyncStatus(SyncPhase.NeedsPermission)
            return
        }
        if (force) transport.stop()
        val key = SyncCrypto.masterKey(pairing.secret)
        masterKey = key
        try {
            transport.start(mapOf(ATTR_TAG to SyncCrypto.discoveryTag(key, SyncCrypto.currentHour())))
        } catch (e: IOException) {
            _status.value = SyncStatus(SyncPhase.Failed, "Couldn't use the network.")
            return
        }
        if (_status.value.phase != SyncPhase.Connected) _status.value = SyncStatus(SyncPhase.Searching)
        if (watchJob == null) watchJob = scope.launch { watchLocalChanges() }
        if (tagJob == null) {
            tagJob = scope.launch {
                while (true) {
                    // Just after the next hour starts, announce the new tag.
                    delay(HOUR_MS - System.currentTimeMillis() % HOUR_MS + 1_000)
                    restart()
                }
            }
        }
    }

    /** Syncs a moment after anything changes here (edits made close together go in one sync). */
    @OptIn(FlowPreview::class)
    private suspend fun watchLocalChanges() {
        combine(database.syncDao().observeLatestSeq(), preferences.timedProfile) { seq, (_, profileTime) ->
            (seq ?: 0L) to profileTime
        }
            .drop(1) // the current state, not a change
            .debounce(CHANGE_DELAY_MS)
            .collect { (seq, profileTime) ->
                val address = partnerAddress ?: return@collect
                if (seq != lastSyncedSeq || profileTime != lastSyncedProfileTime) syncWith(address)
            }
    }

    // Another phone is syncing on this network: is it the partner? The hour
    // before and after are accepted too, in case the clocks differ a little.
    private fun handleSyncFound(attributes: Map<String, String>, address: InetSocketAddress) {
        val key = masterKey ?: return
        val hour = SyncCrypto.currentHour()
        val theirs = attributes[ATTR_TAG] ?: return
        if ((hour - 1..hour + 1).none { SyncCrypto.discoveryTag(key, it) == theirs }) return
        partnerAddress = address
        scope.launch { syncWith(address) }
    }

    /**
     * Connects to the partner and syncs.
     *
     * No lock is held while waiting on the network: both phones may connect
     * to each other at once, and the two syncs then run side by side (saving
     * is one database transaction at a time anyway). A lock here could leave
     * each phone waiting for the other.
     */
    private suspend fun syncWith(address: InetSocketAddress) {
        val pairing = pairingStore.pairing.value ?: return
        _status.value = SyncStatus(SyncPhase.Syncing)
        try {
            transport.connect(address).use { socket ->
                val channel = SyncCrypto.handshake(
                    socket.getInputStream(), socket.getOutputStream(),
                    SyncCrypto.masterKey(pairing.secret), isClient = true
                )
                session.run(channel, isClient = true, onTrusted = {
                    socket.soTimeout = LanTransport.READ_TIMEOUT_MS
                })
            }
            markSynced()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
        }
    }

    /**
     * Another phone connected. Runs on its own thread; LanTransport closes
     * the socket afterwards. It is treated as a stranger, with short waits
     * and small messages, until its first message proves it has the pairing
     * secret.
     */
    private fun handleIncoming(socket: Socket) {
        val pairing = pairingStore.pairing.value ?: return
        var trusted = false
        runBlocking {
            try {
                val channel = SyncCrypto.handshake(
                    socket.getInputStream(), socket.getOutputStream(),
                    SyncCrypto.masterKey(pairing.secret), isClient = false
                )
                session.run(channel, isClient = false, onTrusted = {
                    trusted = true
                    socket.soTimeout = LanTransport.READ_TIMEOUT_MS
                    _status.value = SyncStatus(SyncPhase.Syncing)
                })
                // Changes made here later go to the partner once this
                // phone's own discovery has found it too.
                markSynced()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A stranger's failed attempt isn't worth telling the user about.
                if (trusted) failed(e)
            }
        }
    }

    // ---- Pairing ----

    // Both phones find each other; the one with the lower instance ID connects.
    private fun handlePairingFound(attributes: Map<String, String>, address: InetSocketAddress) {
        val theirs = attributes[LanTransport.ATTR_INSTANCE] ?: return
        if (pairingTransport.instanceId >= theirs) return
        if (!pairingBusy.compareAndSet(false, true)) return
        scope.launch {
            try {
                pairOver(pairingTransport.connect(address), isClient = true)
            } catch (e: IOException) {
                pairingFailed()
            } finally {
                pairingBusy.set(false)
            }
        }
    }

    private fun handlePairingIncoming(socket: Socket) {
        if (!pairingBusy.compareAndSet(false, true)) {
            runCatching { socket.close() }
            return
        }
        try {
            runBlocking { pairOver(socket, isClient = false) }
        } finally {
            pairingBusy.set(false)
        }
    }

    /** The pairing conversation, once connected. See docs/sync-protocol.md. */
    private suspend fun pairOver(socket: Socket, isClient: Boolean) {
        try {
            socket.use {
                val handshake = PairingCrypto.handshake(it.getInputStream(), it.getOutputStream(), isClient)
                val channel = handshake.channel
                val myId = engine.deviceId()

                // Names, so the screen can say which phone it is pairing with.
                channel.send(PairingHello(myId, deviceName()).encode(PairingHello.serializer()))
                val partner = channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES).decode(PairingHello.serializer())
                if (partner.deviceId == myId) throw IOException("Connected to itself")
                // Now people need time to compare the codes.
                it.soTimeout = PAIRING_TIMEOUT_MS

                // The user compares the codes on both phones.
                val answer = CompletableDeferred<Boolean>()
                userAnswer = answer
                _pairingState.value = PairingState.Compare(handshake.comparisonCode, partner.deviceName)
                val match = answer.await()
                userAnswer = null
                channel.send(PairingAnswer(match).encode(PairingAnswer.serializer()))
                if (!match) {
                    pairingTransport.stop()
                    _pairingState.value = PairingState.Failed(
                        "Pairing cancelled. If the codes were different, try again on your own Wi-Fi."
                    )
                    return
                }

                _pairingState.value = PairingState.WaitingForPartner(partner.deviceName)
                if (!channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES).decode(PairingAnswer.serializer()).match) {
                    pairingTransport.stop()
                    _pairingState.value = PairingState.Failed("Your partner's phone didn't confirm the code.")
                    return
                }

                // Both confirmed: the client makes the long-term secret.
                val secret = if (isClient) {
                    SyncCrypto.newPairingCode().also {
                        channel.send(PairingSecret(it).encode(PairingSecret.serializer()))
                    }
                } else {
                    channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES).decode(PairingSecret.serializer()).secret
                }
                if (!BackupCrypto.isValidRecoveryCode(secret)) throw IOException("Bad secret")

                pairingStore.pair(secret, partner.deviceId, partner.deviceName)
                resetProgress()
                pairingTransport.stop()
                _pairingState.value = PairingState.Paired(partner.deviceName)
                restart(force = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pairingFailed()
        } finally {
            userAnswer = null
        }
    }

    private fun pairingFailed() {
        pairingTransport.stop()
        if (_pairingState.value is PairingState.Searching || _pairingState.value is PairingState.Compare ||
            _pairingState.value is PairingState.WaitingForPartner
        ) {
            _pairingState.value = PairingState.Failed(
                "Pairing didn't finish. Keep both phones on this screen, on the same Wi-Fi, and try again."
            )
        }
    }

    private fun <T> T.encode(serializer: KSerializer<T>): ByteArray =
        syncJson.encodeToString(serializer, this).toByteArray()

    private fun <T> ByteArray.decode(serializer: KSerializer<T>): T =
        try {
            syncJson.decodeFromString(serializer, decodeToString())
        } catch (e: SerializationException) {
            throw IOException("Bad pairing message", e)
        }

    private suspend fun markSynced() {
        lastSyncedSeq = database.syncDao().latestSeq()
        lastSyncedProfileTime = preferences.timedProfile.first().second
        _status.value = SyncStatus(SyncPhase.Connected)
    }

    private fun failed(e: Exception) {
        _status.value = SyncStatus(
            SyncPhase.Failed,
            when (e) {
                is NotPairedException -> "Your partner's phone isn't paired with this one any more. Pair again."
                else -> "Couldn't reach your partner's phone. Check you're both on the same Wi-Fi with the app open."
            }
        )
    }

    private fun resetProgress() {
        _status.value = SyncStatus()
        partnerAddress = null
        lastSyncedSeq = -1L
        lastSyncedProfileTime = -1L
    }

    private fun deviceName(): String =
        Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    companion object {
        /** Android 17 (API 37), which asks before apps use the local network. */
        private const val ANDROID_17 = 37
        // Spelled out: the constant only exists when building against API 37.
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

        private const val CHANGE_DELAY_MS = 2_000L
        private const val HOUR_MS = 3_600_000L
        // How long pairing waits for the people to compare codes.
        private const val PAIRING_TIMEOUT_MS = 120_000
        // The announcement attribute holding the pair's discovery tag.
        private const val ATTR_TAG = "t"

        @Volatile
        private var INSTANCE: SyncManager? = null

        fun getInstance(context: Context): SyncManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: SyncManager(context).also { INSTANCE = it }
            }
    }
}
