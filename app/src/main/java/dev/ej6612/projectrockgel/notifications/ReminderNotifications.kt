// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.ej6612.projectrockgel.MainActivity
import dev.ej6612.projectrockgel.R
import dev.ej6612.projectrockgel.data.local.relation.ChecklistWithDetails
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import dev.ej6612.projectrockgel.ui.calendar.CalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.calendar.formatShortDate
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Showing reminder notifications: for events (SRS R9.2) and for
 * checklist dates.
 */
object ReminderNotifications {

    // The "Reminders" category the user sees in the app's notification
    // settings. Renaming the ID would create a second category, so keep it.
    private const val CHANNEL_ID = "event_reminders"

    /**
     * Creates the notification channel. Safe to call every time the app
     * starts: Android ignores it if the channel already exists.
     */
    fun createChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Reminders",
            // High: pops up on screen, since a reminder is time-sensitive.
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Reminders for your scheduled events and checklists"
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /**
     * True if the app may show notifications: the user allowed them
     * (SRS R9.1) and hasn't turned them off in the phone's settings.
     */
    fun areAllowed(context: Context): Boolean {
        return !needsPermission(context) &&
                NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * True if Android must still ask the user before the app may show
     * notifications (Android 13+ and permission not given yet). False when
     * the permission is granted, or the phone doesn't need to ask.
     */
    fun needsPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED

    /** Opens this app's notification settings, where the user can turn them on. */
    fun openSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // Some phones lack this screen; nothing more the app can do.
        }
    }

    /**
     * Shows the reminder for [event], e.g. "Ceremony / Starts at 3:00 PM ·
     * Town Hall". Tapping it opens the event's page.
     */
    fun showForEvent(context: Context, event: Event) {
        val time = formatTime(context, event.start.toLocalTime())
        val customAt = event.customReminderAt
        val timing = when {
            event.reminderMinutesBefore == 0 || customAt == event.start -> "Starting now"
            // A custom reminder can be set for after the event has started.
            customAt != null && customAt.isAfter(event.start) -> "Started at $time"
            event.start.toLocalDate() == LocalDate.now() -> "Starts at $time"
            // e.g. a reminder a day ahead: "Sat, Apr 17 at 3:00 PM".
            else -> "${formatShortDate(event.start.toLocalDate())} at $time"
        }
        show(
            context = context,
            key = ReminderKey.ForEvent(event.id),
            title = event.title,
            text = if (event.location.isBlank()) timing else "$timing · ${event.location}",
            whenMillis = event.start.toEpochMillisHere(),
            contentIntent = openScreenIntent(
                context,
                extraName = MainActivity.EXTRA_OPEN_EVENT_ID,
                id = event.id
            )
        )
    }

    /**
     * Shows the reminder for one of a checklist's dates, e.g.
     * "Pack for the honeymoon / Due today at 3:00 PM · 3 of 10 done".
     * Tapping it opens the checklist's page.
     */
    fun showForChecklist(
        context: Context,
        details: ChecklistWithDetails,
        checklistDate: ChecklistDate
    ) {
        val day = if (checklistDate.date == LocalDate.now()) {
            "today"
        } else {
            formatShortDate(checklistDate.date)
        }
        val due = checklistDate.time
            ?.let { "Due $day at ${formatTime(context, it)}" }
            ?: "Due $day"
        val total = details.items.size
        val progress = if (total > 0) " · ${details.completedCount} of $total done" else ""

        show(
            context = context,
            key = ReminderKey.ForChecklistDate(details.checklist.id, checklistDate.date),
            title = details.checklist.title,
            text = due + progress,
            whenMillis = checklistDate.reminderDateTime.toEpochMillisHere(),
            contentIntent = openScreenIntent(
                context,
                extraName = MainActivity.EXTRA_OPEN_CHECKLIST_ID,
                id = details.checklist.id
            )
        )
    }

    /** Posts a reminder notification. Does nothing if notifications aren't allowed. */
    private fun show(
        context: Context,
        key: ReminderKey,
        title: String,
        text: String,
        whenMillis: Long,
        contentIntent: PendingIntent
    ) {
        if (!areAllowed(context)) return

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_reminder)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            // Show when the event starts (or the checklist is due) as the
            // notification's time.
            .setWhen(whenMillis)
            .setShowWhen(true)
            .setAutoCancel(true)
            .build()

        try {
            // One notification per reminder: a newer one for the same event
            // or checklist date replaces the older one.
            NotificationManagerCompat.from(context).notify(key.id.hashCode(), notification)
        } catch (_: SecurityException) {
            // Permission was taken away a moment ago; nothing to show.
        }
    }

    /** e.g. "15:30" or "3:30 PM", following the phone's 12/24-hour setting. */
    private fun formatTime(context: Context, time: LocalTime): String =
        CalendarTimeFormatter(DateFormat.is24HourFormat(context)).formatTime(time)

    private fun LocalDateTime.toEpochMillisHere(): Long =
        atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /**
     * Opens the app on an event's or checklist's page: MainActivity reads
     * [extraName] (its EXTRA_OPEN_EVENT_ID or EXTRA_OPEN_CHECKLIST_ID).
     */
    private fun openScreenIntent(context: Context, extraName: String, id: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            // A unique address per item, so each notification opens its own page.
            .setData(Uri.parse("projectrockgel://open/$extraName/${Uri.encode(id)}"))
            .putExtra(extraName, id)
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
