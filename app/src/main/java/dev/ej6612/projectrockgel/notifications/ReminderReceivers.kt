// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.ej6612.projectrockgel.data.local.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import kotlin.math.abs

/*
 * The two places Android wakes the app for reminders: an alarm going off,
 * and events that clear or shift alarms. Both are declared in the manifest.
 */

/**
 * Runs [work] off the main thread, keeping the receiver alive until it ends.
 * A receiver normally has to finish as soon as onReceive returns; goAsync
 * gives it up to about 10 seconds, plenty for a database read.
 */
private fun BroadcastReceiver.doInBackground(work: suspend () -> Unit) {
    val pendingResult = goAsync()
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        try {
            work()
        } finally {
            pendingResult.finish()
        }
    }
}

/**
 * Receives a reminder alarm set by ReminderScheduler and shows the
 * notification, for an event or a checklist date.
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(EXTRA_REMINDER_KEY)?.let { ReminderKey.parse(it) } ?: return
        val scheduledFor = intent.getLongExtra(EXTRA_TRIGGER_AT_MILLIS, 0L)

        doInBackground {
            when (key) {
                is ReminderKey.ForEvent -> showEventReminder(context, key, scheduledFor)
                is ReminderKey.ForChecklistDate -> showChecklistReminder(context, key, scheduledFor)
            }
            // Sets the next alarm, if there were more reminders than alarms
            // allowed (see ReminderScheduler).
            ReminderScheduler.syncFromDatabase(context)
        }
    }

    private suspend fun showEventReminder(
        context: Context,
        key: ReminderKey.ForEvent,
        scheduledFor: Long
    ) {
        // Read the event now, so the notification shows its latest title
        // and location. If it was deleted, there's nothing to remind about.
        val event = AppDatabase.getInstance(context).eventDao().findEvent(key.eventId) ?: return
        if (!isCurrent(ReminderScheduler.reminderTime(event), scheduledFor)) return

        ReminderNotifications.showForEvent(context, event)
    }

    private suspend fun showChecklistReminder(
        context: Context,
        key: ReminderKey.ForChecklistDate,
        scheduledFor: Long
    ) {
        val details = AppDatabase.getInstance(context).checklistDao()
            .findChecklistWithDetails(key.checklistId) ?: return
        val checklistDate = details.dates.firstOrNull { it.date == key.date } ?: return
        if (!isCurrent(ReminderScheduler.reminderTime(checklistDate), scheduledFor)) return

        // Nothing to remind about once every item is ticked off.
        if (details.items.isNotEmpty() && details.completedCount == details.items.size) return

        ReminderNotifications.showForChecklist(context, details, checklistDate)
    }

    /**
     * False for an out-of-date alarm, e.g. one set before the reminder was
     * moved or turned off; ReminderScheduler has already set the new one.
     *
     * @param currentTime when the reminder is due now, or null if it is off.
     */
    private fun isCurrent(currentTime: Instant?, scheduledFor: Long): Boolean =
        currentTime != null &&
                abs(currentTime.toEpochMilli() - scheduledFor) <= STALE_TOLERANCE_MILLIS

    companion object {
        const val EXTRA_REMINDER_KEY = "dev.ej6612.projectrockgel.extra.REMINDER_KEY"
        const val EXTRA_TRIGGER_AT_MILLIS = "dev.ej6612.projectrockgel.extra.TRIGGER_AT_MILLIS"

        // How far an alarm's time may differ from the reminder's current
        // time and still count as the same reminder.
        private const val STALE_TOLERANCE_MILLIS = 60 * 1000L
    }
}

/**
 * Sets the reminder alarms again after something clears or shifts them:
 * - the phone restarting (alarms don't survive a restart),
 * - the app being updated,
 * - the phone's time or time zone changing (event times follow the phone's
 *   time zone, see ReminderScheduler.reminderTime),
 * - the user allowing exact alarms (so existing alarms become exact).
 */
class RescheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return
        doInBackground { ReminderScheduler.syncFromDatabase(context) }
    }

    private companion object {
        // Must match the actions listed for this receiver in the manifest.
        val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        )
    }
}
