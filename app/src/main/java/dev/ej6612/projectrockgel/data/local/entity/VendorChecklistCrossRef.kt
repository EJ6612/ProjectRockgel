package dev.ej6612.projectrockgel.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.checklists.Checklist

/**
 * Links one vendor to one checklist (SRS 3.2.4.7, 4.2.4.5). Each row is one
 * link, so either side can have any number of links.
 *
 * Both foreign keys use CASCADE, so deleting either side removes the link
 * automatically and nothing is left pointing at a deleted item (SRS 1.4.1).
 */
@Entity(
    tableName = "vendor_checklist_cross_ref",
    primaryKeys = ["vendor_id", "checklist_id"],
    foreignKeys = [
        ForeignKey(
            entity = Vendor::class,
            parentColumns = ["id"],
            childColumns = ["vendor_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = Checklist::class,
            parentColumns = ["id"],
            childColumns = ["checklist_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        // Makes queries beginning from a checklist efficient.
        Index(value = ["checklist_id"])
    ]
)
data class VendorChecklistCrossRef(
    val vendor_id: String,
    val checklist_id: String
)
