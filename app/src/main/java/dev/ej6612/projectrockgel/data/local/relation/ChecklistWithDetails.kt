// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.relation

import androidx.room.Embedded
import androidx.room.Junction
import androidx.room.Relation
import dev.ej6612.projectrockgel.data.local.entity.EventChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.checklists.Checklist
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import dev.ej6612.projectrockgel.model.checklists.ChecklistItem

/**
 * A checklist with everything attached to it, loaded by Room in one go.
 *
 * Room does not sort @Relation lists, so use [sortedItems], [date],
 * and [sortedEvents] for display.
 */
data class ChecklistWithDetails(
    @Embedded
    val checklist: Checklist,

    @Relation(parentColumn = "id", entityColumn = "parent_id")
    val items: List<ChecklistItem>,

    @Relation(parentColumn = "id", entityColumn = "checklist_id")
    val dates: List<ChecklistDate>,

    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = VendorChecklistCrossRef::class,
            parentColumn = "checklist_id",
            entityColumn = "vendor_id"
        )
    )
    val vendors: List<Vendor>,

    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = EventChecklistCrossRef::class,
            parentColumn = "checklist_id",
            entityColumn = "event_id"
        )
    )
    val events: List<Event>
) {
    /** Items in the user's chosen order. */
    val sortedItems: List<ChecklistItem>
        get() = items.sortedWith(compareBy<ChecklistItem> { it.position }.thenBy { it.id })

    /**
     * The checklist's date, with its time and reminder, or null if it has
     * none. A checklist has at most one (see ChecklistDate); the earliest is
     * taken just in case.
     */
    val date: ChecklistDate?
        get() = dates.minByOrNull { it.date }

    /** Linked events, earliest first. */
    val sortedEvents: List<Event>
        get() = events.sortedBy { it.start }

    /** Linked vendors, alphabetically. */
    val sortedVendors: List<Vendor>
        get() = vendors.sortedBy { it.name.lowercase() }

    val completedCount: Int
        get() = items.count { it.checked }
}
