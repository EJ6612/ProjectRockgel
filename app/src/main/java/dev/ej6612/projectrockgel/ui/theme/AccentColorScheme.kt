// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * The app's colours built from the couple's accent colour (SRS S6.2), as
 * Material 3 builds a scheme from a wallpaper colour: buttons, the
 * navigation bar's selected item and other highlights in tones of the
 * accent, and backgrounds in near-greys tinted with it.
 *
 * The accent's hue and colourfulness are kept, and each role takes the
 * tone Material sets for it ([Tones.tone]), so text stays readable on
 * every colour, light or dark. A dark accent such as navy therefore shows
 * lighter in dark mode, and a pale one such as blush deeper in light mode.
 *
 * @param accent the chosen wedding colour, as ARGB.
 * @param dark dark mode.
 */
fun accentColorScheme(accent: Int, dark: Boolean): ColorScheme {
    val seed = Tones.toLch(accent)
    val hue = seed.hue
    // Colourfulness of each family, as Material uses: the accent's own for
    // primary, a third of it for secondary, a neighbouring hue for
    // tertiary, and only a trace in the backgrounds.
    val primary = seed.chroma
    val secondary = seed.chroma / 3
    val tertiaryHue = (hue + 60) % 360
    val tertiary = seed.chroma * 0.7
    val neutral = minOf(seed.chroma, 0.012)
    val neutralVariant = minOf(seed.chroma, 0.024)

    fun p(t: Int) = Color(Tones.tone(hue, primary, t.toDouble()))
    fun s(t: Int) = Color(Tones.tone(hue, secondary, t.toDouble()))
    fun t(t: Int) = Color(Tones.tone(tertiaryHue, tertiary, t.toDouble()))
    fun n(t: Int) = Color(Tones.tone(hue, neutral, t.toDouble()))
    fun nv(t: Int) = Color(Tones.tone(hue, neutralVariant, t.toDouble()))

    return if (dark) {
        darkColorScheme(
            primary = p(80), onPrimary = p(20), primaryContainer = p(30), onPrimaryContainer = p(90),
            inversePrimary = p(40),
            secondary = s(80), onSecondary = s(20), secondaryContainer = s(30), onSecondaryContainer = s(90),
            tertiary = t(80), onTertiary = t(20), tertiaryContainer = t(30), onTertiaryContainer = t(90),
            background = n(6), onBackground = n(90),
            surface = n(6), onSurface = n(90),
            surfaceVariant = nv(30), onSurfaceVariant = nv(80),
            surfaceTint = p(80),
            inverseSurface = n(90), inverseOnSurface = n(20),
            outline = nv(60), outlineVariant = nv(30),
            surfaceBright = n(24), surfaceDim = n(6),
            surfaceContainerLowest = n(4), surfaceContainerLow = n(10), surfaceContainer = n(12),
            surfaceContainerHigh = n(17), surfaceContainerHighest = n(22)
        )
    } else {
        lightColorScheme(
            primary = p(40), onPrimary = p(100), primaryContainer = p(90), onPrimaryContainer = p(10),
            inversePrimary = p(80),
            secondary = s(40), onSecondary = s(100), secondaryContainer = s(90), onSecondaryContainer = s(10),
            tertiary = t(40), onTertiary = t(100), tertiaryContainer = t(90), onTertiaryContainer = t(10),
            background = n(98), onBackground = n(10),
            surface = n(98), onSurface = n(10),
            surfaceVariant = nv(90), onSurfaceVariant = nv(30),
            surfaceTint = p(40),
            inverseSurface = n(20), inverseOnSurface = n(95),
            outline = nv(50), outlineVariant = nv(80),
            surfaceBright = n(98), surfaceDim = n(87),
            surfaceContainerLowest = n(100), surfaceContainerLow = n(96), surfaceContainer = n(94),
            surfaceContainerHigh = n(92), surfaceContainerHighest = n(90)
        )
    }
}
