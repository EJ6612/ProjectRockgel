package dev.ej6612.projectrockgel

import android.app.Application
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.notifications.ReminderNotifications
import dev.ej6612.projectrockgel.notifications.ReminderScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

        // Keep the reminder alarms in step with the events (SRS 2.2.4.5).
        // Room re-sends the full list after every change, from any screen,
        // so adding, editing or deleting an event updates its alarm.
        appScope.launch {
            AppDatabase.getInstance(this@RockgelApplication).eventDao().observeEvents()
                .collect { events -> ReminderScheduler.sync(this@RockgelApplication, events) }
        }
    }
}
