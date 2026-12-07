package dev.ej6612.projectrockgel.viewmodel

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.ej6612.projectrockgel.sync.SyncManager
import dev.ej6612.projectrockgel.sync.SyncPairing
import dev.ej6612.projectrockgel.sync.SyncStatus
import kotlinx.coroutines.flow.StateFlow

/** Drives the Partner sync screen. The work itself is done by [SyncManager]. */
class SyncViewModel(application: Application) : ViewModel() {

    private val manager = SyncManager.getInstance(application)

    val status: StateFlow<SyncStatus> = manager.status
    val pairing: StateFlow<SyncPairing?> = manager.pairing

    /** A short message to show once, or null. */
    var message by mutableStateOf<String?>(null)
        private set

    fun messageShown() {
        message = null
    }

    fun hasNetworkPermission() = manager.hasNetworkPermission()

    /** Call after the user answers the local network permission request. */
    fun permissionChanged() = manager.onAppVisible()

    /** Makes a new pairing code to show as a QR code. */
    fun showPairingCode() {
        manager.startPairing()
    }

    /** Pairs with a scanned or typed code. */
    fun pairWith(scannedOrTyped: String) {
        if (!manager.pairWith(scannedOrTyped)) {
            message = "That isn't a pairing code from this app."
        }
    }

    fun syncNow() = manager.syncNow()

    fun unpair() = manager.unpair()

    companion object {
        /** What the QR code shows for [pairing]. */
        fun qrPayload(pairing: SyncPairing) = SyncManager.qrPayload(pairing.pairingCode)
    }
}

class SyncViewModelFactory(private val application: Application) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SyncViewModel::class.java)) {
            return SyncViewModel(application) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
