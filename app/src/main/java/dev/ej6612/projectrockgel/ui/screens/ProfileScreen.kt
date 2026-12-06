package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.R
import dev.ej6612.projectrockgel.data.preferences.UserProfile
import dev.ej6612.projectrockgel.ui.theme.ThemeMode
import dev.ej6612.projectrockgel.viewmodel.ProfileViewModel
import android.icu.text.DateIntervalFormat
import android.icu.util.DateInterval
import java.text.FieldPosition
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * Fixed details shown in the About section (SRS 6.3).
 * The app name and version are read from the app itself instead.
 */
private object AboutInfo {
    const val DEVELOPER_NAME = "Elijah Dodge"
    const val REPOSITORY_URL = "https://github.com/EJ6612/ProjectRockgel"
    const val PRIVACY_POLICY_URL =
        "https://github.com/EJ6612/ProjectRockgel/blob/main/PrivacyPolicy.md"
}

/**
 * Groups wedding days into runs of back-to-back days, so they can be shown
 * as ranges. For example Dec 14, 15, 16 and 18 become Dec 14–16 and Dec 18.
 * A day on its own becomes a run of one (start and end are the same day).
 *
 * Shared with the profile form (onboarding and Edit profile).
 *
 * @param dates sorted earliest first, as UserProfile keeps them.
 */
internal fun groupConsecutiveDays(dates: List<LocalDate>): List<ClosedRange<LocalDate>> {
    val runs = mutableListOf<ClosedRange<LocalDate>>()
    for (date in dates) {
        val last = runs.lastOrNull()
        if (last != null && date == last.endInclusive.plusDays(1)) {
            // The day right after the current run: extend the run.
            runs[runs.lastIndex] = last.start..date
        } else {
            runs += date..date
        }
    }
    return runs
}

/**
 * Formats a run of wedding days in the user's language, e.g.
 * "Dec 14 – 16, 2026", or "Dec 18, 2026" for a single day.
 *
 * Android's ICU interval formatter leaves out whatever the two ends share
 * (here the month and year) and orders the parts correctly for each language.
 */
internal fun formatWeddingDays(days: ClosedRange<LocalDate>): String {
    // The formatter works in milliseconds in the phone's time zone. Noon is
    // used so a daylight-saving change can't shift either end to another day.
    fun LocalDate.toMillis(): Long =
        atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    // "yMMMd" asks for year, short month and day, e.g. "Dec 14, 2026".
    val formatter = DateIntervalFormat.getInstance("yMMMd", Locale.getDefault())
    val interval = DateInterval(days.start.toMillis(), days.endInclusive.toMillis())
    return formatter.format(interval, StringBuffer(), FieldPosition(0)).toString()
}

/**
 * The Profile tab (SRS 6): the couple's info, app theme, and About section.
 *
 * @param onEditProfile opens the dedicated edit profile screen.
 * @param onOpenLibraries opens the list of open-source libraries.
 * @param onOpenDiagnostics opens the "send diagnostics" screen.
 */
@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel,
    onEditProfile: () -> Unit,
    onOpenLibraries: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()

    ProfileContent(
        profile = profile,
        themeMode = themeMode,
        onThemeModeChange = viewModel::setThemeMode,
        onEditProfile = onEditProfile,
        onOpenLibraries = onOpenLibraries,
        onOpenDiagnostics = onOpenDiagnostics
    )
}

/**
 * The Profile tab's layout. It takes plain values instead of the ViewModel,
 * so it can be shown in Android Studio's preview.
 *
 * @param profile null while the profile is still loading.
 */
@Composable
private fun ProfileContent(
    profile: UserProfile?,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    onEditProfile: () -> Unit,
    onOpenLibraries: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Profile",
            style = MaterialTheme.typography.headlineSmall
        )

        // SRS 6.1: the couple's basic info. Tapping the card opens the editor.
        WeddingInfoCard(profile = profile, onClick = onEditProfile)

        // SRS 6.2.1: app theme.
        SectionHeader("Appearance")
        ThemeSelector(
            currentThemeMode = themeMode,
            onThemeModeChange = onThemeModeChange
        )

        // SRS 6.3: About.
        SectionHeader("About")
        AboutSection(onOpenLibraries = onOpenLibraries)

        // SRS 8.2.2.1: troubleshooting email.
        SectionHeader("Support")
        ListItem(
            headlineContent = { Text("Send diagnostics") },
            supportingContent = { Text("Email the developer about a problem") },
            leadingContent = {
                // Decorative: the row's text already says what it does.
                Icon(Icons.Filled.BugReport, contentDescription = null)
            },
            trailingContent = {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            },
            modifier = Modifier.clickable(onClick = onOpenDiagnostics)
        )
    }
}

