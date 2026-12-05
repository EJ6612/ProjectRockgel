package dev.ej6612.projectrockgel.data.local.dao
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventVendorCrossRef
import dev.ej6612.projectrockgel.data.local.relation.VendorWithLinks
import kotlinx.coroutines.flow.Flow
import dev.ej6612.projectrockgel.model.Vendor

@Dao
interface VendorDao {

    // Use this for a simple alphabetical vendor list.
    @Query("SELECT * FROM vendors ORDER BY name ASC")
    fun observeVendors(): Flow<List<Vendor>>

    // One vendor with its linked checklists and events (for the edit screen).
    @Transaction
    @Query("SELECT * FROM vendors WHERE id = :id")
    suspend fun findVendorWithLinks(id: String): VendorWithLinks?

    // Live version of findVendorWithLinks, used by the vendor's page.
    // Emits null if the vendor does not exist (for example, after it is deleted).
    @Transaction
    @Query("SELECT * FROM vendors WHERE id = :id")
    fun observeVendorWithLinks(id: String): Flow<VendorWithLinks?>

    // Inserts a new vendor, or updates the existing row in place.
    //
    // NOTE: This intentionally uses @Upsert instead of
    // @Insert(onConflict = REPLACE). REPLACE deletes the old row before inserting
    // the new one, and that delete would CASCADE and wipe every checklist link
    // for the vendor each time it is edited.
    @Upsert
    suspend fun save(vendor: Vendor)

    // SRS 3.2.2. Checklist and event links are removed automatically by
    // ForeignKey.CASCADE (SRS 1.4.1).
    @Delete
    suspend fun delete(vendor: Vendor)

    // Adds a Vendor ↔ Checklist link.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkVendorToChecklist(link: VendorChecklistCrossRef)

    // Adds several Vendor ↔ Checklist links at once. Existing links are ignored.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkVendorToChecklists(links: List<VendorChecklistCrossRef>)

    // Removes only the link. It does not delete the Vendor or Checklist.
    @Query(
        """
        DELETE FROM vendor_checklist_cross_ref
        WHERE vendor_id = :vendorId
        AND checklist_id = :checklistId
        """
    )
    suspend fun unlinkVendorFromChecklist(
        vendorId: String,
        checklistId: String
    )

    // Removes every checklist link for one vendor. Used before re-saving links.
    @Query("DELETE FROM vendor_checklist_cross_ref WHERE vendor_id = :vendorId")
    suspend fun unlinkAllChecklistsFromVendor(vendorId: String)

    // Removes every event link for one vendor. Used before re-saving links.
    @Query("DELETE FROM event_vendor_cross_ref WHERE vendor_id = :vendorId")
    suspend fun unlinkAllEventsFromVendor(vendorId: String)

    // Adds several Vendor ↔ Event links at once. Existing links are ignored.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkVendorToEvents(links: List<EventVendorCrossRef>)

    // SAFETY: links are only saved to items that still exist. A link to a
    // deleted item would break its foreign key, which "INSERT OR IGNORE" does
    // not ignore, and the app would crash. (This could happen if an item is
    // deleted while an editor that offered it is still open.)
    @Query("SELECT id FROM checklists WHERE id IN (:ids)")
    suspend fun findExistingChecklistIds(ids: Collection<String>): List<String>

    @Query("SELECT id FROM events WHERE id IN (:ids)")
    suspend fun findExistingEventIds(ids: Collection<String>): List<String>

    // Saves a vendor and replaces all of its links in a single transaction,
    // so the database is never left with a half-saved vendor.
    //
    // checklistIds and eventIds are the complete sets the vendor should be
    // linked to after saving; anything not in a set is unlinked.
    @Transaction
    suspend fun saveVendorWithLinks(
        vendor: Vendor,
        checklistIds: Set<String>,
        eventIds: Set<String>
    ) {
        save(vendor)

        unlinkAllChecklistsFromVendor(vendor.id)
        linkVendorToChecklists(
            findExistingChecklistIds(checklistIds).map { checklistId ->
                VendorChecklistCrossRef(
                    vendor_id = vendor.id,
                    checklist_id = checklistId
                )
            }
        )

        unlinkAllEventsFromVendor(vendor.id)
        linkVendorToEvents(
            findExistingEventIds(eventIds).map { eventId ->
                EventVendorCrossRef(eventId = eventId, vendorId = vendor.id)
            }
        )
    }
}
