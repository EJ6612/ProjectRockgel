// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import dev.ej6612.projectrockgel.data.local.entity.EventChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventVendorCrossRef
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.sync.SyncMeta
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.WeddingColour
import dev.ej6612.projectrockgel.model.checklists.Checklist
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import dev.ej6612.projectrockgel.model.checklists.ChecklistItem
import java.time.LocalDate

/**
 * Database access for partner sync: what changed, and saving the
 * partner's changes. See SyncEngine.
 *
 * Upserts insert or update in place. REPLACE would delete the row first,
 * which deletes its checklist items and links with it (foreign keys).
 */
@Dao
interface SyncDao {

    @Query("SELECT device_id FROM sync_state WHERE id = 1")
    suspend fun deviceId(): String

    /** Turns the change-recording triggers off (true) or back on (false). */
    @Query("UPDATE sync_state SET applying = :applying WHERE id = 1")
    suspend fun setApplying(applying: Boolean)

    /** Changes after change number [afterSeq], skipping those [exceptDevice] made. */
    @Query("SELECT * FROM sync_meta WHERE seq > :afterSeq AND device_id <> :exceptDevice ORDER BY seq")
    suspend fun changesSince(afterSeq: Long, exceptDevice: String): List<SyncMeta>

    /** Changes [device] made after change number [afterSeq] (group sync sends only its own). */
    @Query("SELECT * FROM sync_meta WHERE seq > :afterSeq AND device_id = :device ORDER BY seq")
    suspend fun changesBy(afterSeq: Long, device: String): List<SyncMeta>

    @Query("SELECT * FROM sync_meta WHERE table_name = :table AND row_key = :key")
    suspend fun meta(table: String, key: String): SyncMeta?

    @Query("SELECT COALESCE(MAX(seq), 0) FROM sync_meta")
    suspend fun latestSeq(): Long

    /** Records a change from the partner, with their time and ID, under a new change number. */
    @Query(
        """
        INSERT OR REPLACE INTO sync_meta (table_name, row_key, updated_at, device_id, deleted, seq)
        VALUES (:table, :key, :updatedAt, :deviceId, :deleted,
                (SELECT COALESCE(MAX(seq), 0) + 1 FROM sync_meta))
        """
    )
    suspend fun recordRemoteChange(table: String, key: String, updatedAt: Long, deviceId: String, deleted: Boolean)

    // ---- Reading one row ----

    @Query("SELECT * FROM categories WHERE id = :id") suspend fun category(id: String): Category?
    @Query("SELECT * FROM vendors WHERE id = :id") suspend fun vendor(id: String): Vendor?
    @Query("SELECT * FROM checklists WHERE id = :id") suspend fun checklist(id: String): Checklist?
    @Query("SELECT * FROM checklist_items WHERE id = :id") suspend fun checklistItem(id: String): ChecklistItem?
    @Query("SELECT * FROM events WHERE id = :id") suspend fun event(id: String): Event?
    @Query("SELECT * FROM wedding_colours WHERE id = :id") suspend fun weddingColour(id: String): WeddingColour?

    @Query("SELECT * FROM checklist_dates WHERE checklist_id = :checklistId AND date = :date")
    suspend fun checklistDate(checklistId: String, date: LocalDate): ChecklistDate?

    @Query("SELECT * FROM event_vendor_cross_ref WHERE event_id = :eventId AND vendor_id = :vendorId")
    suspend fun eventVendorLink(eventId: String, vendorId: String): EventVendorCrossRef?

    @Query("SELECT * FROM event_checklist_cross_ref WHERE event_id = :eventId AND checklist_id = :checklistId")
    suspend fun eventChecklistLink(eventId: String, checklistId: String): EventChecklistCrossRef?

    @Query("SELECT * FROM vendor_checklist_cross_ref WHERE vendor_id = :vendorId AND checklist_id = :checklistId")
    suspend fun vendorChecklistLink(vendorId: String, checklistId: String): VendorChecklistCrossRef?

    // ---- Saving one row ----

    @Upsert suspend fun upsertCategory(row: Category)
    @Upsert suspend fun upsertVendor(row: Vendor)
    @Upsert suspend fun upsertChecklist(row: Checklist)
    @Upsert suspend fun upsertChecklistItem(row: ChecklistItem)
    @Upsert suspend fun upsertChecklistDate(row: ChecklistDate)
    @Upsert suspend fun upsertEvent(row: Event)
    @Upsert suspend fun upsertWeddingColour(row: WeddingColour)
    // Links have no other columns, so "insert if missing" is all they need.
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertEventVendorLink(row: EventVendorCrossRef)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertEventChecklistLink(row: EventChecklistCrossRef)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertVendorChecklistLink(row: VendorChecklistCrossRef)

    // ---- Deleting one row ----

    @Query("DELETE FROM categories WHERE id = :id AND id <> '${Category.OTHER_ID}'")
    suspend fun deleteCategory(id: String)

    @Query("DELETE FROM vendors WHERE id = :id") suspend fun deleteVendor(id: String)
    @Query("DELETE FROM checklists WHERE id = :id") suspend fun deleteChecklist(id: String)
    @Query("DELETE FROM checklist_items WHERE id = :id") suspend fun deleteChecklistItem(id: String)
    @Query("DELETE FROM events WHERE id = :id") suspend fun deleteEvent(id: String)
    @Query("DELETE FROM wedding_colours WHERE id = :id") suspend fun deleteWeddingColour(id: String)

    @Query("DELETE FROM checklist_dates WHERE checklist_id = :checklistId AND date = :date")
    suspend fun deleteChecklistDate(checklistId: String, date: String)

    @Query("DELETE FROM event_vendor_cross_ref WHERE event_id = :eventId AND vendor_id = :vendorId")
    suspend fun deleteEventVendorLink(eventId: String, vendorId: String)

    @Query("DELETE FROM event_checklist_cross_ref WHERE event_id = :eventId AND checklist_id = :checklistId")
    suspend fun deleteEventChecklistLink(eventId: String, checklistId: String)

    @Query("DELETE FROM vendor_checklist_cross_ref WHERE vendor_id = :vendorId AND checklist_id = :checklistId")
    suspend fun deleteVendorChecklistLink(vendorId: String, checklistId: String)

    /** After the partner deleted a category: its events move to "Other" (SRS R5.4). */
    @Query(
        """
        UPDATE events SET category_id = '${Category.OTHER_ID}'
        WHERE category_id NOT IN (SELECT id FROM categories)
        """
    )
    suspend fun moveEventsWithMissingCategoryToOther()
}
