// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.R
import dev.ej6612.projectrockgel.backup.AutoBackupWorker
import dev.ej6612.projectrockgel.backup.BackupData
import dev.ej6612.projectrockgel.backup.BackupRepository
import dev.ej6612.projectrockgel.backup.OpenedBackup
import dev.ej6612.projectrockgel.backup.RestoreException
import dev.ej6612.projectrockgel.backup.RestoreProblem
import dev.ej6612.projectrockgel.data.preferences.AutoBackupFrequency
import dev.ej6612.projectrockgel.data.preferences.BackupPreferences
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.data.preferences.UserProfile
import dev.ej6612.projectrockgel.sync.group.CloudApi
import dev.ej6612.projectrockgel.sync.group.GroupState
import dev.ej6612.projectrockgel.sync.group.Role
import dev.ej6612.projectrockgel.sync.sharing.GroupSyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

/** Where a restore is up to. */
sealed interface RestoreState {
    /** Nothing happening. */
    data object Idle : RestoreState

    /** Reading or restoring the file. */
    data object Working : RestoreState

    /**
     * The backup is encrypted with a code this phone doesn't have: ask for it.
     * @property wrongCode true after the user typed a code that didn't work.
     */
    data class NeedsCode(val wrongCode: Boolean) : RestoreState

    /**
     * Done. [profile] is the couple's details from the backup, or null if
     * they couldn't be read.
     */
    data class Restored(val profile: UserProfile?) : RestoreState
}

/** The team cloud's daily backups (SRS R11.7f). */
sealed interface CloudList {
    /** No online wedding team, so no team cloud. */
    data object NoTeam : CloudList
    data object Loading : CloudList
    data class Loaded(val backups: List<GroupSyncManager.TeamBackup>) : CloudList
    data class Failed(val message: String) : CloudList
}

/**
 * Drives the Backup & restore screen (SRS R10) and the "Restore from a
 * backup" option in onboarding (SRS R2.2).
 *
 * @param restoreProfile restore the couple's details along with everything
 *   else. Onboarding turns this off and saves them itself when it finishes.
 */
