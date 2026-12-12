// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The accent colour's tones (SRS S6.2): readable whatever colour is picked (SRS R15.4). */
class TonesTest {

    // A spread of colours a couple might pick: every hue at several
    // strengths, plus black, white and near-greys.
    private val seeds: List<Int> = buildList {
        for (hue in 0 until 360 step 15) for (chroma in listOf(0.03, 0.08, 0.15, 0.3)) {
            add(Tones.tone(hue.toDouble(), chroma, 60.0))
        }
        addAll(listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFF0.toInt(), 0xFF808080.toInt()))
    }

    @Test
    fun textOnAccentRoles_meetsContrastInLightAndDark() {
        for (seed in seeds) {
            val lch = Tones.toLch(seed)
            fun t(tone: Int) = Tones.tone(lch.hue, lch.chroma, tone.toDouble())
            // Light: buttons (40 on 100) and containers (90 with 10). Dark: 80 on 20, 30 with 90.
            for ((back, front) in listOf(40 to 100, 90 to 10, 80 to 20, 30 to 90)) {
                val ratio = Tones.contrast(t(back), t(front))
                assertTrue("seed %06X tones %d/%d: %.2f".format(seed and 0xFFFFFF, back, front, ratio), ratio >= 4.5)
            }
        }
    }

    @Test
    fun tone_keepsTheRequestedLightness() {
        // Tone 50 is mid-grey's lightness: L* 50 is luminance 0.184.
        val grey = Tones.tone(0.0, 0.0, 50.0)
        val expected = Math.cbrt(Math.pow(66.0 / 116.0, 3.0))
        assertEquals(expected, Tones.toLch(grey).lightness, 0.01)
        // A vivid colour that can't be that dark keeps its lightness and loses chroma instead.
        val darkYellow = Tones.tone(100.0, 0.3, 20.0)
        assertEquals(Tones.toLch(Tones.tone(0.0, 0.0, 20.0)).lightness, Tones.toLch(darkYellow).lightness, 0.01)
    }

    @Test
    fun tone_keepsTheHueOfAColourfulSeed() {
        val burgundy = 0xFF800020.toInt()
        val lch = Tones.toLch(burgundy)
        val lighter = Tones.toLch(Tones.tone(lch.hue, lch.chroma, 80.0))
        assertEquals(lch.hue, lighter.hue, 4.0)
    }

    @Test
    fun contrast_ofBlackAndWhiteIs21() {
        assertEquals(21.0, Tones.contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01)
        assertEquals(1.0, Tones.contrast(0xFF123456.toInt(), 0xFF123456.toInt()), 0.0001)
    }
}
