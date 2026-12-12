// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.theme

import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Colour maths for the accent colour (SRS S6.2), in OKLCH: lightness,
 * chroma (how colourful) and hue, where equal steps look equal to the eye.
 *
 * Material 3 builds its colour roles from "tones" of a colour: the same hue
 * at set lightnesses, 0 (black) to 100 (white), e.g. buttons at tone 40 in
 * light mode and 80 in dark mode. [tone] makes those, so text on them keeps
 * its contrast whatever colour the couple picked.
 *
 * Plain Kotlin with ARGB ints, so it runs and can be tested off Android.
 */
object Tones {

    /** A colour as OKLCH: [lightness] 0 to 1, [chroma] 0 to about 0.37, [hue] in degrees. */
    data class Lch(val lightness: Double, val chroma: Double, val hue: Double)

    /** [argb] (alpha ignored) as OKLCH. */
    fun toLch(argb: Int): Lch {
        val r = linear(((argb shr 16) and 0xFF) / 255.0)
        val g = linear(((argb shr 8) and 0xFF) / 255.0)
        val b = linear((argb and 0xFF) / 255.0)
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        val lightness = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
        val a = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
        val bb = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        val hue = Math.toDegrees(atan2(bb, a)).let { if (it < 0) it + 360 else it }
        return Lch(lightness, sqrt(a * a + bb * bb), hue)
    }

    /**
     * The colour of [hue] and [chroma] at Material tone [tone] (0 to 100),
     * as opaque ARGB. Where that chroma can't be shown at that lightness
     * (a vivid yellow can't be dark), it is lowered until it can, keeping
     * the hue and the lightness.
     */
    fun tone(hue: Double, chroma: Double, tone: Double): Int {
        val lightness = toneToLightness(tone)
        if (toRgb(lightness, chroma, hue) != null) return pack(toRgb(lightness, chroma, hue)!!)
        // The most chroma that fits, found by halving the gap.
        var low = 0.0
        var high = chroma
        repeat(24) {
            val mid = (low + high) / 2
            if (toRgb(lightness, mid, hue) != null) low = mid else high = mid
        }
        return pack(toRgb(lightness, low, hue) ?: doubleArrayOf(0.0, 0.0, 0.0))
    }

    /**
     * Material's tone is CIE L*, the lightness of a grey. A grey's OKLab
     * lightness is the cube root of its luminance, so the two convert
     * through luminance.
     */
    private fun toneToLightness(tone: Double): Double {
        val t = tone.coerceIn(0.0, 100.0)
        val luminance = if (t > 8.0) ((t + 16.0) / 116.0).pow(3) else t / 903.2962963
        return cbrt(luminance)
    }

    /** Linear sRGB for OKLCH, or null if it is outside what a screen shows. */
    private fun toRgb(lightness: Double, chroma: Double, hue: Double): DoubleArray? {
        val h = Math.toRadians(hue)
        val a = chroma * cos(h)
        val b = chroma * sin(h)
        val l = (lightness + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m = (lightness - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s = (lightness - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        val rgb = doubleArrayOf(
            4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
        )
        val tolerance = 1e-4
        return if (rgb.all { it in -tolerance..1.0 + tolerance }) rgb else null
    }

    private fun pack(linearRgb: DoubleArray): Int {
        val (r, g, b) = linearRgb.map { (gamma(it.coerceIn(0.0, 1.0)) * 255).roundToInt() }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    // sRGB's transfer curve, and back.
    private fun linear(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    private fun gamma(c: Double) = if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055

    /** The WCAG contrast ratio of two colours, 1 to 21. */
    fun contrast(argb1: Int, argb2: Int): Double {
        fun luminance(argb: Int): Double {
            val r = linear(((argb shr 16) and 0xFF) / 255.0)
            val g = linear(((argb shr 8) and 0xFF) / 255.0)
            val b = linear((argb and 0xFF) / 255.0)
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }
        val (high, low) = listOf(luminance(argb1), luminance(argb2)).sortedDescending()
        return (high + 0.05) / (low + 0.05)
    }
}
