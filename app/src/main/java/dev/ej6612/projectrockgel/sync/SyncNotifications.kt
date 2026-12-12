// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.ej6612.projectrockgel.MainActivity
import dev.ej6612.projectrockgel.R
import dev.ej6612.projectrockgel.notifications.ReminderNotifications

/**
 * Partner sync's notifications, for a sync that carries on after the user
 * leaves the Partner sync screen:
 * - while it runs, a notification that stays until it ends ("Syncing with
 *   Sam's phone…"), and
 * - when it ends, "Sync complete" (or that it didn't finish), replacing it.
 *
 * Tapping either opens the Partner sync screen. Nothing is shown if the
 * user hasn't allowed notifications.
 */
object SyncNotifications {

    // The categories the user sees in the app's notification settings.
    // Renaming an ID would create a second category, so keep them.
    private const val PROGRESS_CHANNEL_ID = "sync_progress"
    private const val RESULT_CHANNEL_ID = "sync_result"

    /** The running sync's notification. Also used by [SyncRunWorker]. */
    const val RUNNING_ID = 5901
    private const val RESULT_ID = 5902

    /** Creates the channels. Safe to call every time the app starts. */
    fun createChannels(context: Context) {
        val progress = NotificationChannel(
            PROGRESS_CHANNEL_ID,
            "Wi-Fi sync in progress",
            // Low: shown in the shade without a sound or pop-up.
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shown while a sync with your partner's phone runs in the background"
        }
        val result = NotificationChannel(
            RESULT_CHANNEL_ID,
            "Wi-Fi sync results",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "When a sync that ran in the background finishes"
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannels(listOf(progress, result))
    }

    /**
     * The notification for a running sync, e.g. "Syncing with Sam's phone" /
     * "Searching for Sam's phone…". It can't be swiped away on older
     * Android versions; from Android 14 the user can dismiss it.
     */
    fun running(context: Context, title: String, text: String): Notification =
        NotificationCompat.Builder(context, PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openSyncScreen(context))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true) // a moving bar: how long is unknown
            .build()

    fun showRunning(context: Context, title: String, text: String) {
        post(context, RUNNING_ID, running(context, title, text))
    }

    fun cancelRunning(context: Context) {
        NotificationManagerCompat.from(context).cancel(RUNNING_ID)
    }

    /** Replaces the running notification with the result, e.g. "Sync complete". */
    fun showResult(context: Context, title: String, text: String) {
        cancelRunning(context)
        val notification = NotificationCompat.Builder(context, RESULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openSyncScreen(context))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .build()
        post(context, RESULT_ID, notification)
    }

    private fun post(context: Context, id: Int, notification: Notification) {
        if (!ReminderNotifications.areAllowed(context)) return
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            // Permission was taken away a moment ago; nothing to show.
        }
    }

    /** Opens the app on the Partner sync screen (MainActivity reads EXTRA_OPEN_SYNC). */
    private fun openSyncScreen(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setData(Uri.parse("projectrockgel://open/sync"))
            .putExtra(MainActivity.EXTRA_OPEN_SYNC, true)
            // Reuse the open app if there is one (see launchMode in the manifest).
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
