// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.checklists.Checklist

/*
 * Link tables between events and the items they can be linked to
 * (SRS R3.2f, R8). Each row is one link.
 *
 * Both foreign keys use CASCADE, so deleting either side removes the link
 * automatically and nothing is left pointing at a deleted item (SRS R8.4).
 */

/** Links one event to one vendor. */
@Entity(
    tableName = "event_vendor_cross_ref",
    primaryKeys = ["event_id", "vendor_id"],
    foreignKeys = [
        ForeignKey(
            entity = Event::class,
            parentColumns = ["id"],
            childColumns = ["event_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = Vendor::class,
            parentColumns = ["id"],
            childColumns = ["vendor_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    // event_id is already covered by the primary key; this index makes
    // lookups starting from a vendor efficient.
    indices = [Index(value = ["vendor_id"])]
)
data class EventVendorCrossRef(
    @ColumnInfo(name = "event_id") val eventId: String,
    @ColumnInfo(name = "vendor_id") val vendorId: String
)

/** Links one event to one checklist. */
@Entity(
    tableName = "event_checklist_cross_ref",
    primaryKeys = ["event_id", "checklist_id"],
    foreignKeys = [
        ForeignKey(
            entity = Event::class,
            parentColumns = ["id"],
            childColumns = ["event_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = Checklist::class,
            parentColumns = ["id"],
            childColumns = ["checklist_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["checklist_id"])]
)
data class EventChecklistCrossRef(
    @ColumnInfo(name = "event_id") val eventId: String,
    @ColumnInfo(name = "checklist_id") val checklistId: String
)
