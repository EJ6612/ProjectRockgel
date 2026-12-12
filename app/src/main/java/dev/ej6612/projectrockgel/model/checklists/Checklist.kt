// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.model.checklists

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.LocalDate
import java.util.UUID

/**
 * A checklist, e.g. "Pack for the honeymoon" (SRS R7.2).
 *
 * Its items, date, and links are stored in their own tables:
 * ChecklistItem, ChecklistDate, VendorChecklistCrossRef and
 * EventChecklistCrossRef. ChecklistWithDetails loads them all together.
 */
@Entity(tableName = "checklists")
data class Checklist(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "title") val title: String,

    // LEGACY, no longer used: replaced by the checklist_dates table in
    // database version 4, which allows several dates per checklist.
    // The column stays because SQLite on older Android versions can't drop a
    // column without rebuilding the table, and rebuilding it would trigger
    // ON DELETE CASCADE and wipe every checklist's items and links.
    // Always leave this null.
    @ColumnInfo(name = "date") val legacyDate: LocalDate? = null
)
