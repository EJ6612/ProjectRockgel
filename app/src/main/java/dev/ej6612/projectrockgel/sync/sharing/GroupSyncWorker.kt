// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.sharing

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Syncs with the wedding team in the background on the wedding day only,
 * about every 15 minutes (Android's shortest interval) while there is an
 * internet connection. On other days the app syncs when it opens
 * ([GroupSyncManager.onAppVisible]).
 */
class GroupSyncWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val manager = GroupSyncManager.getInstance(applicationContext)
        // The day is over (or the date moved): stop, and wait for the next one.
        if (!manager.isWeddingDay()) {
            manager.updateBackgroundSync()
            return Result.success()
        }
        return if (manager.syncInBackground()) Result.success() else Result.retry()
    }

    companion object {
        private const val WORK_NAME = "group_sync"
        private const val START_NAME = "group_sync_wedding_day"

        /**
         * Sets up the background syncs for [weddingDate], or turns them off
         * when it is null (no date, or not in a team) or past:
         * every 15 minutes on the day itself, and a start at midnight
         * before it.
         */
        fun planFor(context: Context, weddingDate: LocalDate?, now: ZonedDateTime = ZonedDateTime.now()) {
            val work = WorkManager.getInstance(context)
            val today = now.toLocalDate()
            when {
                weddingDate == null || weddingDate.isBefore(today) -> {
                    work.cancelUniqueWork(START_NAME)
                    work.cancelUniqueWork(WORK_NAME)
                }
                weddingDate == today -> {
                    work.cancelUniqueWork(START_NAME)
                    val request = PeriodicWorkRequestBuilder<GroupSyncWorker>(15, TimeUnit.MINUTES)
                        .setConstraints(connected())
                        .build()
                    work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
                }
                else -> {
                    work.cancelUniqueWork(WORK_NAME)
                    val start = weddingDate.atStartOfDay(now.zone)
                    val request = OneTimeWorkRequestBuilder<WeddingDayStartWorker>()
                        .setInitialDelay(Duration.between(now, start).toMillis(), TimeUnit.MILLISECONDS)
                        .build()
                    work.enqueueUniqueWork(START_NAME, ExistingWorkPolicy.REPLACE, request)
                }
            }
        }

        private fun connected() =
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    }
}

/** Runs at midnight before the wedding day, to start [GroupSyncWorker]. */
class WeddingDayStartWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        GroupSyncManager.getInstance(applicationContext).updateBackgroundSync()
        return Result.success()
    }
}
