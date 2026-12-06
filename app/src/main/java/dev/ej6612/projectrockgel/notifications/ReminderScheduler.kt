package dev.ej6612.projectrockgel.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.model.Event
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId

/**
 * Keeps one Android alarm per upcoming event reminder (SRS 2.2.4.5).
 *
 * Instead of scheduling and cancelling reminders one at a time from every
 * place that changes an event, [sync] looks at all events and makes the
 * alarms match: it sets an alarm for every reminder still in the future, and
 * cancels alarms for events that were deleted, had their reminder turned
 * off, or whose reminder time has passed.
 *
 * sync runs whenever the events table changes (see RockgelApplication), and
 * after anything that clears or shifts alarms: a reboot, an app update, the
 * phone's time or time zone changing (see RescheduleReceiver).
 *
 * When an alarm goes off, ReminderReceiver shows the notification.
 */
object ReminderScheduler {

    // The IDs of events that currently have an alarm set, kept so their
    // alarms can be cancelled later even if the event has been deleted.
    // Stored in the app's private storage, which is never backed up.
    private const val PREFS_NAME = "reminder_alarms"
    private const val KEY_SCHEDULED_IDS = "scheduled_event_ids"

    // How late a reminder may arrive when exact alarms aren't allowed
    // (see scheduleAlarm). 10 minutes is the shortest Android accepts.
    private const val INEXACT_WINDOW_MILLIS = 10 * 60 * 1000L

    // Only one sync at a time, so two can't overwrite each other's saved IDs.
    private val syncLock = Mutex()

    /** Reads every event from the database, then [sync]s their alarms. */
    suspend fun syncFromDatabase(context: Context) {
        val events = AppDatabase.getInstance(context).eventDao().observeEvents().first()
        sync(context, events)
    }

    /**
     * Makes the alarms match [events]: see the class description.
     *
     * @param events every event in the app, not just the changed ones.
     */
    suspend fun sync(context: Context, events: List<Event>) = syncLock.withLock {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = Instant.now()

        // Events whose reminder is still to come, with the time it is due.
        val upcoming = events.mapNotNull { event ->
            reminderTime(event)?.takeIf { it.isAfter(now) }?.let { time -> event.id to time }
        }.toMap()

        // Cancel alarms that are no longer wanted.
        val previouslyScheduled = prefs.getStringSet(KEY_SCHEDULED_IDS, emptySet()).orEmpty()
        (previouslyScheduled - upcoming.keys).forEach { eventId ->
            cancelAlarm(appContext, eventId)
        }

        // Set (or move) the rest. Setting an alarm that already exists
        // replaces it, so an event whose time changed is simply moved.
        upcoming.forEach { (eventId, time) ->
            scheduleAlarm(appContext, eventId, time)
        }

        prefs.edit { putStringSet(KEY_SCHEDULED_IDS, upcoming.keys) }
    }

    /**
     * When [event]'s reminder is due, or null if it has no reminder.
     *
     * Event times have no time zone (see Event), so they are read in the
     * phone's current time zone.
     */
    fun reminderTime(event: Event): Instant? {
        val minutesBefore = event.reminderMinutesBefore ?: return null
        return event.start
            .minusMinutes(minutesBefore.toLong())
            .atZone(ZoneId.systemDefault())
            .toInstant()
    }

    /**
     * True if alarms can go off at the exact minute. Android 12 and later
     * need the user's permission for this ("Alarms & reminders" in the app's
     * settings); without it, reminders can arrive up to 10 minutes late.
     */
    fun canUseExactAlarms(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /**
     * Opens the "Alarms & reminders" setting for this app (Android 12+), where
     * the user can allow exact alarms. Does nothing on older Android, which
     * doesn't need it.
     */
    fun openExactAlarmSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val intent = Intent(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            Uri.parse("package:${context.packageName}")
        )
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // Some phones lack this screen; reminders still work, a little late.
        }
    }

    private fun scheduleAlarm(context: Context, eventId: String, time: Instant) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pendingIntent = alarmPendingIntent(context, eventId, time.toEpochMilli())
        val triggerAtMillis = time.toEpochMilli()

        if (canUseExactAlarms(context)) {
            try {
                // On time, even while the phone is idle (Doze).
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
                return
            } catch (_: SecurityException) {
                // The permission was taken away a moment ago; fall through.
            }
        }

        // Without permission for exact alarms, ask for the alarm to go off
        // within 10 minutes of the reminder time instead.
        alarmManager.setWindow(
            AlarmManager.RTC_WAKEUP,
            triggerAtMillis,
            INEXACT_WINDOW_MILLIS,
            pendingIntent
        )
    }

    private fun cancelAlarm(context: Context, eventId: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        alarmManager.cancel(alarmPendingIntent(context, eventId, triggerAtMillis = 0L))
    }

    /**
     * The message the alarm sends to ReminderReceiver.
     *
     * Android tells alarms apart by their Intent's data (not its extras), so
     * each event gets its own address, e.g. "projectrockgel://reminder/<id>".
     * Building it again with the same ID finds the same alarm, which is how
     * [cancelAlarm] works.
     */
    private fun alarmPendingIntent(
        context: Context,
        eventId: String,
        triggerAtMillis: Long
    ): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setData(Uri.parse("projectrockgel://reminder/${Uri.encode(eventId)}"))
            .putExtra(ReminderReceiver.EXTRA_EVENT_ID, eventId)
            .putExtra(ReminderReceiver.EXTRA_TRIGGER_AT_MILLIS, triggerAtMillis)

        return PendingIntent.getBroadcast(
            context,
            0,
            intent,
            // UPDATE_CURRENT: replace the extras of an existing alarm.
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
