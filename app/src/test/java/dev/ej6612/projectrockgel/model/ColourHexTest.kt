// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Wedding colours' hex codes (SRS S6.1), as the form, backups and sync use them. */
class ColourHexTest {

    @Test
    fun parse_readsTheUsualForms() {
        assertEquals(0xFF9CAF88.toInt(), ColourHex.parse("#9CAF88"))
        assertEquals(0xFF9CAF88.toInt(), ColourHex.parse("9caf88"))
        assertEquals(0xFF9CAF88.toInt(), ColourHex.parse("  #9cAF88 "))
        assertEquals(0xFFFFCC00.toInt(), ColourHex.parse("#FC0"))
    }

    @Test
    fun parse_refusesWhatIsNotAColour() {
        for (text in listOf("", "#", "#12345", "#1234567", "#GG0000", "red", "#12 456")) {
            assertNull(text, ColourHex.parse(text))
        }
    }

    @Test
    fun format_dropsTransparency() {
        assertEquals("#9CAF88", ColourHex.format(0xFF9CAF88.toInt()))
        assertEquals("#9CAF88", ColourHex.format(0x009CAF88))
        assertEquals("#000000", ColourHex.format(0xFF000000.toInt()))
    }

    @Test
    fun formatThenParse_roundTrips() {
        for (argb in listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF800020.toInt(), 0xFF1F305E.toInt())) {
            assertEquals(argb, ColourHex.parse(ColourHex.format(argb)))
        }
    }
}
