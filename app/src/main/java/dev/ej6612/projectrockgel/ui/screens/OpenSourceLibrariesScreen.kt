package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

/** One open-source library used by the app, as listed on the libraries screen. */
private data class OpenSourceLibrary(
    val name: String,
    val license: String,
    val url: String
)

/*
 * The libraries the app is built with (SRS 6.3.5).
 *
 * MAINTENANCE: keep this list in step with the dependencies in
 * app/build.gradle.kts and gradle/libs.versions.toml. Test-only libraries
 * (JUnit, Espresso, etc.) are not shipped in the app, so they are not listed.
 */
private val OpenSourceLibraries = listOf(
    OpenSourceLibrary(
        name = "Jetpack Compose (UI, Foundation, Material 3, Material Icons)",
        license = "Apache License 2.0",
        url = "https://developer.android.com/jetpack/androidx/releases/compose"
    ),
    OpenSourceLibrary(
        name = "AndroidX Activity",
        license = "Apache License 2.0",
        url = "https://developer.android.com/jetpack/androidx/releases/activity"
    ),
    OpenSourceLibrary(
        name = "AndroidX Core",
        license = "Apache License 2.0",
        url = "https://developer.android.com/jetpack/androidx/releases/core"
    ),
    OpenSourceLibrary(
        name = "AndroidX DataStore",
        license = "Apache License 2.0",
        url = "https://developer.android.com/jetpack/androidx/releases/datastore"
    ),
    OpenSourceLibrary(
        name = "AndroidX Emoji2 (emoji picker)",
        license = "Apache License 2.0",
        url = "https://developer.android.com/jetpack/androidx/releases/emoji2"
    ),
    OpenSourceLibrary(
        name = "AndroidX Lifecycle",
        license = "Apache License 2.0",
        url = "https://developer.android.com/jetpack/androidx/releases/lifecycle"
    ),
    OpenSourceLibrary(
        name = "AndroidX Navigation",
        license = "Apache License 2.0",
        url = "https://developer.android.com/jetpack/androidx/releases/navigation"
    ),
    OpenSourceLibrary(
        name = "AndroidX Room",
        license = "Apache License 2.0",
        url = "https://developer.android.com/jetpack/androidx/releases/room"
    ),
    OpenSourceLibrary(
        name = "AndroidX WorkManager",
        license = "Apache License 2.0",
        url = "https://developer.android.com/jetpack/androidx/releases/work"
    ),
    OpenSourceLibrary(
        name = "ZXing Android Embedded (QR codes)",
        license = "Apache License 2.0",
        url = "https://github.com/journeyapps/zxing-android-embedded"
    ),
    OpenSourceLibrary(
        name = "Kotlin Standard Library",
        license = "Apache License 2.0",
        url = "https://github.com/JetBrains/kotlin"
    ),
    OpenSourceLibrary(
        name = "Kotlin Coroutines",
        license = "Apache License 2.0",
        url = "https://github.com/Kotlin/kotlinx.coroutines"
    ),
    OpenSourceLibrary(
        name = "Kotlin Serialization",
        license = "Apache License 2.0",
        url = "https://github.com/Kotlin/kotlinx.serialization"
    )
)

/**
 * Lists the open-source libraries the app uses. Tapping one opens its
 * project page in the browser.
 *
 * @param onBack returns to the Profile tab.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenSourceLibrariesScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Open-source libraries") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            items(OpenSourceLibraries, key = { it.name }) { library ->
                ListItem(
                    headlineContent = { Text(library.name) },
                    supportingContent = { Text(library.license) },
                    // Decorative: the row's text already says what it is.
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                    modifier = Modifier.clickable { context.openWebPage(library.url) }
                )
            }
        }
    }
}
