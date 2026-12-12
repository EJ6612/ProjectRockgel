// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.model.checklists

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * One line in a checklist (SRS R7.4), e.g. "Book the photographer".
 * Deleting the checklist deletes its items (ForeignKey.CASCADE).
 *
 * @property position order within the checklist, lowest first (SRS R7.4e).
 *   Positions only need to be in the right order; gaps are fine.
 */
@Entity(
    tableName = "checklist_items",
    foreignKeys = [
        ForeignKey(
            entity = Checklist::class,
            parentColumns = ["id"],
            childColumns = ["parent_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("parent_id")]
)
data class ChecklistItem(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "checked") val checked: Boolean = false,
    @ColumnInfo(name = "parent_id") val parentId: String,
    // defaultValue must match the "DEFAULT 0" in the version 4 migration,
    // or Room will reject the migrated database.
    @ColumnInfo(name = "position", defaultValue = "0") val position: Int = 0
)
