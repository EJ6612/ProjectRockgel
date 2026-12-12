// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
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
    const val LICENSE_URL = "https://github.com/EJ6612/ProjectRockgel/blob/main/LICENSE"
    const val WEBSITE_URL = "https://ej6612.dev"
    const val COPYRIGHT = "© Elijah Dodge 2026"
    const val LICENSE_NOTICE =
        "Free software: you can share and change it under the GNU General Public License, " +
            "version 3 or later. It comes with no warranty."
}

/**
 * The About page, opened from the Profile tab: app name, version,
 * developer, and links (SRS R2.6a to R2.6e), plus the privacy policy.
 * At the bottom, the developer's logo (which opens their website) and the
 * copyright line.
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
        // At least the screen's height, so the logo sits at the bottom; it
        // scrolls when the text is too tall to fit (e.g. with large fonts).
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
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
                // SRS R16.3a: the app's licence. With the copyright line and
                // LICENSE_NOTICE at the bottom, these are the GPL's
                // "Appropriate Legal Notices" for an app with a screen.
                ListItem(
                    headlineContent = { Text("Licence") },
                    supportingContent = { Text("GNU General Public License, version 3 or later") },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                    modifier = Modifier.clickable { context.openWebPage(AboutInfo.LICENSE_URL) }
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

                // The developer's logo, at the bottom: opens their website.
                Spacer(Modifier.weight(1f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 32.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Image(
                        painter = painterResource(R.drawable.ejd_logo),
                        contentDescription = "Elijah Dodge's website",
                        // The logo is drawn in white: tint it in the accent colour,
                        // the couple's wedding colour if they chose one (SRS S6.2),
                        // which also reads on any theme.
                        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .width(160.dp)
                            .aspectRatio(16f / 9f)
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(role = Role.Button) { context.openWebPage(AboutInfo.WEBSITE_URL) }
                    )
                    Text(
                        AboutInfo.COPYRIGHT,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    Text(
                        AboutInfo.LICENSE_NOTICE,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp, start = 24.dp, end = 24.dp)
                    )
                }
            }
        }
    }
}