class BackupViewModel(
    private val application: Application,
    private val restoreProfile: Boolean
) : ViewModel() {

    private val repository = BackupRepository.getInstance(application)
    private val preferences = UserPreferencesRepository.getInstance(application)
    private val team = GroupSyncManager.getInstance(application)

    /** This phone's wedding team, whose server keeps the team cloud (SRS R11.7); null if none. */
    val group: StateFlow<GroupState?> = team.group

    /** True while a partner's restore of a team cloud backup is under way. */
    var isCloudWorking by mutableStateOf(false)
        private set

    /** The team cloud's backups. */
    var cloudList by mutableStateOf<CloudList>(CloudList.NoTeam)
        private set

    /** The backup settings; null until read. */
    val settings: StateFlow<BackupPreferences?> = preferences.backupPreferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The name of the automatic backup folder, as its app shows it; null if none. */
    val autoBackupFolderName: StateFlow<String?> = preferences.backupPreferences
        .map { it.autoBackupFolder }
        .distinctUntilChanged() // read the name again only when the folder changes
        .map { tree -> tree?.let { backupFolderName(application, Uri.parse(it)) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** This phone's recovery code, once loaded (it is made the first time). */
    var recoveryCode by mutableStateOf<String?>(null)
        private set

    /** True while a backup is being written. */
    var isBackingUp by mutableStateOf(false)
        private set

    var restoreState by mutableStateOf<RestoreState>(RestoreState.Idle)
        private set

    /** A short message to show once (in a snackbar), or null. */
    var message by mutableStateOf<String?>(null)
        private set

    // The file being restored, kept while the user types its recovery code.
    private var pendingBackup: OpenedBackup? = null

    init {
        viewModelScope.launch { recoveryCode = repository.recoveryCode() }
    }

    fun messageShown() {
        message = null
    }

    fun setEncrypt(encrypt: Boolean) {
        viewModelScope.launch { preferences.setBackupEncrypt(encrypt) }
    }

    /** Writes a backup to [uri], a file the user just made with the "save as" picker. */
    fun backUpTo(uri: Uri) {
        if (isBackingUp) return
        isBackingUp = true
        viewModelScope.launch {
            message = try {
                repository.writeBackup(uri)
                "Backup saved"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't save the backup. Try another place."
            } finally {
                isBackingUp = false
            }
        }
    }

    /**
     * Uses [uri], a folder the user just chose, for automatic backups.
     * Keeps permission to write there after the phone restarts, and turns
     * on weekly backups if they were off.
     */
    fun setAutoBackupFolder(uri: Uri) {
        viewModelScope.launch {
            val resolver = application.contentResolver
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            try {
                resolver.takePersistableUriPermission(uri, flags)
            } catch (e: SecurityException) {
                message = "That folder can't be used. Choose another."
                return@launch
            }

            // Let go of the old folder, unless the same one was picked again.
            val old = preferences.backupPreferences.first().autoBackupFolder
            if (old != null && old != uri.toString()) {
                runCatching { resolver.releasePersistableUriPermission(Uri.parse(old), flags) }
            }

            preferences.setAutoBackupFolder(uri.toString())
            var frequency = preferences.backupPreferences.first().autoBackupFrequency
            if (frequency == AutoBackupFrequency.Off) {
                frequency = AutoBackupFrequency.Weekly
                preferences.setAutoBackupFrequency(frequency)
            }
            AutoBackupWorker.schedule(application, frequency, hasFolder = true)
        }
    }

    fun setAutoBackupFrequency(frequency: AutoBackupFrequency) {
        viewModelScope.launch {
            preferences.setAutoBackupFrequency(frequency)
            val hasFolder = preferences.backupPreferences.first().autoBackupFolder != null
            AutoBackupWorker.schedule(application, frequency, hasFolder)
        }
    }

    // ---- The team cloud (SRS R11.7) ----

    /** True if this phone's member may restore a team cloud backup: partners only (R11.7f). */
    fun canRestoreCloud(): Boolean = team.canRestoreBackups()

    /** Lists the team cloud's backups; with no online team, there are none. */
    fun loadCloudBackups() {
        val state = team.group.value
        if (state == null || state.removed || state.group.server == null) {
            cloudList = CloudList.NoTeam
            return
        }
        cloudList = CloudList.Loading
        viewModelScope.launch {
            cloudList = try {
                CloudList.Loaded(team.cloudBackups())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CloudList.Failed("Couldn't get the team cloud's backups. Check your internet connection.")
            }
        }
    }

    /**
     * Restores [backup] for the whole team (SRS R11.7f), once a partner
     * confirmed. A problem shows on the Sync and Wedding team screens'
     * status, and here as a message.
     */
    fun restoreFromCloud(backup: CloudApi.CloudBackup) {
        if (isCloudWorking || team.group.value?.role != Role.Partner) return
        isCloudWorking = true
        viewModelScope.launch {
            try {
                val ok = team.restoreBackup(backup)
                message = if (ok) {
                    "Restored the backup of ${backup.day} for the whole team"
                } else {
                    team.status.value.problem ?: "Couldn't restore that backup. Nothing was changed."
                }
                if (!ok) team.dismissProblem()
            } finally {
                isCloudWorking = false
            }
        }
    }

    /** Reads the backup at [uri] and restores it, asking for its code if needed. */
    fun startRestore(uri: Uri) {
        if (restoreState == RestoreState.Working) return
        restoreState = RestoreState.Working
        viewModelScope.launch {
            try {
                val backup = repository.open(uri)
                pendingBackup = backup
                finishRestore(backup, typedCode = null)
            } catch (e: RestoreException) {
                fail(e.problem)
            }
        }
    }

    /** Tries the recovery code the user typed. */
    fun submitRecoveryCode(code: String) {
        val backup = pendingBackup ?: return
        restoreState = RestoreState.Working
        viewModelScope.launch { finishRestore(backup, typedCode = code) }
    }

    /** Gives up on the restore in progress. Nothing has been changed. */
    fun cancelRestore() {
        pendingBackup = null
        restoreState = RestoreState.Idle
    }

    /** Call once the screen has handled [RestoreState.Restored]. */
    fun restoreHandled() {
        restoreState = RestoreState.Idle
    }

    private suspend fun finishRestore(backup: OpenedBackup, typedCode: String?) {
        val data: BackupData
        try {
            data = repository.decode(backup, typedCode)
        } catch (e: RestoreException) {
            if (e.problem == RestoreProblem.WrongRecoveryCode) {
                // The saved code didn't work: ask. A typed one didn't either: say so.
                restoreState = RestoreState.NeedsCode(wrongCode = typedCode != null)
            } else {
                fail(e.problem)
            }
            return
        }

        try {
            repository.restore(data, restoreProfile)
        } catch (e: RestoreException) {
            fail(e.problem)
            return
        }
        pendingBackup = null
        recoveryCode = repository.recoveryCode() // may be the backup's code now
        if (restoreProfile) message = "Backup restored"
        restoreState = RestoreState.Restored(repository.profileOf(data))
    }

    /** SRS R10.4: say why, and leave everything as it was. */
    private fun fail(problem: RestoreProblem) {
        pendingBackup = null
        restoreState = RestoreState.Idle
        val appName = application.getString(R.string.app_name)
        message = when (problem) {
            RestoreProblem.NotABackup -> "This file isn't a $appName backup. Nothing was changed."
            RestoreProblem.NewerVersion ->
                "This backup was made by a newer version of $appName. Update the app, then try again."
            RestoreProblem.Damaged -> "This backup is damaged and can't be restored. Nothing was changed."
            RestoreProblem.WrongRecoveryCode -> "Wrong recovery code. Nothing was changed."
            RestoreProblem.WrongAccount ->
                "This is a cloud backup from an older version of $appName, which can't be restored. Nothing was changed."
        }
    }

    companion object {
        /** The name the "save as" picker suggests, e.g. "rockgel-backup-2026-12-06.zip". */
        fun suggestedFileName(today: LocalDate = LocalDate.now()) = "rockgel-backup-$today.zip"
    }
}

class BackupViewModelFactory(
    private val application: Application,
    private val restoreProfile: Boolean = true
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(BackupViewModel::class.java)) {
            return BackupViewModel(application, restoreProfile) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

/**
 * The name of the automatic backup folder [tree], as the app it belongs to
 * shows it (e.g. "Backups" in Google Drive). Null if it can't be read, e.g.
 * once the folder is deleted. Also used by the Sync screen's backup card.
 */
internal suspend fun backupFolderName(context: Context, tree: Uri): String? =
    withContext(Dispatchers.IO) {
        runCatching {
            val document = DocumentsContract.buildDocumentUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree)
            )
            context.contentResolver.query(
                document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
            )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
    }
