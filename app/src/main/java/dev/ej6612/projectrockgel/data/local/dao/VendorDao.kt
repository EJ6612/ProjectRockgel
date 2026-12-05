package dev.ej6612.projectrockgel.data.local.dao
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.relation.VendorWithChecklists
import kotlinx.coroutines.flow.Flow
import dev.ej6612.projectrockgel.model.Vendor

@Dao
interface VendorDao {

    // Use this for a simple alphabetical vendor list.
    @Query("SELECT * FROM vendors ORDER BY name ASC")
    fun observeVendors(): Flow<List<Vendor>>

    // Use this when a screen needs each vendor and its linked checklists.
    @Transaction
    @Query("SELECT * FROM vendors ORDER BY name ASC")
    fun observeVendorsWithChecklists(): Flow<List<VendorWithChecklists>>

    @Transaction
    @Query("SELECT * FROM vendors WHERE id = :id")
    suspend fun findVendorWithChecklists(id: String): VendorWithChecklists?

    // Live version of findVendorWithChecklists, used by the vendor detail page.
    // Emits null if the vendor does not exist (for example, after it is deleted).
    @Transaction
    @Query("SELECT * FROM vendors WHERE id = :id")
    fun observeVendorWithChecklists(id: String): Flow<VendorWithChecklists?>

    // Inserts a new vendor, or updates the existing row in place.
    //
    // NOTE: This intentionally uses @Upsert instead of
    // @Insert(onConflict = REPLACE). REPLACE deletes the old row before inserting
    // the new one, and that delete would CASCADE and wipe every checklist link
    // for the vendor each time it is edited.
    @Upsert
    suspend fun save(vendor: Vendor)

    // Checklist links are removed automatically by ForeignKey.CASCADE.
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

    // Saves a vendor and replaces its checklist links in a single transaction,
    // so the database is never left with a half-saved vendor.
    //
    // checklistIds is the complete set of checklists the vendor should be
    // linked to after saving; anything not in the set is unlinked.
    @Transaction
    suspend fun saveVendorWithChecklists(
        vendor: Vendor,
        checklistIds: Set<String>
    ) {
        save(vendor)
        unlinkAllChecklistsFromVendor(vendor.id)
        linkVendorToChecklists(
            checklistIds.map { checklistId ->
                VendorChecklistCrossRef(
                    vendor_id = vendor.id,
                    checklist_id = checklistId
                )
            }
        )
    }
}
