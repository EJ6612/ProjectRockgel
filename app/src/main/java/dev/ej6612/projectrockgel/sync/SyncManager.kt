package dev.ej6612.projectrockgel.sync

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.edit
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * What partner sync is doing, for the Partner sync screen. Searching to
 * Syncing are the steps of one sync, in order.
 */
enum class SyncPhase {
    /** Not paired, or the app is in the background. */
    Off,
    /** No permission to use the local network (Android 17+). */
    NeedsPermission,
    /** Paired, with auto sync off: waiting for the user to tap Sync now. */
    Ready,
    /** Looking for the partner's phone on this Wi-Fi network. */
    Searching,
    /** The partner's phone was found. */
    Found,
    /** Connecting, and checking the other phone has the pairing secret. */
    Connecting,
    /** Swapping and saving changes. */
    Syncing,
    /** The sync finished; see [SyncStatus.changesReceived]. */
    Done,
    /** The sync didn't finish; see [SyncStatus.problem]. */
    Failed;

    /** True for the steps of a sync that is under way. */
    val inProgress: Boolean get() = this >= Searching && this <= Syncing
}

/**
 * @property changesReceived after [SyncPhase.Done]: how many rows changed on this phone.
 * @property auto true if auto sync is on, false for a sync the user started.
 */
