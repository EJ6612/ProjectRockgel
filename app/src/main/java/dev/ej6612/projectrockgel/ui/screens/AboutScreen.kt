package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.ej6612.projectrockgel.R

/**
 * Fixed details shown on the About page (SRS R2.6).
 * The app name and version are read from the app itself instead.
 */
private object AboutInfo {
    const val DEVELOPER_NAME = "Elijah Dodge"
    const val REPOSITORY_URL = "https://github.com/EJ6612/ProjectRockgel"
    const val PRIVACY_POLICY_URL =
        "https://github.com/EJ6612/ProjectRockgel/blob/main/PrivacyPolicy.md"
}

/**
 * The About page, opened from the Profile tab: app name, version,
 * developer, and links (SRS R2.6a to R2.6e), plus the privacy policy.
 *
 * @param onOpenLibraries opens the list of open-source libraries.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onOpenLibraries: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current

    // The version comes from versionName in app/build.gradle.kts, so this
    // never needs updating by hand.
    val appVersion = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "Unknown"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("About") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
        ) {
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
}
