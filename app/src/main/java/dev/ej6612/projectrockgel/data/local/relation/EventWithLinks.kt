// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.relation

import androidx.room.Embedded
import androidx.room.Junction
import androidx.room.Relation
import dev.ej6612.projectrockgel.data.local.entity.EventChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventVendorCrossRef
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.checklists.Checklist

/**
 * An event with every vendor and checklist linked to it (SRS R3.2f, R8).
 * An event can be linked to any number of each.
 *
 * Room does not sort @Relation lists; use [sortedVendors] and
 * [sortedChecklists] for display.
 */
data class EventWithLinks(
    @Embedded
    val event: Event,

    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = EventVendorCrossRef::class,
            parentColumn = "event_id",
            entityColumn = "vendor_id"
        )
    )
    val vendors: List<Vendor>,

    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = EventChecklistCrossRef::class,
            parentColumn = "event_id",
            entityColumn = "checklist_id"
        )
    )
    val checklists: List<Checklist>
) {
    /** Linked vendors, alphabetically. */
    val sortedVendors: List<Vendor>
        get() = vendors.sortedBy { it.name.lowercase() }

    /** Linked checklists, alphabetically. */
    val sortedChecklists: List<Checklist>
        get() = checklists.sortedBy { it.title.lowercase() }
}
