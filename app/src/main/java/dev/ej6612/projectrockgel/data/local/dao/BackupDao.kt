// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import dev.ej6612.projectrockgel.data.local.entity.EventChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventVendorCrossRef
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.WeddingColour
import dev.ej6612.projectrockgel.model.checklists.Checklist
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import dev.ej6612.projectrockgel.model.checklists.ChecklistItem

/** Every row of every table, as backed up and restored (SRS R10.1). */
data class DatabaseContents(
    val categories: List<Category>,
    val events: List<Event>,
    val vendors: List<Vendor>,
    val checklists: List<Checklist>,
    val checklistItems: List<ChecklistItem>,
    val checklistDates: List<ChecklistDate>,
    val eventVendorLinks: List<EventVendorCrossRef>,
    val eventChecklistLinks: List<EventChecklistCrossRef>,
    val vendorChecklistLinks: List<VendorChecklistCrossRef>,
    val weddingColours: List<WeddingColour>
)

/**
 * Reads the whole database for a backup, and replaces it on restore.
 * The other DAOs work on one screen's data; this one works on all of it.
 */
@Dao
interface BackupDao {

    /** Everything, read in one transaction so the backup is consistent. */
    @Transaction
    suspend fun readAll(): DatabaseContents = DatabaseContents(
        categories = allCategories(),
        events = allEvents(),
        vendors = allVendors(),
        checklists = allChecklists(),
        checklistItems = allChecklistItems(),
        checklistDates = allChecklistDates(),
        eventVendorLinks = allEventVendorLinks(),
        eventChecklistLinks = allEventChecklistLinks(),
        vendorChecklistLinks = allVendorChecklistLinks(),
        weddingColours = allWeddingColours()
    )

    /**
     * Deletes everything and inserts [contents] in its place (SRS R10.2).
     *
     * One transaction: if anything fails (such as a link to a missing
     * checklist, or two rows with the same ID), nothing changes and the
     * user's current data stays as it was.
     */
    @Transaction
    suspend fun replaceAll(contents: DatabaseContents) {
        // Links and child rows first; deleting the parents would also remove
        // them (foreign keys), but being explicit doesn't depend on that.
        deleteVendorChecklistLinks()
        deleteEventChecklistLinks()
        deleteEventVendorLinks()
        deleteChecklistDates()
        deleteChecklistItems()
        deleteChecklists()
        deleteEvents()
        deleteVendors()
        deleteCategories()
        deleteWeddingColours()

        // Parents before the rows that point at them.
        insertCategories(contents.categories)
        insertVendors(contents.vendors)
        insertChecklists(contents.checklists)
        insertChecklistItems(contents.checklistItems)
        insertChecklistDates(contents.checklistDates)
        insertEvents(contents.events)
        insertEventVendorLinks(contents.eventVendorLinks)
        insertEventChecklistLinks(contents.eventChecklistLinks)
        insertVendorChecklistLinks(contents.vendorChecklistLinks)
        insertWeddingColours(contents.weddingColours)

        // The built-in "Other" category must always exist (SRS R5.4), and
        // every event needs a category that exists.
        insertCategoryIfMissing(Category.OTHER_DEFAULT)
        moveEventsWithMissingCategoryToOther()
    }

    @Query("SELECT * FROM categories") suspend fun allCategories(): List<Category>
    @Query("SELECT * FROM events") suspend fun allEvents(): List<Event>
    @Query("SELECT * FROM vendors") suspend fun allVendors(): List<Vendor>
    @Query("SELECT * FROM checklists") suspend fun allChecklists(): List<Checklist>
    @Query("SELECT * FROM checklist_items") suspend fun allChecklistItems(): List<ChecklistItem>
    @Query("SELECT * FROM checklist_dates") suspend fun allChecklistDates(): List<ChecklistDate>
    @Query("SELECT * FROM event_vendor_cross_ref") suspend fun allEventVendorLinks(): List<EventVendorCrossRef>
    @Query("SELECT * FROM event_checklist_cross_ref") suspend fun allEventChecklistLinks(): List<EventChecklistCrossRef>
    @Query("SELECT * FROM vendor_checklist_cross_ref") suspend fun allVendorChecklistLinks(): List<VendorChecklistCrossRef>
    @Query("SELECT * FROM wedding_colours") suspend fun allWeddingColours(): List<WeddingColour>

    @Query("DELETE FROM categories") suspend fun deleteCategories()
    @Query("DELETE FROM events") suspend fun deleteEvents()
    @Query("DELETE FROM vendors") suspend fun deleteVendors()
    @Query("DELETE FROM checklists") suspend fun deleteChecklists()
    @Query("DELETE FROM checklist_items") suspend fun deleteChecklistItems()
    @Query("DELETE FROM checklist_dates") suspend fun deleteChecklistDates()
    @Query("DELETE FROM event_vendor_cross_ref") suspend fun deleteEventVendorLinks()
    @Query("DELETE FROM event_checklist_cross_ref") suspend fun deleteEventChecklistLinks()
    @Query("DELETE FROM vendor_checklist_cross_ref") suspend fun deleteVendorChecklistLinks()
    @Query("DELETE FROM wedding_colours") suspend fun deleteWeddingColours()

    // The default conflict strategy (ABORT) makes a duplicate ID fail the restore.
    @Insert suspend fun insertCategories(rows: List<Category>)
    @Insert suspend fun insertEvents(rows: List<Event>)
    @Insert suspend fun insertVendors(rows: List<Vendor>)
    @Insert suspend fun insertChecklists(rows: List<Checklist>)
    @Insert suspend fun insertChecklistItems(rows: List<ChecklistItem>)
    @Insert suspend fun insertChecklistDates(rows: List<ChecklistDate>)
    @Insert suspend fun insertEventVendorLinks(rows: List<EventVendorCrossRef>)
    @Insert suspend fun insertEventChecklistLinks(rows: List<EventChecklistCrossRef>)
    @Insert suspend fun insertVendorChecklistLinks(rows: List<VendorChecklistCrossRef>)
    @Insert suspend fun insertWeddingColours(rows: List<WeddingColour>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategoryIfMissing(category: Category)

    @Query(
        """
        UPDATE events SET category_id = '${Category.OTHER_ID}'
        WHERE category_id NOT IN (SELECT id FROM categories)
        """
    )
    suspend fun moveEventsWithMissingCategoryToOther()
}
