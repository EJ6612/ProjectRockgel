package dev.ej6612.projectrockgel.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ej6612.projectrockgel.R
import dev.ej6612.projectrockgel.notifications.ReminderNotifications
import dev.ej6612.projectrockgel.viewmodel.BackupViewModel
import dev.ej6612.projectrockgel.viewmodel.ProfileEditViewModel
import dev.ej6612.projectrockgel.viewmodel.RestoreState

/** The pages of onboarding, in the order the user sees them. */
private enum class OnboardingStep { Welcome, Details, Notifications }

/**
 * The setup form shown the first time the app opens (SRS 5.1).
 *
 * Three pages:
 * 1. Welcome, which also offers to restore a backup (SRS 5.3, 7.2).
 * 2. The couple's details: both names and the wedding date, all required
 *    (SRS 5.2).
 * 3. Asking for notification access, used for event reminders (SRS 1.3.1).
 *    Skipped on Android 12 and earlier, where apps don't need to ask, and
 *    when access was already given.
 *
 * Nothing is saved until the last page. Saving a complete profile is what
 * ends onboarding: MainActivity then shows the full app (SRS testing b.f).
 *
 * Restoring a backup brings back everything, then fills the form with the
 * backup's details and skips the details page (SRS 5.2, "excluding when
 * user selects 5.3"), unless the backup's details are incomplete.
 *
 * @param viewModel holds the form. The same one the Edit profile screen uses.
 * @param restoreViewModel restores a backup, without saving its details:
 *   they go into the form and are saved when onboarding finishes.
 */
@Composable
fun OnboardingScreen(viewModel: ProfileEditViewModel, restoreViewModel: BackupViewModel) {
    val context = LocalContext.current

    // Saveable so the current page survives screen rotation.
    var step by rememberSaveable { mutableStateOf(OnboardingStep.Welcome) }

    // Missing details are only shown in red after the user tries to continue.
    var showErrors by rememberSaveable { mutableStateOf(false) }

    // Saves the profile, which finishes onboarding.
    val finish: () -> Unit = { viewModel.save(onSaved = {}) }

    // The system's "Allow notifications?" pop-up. Whatever the user answers,
    // onboarding then finishes; they can change it later in phone Settings.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> finish() }

    // Android's file picker, for restoring a backup. Any type is allowed,
    // because cloud apps don't always label .zip files the same way.
    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let(restoreViewModel::startRestore) }

    // Once restored, carry on with the backup's details.
    val restoreState = restoreViewModel.restoreState
    LaunchedEffect(restoreState) {
        if (restoreState !is RestoreState.Restored) return@LaunchedEffect
        restoreViewModel.restoreHandled()
        restoreState.profile?.let(viewModel::fillFrom)
        when {
            !viewModel.form.isComplete -> step = OnboardingStep.Details
            ReminderNotifications.needsPermission(context) -> step = OnboardingStep.Notifications
            else -> finish()
        }
    }

    // Back goes to the previous page. On the first page it leaves the app as usual.
    BackHandler(enabled = step != OnboardingStep.Welcome) {
        step = OnboardingStep.entries[step.ordinal - 1]
    }

    when (step) {
        OnboardingStep.Welcome -> OnboardingPage(
            header = { AppLogo() },
            title = "Welcome to ${stringResource(R.string.app_name)}",
            body = "Plan your wedding in one place: your schedule, vendors, and " +
                    "checklists. Everything stays on your own phones.",
            primaryLabel = "Get started",
            onPrimary = { step = OnboardingStep.Details },
            primaryEnabled = restoreState == RestoreState.Idle,
            // SRS 5.3: restore instead of starting fresh.
            secondaryLabel = if (restoreState == RestoreState.Working) "Restoring…" else "Restore a backup",
            onSecondary = {
                if (restoreState == RestoreState.Idle) restoreLauncher.launch(arrayOf("*/*"))
            }
        )

        OnboardingStep.Details -> OnboardingPage(
            title = "About your wedding",
            body = "You can change these later on the Profile tab.",
            primaryLabel = "Continue",
            // Wait until any saved details have been loaded into the form.
            primaryEnabled = viewModel.isLoaded && !viewModel.isSaving,
            onPrimary = {
                if (!viewModel.form.isComplete) {
                    showErrors = true
                } else if (ReminderNotifications.needsPermission(context)) {
                    step = OnboardingStep.Notifications
                } else {
                    finish()
                }
            },
            secondaryLabel = "Back",
            onSecondary = { step = OnboardingStep.Welcome }
        ) {
            // SRS 5.2: the same fields as Edit profile.
            ProfileFormFields(
                form = viewModel.form,
                onPartnerOneNameChange = viewModel::updatePartnerOneName,
                onPartnerTwoNameChange = viewModel::updatePartnerTwoName,
                onWeddingDateChange = viewModel::setWeddingDate,
                showErrors = showErrors,
                modifier = Modifier.padding(top = 16.dp)
            )
        }

        OnboardingStep.Notifications -> OnboardingPage(
            header = { PageIcon(Icons.Outlined.Notifications) },
            title = "Stay on schedule",
            body = "Allow notifications so the app can remind you before your events.",
            primaryLabel = "Allow notifications",
            primaryEnabled = !viewModel.isSaving,
            onPrimary = {
                // Only reached on Android 13+, see ReminderNotifications.needsPermission.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    finish()
                }
            },
            secondaryLabel = "Not now",
            onSecondary = finish
        )
    }

    // An encrypted backup this phone has no code for (on a new phone, always).
    (restoreState as? RestoreState.NeedsCode)?.let { state ->
        RecoveryCodeDialog(
            wrongCode = state.wrongCode,
            onSubmit = restoreViewModel::submitRecoveryCode,
            onDismiss = restoreViewModel::cancelRestore
        )
    }

    // SRS 7.3.1: say why a file couldn't be restored.
    restoreViewModel.message?.let { message ->
        AlertDialog(
            onDismissRequest = restoreViewModel::messageShown,
            title = { Text("Couldn't restore") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = restoreViewModel::messageShown) { Text("OK") }
            }
        )
    }
}

