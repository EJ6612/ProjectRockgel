package dev.ej6612.projectrockgel.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.ej6612.projectrockgel.sync.PairingState
import dev.ej6612.projectrockgel.sync.SyncManager
import dev.ej6612.projectrockgel.sync.SyncPairing
import dev.ej6612.projectrockgel.sync.SyncStatus
import kotlinx.coroutines.flow.StateFlow

/** Drives the Partner sync screen. The work itself is done by [SyncManager]. */
class SyncViewModel(application: Application) : ViewModel() {

    private val manager = SyncManager.getInstance(application)

    val status: StateFlow<SyncStatus> = manager.status
    val pairing: StateFlow<SyncPairing?> = manager.pairing
    val pairingState: StateFlow<PairingState> = manager.pairingState
    val autoSync: StateFlow<Boolean> = manager.autoSync

    fun hasNetworkPermission() = manager.hasNetworkPermission()

    /** Call after the user answers the local network permission request. */
    fun permissionChanged() = manager.onAppVisible()

    fun startPairing() = manager.startPairing()
    fun answerComparison(match: Boolean) = manager.answerComparison(match)
    fun cancelPairing() = manager.cancelPairing()
    fun pairingResultShown() = manager.pairingResultShown()

    fun syncNow() = manager.syncNow()
    fun cancelSync() = manager.cancelSync()
    fun setAutoSync(enabled: Boolean) = manager.setAutoSync(enabled)
    fun unpair() = manager.unpair()

    // Leaving the screen stops pairing; syncing carries on.
    override fun onCleared() {
        manager.cancelPairing()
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