data class SyncStatus(
    val phase: SyncPhase = SyncPhase.Off,
    val problem: String? = null,
    val changesReceived: Int? = null,
    val auto: Boolean = false
)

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
 * Runs partner sync while the app is open. Two ways to sync:
 *
 * - **Sync now** (the default): both partners tap Sync now on the same
 *   Wi-Fi. Each phone looks for the other for up to a minute, they sync
 *   once, and stop. The screen shows each step as it happens.
 * - **Auto sync** (opt-in, [setAutoSync]): while the app is open, the phone
 *   keeps looking for the partner's, syncs when it is found, and again a
 *   moment after anything changes on either phone. A failed sync is tried
 *   again after a growing wait.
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

    // This phone's choice; off until the user turns it on. Kept when unpairing.
    private val settings = appContext.getSharedPreferences("sync_settings", Context.MODE_PRIVATE)
    private val _autoSync = MutableStateFlow(settings.getBoolean(KEY_AUTO_SYNC, false))
    /** True if this phone syncs by itself while the app is open. */
    val autoSync: StateFlow<Boolean> = _autoSync.asStateFlow()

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

    // The sync the user started with Sync now, while it runs.
    @Volatile private var manualRun: ManualRun? = null

    // Auto sync only.
    // Announces a new discovery tag every hour.
    private var tagJob: Job? = null
    private var watchJob: Job? = null
    // Tries again after a failed sync; failures in a row set the wait.
    private var retryJob: Job? = null
    private val failures = AtomicInteger(0)
    // What this phone had sent at the end of the last sync, so a sync is only
    // started again when something here has changed since.
    @Volatile private var lastSyncedSeq = -1L
    @Volatile private var lastSyncedProfileTime = -1L

    /** One sync started with Sync now. */
    private class ManualRun {
        /** Set once the run has ended, however it ended. */
        val finished = AtomicBoolean(false)
        /** Set once a phone that proved it has the pairing secret connected. */
        @Volatile var trusted = false
        /** True while connecting to the partner, so it isn't done twice at once. */
        val connecting = AtomicBoolean(false)
        var timeoutJob: Job? = null
    }

    /** How a sync attempt ended. */
    private enum class Outcome {
        Synced,
        /** Couldn't connect, or the other phone didn't prove itself. */
        NotReached,
        /** Failed partway through, after the partner proved itself. */
        Broken
    }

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

    /** Turns auto sync on or off on this phone. */
    fun setAutoSync(enabled: Boolean) {
        settings.edit { putBoolean(KEY_AUTO_SYNC, enabled) }
        _autoSync.value = enabled
        endManualRun()
        failures.set(0)
        _status.value = SyncStatus()
        restart(force = true)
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
        endManualRun()
        pairingStore.unpair()
        resetProgress()
        restart()
    }

    /**
     * Syncs now. With auto sync off, this phone looks for the partner's for
     * up to a minute; the partner taps Sync now too.
     */
    fun syncNow() {
        if (_autoSync.value) {
            val address = partnerAddress
            if (address != null) scope.launch { syncWith(address, run = null) } else restart(force = true)
        } else {
            startManualRun()
        }
    }

    /** Stops a sync the user started, if it hasn't finished. */
    fun cancelSync() {
        if (endManualRun()) _status.value = SyncStatus(SyncPhase.Ready)
    }

    // ---- Sync now ----

    @Synchronized
    private fun startManualRun() {
        if (manualRun != null || !visible) return
        val pairing = pairingStore.pairing.value ?: return
        if (!hasNetworkPermission()) {
            _status.value = SyncStatus(SyncPhase.NeedsPermission)
            return
        }
        val run = ManualRun()
        manualRun = run
        _status.value = SyncStatus(SyncPhase.Searching)
        val key = SyncCrypto.masterKey(pairing.secret)
        masterKey = key
        try {
            transport.stop() // a fresh announcement, so the partner's phone sees it again
            transport.start(mapOf(ATTR_TAG to SyncCrypto.discoveryTag(key, SyncCrypto.currentHour())))
        } catch (e: IOException) {
            finishRun(run, SyncStatus(SyncPhase.Failed, "Couldn't use the network."))
            return
        }
        run.timeoutJob = scope.launch {
            delay(MANUAL_SEARCH_MS)
            // Once the partner is connected, the connection's own time limits apply.
            if (!run.trusted) {
                finishRun(run, SyncStatus(SyncPhase.Failed, notFoundMessage()))
            }
        }
    }

    /**
     * Ends [run] with [result] shown, unless it has already ended. Late news
     * from its other connections is then ignored.
     *
     * @return true if this call ended it.
     */
    @Synchronized
    private fun finishRun(run: ManualRun, result: SyncStatus): Boolean {
        if (run !== manualRun || !run.finished.compareAndSet(false, true)) return false
        manualRun = null
        run.timeoutJob?.cancel()
        transport.stop()
        _status.value = result
        return true
    }

    /** Ends the current Sync now without a result. @return true if one was running. */
    @Synchronized
    private fun endManualRun(): Boolean {
        val run = manualRun ?: return false
        run.finished.set(true)
        manualRun = null
        run.timeoutJob?.cancel()
        transport.stop()
        return true
    }

    private fun notFoundMessage(): String =
        "Couldn't find ${partnerLabel()}. Make sure you both tap Sync now while on the same Wi-Fi."

    private fun partnerLabel(): String =
        pairingStore.pairing.value?.partnerName?.takeIf { it.isNotBlank() } ?: "your partner's phone"

    /**
     * Shows a sync's step. A step from a finished Sync now is ignored, and
     * while one runs the steps only move forward (both phones may connect
     * to each other at once, so two connections can report).
     */
    private fun report(run: ManualRun?, phase: SyncPhase) {
        if (run != null) {
            if (run !== manualRun || run.finished.get()) return
            val current = _status.value.phase
            if (current.inProgress && phase < current) return
        } else if (!_autoSync.value) {
            return
        }
        _status.value = SyncStatus(phase, auto = run == null)
    }

    // ---- Auto sync ----

    /** Starts or stops auto sync to match the current state. */
    @Synchronized
    private fun restart(force: Boolean = false) {
        val pairing = pairingStore.pairing.value
        if (!visible || pairing == null) {
            endManualRun()
            stopAutoSync()
            partnerAddress = null
            _status.value = SyncStatus(SyncPhase.Off)
            return
        }
        if (!_autoSync.value) {
            // Sync now only: nothing runs until the user taps it.
            if (manualRun == null) {
                stopAutoSync()
                if (_status.value.phase != SyncPhase.Done && _status.value.phase != SyncPhase.Failed) {
                    _status.value = SyncStatus(SyncPhase.Ready)
                }
            }
            return
        }
        if (!hasNetworkPermission()) {
            stopAutoSync()
            _status.value = SyncStatus(SyncPhase.NeedsPermission, auto = true)
            return
        }
        if (force) transport.stop()
        val key = SyncCrypto.masterKey(pairing.secret)
        masterKey = key
        try {
            transport.start(mapOf(ATTR_TAG to SyncCrypto.discoveryTag(key, SyncCrypto.currentHour())))
        } catch (e: IOException) {
            _status.value = SyncStatus(SyncPhase.Failed, "Couldn't use the network.", auto = true)
            scheduleRetry()
            return
        }
        val phase = _status.value.phase
        if (!phase.inProgress && phase != SyncPhase.Done && phase != SyncPhase.Failed) {
            _status.value = SyncStatus(SyncPhase.Searching, auto = true)
        }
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

    private fun stopAutoSync() {
        transport.stop()
        watchJob?.cancel()
        watchJob = null
        tagJob?.cancel()
        tagJob = null
        retryJob?.cancel()
        retryJob = null
    }

    /**
     * After a failed auto sync: tries again after 5 seconds, then waits
     * longer after each failure in a row, up to 5 minutes.
     */
    @Synchronized
    private fun scheduleRetry() {
        val wait = RETRY_DELAYS_MS[minOf(failures.getAndIncrement(), RETRY_DELAYS_MS.lastIndex)]
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(wait)
            if (!_autoSync.value || failures.get() == 0) return@launch // synced meanwhile
            val address = partnerAddress
            // No known address: look again (the partner's phone may have moved).
            if (address != null) syncWith(address, run = null) else restart(force = true)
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
                if (seq != lastSyncedSeq || profileTime != lastSyncedProfileTime) syncWith(address, run = null)
            }
    }

    // ---- Connections ----

    // Another phone is syncing on this network: is it the partner? The hour
    // before and after are accepted too, in case the clocks differ a little.
    private fun handleSyncFound(attributes: Map<String, String>, address: InetSocketAddress) {
        val key = masterKey ?: return
        val hour = SyncCrypto.currentHour()
        val theirs = attributes[ATTR_TAG] ?: return
        if ((hour - 1..hour + 1).none { SyncCrypto.discoveryTag(key, it) == theirs }) return

        val run = manualRun
        if (run != null) {
            if (!run.connecting.compareAndSet(false, true)) return
            report(run, SyncPhase.Found)
            scope.launch {
                try {
                    // Until it works or the run ends: the partner's phone may
                    // still be getting ready.
                    while (!run.finished.get()) {
                        if (syncWith(address, run) != Outcome.NotReached) break
                        delay(MANUAL_RETRY_MS)
                    }
                } finally {
                    run.connecting.set(false)
                }
            }
        } else if (_autoSync.value) {
            partnerAddress = address
            scope.launch { syncWith(address, run = null) }
        }
    }

    /**
     * Connects to the partner and syncs, for [run] (null for auto sync).
     *
     * No lock is held while waiting on the network: both phones may connect
     * to each other at once, and the two syncs then run side by side (saving
     * is one database transaction at a time anyway). A lock here could leave
     * each phone waiting for the other.
     */
    private suspend fun syncWith(address: InetSocketAddress, run: ManualRun?): Outcome {
        val pairing = pairingStore.pairing.value ?: return Outcome.NotReached
        var trusted = false
        report(run, SyncPhase.Connecting)
        return try {
            val applied = transport.connect(address).use { socket ->
                val channel = SyncCrypto.handshake(
                    socket.getInputStream(), socket.getOutputStream(),
                    SyncCrypto.masterKey(pairing.secret), isClient = true
                )
                session.run(channel, isClient = true, onTrusted = {
                    trusted = true
                    run?.trusted = true
                    socket.soTimeout = LanTransport.READ_TIMEOUT_MS
                    report(run, SyncPhase.Syncing)
                })
            }
            succeeded(run, applied)
            Outcome.Synced
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(run, e, trusted)
            if (trusted) Outcome.Broken else Outcome.NotReached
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
        val run = manualRun
        if (run == null && !_autoSync.value) return
        var trusted = false
        runBlocking {
            try {
                val channel = SyncCrypto.handshake(
                    socket.getInputStream(), socket.getOutputStream(),
                    SyncCrypto.masterKey(pairing.secret), isClient = false
                )
                val applied = session.run(channel, isClient = false, onTrusted = {
                    trusted = true
                    run?.trusted = true
                    socket.soTimeout = LanTransport.READ_TIMEOUT_MS
                    report(run, SyncPhase.Syncing)
                })
                succeeded(run, applied)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A stranger's failed attempt isn't worth telling the user about.
                if (trusted) failed(run, e, trusted = true)
            }
        }
    }

    private suspend fun succeeded(run: ManualRun?, applied: Int) {
        val done = SyncStatus(SyncPhase.Done, changesReceived = applied, auto = run == null)
        if (run != null) {
            finishRun(run, done)
            return
        }
        failures.set(0)
        lastSyncedSeq = database.syncDao().latestSeq()
        lastSyncedProfileTime = preferences.timedProfile.first().second
        if (_autoSync.value) _status.value = done
    }

    private fun failed(run: ManualRun?, e: Exception, trusted: Boolean) {
        val message = when {
            e is NotPairedException ->
                "${partnerLabel().replaceFirstChar { it.uppercase() }} isn't paired with this one any more. Pair again."
            run != null -> "The connection to ${partnerLabel()} was lost. Try again."
            else -> "Couldn't reach ${partnerLabel()}. Trying again shortly."
        }
        if (run != null) {
            // Before the partner proves itself, the run keeps trying until it times out.
            if (trusted) finishRun(run, SyncStatus(SyncPhase.Failed, message))
            return
        }
        if (!_autoSync.value) return
        // The address may be out of date (the partner's phone reconnected): look again.
        if (!trusted) partnerAddress = null
        _status.value = SyncStatus(SyncPhase.Failed, message, auto = true)
        scheduleRetry()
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
        // How long Sync now looks for the partner's phone.
        private const val MANUAL_SEARCH_MS = 60_000L
        // Between tries to connect, while Sync now runs.
        private const val MANUAL_RETRY_MS = 2_000L
        // Waits before trying a failed auto sync again; the last repeats.
        private val RETRY_DELAYS_MS = longArrayOf(5_000, 15_000, 30_000, 60_000, 120_000, 300_000)
        private const val KEY_AUTO_SYNC = "auto_sync"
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
