package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Sync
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.R
import dev.ej6612.projectrockgel.data.preferences.UserProfile
import dev.ej6612.projectrockgel.ui.theme.ThemeMode
import dev.ej6612.projectrockgel.viewmodel.ProfileViewModel
import java.time.LocalDate

/**
 * Fixed details shown in the About section (SRS R2.6).
 * The app name and version are read from the app itself instead.
 */
private object AboutInfo {
    const val DEVELOPER_NAME = "Elijah Dodge"
    const val REPOSITORY_URL = "https://github.com/EJ6612/ProjectRockgel"
    const val PRIVACY_POLICY_URL =
        "https://github.com/EJ6612/ProjectRockgel/blob/main/PrivacyPolicy.md"
}

/**
 * The Profile tab (SRS R2.5 to R2.7): the couple's info, app theme, backups, and About section.
 *
 * @param teamCouple for a coordinator or viewer in a wedding team, the
 *   couple's names from the team, e.g. "Alex & Sam"; null otherwise.
 * @param onEditProfile opens the dedicated edit profile screen.
 * @param onOpenBackup opens the Backup & restore screen.
 * @param onOpenSync opens the Partner sync screen.
 * @param onOpenSharing opens the Wedding team screen.
 * @param accountName the username signed in on this phone, if any.
 * @param onOpenAccount opens the Account screen.
 * @param onOpenLibraries opens the list of open-source libraries.
 * @param onOpenDiagnostics opens the "send diagnostics" screen.
 */
