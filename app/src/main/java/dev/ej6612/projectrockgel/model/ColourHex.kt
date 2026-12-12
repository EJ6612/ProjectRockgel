// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.model

/** Colours as "#RRGGBB" text, as the colour form, backups and sync write them. */
object ColourHex {

    /** [argb] as "#RRGGBB"; its transparency is left out. */
    fun format(argb: Int): String = "#%06X".format(argb and 0xFFFFFF)

    /**
     * "#RRGGBB" or "RRGGBB" (or the short "#RGB"), in any case, as opaque
     * ARGB; null if it isn't one.
     */
    fun parse(text: String): Int? {
        val digits = text.trim().removePrefix("#")
        val full = when (digits.length) {
            3 -> digits.map { "$it$it" }.joinToString("")
            6 -> digits
            else -> return null
        }
        if (!full.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        return (0xFF shl 24) or full.toInt(16)
    }
}
