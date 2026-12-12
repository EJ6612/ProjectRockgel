// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.ej6612.projectrockgel.backup.AutoBackupWorker
import dev.ej6612.projectrockgel.backup.CloudBackupWorker
import dev.ej6612.projectrockgel.data.preferences.AutoBackupFrequency
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.sync.PairingState
import dev.ej6612.projectrockgel.sync.SyncManager
import dev.ej6612.projectrockgel.sync.SyncPairing
import dev.ej6612.projectrockgel.sync.SyncStatus
import dev.ej6612.projectrockgel.sync.sharing.AccountManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The backups that run by themselves, at a glance, for the Sync screen's
 * Backup & restore card (SRS R10.6, R11.7).
 *
 * Automatic backups to a folder:
 * @property fileFrequency how often they're made; Off if they're off or no
 *   folder is chosen.
 * @property folderName the folder's name, if it can be read.
 * @property lastFileAt when the last one was made (ISO-8601), if ever.
 * @property fileFailed whether the last one failed.
 * @property fileRunning whether a scheduled one is being made now.
 *
 * Cloud backups:
 * @property cloudServer the signed-in account's server; null if signed out,
 *   when cloud backup can't be used.
 * @property cloudOn whether cloud backup is on (and signed in).
 * @property cloudFrequency how often they're made; Off for only when the
 *   user taps Back up.
 * @property lastCloudAt when the last one was made (ISO-8601), if ever.
 * @property cloudFailed whether the last one failed.
 * @property cloudRunning whether a scheduled one is being made now (one the
 *   user starts with Back up now shows on the Backup & restore page instead).
 */
data class BackupSummary(
    val fileFrequency: AutoBackupFrequency = AutoBackupFrequency.Off,
    val folderName: String? = null,
    val lastFileAt: String? = null,
    val fileFailed: Boolean = false,
    val fileRunning: Boolean = false,
    val cloudServer: String? = null,
    val cloudOn: Boolean = false,
    val cloudFrequency: AutoBackupFrequency = AutoBackupFrequency.Daily,
    val lastCloudAt: String? = null,
    val cloudFailed: Boolean = false,
    val cloudRunning: Boolean = false
) {
    val fileOn: Boolean get() = fileFrequency != AutoBackupFrequency.Off
}

/**
 * Drives the Sync screen's Wi-Fi sync with the partner's phone, and its
 * summary of backups. The work itself is done by [SyncManager].
 */
class SyncViewModel(application: Application) : ViewModel() {

    private val manager = SyncManager.getInstance(application)
    private val preferences = UserPreferencesRepository.getInstance(application)
    private val workManager = WorkManager.getInstance(application)

    /** Whether a phone in an online team also syncs over Wi-Fi (SRS R13). */
    val wifiSyncWithTeam: StateFlow<Boolean> = preferences.wifiSyncWithTeam
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setWifiSyncWithTeam(on: Boolean) {
        viewModelScope.launch { preferences.setWifiSyncWithTeam(on) }
    }

    /** The automatic backup folder's name; read again only when the folder changes. */
    private val backupFolder: Flow<String?> = preferences.backupPreferences
        .map { it.autoBackupFolder }
        .distinctUntilChanged()
        .map { tree -> tree?.let { backupFolderName(application, Uri.parse(it)) } }

    /** The automatic backups, and whether one is being made now. */
    val backupSummary: StateFlow<BackupSummary> =
        combine(
            preferences.backupPreferences,
            AccountManager.getInstance(application).account,
            backupFolder,
            isRunning(AutoBackupWorker.WORK_NAME),
            isRunning(CloudBackupWorker.WORK_NAME)
        ) { prefs, account, folder, fileRunning, cloudRunning ->
            BackupSummary(
                fileFrequency = if (prefs.autoBackupFolder == null) AutoBackupFrequency.Off else prefs.autoBackupFrequency,
                folderName = folder,
                lastFileAt = prefs.lastAutoBackupAt,
                fileFailed = prefs.lastAutoBackupFailed,
                fileRunning = fileRunning,
                cloudServer = account?.server,
                cloudOn = account != null && prefs.cloudBackupOn,
                cloudFrequency = prefs.cloudBackupFrequency,
                lastCloudAt = prefs.lastCloudBackupAt,
                cloudFailed = prefs.lastCloudBackupFailed,
                cloudRunning = cloudRunning
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupSummary())

    /** Whether the scheduled backup worker named [workName] is making a backup now. */
    private fun isRunning(workName: String): Flow<Boolean> =
        workManager.getWorkInfosForUniqueWorkFlow(workName)
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
            .distinctUntilChanged()

    val status: StateFlow<SyncStatus> = manager.status
    val pairing: StateFlow<SyncPairing?> = manager.pairing
    val pairingState: StateFlow<PairingState> = manager.pairingState

    fun hasNetworkPermission() = manager.hasNetworkPermission()

    /** Call after the user answers the local network permission request. */
    fun permissionChanged() = manager.onAppVisible()

    fun startPairing() = manager.startPairing()
    fun answerComparison(match: Boolean) = manager.answerComparison(match)
    fun cancelPairing() = manager.cancelPairing()
    fun pairingResultShown() = manager.pairingResultShown()

    fun syncNow() = manager.syncNow()
    fun cancelSync() = manager.cancelSync()
    fun screenShown(shown: Boolean) = manager.onSyncScreenShown(shown)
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
