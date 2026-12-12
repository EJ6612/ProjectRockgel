// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.model.checklists

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * A checklist's date (SRS R7.2c). A checklist has at most one: the app
 * only ever saves one (see ChecklistEditorViewModel), and database version 7
 * removed any extras. The table itself allows several, from when checklists
 * could have more than one date.
 * Removed automatically when the checklist is deleted (ForeignKey.CASCADE).
 *
 * @property time an optional time on that day, e.g. 15:00. null means no
 *   time was set; the reminder then goes off at 00:00 that day.
 * @property remind true to show a reminder notification at [time].
 */
@Entity(
    tableName = "checklist_dates",
    primaryKeys = ["checklist_id", "date"],
    foreignKeys = [
        ForeignKey(
            entity = Checklist::class,
            parentColumns = ["id"],
            childColumns = ["checklist_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ChecklistDate(
    @ColumnInfo(name = "checklist_id") val checklistId: String,
    @ColumnInfo(name = "date") val date: LocalDate,
    // Added in database version 5.
    @ColumnInfo(name = "time") val time: LocalTime? = null,
    // "defaultValue" must match the migration's DEFAULT 0, or Room rejects it.
    @ColumnInfo(name = "remind", defaultValue = "0") val remind: Boolean = false
) {
    /** When the reminder goes off: [time] on [date], or 00:00 if no time is set. */
    val reminderDateTime: LocalDateTime
        get() = date.atTime(time ?: LocalTime.MIDNIGHT)
}
