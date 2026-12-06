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
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.ui.calendar.CalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.calendar.formatDayButtonLabel
import java.time.LocalDate
import java.time.ZoneId

/**
 * Showing event reminder notifications (SRS 2.2.4.5).
 */
object ReminderNotifications {

    // The "Event reminders" category the user sees in the app's notification
    // settings. Renaming the ID would create a second category, so keep it.
    private const val CHANNEL_ID = "event_reminders"

    /**
     * Creates the notification channel. Safe to call every time the app
     * starts: Android ignores it if the channel already exists.
     */
    fun createChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Event reminders",
            // High: pops up on screen, since a reminder is time-sensitive.
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Reminders before your scheduled events"
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /**
     * True if the app may show notifications: the user allowed them
     * (SRS 1.3.1) and hasn't turned them off in the phone's settings.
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
     * Town Hall". Tapping it opens the event's page. Does nothing if
     * notifications aren't allowed.
     */
    fun show(context: Context, event: Event) {
        if (!areAllowed(context)) return

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_event)
            .setContentTitle(event.title)
            .setContentText(describeTiming(context, event))
            .setContentIntent(openEventIntent(context, event.id))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            // Show the event's start time as the notification's time.
            .setWhen(event.start.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
            .setShowWhen(true)
            .setAutoCancel(true)
            .build()

        try {
            // One notification per event: a newer reminder for the same event
            // replaces the older one.
            NotificationManagerCompat.from(context).notify(event.id.hashCode(), notification)
        } catch (_: SecurityException) {
            // Permission was taken away a moment ago; nothing to show.
        }
    }

    /**
     * The notification's text: when the event starts, and where.
     * e.g. "Starting now", "Starts at 3:00 PM · Town Hall",
     * or "Sat, Apr 17 at 3:00 PM" for a reminder a day ahead.
     */
    private fun describeTiming(context: Context, event: Event): String {
        val time = CalendarTimeFormatter(DateFormat.is24HourFormat(context))
            .formatTime(event.start.toLocalTime())
        val timing = when {
            event.reminderMinutesBefore == 0 -> "Starting now"
            event.start.toLocalDate() == LocalDate.now() -> "Starts at $time"
            else -> "${formatDayButtonLabel(event.start.toLocalDate())} at $time"
        }
        return if (event.location.isBlank()) timing else "$timing · ${event.location}"
    }

    /** Opens the app on [eventId]'s page (see MainActivity.EXTRA_OPEN_EVENT_ID). */
    private fun openEventIntent(context: Context, eventId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            // A unique address per event, so each notification opens its own event.
            .setData(Uri.parse("projectrockgel://event/${Uri.encode(eventId)}"))
            .putExtra(MainActivity.EXTRA_OPEN_EVENT_ID, eventId)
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