/** Shows the partners' names and wedding date(s), or a prompt to add them. */
@Composable
private fun WeddingInfoCard(
    profile: UserProfile?,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Your wedding",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Icon(Icons.Filled.Edit, contentDescription = "Edit wedding details")
            }

            // Nothing is shown in the body until the profile has loaded.
            if (profile != null) {
                // Show whichever names are set, joined with "&".
                val names = listOf(profile.partnerOneName, profile.partnerTwoName)
                    .filter { it.isNotBlank() }
                    .joinToString(" & ")

                if (names.isEmpty() && profile.weddingDates.isEmpty()) {
                    Text("Tap to add your names and wedding date(s).")
                } else {
                    if (names.isNotEmpty()) {
                        Text(text = names, style = MaterialTheme.typography.titleLarge)
                    }

                    if (profile.weddingDates.isEmpty()) {
                        Text("No wedding date set")
                    } else {
                        // One line per run of back-to-back days, e.g. "Dec 14 – 16, 2026".
                        groupConsecutiveDays(profile.weddingDates).forEach { days ->
                            Text(
                                text = formatWeddingDays(days),
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Light / Dark / System buttons. The choice is saved and applied immediately. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeSelector(
    currentThemeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit
) {
    val modes = ThemeMode.entries

    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        modes.forEachIndexed { index, mode ->
            SegmentedButton(
                selected = mode == currentThemeMode,
                onClick = { onThemeModeChange(mode) },
                // Rounds the outer corners of the first and last buttons only.
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size)
            ) {
                Text(mode.name)
            }
        }
    }
}

/**
 * App name, version, developer, and links (SRS 6.3.1 to 6.3.5),
 * plus a link to the privacy policy.
 */
@Composable
private fun AboutSection(onOpenLibraries: () -> Unit) {
    val context = LocalContext.current

    // The version comes from versionName in app/build.gradle.kts, so this
    // never needs updating by hand.
    val appVersion = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "Unknown"
    }

    Column {
        // SRS 6.3.2: App name.
        ListItem(
            headlineContent = { Text("App name") },
            supportingContent = { Text(stringResource(R.string.app_name)) }
        )
        // SRS 6.3.3: App version.
        ListItem(
            headlineContent = { Text("Version") },
            supportingContent = { Text(appVersion) }
        )
        // SRS 6.3.1: Developer name.
        ListItem(
            headlineContent = { Text("Developer") },
            supportingContent = { Text(AboutInfo.DEVELOPER_NAME) }
        )

        // Links open in the browser. The icon is decorative: the row's
        // text already tells screen reader users what it does.
        // SRS 6.3.4: Link to repository.
        ListItem(
            headlineContent = { Text("Source code") },
            supportingContent = { Text("View the project on GitHub") },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
            modifier = Modifier.clickable { context.openWebPage(AboutInfo.REPOSITORY_URL) }
        )
        ListItem(
            headlineContent = { Text("Privacy policy") },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
            modifier = Modifier.clickable { context.openWebPage(AboutInfo.PRIVACY_POLICY_URL) }
        )

        // SRS 6.3.5: Link to the list of libraries (a screen inside the app).
        ListItem(
            headlineContent = { Text("Open-source libraries") },
            supportingContent = { Text("Libraries used to build this app") },
            trailingContent = {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            },
            modifier = Modifier.clickable(onClick = onOpenLibraries)
        )
    }
}

/** A small heading that separates the sections of the Profile tab. */
@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp)
    )
}

@Preview(showBackground = true)
@Composable
private fun ProfileContentPreview() {
    ProfileContent(
        profile = UserProfile(
            partnerOneName = "Alex",
            partnerTwoName = "Sam",
            weddingDates = listOf(LocalDate.of(2027, 4, 17))
        ),
        themeMode = ThemeMode.System,
        onThemeModeChange = {},
        onEditProfile = {},
        onOpenLibraries = {},
        onOpenDiagnostics = {}
    )
}