@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel,
    teamCouple: String? = null,
    onEditProfile: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenSharing: () -> Unit,
    onOpenLibraries: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    accountName: String? = null,
    onOpenAccount: () -> Unit = {}
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()

    ProfileContent(
        profile = profile,
        teamCouple = teamCouple,
        themeMode = themeMode,
        onThemeModeChange = viewModel::setThemeMode,
        onEditProfile = onEditProfile,
        onOpenBackup = onOpenBackup,
        onOpenSync = onOpenSync,
        onOpenSharing = onOpenSharing,
        onOpenLibraries = onOpenLibraries,
        onOpenDiagnostics = onOpenDiagnostics,
        accountName = accountName,
        onOpenAccount = onOpenAccount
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
    teamCouple: String?,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    onEditProfile: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenSharing: () -> Unit,
    onOpenLibraries: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    accountName: String? = null,
    onOpenAccount: () -> Unit = {}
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

        // SRS R2.5: the couple's basic info. Tapping the card opens the editor.
        WeddingInfoCard(profile = profile, teamCouple = teamCouple, onClick = onEditProfile)

        // SRS R2.5d: app theme.
        SectionHeader("Appearance")
        ThemeSelector(
            currentThemeMode = themeMode,
            onThemeModeChange = onThemeModeChange
        )

        // SRS R2.7, R10: backups.
        SectionHeader("Your data")
        ListItem(
            headlineContent = { Text("Backup & restore") },
            supportingContent = { Text("Save a copy of everything, or restore one") },
            leadingContent = { Icon(Icons.Filled.Backup, contentDescription = null) },
            trailingContent = {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            },
            modifier = Modifier.clickable(onClick = onOpenBackup)
        )
        ListItem(
            headlineContent = { Text("Wedding team") },
            supportingContent = { Text("Share your plan with your partner and team online") },
            leadingContent = { Icon(Icons.Filled.Groups, contentDescription = null) },
            trailingContent = {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            },
            modifier = Modifier.clickable(onClick = onOpenSharing)
        )
        ListItem(
            headlineContent = { Text("Account") },
            supportingContent = {
                Text(accountName?.let { "Signed in as $it" } ?: "Sign in to sync as the couple or a coordinator")
            },
            leadingContent = { Icon(Icons.Filled.AccountCircle, contentDescription = null) },
            trailingContent = {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            },
            modifier = Modifier.clickable(onClick = onOpenAccount)
        )
        ListItem(
            headlineContent = { Text("Partner sync") },
            supportingContent = { Text("Share your plans with your partner's phone over Wi-Fi") },
            leadingContent = { Icon(Icons.Filled.Sync, contentDescription = null) },
            trailingContent = {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            },
            modifier = Modifier.clickable(onClick = onOpenSync)
        )

        // SRS R2.6: About.
        SectionHeader("About")
        AboutSection(onOpenLibraries = onOpenLibraries)

        // SRS R14.7: troubleshooting email.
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

/**
 * Shows the partners' names and wedding date, or a prompt to add them. For
 * a coordinator or viewer ([teamCouple] set), the couple's names and then
 * the user's own.
 */
@Composable
private fun WeddingInfoCard(
    profile: UserProfile?,
    teamCouple: String?,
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
                    text = if (teamCouple != null) "The wedding" else "Your wedding",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Icon(Icons.Filled.Edit, contentDescription = "Edit wedding details")
            }

            // Nothing is shown in the body until the profile has loaded.
            if (profile != null) {
                // Show whichever names are set, joined with "&".
                val names = teamCouple ?: listOf(profile.yourName, profile.partnerName)
                    .filter { it.isNotBlank() }
                    .joinToString(" & ")

                if (names.isEmpty() && profile.weddingDate == null) {
                    Text("Tap to add your names and wedding date.")
                } else {
                    if (names.isNotEmpty()) {
                        Text(text = names, style = MaterialTheme.typography.titleLarge)
                    }
                    if (teamCouple != null && profile.yourName.isNotBlank()) {
                        Text("You: ${profile.yourName}", style = MaterialTheme.typography.bodyMedium)
                    }

                    val weddingDate = profile.weddingDate
                    if (weddingDate == null) {
                        Text("No wedding date set")
                    } else {
                        Text(
                            text = formatWeddingDate(weddingDate),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
        }
    }
}

/**
 * Light / Dark / System buttons. The choice is saved and applied immediately.
 * The selected button shows a sun (Light), a moon (Dark) or a tick (System).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeSelector(
    currentThemeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit
) {
    val modes = ThemeMode.entries

    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        modes.forEachIndexed { index, mode ->
            val selected = mode == currentThemeMode
            SegmentedButton(
                selected = selected,
                onClick = { onThemeModeChange(mode) },
                // Rounds the outer corners of the first and last buttons only.
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                // Shown only while selected, with the same animation as the tick.
                icon = {
                    when (mode) {
                        ThemeMode.Light -> SegmentedButtonDefaults.Icon(
                            active = selected,
                            activeContent = { ThemeModeIcon(Icons.Filled.LightMode) }
                        )
                        ThemeMode.Dark -> SegmentedButtonDefaults.Icon(
                            active = selected,
                            activeContent = { ThemeModeIcon(Icons.Filled.DarkMode) }
                        )
                        ThemeMode.System -> SegmentedButtonDefaults.Icon(active = selected)
                    }
                }
            ) {
                Text(mode.name)
            }
        }
    }
}

/** A theme button's icon, at the size Material uses for the tick. */
@Composable
private fun ThemeModeIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(SegmentedButtonDefaults.IconSize))
}

/**
 * App name, version, developer, and links (SRS R2.6a to R2.6e),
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
        // SRS R2.6b: App name.
        ListItem(
            headlineContent = { Text("App name") },
            supportingContent = { Text(stringResource(R.string.app_name)) }
        )
        // SRS R2.6c: App version.
        ListItem(
            headlineContent = { Text("Version") },
            supportingContent = { Text(appVersion) }
        )
        // SRS R2.6a: Developer name.
        ListItem(
            headlineContent = { Text("Developer") },
            supportingContent = { Text(AboutInfo.DEVELOPER_NAME) }
        )

        // Links open in the browser. The icon is decorative: the row's
        // text already tells screen reader users what it does.
        // SRS R2.6d: Link to repository.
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

        // SRS R2.6e: Link to the list of libraries (a screen inside the app).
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
            yourName = "Alex",
            partnerName = "Sam",
            weddingDate = LocalDate.of(2027, 4, 17)
        ),
        teamCouple = null,
        themeMode = ThemeMode.System,
        onThemeModeChange = {},
        onEditProfile = {},
        onOpenBackup = {},
        onOpenSync = {},
        onOpenSharing = {},
        onOpenLibraries = {},
        onOpenDiagnostics = {},
        accountName = null,
        onOpenAccount = {}
    )
}
