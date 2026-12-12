// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Wedding colours (SRS S6.1): hex codes, and the saved list. */
class WeddingColourTest {

    @Test
    fun parseHex_readsTheUsualForms() {
        assertEquals(0xFF9CAF88.toInt(), WeddingColour.parseHex("#9CAF88"))
        assertEquals(0xFF9CAF88.toInt(), WeddingColour.parseHex("9caf88"))
        assertEquals(0xFF9CAF88.toInt(), WeddingColour.parseHex("  #9cAF88 "))
        assertEquals(0xFFFFCC00.toInt(), WeddingColour.parseHex("#FC0"))
    }

    @Test
    fun parseHex_refusesWhatIsNotAColour() {
        for (text in listOf("", "#", "#12345", "#1234567", "#GG0000", "red", "#12 456")) {
            assertNull(text, WeddingColour.parseHex(text))
        }
    }

    @Test
    fun hex_andLabel() {
        val sage = WeddingColour(0xFF9CAF88.toInt(), "Sage")
        assertEquals("#9CAF88", sage.hex)
        assertEquals("Sage", sage.label)
        assertEquals("#000000", WeddingColour(0xFF000000.toInt()).label)
    }

    @Test
    fun codec_roundTrips() {
        val colours = listOf(WeddingColour(0xFF9CAF88.toInt(), "Sage"), WeddingColour(0xFFF4C2C2.toInt(), ""))
        assertEquals(colours, WeddingColourCodec.decode(WeddingColourCodec.encode(colours)))
    }

    @Test
    fun codec_skipsDamagedEntries_andKeepsAtMostTen() {
        assertEquals(emptyList<WeddingColour>(), WeddingColourCodec.decode(null))
        assertEquals(emptyList<WeddingColour>(), WeddingColourCodec.decode("not json"))
        assertEquals(
            listOf(WeddingColour(0xFF112233.toInt(), "Kept")),
            WeddingColourCodec.decode("""[{"color":"#112233","name":"Kept"},{"color":"blue"}]""")
        )
        val eleven = (0 until 11).map { WeddingColour((0xFF shl 24) or it, "c$it") }
        assertEquals(WeddingColour.MAX, WeddingColourCodec.decode(WeddingColourCodec.encode(eleven)).size)
    }
}
