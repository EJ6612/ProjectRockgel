// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** How the partner is named on the Partner sync screen. */
class PartnerNamesTest {

    @Test
    fun usesThePartnersOwnName_whenKnown() {
        val partner = PartnerNames(name = "Sam", deviceName = "Pixel 8")
        assertEquals("Sam", partner.label)
        assertEquals("Sam's phone", partner.phone)
    }

    @Test
    fun fallsBackToThePhonesName() {
        val partner = PartnerNames(name = "", deviceName = "Pixel 8")
        assertEquals("Pixel 8", partner.label)
        assertEquals("Pixel 8", partner.phone)
    }

    @Test
    fun saysYourPartner_whenNothingIsKnown() {
        val partner = PartnerNames(name = "", deviceName = "")
        assertEquals("your partner", partner.label)
        assertEquals("your partner's phone", partner.phone)
    }
}