/**
 * The layout every onboarding page shares: an optional [header] picture, a title and a
 * short explanation, any extra [content], then the buttons pinned to the
 * bottom of the screen.
 *
 * @param secondaryLabel the text button beside the main button; omit for none.
 */
@Composable
private fun OnboardingPage(
    title: String,
    body: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    header: (@Composable () -> Unit)? = null,
    primaryEnabled: Boolean = true,
    secondaryLabel: String? = null,
    onSecondary: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit = {}
) {
    Scaffold(
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // Keep the buttons above the gesture bar and the keyboard.
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (secondaryLabel != null) {
                    TextButton(onClick = onSecondary) {
                        Text(secondaryLabel)
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(onClick = onPrimary, enabled = primaryEnabled) {
                    Text(primaryLabel)
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            // Pages with a picture are centred; the details form reads top to bottom.
            horizontalAlignment = if (header != null) Alignment.CenterHorizontally else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (header != null) {
                Box(Modifier.padding(top = 48.dp, bottom = 8.dp)) {
                    header()
                }
            }

            val textAlign = if (header != null) TextAlign.Center else TextAlign.Start
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                textAlign = textAlign
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = textAlign
            )

            content()
        }
    }
}

/**
 * The app logo, drawn the way the home screen shows it: the logo's
 * foreground layer on its background colour, cropped to a circle.
 *
 * The launcher icon itself is an adaptive icon, which Compose can't draw, so
 * its two layers are drawn here instead. Only the middle 72 of the
 * foreground's 108 units is meant to be visible (Android's adaptive-icon safe
 * zone), so the picture is drawn 108/72 = 1.5 times the circle's size and the
 * edges are cropped off.
 */
@Composable
private fun AppLogo() {
    Box(
        modifier = Modifier
            .size(LOGO_SIZE)
            .clip(CircleShape)
            .background(colorResource(R.color.ic_launcher_background)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(R.mipmap.ic_launcher_foreground),
            // Decorative: the title below names the app.
            contentDescription = null,
            // requiredSize lets the picture be larger than the circle.
            modifier = Modifier.requiredSize(LOGO_SIZE * 1.5f)
        )
    }
}

private val LOGO_SIZE = 112.dp

/** A large icon in the theme's main colour, at the top of a page. */
@Composable
private fun PageIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        // Decorative: the title says what the page is about.
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(72.dp)
    )
}
