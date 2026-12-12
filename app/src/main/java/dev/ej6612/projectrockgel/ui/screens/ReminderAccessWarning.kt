// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.ej6612.projectrockgel.notifications.ReminderNotifications
import dev.ej6612.projectrockgel.notifications.ReminderScheduler

/**
 * A note under a reminder setting when reminders can't work as expected,
 * with a button to fix it:
 * - notifications are off for the app, so reminders won't show at all
 *   (SRS R9.7: the button asks for access, or opens the app's settings);
 * - exact alarms aren't allowed, so they may arrive up to 10 minutes late.
 * Shows nothing when both are fine. Used by the event and checklist editors.
 */
@Composable
internal fun ReminderAccessWarning() {
    val context = LocalContext.current

    // Checked again each time the user returns to the app, e.g. from Settings.
    var notificationsAllowed by remember { mutableStateOf(true) }
    var exactAlarmsAllowed by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        notificationsAllowed = ReminderNotifications.areAllowed(context)
        exactAlarmsAllowed = ReminderScheduler.canUseExactAlarms(context)
        onPauseOrDispose { }
    }

    // Android only shows its "Allow notifications?" pop-up a limited number
    // of times, so after asking once here, the button opens Settings instead.
    var askedForPermission by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        askedForPermission = true
        notificationsAllowed = ReminderNotifications.areAllowed(context)
    }

    when {
        !notificationsAllowed -> WarningWithAction(
            text = "Notifications are off for this app, so reminders won't appear.",
            actionLabel = "Turn on",
            onAction = {
                if (ReminderNotifications.needsPermission(context) && !askedForPermission &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ) {
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    ReminderNotifications.openSettings(context)
                }
            }
        )

        !exactAlarmsAllowed -> WarningWithAction(
            text = "Reminders may arrive up to 10 minutes late.",
            actionLabel = "Allow exact timing",
            onAction = { ReminderScheduler.openExactAlarmSettings(context) }
        )
    }
}

/** A small note with a button after it that fixes the problem. */
@Composable
private fun WarningWithAction(text: String, actionLabel: String, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onAction) {
            Text(actionLabel)
        }
    }
}
