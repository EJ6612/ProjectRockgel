// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.relation

import androidx.room.Embedded
import androidx.room.Junction
import androidx.room.Relation
import dev.ej6612.projectrockgel.data.local.entity.EventVendorCrossRef
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.checklists.Checklist

/**
 * A vendor with every checklist and event linked to it (SRS R6.3f, R8).
 * A vendor can be linked to any number of each.
 *
 * Room does not sort @Relation lists; use [sortedChecklists] and
 * [sortedEvents] for display.
 */
data class VendorWithLinks(
    @Embedded
    val vendor: Vendor,

    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = VendorChecklistCrossRef::class,
            parentColumn = "vendor_id",
            entityColumn = "checklist_id"
        )
    )
    val checklists: List<Checklist>,

    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = EventVendorCrossRef::class,
            parentColumn = "vendor_id",
            entityColumn = "event_id"
        )
    )
    val events: List<Event>
) {
    /** Linked checklists, alphabetically. */
    val sortedChecklists: List<Checklist>
        get() = checklists.sortedBy { it.title.lowercase() }

    /** Linked events, earliest first. */
    val sortedEvents: List<Event>
        get() = events.sortedBy { it.start }
}
