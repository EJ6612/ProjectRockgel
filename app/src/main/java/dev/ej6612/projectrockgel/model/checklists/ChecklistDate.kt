package dev.ej6612.projectrockgel.model.checklists

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import java.time.LocalDate

/**
 * One date assigned to a checklist (SRS 4.2.4.3). A checklist can have
 * several, e.g. both days of a two-day wedding.
 * Removed automatically when the checklist is deleted (ForeignKey.CASCADE).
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
    @ColumnInfo(name = "date") val date: LocalDate
)
