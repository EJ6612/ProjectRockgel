// SPDX-License-Identifier: GPL-3.0-or-later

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
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Identifies one reminder, and its alarm. Saved as text ([id]) so alarms can
 * be found again later, e.g. "event/<event id>" or
 * "checklist/<checklist id>/2027-04-17".
 */
sealed interface ReminderKey {
    val id: String

    /** An event's reminder (SRS R3.2d, R9.2). */
    data class ForEvent(val eventId: String) : ReminderKey {
        override val id: String get() = "$EVENT_PREFIX/$eventId"
    }

    /** The reminder for one of a checklist's dates. */
    data class ForChecklistDate(val checklistId: String, val date: LocalDate) : ReminderKey {
        override val id: String get() = "$CHECKLIST_PREFIX/$checklistId/$date"
    }

    companion object {
        const val EVENT_PREFIX = "event"
        const val CHECKLIST_PREFIX = "checklist"

        /** Reads a key back from its [id]; null if it isn't a valid key. */
        fun parse(id: String): ReminderKey? {
            val parts = id.split("/")
            return when {
                parts.size == 2 && parts[0] == EVENT_PREFIX -> ForEvent(parts[1])
                parts.size == 3 && parts[0] == CHECKLIST_PREFIX -> {
                    val date = runCatching { LocalDate.parse(parts[2]) }.getOrNull()
                    date?.let { ForChecklistDate(parts[1], it) }
                }
                else -> null
            }
        }
    }
}

/**
 * Keeps one Android alarm per upcoming reminder: event reminders
 * (SRS R9.2) and checklist date reminders (SRS R9.3).
 *
 * Instead of scheduling and cancelling reminders one at a time from every
 * place that changes them, [sync] looks at all of them and makes the alarms
 * match: it sets an alarm for every reminder still in the future, and
 * cancels alarms whose event or checklist was deleted, whose reminder was
 * turned off, or whose time has passed.
 *
 * sync runs whenever events or checklist dates change (see
 * RockgelApplication), and after anything that clears or shifts alarms: a
 * reboot, an app update, the phone's time or time zone changing (see
 * RescheduleReceiver).
 *
 * When an alarm goes off, ReminderReceiver shows the notification.
 */
object ReminderScheduler {

    // The keys (ReminderKey.id) of reminders that currently have an alarm
    // set, kept so their alarms can be cancelled later even if what they
    // belong to has been deleted. Stored in the app's private storage,
    // which is never backed up.
    private const val PREFS_NAME = "reminder_alarms"
    private const val KEY_SCHEDULED = "scheduled_reminder_keys"

    // How late a reminder may arrive when exact alarms aren't allowed
    // (see scheduleAlarm). 10 minutes is the shortest Android accepts.
    private const val INEXACT_WINDOW_MILLIS = 10 * 60 * 1000L

    // Android lets an app have at most 500 alarms set, and throws (crashing
    // the app) past that. Only the soonest reminders get alarms; the rest are
    // set as earlier ones go off (ReminderReceiver syncs again each time).
    private const val MAX_ALARMS = 400

    // Only one sync at a time, so two can't overwrite each other's saved keys.
    private val syncLock = Mutex()

    /** Reads every reminder from the database, then [sync]s their alarms. */
    suspend fun syncFromDatabase(context: Context) {
        val database = AppDatabase.getInstance(context)
        sync(
            context = context,
            events = database.eventDao().observeEvents().first(),
            checklistDates = database.checklistDao().observeReminderDates().first()
        )
    }

    /**
     * Makes the alarms match the reminders: see the class description.
     *
     * @param events every event in the app, not just the changed ones.
     * @param checklistDates every checklist date with its reminder on.
     */
    suspend fun sync(
        context: Context,
        events: List<Event>,
        checklistDates: List<ChecklistDate>
    ) = syncLock.withLock {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = Instant.now()

        // Every reminder with the time it is due...
        val allReminders: List<Pair<String, Instant?>> =
            events.map { ReminderKey.ForEvent(it.id).id to reminderTime(it) } +
                    checklistDates.map {
                        ReminderKey.ForChecklistDate(it.checklistId, it.date).id to reminderTime(it)
                    }
        // ...keeping the soonest of those still to come.
        val upcoming: Map<String, Instant> = allReminders
            .mapNotNull { (key, time) -> time?.takeIf { it.isAfter(now) }?.let { key to it } }
            .sortedBy { (_, time) -> time }
            .take(MAX_ALARMS)
            .toMap()

        // Cancel alarms that are no longer wanted.
        val previouslyScheduled = prefs.getStringSet(KEY_SCHEDULED, emptySet()).orEmpty()
        (previouslyScheduled - upcoming.keys).forEach { key ->
            cancelAlarm(appContext, key)
        }

        // Set (or move) the rest. Setting an alarm that already exists
        // replaces it, so a reminder whose time changed is simply moved.
        upcoming.forEach { (key, time) ->
            scheduleAlarm(appContext, key, time)
        }

        prefs.edit { putStringSet(KEY_SCHEDULED, upcoming.keys) }
    }

    /**
     * When [event]'s reminder is due: its custom date and time if it has one,
     * otherwise the chosen number of minutes before it starts. null if it has
     * no reminder.
     *
     * Times have no time zone (see Event), so they are read in the phone's
     * current time zone.
     */
    fun reminderTime(event: Event): Instant? {
        event.customReminderAt?.let { return it.toInstantHere() }
        val minutesBefore = event.reminderMinutesBefore ?: return null
        return event.start.minusMinutes(minutesBefore.toLong()).toInstantHere()
    }

    /**
     * When a checklist date's reminder is due: its time that day, or 00:00
     * if no time is set. null if its reminder is off.
     */
    fun reminderTime(checklistDate: ChecklistDate): Instant? =
        if (checklistDate.remind) checklistDate.reminderDateTime.toInstantHere() else null

    private fun LocalDateTime.toInstantHere(): Instant =
        atZone(ZoneId.systemDefault()).toInstant()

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

    private fun scheduleAlarm(context: Context, key: String, time: Instant) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pendingIntent = alarmPendingIntent(context, key, time.toEpochMilli())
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

    private fun cancelAlarm(context: Context, key: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        alarmManager.cancel(alarmPendingIntent(context, key, triggerAtMillis = 0L))
    }

    /**
     * The message the alarm sends to ReminderReceiver.
     *
     * Android tells alarms apart by their Intent's data (not its extras), so
     * each reminder gets its own address, e.g.
     * "projectrockgel://reminder/event/<id>". Building it again with the same
     * key finds the same alarm, which is how [cancelAlarm] works.
     */
    private fun alarmPendingIntent(
        context: Context,
        key: String,
        triggerAtMillis: Long
    ): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setData(Uri.parse("projectrockgel://reminder/$key"))
            .putExtra(ReminderReceiver.EXTRA_REMINDER_KEY, key)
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
