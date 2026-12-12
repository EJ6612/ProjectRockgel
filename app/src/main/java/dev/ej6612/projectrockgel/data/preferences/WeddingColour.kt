// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.preferences

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * One of the couple's wedding colours (SRS S6.1).
 *
 * @property color the colour as opaque ARGB, e.g. 0xFF9CAF88.
 * @property name what the couple calls it, e.g. "Sage"; may be blank.
 */
data class WeddingColour(val color: Int, val name: String = "") {
    /** The colour as "#RRGGBB", as backups and the colour form show it. */
    val hex: String get() = toHex(color)

    /** The name, or the hex code when there is none, e.g. for a screen reader. */
    val label: String get() = name.ifBlank { hex }

    companion object {
        /** The most wedding colours that can be saved (SRS S6.1). */
        const val MAX = 10

        /** The longest name a colour can have. */
        const val MAX_NAME_LENGTH = 30

        /** [argb] as "#RRGGBB". */
        fun toHex(argb: Int): String = "#%06X".format(argb and 0xFFFFFF)

        /**
         * "#RRGGBB" or "RRGGBB" (or the short "#RGB"), in any case, as opaque
         * ARGB; null if it isn't one.
         */
        fun parseHex(text: String): Int? {
            val digits = text.trim().removePrefix("#")
            val full = when {
                digits.length == 3 -> digits.map { "$it$it" }.joinToString("")
                digits.length == 6 -> digits
                else -> return null
            }
            if (!full.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
            return (0xFF shl 24) or full.toInt(16)
        }
    }
}

/** How the list is kept in preferences: JSON, each colour as "#RRGGBB". */
internal object WeddingColourCodec {
    @Serializable
    private data class Stored(val color: String, val name: String = "")

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Stored.serializer())

    fun encode(colours: List<WeddingColour>): String =
        json.encodeToString(serializer, colours.map { Stored(it.hex, it.name) })

    /** The saved list; empty if there is none or it can't be read. */
    fun decode(text: String?): List<WeddingColour> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(serializer, text) }.getOrDefault(emptyList())
            .mapNotNull { stored -> WeddingColour.parseHex(stored.color)?.let { WeddingColour(it, stored.name) } }
            .take(WeddingColour.MAX)
    }
}
