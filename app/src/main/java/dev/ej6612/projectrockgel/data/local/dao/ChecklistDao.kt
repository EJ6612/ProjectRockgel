// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import dev.ej6612.projectrockgel.data.local.entity.EventChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.relation.ChecklistReminder
import dev.ej6612.projectrockgel.data.local.relation.ChecklistWithDetails
import dev.ej6612.projectrockgel.model.checklists.Checklist
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import dev.ej6612.projectrockgel.model.checklists.ChecklistItem
import kotlinx.coroutines.flow.Flow

@Dao
interface ChecklistDao {

    // ---- Reading ----

    // Just the checklists, alphabetically. Used by the vendor and event
    // editors to offer checklists to link.
    @Query("SELECT * FROM checklists ORDER BY title COLLATE NOCASE ASC")
    fun observeAllChecklists(): Flow<List<Checklist>>

    // Every checklist with its items, dates, and links (Checklists tab).
    // The Flow emits again whenever any of those tables change.
    @Transaction
    @Query("SELECT * FROM checklists ORDER BY title COLLATE NOCASE ASC")
    fun observeChecklistsWithDetails(): Flow<List<ChecklistWithDetails>>

    // One checklist's page. Emits null if it doesn't exist (e.g. deleted).
    @Transaction
    @Query("SELECT * FROM checklists WHERE id = :id")
    fun observeChecklistWithDetails(id: String): Flow<ChecklistWithDetails?>

    // One-off read for the edit screen.
    @Transaction
    @Query("SELECT * FROM checklists WHERE id = :id")
    suspend fun findChecklistWithDetails(id: String): ChecklistWithDetails?

    // Every checklist date with its reminder switched on, for scheduling
    // reminders (see ReminderScheduler). Emits again on any change.
    @Query("SELECT * FROM checklist_dates WHERE remind = 1")
    fun observeReminderDates(): Flow<List<ChecklistDate>>

    // Every checklist date with its checklist's title, for the calendar,
    // whether or not its reminder is on (SRS R4.12: checklists with a date
    // are shown on that day). Emits again when a date or a title changes.
    @Query(
        """
        SELECT checklist_dates.checklist_id AS checklistId,
               checklists.title AS title,
               checklist_dates.date AS date,
               checklist_dates.time AS time
        FROM checklist_dates
        JOIN checklists ON checklists.id = checklist_dates.checklist_id
        """
    )
    fun observeChecklistReminders(): Flow<List<ChecklistReminder>>

    // ---- Checklists ----

    // Inserts or updates in place. (Not REPLACE: that deletes the row first,
    // which would CASCADE and wipe the checklist's items, dates, and links.)
    @Upsert
    suspend fun saveChecklist(checklist: Checklist)

    // SRS R7.2. Items, dates, and links are removed automatically by
    // ForeignKey.CASCADE (SRS R8.4).
    @Delete
    suspend fun deleteChecklist(checklist: Checklist)

    @Query("DELETE FROM checklist_dates WHERE checklist_id = :checklistId")
    suspend fun deleteAllDates(checklistId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDates(dates: List<ChecklistDate>)

    @Query("DELETE FROM vendor_checklist_cross_ref WHERE checklist_id = :checklistId")
    suspend fun unlinkAllVendors(checklistId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkVendors(links: List<VendorChecklistCrossRef>)

    @Query("DELETE FROM event_checklist_cross_ref WHERE checklist_id = :checklistId")
    suspend fun unlinkAllEvents(checklistId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkEvents(links: List<EventChecklistCrossRef>)

    // SAFETY: links are only saved to items that still exist. A link to a
    // deleted item would break its foreign key, which "INSERT OR IGNORE" does
    // not ignore, and the app would crash. (This could happen if an item is
    // deleted while an editor that offered it is still open.)
    @Query("SELECT id FROM vendors WHERE id IN (:ids)")
    suspend fun findExistingVendorIds(ids: Collection<String>): List<String>

    @Query("SELECT id FROM events WHERE id IN (:ids)")
    suspend fun findExistingEventIds(ids: Collection<String>): List<String>

    /**
     * Saves a checklist's title, date, and links in one transaction
     * (used by the edit screen). Items are not touched; they are edited on
     * the checklist's own page.
     *
     * The sets are the complete lists the checklist should have afterwards.
     */
    @Transaction
    suspend fun saveChecklistWithDetails(
        checklist: Checklist,
        dates: List<ChecklistDate>,
        vendorIds: Set<String>,
        eventIds: Set<String>
    ) {
        saveChecklist(checklist)

        deleteAllDates(checklist.id)
        // copy() makes sure every date belongs to this checklist.
        insertDates(dates.map { it.copy(checklistId = checklist.id) })

        unlinkAllVendors(checklist.id)
        linkVendors(
            findExistingVendorIds(vendorIds).map {
                VendorChecklistCrossRef(vendor_id = it, checklist_id = checklist.id)
            }
        )

        unlinkAllEvents(checklist.id)
        linkEvents(
            findExistingEventIds(eventIds).map {
                EventChecklistCrossRef(eventId = it, checklistId = checklist.id)
            }
        )
    }

    // ---- Items ----

    @Insert
    suspend fun insertItem(item: ChecklistItem)

    @Update
    suspend fun updateItem(item: ChecklistItem)

    @Update
    suspend fun updateItems(items: List<ChecklistItem>)

    @Delete
    suspend fun deleteItem(item: ChecklistItem)

    // One past the highest position in the checklist (0 if it has no items).
    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM checklist_items WHERE parent_id = :checklistId")
    suspend fun nextItemPosition(checklistId: String): Int

    /** Adds a new item at the bottom of its checklist. */
    @Transaction
    suspend fun addItemAtEnd(checklistId: String, title: String) {
        insertItem(
            ChecklistItem(
                title = title,
                parentId = checklistId,
                position = nextItemPosition(checklistId)
            )
        )
    }
}
