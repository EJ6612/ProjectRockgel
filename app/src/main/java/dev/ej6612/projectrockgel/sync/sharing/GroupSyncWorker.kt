package dev.ej6612.projectrockgel.sync.sharing

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Syncs with the wedding team in the background, about every 15 minutes
 * (Android's shortest interval) while there is an internet connection
 * (R11.4).
 */
class GroupSyncWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result =
        if (GroupSyncManager.getInstance(applicationContext).syncInBackground()) {
            Result.success()
        } else {
            Result.retry()
        }

    companion object {
        private const val WORK_NAME = "group_sync"

        /** Starts the background syncs; does nothing if they are already scheduled. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<GroupSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
