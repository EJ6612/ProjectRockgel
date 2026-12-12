// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = Purple80,
    secondary = PurpleGrey80,
    tertiary = Pink80
)

private val LightColorScheme = lightColorScheme(
    primary = Purple40,
    secondary = PurpleGrey40,
    tertiary = Pink40

    /* Other default colors to override
    background = Color(0xFFFFFBFE),
    surface = Color(0xFFFFFBFE),
    onPrimary = Color.White,
    onSecondary = Color.White,
    onTertiary = Color.White,
    onBackground = Color(0xFF1C1B1F),
    onSurface = Color(0xFF1C1B1F),
    */
)

/**
 * The app's Material 3 theme (SRS C1). Every screen is built from
 * Material 3 components inside it.
 *
 * @param themeMode Light, Dark, or follow the phone's setting (SRS R2.5d).
 * @param accent the wedding colour chosen as the app's accent (SRS S6.2),
 *   as ARGB; null for the usual colours.
 * @param dynamicColor without an accent, use the phone's wallpaper colours
 *   on Android 12+.
 */
@Composable
fun ProjectRockgelTheme(
    themeMode: ThemeMode = ThemeMode.System,
    accent: Int? = null,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
        ThemeMode.System -> isSystemInDarkTheme()
    }

    val colorScheme = when {
        // Worked out again only when the accent or the mode changes.
        accent != null -> remember(accent, darkTheme) { accentColorScheme(accent, darkTheme) }

        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> dev.ej6612.projectrockgel.ui.theme.DarkColorScheme
        else ->      dev.ej6612.projectrockgel.ui.theme.LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}