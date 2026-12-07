package dev.ej6612.projectrockgel.sync

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import dev.ej6612.projectrockgel.backup.BackupCrypto
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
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
    private val transport = LanTransport(appContext, ::handleIncoming, ::handlePartnerFound)

    // One sync at a time; both phones may connect to each other at once.
    private val syncLock = Mutex()

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    /** The pairing, or null if not paired. */
    val pairing: StateFlow<SyncPairing?> = pairingStore.pairing

    // Used from several threads (network callbacks, incoming connections).
    @Volatile private var visible = false
    @Volatile private var partnerAddress: InetSocketAddress? = null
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
        restart()
    }

    /**
     * Shows-QR side of pairing: makes and saves a new pairing code.
     * @return what the QR code holds.
     */
    fun startPairing(): String {
        val code = SyncCrypto.newPairingCode()
        pairingStore.pair(code, madeHere = true)
        resetProgress()
        restart()
        return qrPayload(code)
    }

    /**
     * Scanning side of pairing: saves the code from the partner's QR code
     * (or typed in).
     * @return false if [scannedOrTyped] isn't a pairing code.
     */
    fun pairWith(scannedOrTyped: String): Boolean {
        val code = parsePairingCode(scannedOrTyped) ?: return false
        pairingStore.pair(code, madeHere = false)
        resetProgress()
        restart()
        return true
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
        val masterKey = SyncCrypto.masterKey(pairing.pairingCode)
        try {
            transport.start(SyncCrypto.discoveryTag(masterKey))
        } catch (e: IOException) {
            _status.value = SyncStatus(SyncPhase.Failed, "Couldn't use the network.")
            return
        }
        if (_status.value.phase != SyncPhase.Connected) _status.value = SyncStatus(SyncPhase.Searching)
        if (watchJob == null) watchJob = scope.launch { watchLocalChanges() }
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

    private fun handlePartnerFound(address: InetSocketAddress) {
        partnerAddress = address
        scope.launch { syncWith(address) }
    }

    /** Connects to the partner and syncs. */
    private suspend fun syncWith(address: InetSocketAddress) {
        val pairing = pairingStore.pairing.value ?: return
        syncLock.withLock {
            _status.value = SyncStatus(SyncPhase.Syncing)
            try {
                transport.connect(address).use { socket ->
                    val channel = SyncCrypto.handshake(
                        socket.getInputStream(), socket.getOutputStream(),
                        SyncCrypto.masterKey(pairing.pairingCode), isClient = true
                    )
                    session.run(channel, isClient = true)
                }
                markSynced()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            }
        }
    }

    /** The partner connected to this phone. Runs on its own thread. */
    private fun handleIncoming(socket: Socket) {
        val pairing = pairingStore.pairing.value
        if (pairing == null) {
            runCatching { socket.close() }
            return
        }
        runBlocking {
            syncLock.withLock {
                _status.value = SyncStatus(SyncPhase.Syncing)
                try {
                    socket.use {
                        it.soTimeout = LanTransport.READ_TIMEOUT_MS
                        val channel = SyncCrypto.handshake(
                            it.getInputStream(), it.getOutputStream(),
                            SyncCrypto.masterKey(pairing.pairingCode), isClient = false
                        )
                        session.run(channel, isClient = false)
                    }
                    // Changes made here later go to the partner once this
                    // phone's own discovery has found it too.
                    markSynced()
                } catch (e: Exception) {
                    failed(e)
                }
            }
        }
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
                is NotPairedException -> "The other phone has a different pairing code. Pair again."
                else -> "Couldn't reach your partner's phone. Check you're both on the same Wi-Fi with the app open."
            }
        )
    }

    private fun resetProgress() {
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
        private const val QR_PREFIX = "rockgel-pair:1:"

        /** What a pairing QR code holds. */
        fun qrPayload(code: String) = QR_PREFIX + code

        /** The code in a scanned QR code or typed text, or null if there isn't one. */
        fun parsePairingCode(text: String): String? {
            val candidate = text.trim().removePrefix(QR_PREFIX)
            return if (BackupCrypto.isValidRecoveryCode(candidate)) {
                BackupCrypto.normalizeRecoveryCode(candidate)
            } else null
        }

        @Volatile
        private var INSTANCE: SyncManager? = null

        fun getInstance(context: Context): SyncManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: SyncManager(context).also { INSTANCE = it }
            }
    }
}
