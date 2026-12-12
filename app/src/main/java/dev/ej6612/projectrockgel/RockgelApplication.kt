// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel

import android.app.Application
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.notifications.ReminderNotifications
import dev.ej6612.projectrockgel.notifications.ReminderScheduler
import dev.ej6612.projectrockgel.sync.SyncNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * App-wide setup, run once each time the app's process starts (before any
 * screen). Named in the manifest's <application android:name>.
 */
class RockgelApplication : Application() {

    // Lives as long as the app's process, for work not tied to a screen.
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()

        ReminderNotifications.createChannel(this)
        SyncNotifications.createChannels(this)

        // Keep the reminder alarms in step with the events (SRS R9.6) and
        // checklist dates. Room re-sends the full lists after every change,
        // from any screen, so adding, editing or deleting one updates its alarm.
        val database = AppDatabase.getInstance(this)
        appScope.launch {
            combine(
                database.eventDao().observeEvents(),
                database.checklistDao().observeReminderDates()
            ) { events, checklistDates -> events to checklistDates }
                .collect { (events, checklistDates) ->
                    ReminderScheduler.sync(this@RockgelApplication, events, checklistDates)
                }
        }
    }
}
