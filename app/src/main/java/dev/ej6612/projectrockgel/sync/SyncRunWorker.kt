// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the app running while a sync carries on in the background, after
 * the user left the app mid-sync.
 *
 * The sync itself runs in SyncManager; this only waits for it to end.
 * Android pauses apps soon after they leave the screen unless they have
 * work running, and this is that work. It runs as "expedited" work, which
 * Android starts straight away.
 */
class SyncRunWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // A sync looks for the partner for at most a minute, and each step
        // of the connection has its own time limit; this is a safety net.
        withTimeoutOrNull(MAX_WAIT_MS) {
            SyncManager.getInstance(applicationContext).awaitSyncEnd()
        }
        return Result.success()
    }

    // Before Android 12, expedited work runs as a foreground service, which
    // needs a notification: the same one the sync already shows.
    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(
            SyncNotifications.RUNNING_ID,
            SyncNotifications.running(applicationContext, "Wi-Fi sync", "Syncing in the background…")
        )

    companion object {
        private const val WORK_NAME = "partner_sync_run"
        private const val MAX_WAIT_MS = 5 * 60_000L

        fun start(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncRunWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
