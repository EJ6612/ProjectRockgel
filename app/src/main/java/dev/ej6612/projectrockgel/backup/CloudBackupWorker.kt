// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.ej6612.projectrockgel.data.preferences.AutoBackupFrequency
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.sync.sharing.AccountManager
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Automatic cloud backups (SRS R11.7b): every day or week, while cloud backup
 * is on and an account is signed in, uploads a backup to the account's server.
 * Runs only with a network connection; WorkManager keeps the schedule across
 * restarts.
 */
class CloudBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val settings = UserPreferencesRepository.getInstance(applicationContext).backupPreferences.first()
        if (!settings.cloudBackupOn || settings.cloudBackupFrequency == AutoBackupFrequency.Off) return Result.success()
        if (AccountManager.getInstance(applicationContext).account.value == null) return Result.success()
        return try {
            CloudBackupRepository.getInstance(applicationContext).backUpNow()
            Result.success()
        } catch (e: CancellationException) {
            throw e // Android stopped the work; it runs again later.
        } catch (e: Exception) {
            // Recorded, and shown on the Backup screen; the next scheduled run tries again.
            Result.failure()
        }
    }

    companion object {
        /** The unique name the schedule is kept under. */
        const val WORK_NAME = "cloud_backup"

        /**
         * Starts, changes or stops the schedule to match the settings. Call
         * whenever cloud backup is turned on or off, or its frequency changes.
         */
        fun schedule(context: Context, on: Boolean, frequency: AutoBackupFrequency) {
            val workManager = WorkManager.getInstance(context)
            val days = when (frequency) {
                AutoBackupFrequency.Daily -> 1L
                AutoBackupFrequency.Weekly -> 7L
                AutoBackupFrequency.Off -> 0L
            }
            if (!on || days == 0L) {
                workManager.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<CloudBackupWorker>(days, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
