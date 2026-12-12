// SPDX-License-Identifier: GPL-3.0-or-later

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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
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
    /** Paired: waiting for the user to tap Sync now. */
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

/** @property changesReceived after [SyncPhase.Done]: how many rows changed on this phone. */
data class SyncStatus(
    val phase: SyncPhase = SyncPhase.Off,
    val problem: String? = null,
    val changesReceived: Int? = null
)

/** Where pairing is up to, for the Partner sync screen. */
sealed interface PairingState {
    data object Idle : PairingState

    /** Looking for another phone on the pairing screen, on this Wi-Fi. */
    data object Searching : PairingState

    /** Both phones show [code]; the user says whether they match. */
    data class Compare(val code: String, val partner: PartnerNames) : PairingState

    /** This user said the codes match; waiting for the partner to say so too. */
    data class WaitingForPartner(val partner: PartnerNames) : PairingState

    data class Paired(val partner: PartnerNames) : PairingState

    data class Failed(val message: String) : PairingState
}

/**
 * Runs partner sync. Both partners tap Sync now on the same Wi-Fi: each
 * phone announces itself and looks for the other for up to a minute, they
 * sync once, and both stop. The screen shows each step as it happens.
 *
 * Nothing is announced on the network at any other time. A sync starts
 * only while the app is on screen (MainActivity calls [onAppVisible] and
 * [onAppHidden]). If the user leaves the Partner sync screen mid-sync, the
 * sync carries on in the background, with a notification until it ends
 * and then one saying how it went (SyncNotifications, SyncRunWorker).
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
    // The pairing conversation's connection, so cancelling can close it.
    @Volatile private var pairingSocket: Socket? = null

    // Used from several threads (network callbacks, incoming connections).
    @Volatile private var visible = false
    // The pair's master key while looking for the partner, to check the
    // discovery tags other phones announce.
    @Volatile private var masterKey: ByteArray? = null
    // The sync the user started with Sync now, while it runs.
    @Volatile private var currentRun: SyncRun? = null
    private val _running = MutableStateFlow(false)
    // True while the Partner sync screen is on screen.
    @Volatile private var screenShown = false
    // True while the running sync's notification is shown (the user left the screen).
    @Volatile private var notifying = false
    // Shows the notification a moment after the screen is left (see onSyncScreenShown).
    private var leaveJob: Job? = null

    init {
        // Keeps the running sync's notification up to date with its steps.
        scope.launch { _status.collect { updateRunningNotification(it) } }
    }

    // Under the lock, so a late update can't bring back the notification
    // after finishRun has replaced it with the result.
    @Synchronized
    private fun updateRunningNotification(status: SyncStatus) {
        if (notifying && status.phase.inProgress) {
            SyncNotifications.showRunning(appContext, runningTitle(), stepText(status.phase))
        }
    }

    /** One sync started with Sync now. */
    private class SyncRun {
        /** Set once the run has ended, however it ended. */
        val finished = AtomicBoolean(false)
        /** Set once a phone that proved it has the pairing secret connected. */
        @Volatile var trusted = false
        /**
         * Phones announcing the pair's tag that are being tried now. Every
         * one is tried, not just the first: a device on the network could
         * copy the tag to draw the connection away from the partner.
         */
        val trying: MutableSet<InetSocketAddress> = ConcurrentHashMap.newKeySet()
        /** Phones that answered but failed the check; not tried again in this run. */
        val rejected: MutableSet<InetSocketAddress> = ConcurrentHashMap.newKeySet()
        var timeoutJob: Job? = null
    }

    /** How a sync attempt ended. */
    private enum class Outcome {
        Synced,
        /** Couldn't connect, or the connection closed before the check: try again. */
        NotReached,
        /** The other phone answered but isn't the partner: don't try it again. */
        WrongPhone,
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
        refresh()
    }

    fun onAppHidden() {
        visible = false
        cancelPairing()
        refresh()
    }

    /**
     * The Partner sync screen was shown or left (including by leaving the
     * app). Leaving it mid-sync moves the sync to the background, with a
     * notification; coming back removes the notification.
     */
    @Synchronized
    fun onSyncScreenShown(shown: Boolean) {
        screenShown = shown
        leaveJob?.cancel()
        leaveJob = null
        if (shown) {
            if (notifying) {
                notifying = false
                SyncNotifications.cancelRunning(appContext)
            }
        } else if (currentRun != null && !notifying) {
            // A moment later, so turning the phone (which briefly stops and
            // restarts the screen) doesn't flash the notification.
            leaveJob = scope.launch {
                delay(LEAVE_GRACE_MS)
                moveToBackground()
            }
        }
    }

    @Synchronized
    private fun moveToBackground() {
        if (screenShown || currentRun == null || notifying) return
        notifying = true
        SyncNotifications.showRunning(appContext, runningTitle(), stepText(_status.value.phase))
        SyncRunWorker.start(appContext)
    }

    /** Waits until no sync is running. */
    suspend fun awaitSyncEnd() {
        _running.first { !it }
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

    /** Stops pairing, including a conversation under way. */
    fun cancelPairing() {
        // First, so the conversation ending below doesn't show a message.
        if (_pairingState.value !is PairingState.Paired) _pairingState.value = PairingState.Idle
        pairingTransport.stop()
        userAnswer?.complete(false)
        runCatching { pairingSocket?.close() }
    }

    /** Call once the screen has shown the result of pairing. */
    fun pairingResultShown() {
        _pairingState.value = PairingState.Idle
    }

    fun unpair() {
        endRun()
        pairingStore.unpair()
        _status.value = SyncStatus()
        refresh()
    }

    /**
     * Syncs now: looks for the partner's phone for up to a minute (the
     * partner taps Sync now too), syncs once and stops.
     */
    @Synchronized
    fun syncNow() {
        if (currentRun != null || !visible) return
        val pairing = pairingStore.pairing.value ?: return
        if (!hasNetworkPermission()) {
            _status.value = SyncStatus(SyncPhase.NeedsPermission)
            return
        }
        val run = SyncRun()
        currentRun = run
        _running.value = true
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
            delay(SEARCH_MS)
            // Once the partner is connected, the connection's own time limits apply.
            if (!run.trusted) {
                finishRun(run, SyncStatus(SyncPhase.Failed, notFoundMessage()))
            }
        }
    }

    /** Stops the sync the user started, if it hasn't finished. */
    fun cancelSync() {
        if (endRun()) _status.value = SyncStatus(SyncPhase.Ready)
    }

    /** Matches the status to whether the app is open and paired. */
    @Synchronized
    private fun refresh() {
        if (pairingStore.pairing.value == null) {
            endRun()
            _status.value = SyncStatus(SyncPhase.Off)
            return
        }
        // In the background, leave the status as it is: a running sync
        // carries on (see onSyncScreenShown), and a result is still shown
        // when the user comes back.
        if (!visible) return
        // Keep showing a sync that is running or has just finished.
        val phase = _status.value.phase
        if (currentRun == null && phase != SyncPhase.Done && phase != SyncPhase.Failed) {
            _status.value = SyncStatus(SyncPhase.Ready)
        }
    }

    /**
     * Ends [run] with [result] shown, unless it has already ended. Late news
     * from its other connections is then ignored.
     *
     * @return true if this call ended it.
     */
    @Synchronized
    private fun finishRun(run: SyncRun, result: SyncStatus): Boolean {
        if (run !== currentRun || !run.finished.compareAndSet(false, true)) return false
        currentRun = null
        masterKey = null
        run.timeoutJob?.cancel()
        transport.stop()
        _status.value = result
        if (notifying) {
            // The user left the screen: say how it went.
            notifying = false
            if (result.phase == SyncPhase.Done) {
                SyncNotifications.showResult(appContext, "Sync complete", doneText(result.changesReceived ?: 0))
            } else {
                SyncNotifications.showResult(appContext, "Sync didn't finish", result.problem ?: "Try again.")
            }
        }
        _running.value = false
        return true
    }

    /** Ends the current sync without a result. @return true if one was running. */
    @Synchronized
    private fun endRun(): Boolean {
        val run = currentRun ?: return false
        run.finished.set(true)
        currentRun = null
        masterKey = null
        run.timeoutJob?.cancel()
        transport.stop()
        if (notifying) {
            notifying = false
            SyncNotifications.cancelRunning(appContext)
        }
        _running.value = false
        return true
    }

    private fun runningTitle(): String = "Syncing with ${partnerPhone()}"

    /** What a step of a sync is doing, as the screen says it. */
    private fun stepText(phase: SyncPhase): String = when (phase) {
        SyncPhase.Searching -> "Searching for ${partnerPhone()}…"
        SyncPhase.Found -> "Found ${partnerPhone()}"
        SyncPhase.Connecting -> "Establishing a secure connection…"
        else -> "Syncing…"
    }

    private fun doneText(changes: Int): String {
        val partner = pairingStore.pairing.value?.partner?.label ?: "your partner"
        return when (changes) {
            0 -> "You're up to date."
            1 -> "1 change from $partner."
            else -> "$changes changes from $partner."
        }
    }

    private fun notFoundMessage(): String =
        "Couldn't find ${partnerPhone()}. Make sure you both tap Sync now while on the same Wi-Fi."

    private fun partnerPhone(): String =
        pairingStore.pairing.value?.partner?.phone ?: "your partner's phone"

    /**
     * Shows a step of [run]. Ignored once the run has ended, and the steps
     * only move forward (both phones may connect to each other at once, so
     * two connections can report).
     */
    private fun report(run: SyncRun, phase: SyncPhase) {
        if (run !== currentRun || run.finished.get()) return
        if (phase < _status.value.phase) return
        _status.value = SyncStatus(phase)
    }

    // ---- Connections ----

    // Another phone is syncing on this network: is it the partner? The hour
    // before and after are accepted too, in case the clocks differ a little.
    private fun handleSyncFound(attributes: Map<String, String>, address: InetSocketAddress) {
        val run = currentRun ?: return
        val key = masterKey ?: return
        val hour = SyncCrypto.currentHour()
        val theirs = attributes[ATTR_TAG] ?: return
        if ((hour - 1..hour + 1).none { SyncCrypto.discoveryTag(key, it) == theirs }) return

        if (address in run.rejected || run.trying.size >= MAX_CANDIDATES) return
        if (!run.trying.add(address)) return // already being tried
        report(run, SyncPhase.Found)
        scope.launch {
            try {
                // Until it works or the run ends: the partner's phone may
                // still be getting ready.
                while (!run.finished.get()) {
                    when (syncWith(address, run)) {
                        Outcome.NotReached -> delay(RETRY_MS)
                        Outcome.WrongPhone -> {
                            run.rejected.add(address)
                            break
                        }
                        Outcome.Synced, Outcome.Broken -> break
                    }
                }
            } finally {
                run.trying.remove(address)
            }
        }
    }

    /**
     * Connects to the partner and syncs.
     *
     * Both phones may connect to each other at once; the two syncs then run
     * side by side (saving is one database transaction at a time anyway),
     * and the first to finish ends the run.
     */
    private suspend fun syncWith(address: InetSocketAddress, run: SyncRun): Outcome {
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
                    run.trusted = true
                    socket.soTimeout = LanTransport.READ_TIMEOUT_MS
                    report(run, SyncPhase.Syncing)
                })
            }
            finishRun(run, done(applied))
            Outcome.Synced
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Before the partner proves itself, the run keeps trying until it
            // times out, unless this phone answered and failed the check.
            if (!trusted) {
                return if (e is NotPairedException || e is WrongPhoneException) Outcome.WrongPhone
                else Outcome.NotReached
            }
            finishRun(run, SyncStatus(SyncPhase.Failed, failureMessage(e)))
            Outcome.Broken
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
        val run = currentRun ?: return
        var trusted = false
        runBlocking {
            try {
                val channel = SyncCrypto.handshake(
                    socket.getInputStream(), socket.getOutputStream(),
                    SyncCrypto.masterKey(pairing.secret), isClient = false
                )
                val applied = session.run(channel, isClient = false, onTrusted = {
                    trusted = true
                    run.trusted = true
                    socket.soTimeout = LanTransport.READ_TIMEOUT_MS
                    report(run, SyncPhase.Syncing)
                })
                finishRun(run, done(applied))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A stranger's failed attempt isn't worth telling the user about.
                if (trusted) finishRun(run, SyncStatus(SyncPhase.Failed, failureMessage(e)))
            }
        }
    }

    private fun done(applied: Int) = SyncStatus(SyncPhase.Done, changesReceived = applied)

    private fun failureMessage(e: Exception): String = when (e) {
        is ProtocolVersionException ->
            "This app and the one on ${partnerPhone()} can't sync with each other. Update the app on both phones."
        else -> "The connection to ${partnerPhone()} was lost. Try again."
    }

    // ---- Pairing ----

    // Both phones find each other; the one with the lower instance ID connects.
    private fun handlePairingFound(attributes: Map<String, String>, address: InetSocketAddress) {
        val theirs = attributes[LanTransport.ATTR_INSTANCE] ?: return
        if (pairingTransport.instanceId >= theirs) return
        scope.launch {
            // A few tries while still searching: the other phone may still be getting ready.
            repeat(PAIRING_CONNECT_TRIES) {
                if (_pairingState.value != PairingState.Searching) return@launch
                val socket = try {
                    pairingTransport.connect(address)
                } catch (e: IOException) {
                    null
                }
                if (socket != null) {
                    if (!pairingBusy.compareAndSet(false, true)) {
                        runCatching { socket.close() } // already pairing over another connection
                        return@launch
                    }
                    try {
                        pairOver(socket, isClient = true)
                    } finally {
                        pairingBusy.set(false)
                    }
                    return@launch
                }
                delay(RETRY_MS)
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
        pairingSocket = socket
        try {
            socket.use {
                val handshake = PairingCrypto.handshake(it.getInputStream(), it.getOutputStream(), isClient)
                val channel = handshake.channel
                val myId = engine.deviceId()

                // Names, so the screen can say which phone it is pairing with.
                val myHello = PairingHello(
                    deviceId = myId,
                    deviceName = deviceName().take(MAX_NAME_CHARS),
                    userName = engine.yourName().take(MAX_NAME_CHARS)
                )
                channel.send(myHello.encode(PairingHello.serializer()))
                val partner = channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES).decode(PairingHello.serializer())
                if (partner.deviceId == myId) throw IOException("Connected to itself")
                val names = PartnerNames(partner.userName, partner.deviceName)
                // Now people need time to compare the codes.
                it.soTimeout = PAIRING_TIMEOUT_MS

                // The user compares the codes on both phones.
                val answer = CompletableDeferred<Boolean>()
                userAnswer = answer
                _pairingState.value = PairingState.Compare(handshake.comparisonCode, names)
                // No answer in time counts as No.
                val answered = withTimeoutOrNull(PAIRING_TIMEOUT_MS.toLong()) { answer.await() }
                val match = answered ?: false
                userAnswer = null
                channel.send(PairingAnswer(match).encode(PairingAnswer.serializer()))
                if (!match) {
                    pairingTransport.stop()
                    // Not if cancelPairing() has already reset the screen.
                    if (_pairingState.value is PairingState.Compare) {
                        _pairingState.value = PairingState.Failed(
                            if (answered == null) {
                                "Pairing timed out. Try again, and confirm the code on both phones."
                            } else {
                                "Pairing cancelled. If the codes were different, try again on your own Wi-Fi."
                            }
                        )
                    }
                    return
                }

                _pairingState.value = PairingState.WaitingForPartner(names)
                if (!channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES).decode(PairingAnswer.serializer()).match) {
                    pairingTransport.stop()
                    _pairingState.value = PairingState.Failed("Your partner's phone didn't confirm the code.")
                    return
                }

                // Both confirmed: the client makes the long-term secret and
                // sends it. The server saves it, then says so; only then does
                // the client save it, so a dropped connection can't leave the
                // server waiting for a phone that thinks it is paired.
                if (isClient) {
                    val secret = SyncCrypto.newPairingCode()
                    channel.send(PairingSecret(secret).encode(PairingSecret.serializer()))
                    val reply = channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES).decode(PairingSaved.serializer())
                    if (!reply.saved) throw IOException("The other phone didn't save the pairing")
                    pairingStore.pair(secret, partner.deviceId, names)
                } else {
                    val secret = channel.receive(SyncCrypto.MAX_UNTRUSTED_FRAME_BYTES)
                        .decode(PairingSecret.serializer()).secret
                    if (!BackupCrypto.isValidRecoveryCode(secret)) {
                        channel.send(PairingSaved(saved = false).encode(PairingSaved.serializer()))
                        throw IOException("Bad secret")
                    }
                    pairingStore.pair(secret, partner.deviceId, names)
                    channel.send(PairingSaved().encode(PairingSaved.serializer()))
                }

                // Their own name replaces the partner name typed on this phone.
                engine.applyPartnersOwnName(partner.userName)
                endRun() // a sync with the old pairing, if one was running
                _status.value = SyncStatus()
                pairingTransport.stop()
                _pairingState.value = PairingState.Paired(names)
                refresh()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Before the codes were shown, this may have been any device on
            // the network: keep looking. After, the pairing didn't finish.
            pairingFailed()
        } finally {
            userAnswer = null
            pairingSocket = null
        }
    }

    /** Ends pairing with a message, if the codes had been shown. */
    private fun pairingFailed() {
        val state = _pairingState.value
        if (state is PairingState.Compare || state is PairingState.WaitingForPartner) {
            pairingTransport.stop()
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

    private fun deviceName(): String =
        Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    companion object {
        /** Android 17 (API 37), which asks before apps use the local network. */
        private const val ANDROID_17 = 37
        // Spelled out: the constant only exists when building against API 37.
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

        // How long Sync now looks for the partner's phone.
        private const val SEARCH_MS = 60_000L
        // Between tries to connect while it does.
        private const val RETRY_MS = 2_000L
        // How long after leaving the screen mid-sync its notification appears.
        private const val LEAVE_GRACE_MS = 1_000L
        // The most phones announcing the pair's tag tried at once in a sync.
        private const val MAX_CANDIDATES = 8
        // How long pairing waits for the people to compare codes.
        private const val PAIRING_TIMEOUT_MS = 120_000
        // Tries to connect to a phone found on the pairing screen.
        private const val PAIRING_CONNECT_TRIES = 5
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
