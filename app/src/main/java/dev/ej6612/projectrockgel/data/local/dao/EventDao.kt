// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import dev.ej6612.projectrockgel.data.local.entity.EventChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventVendorCrossRef
import dev.ej6612.projectrockgel.data.local.relation.EventWithLinks
import dev.ej6612.projectrockgel.model.Event
import kotlinx.coroutines.flow.Flow

@Dao
interface EventDao {

    // Every event, earliest first. A wedding has few enough events that the
    // calendar can load them all and pick out each day's events in Kotlin.
    @Query("SELECT * FROM events ORDER BY start_time ASC")
    fun observeEvents(): Flow<List<Event>>

    @Query("SELECT * FROM events WHERE id = :id")
    suspend fun findEvent(id: String): Event?

    // One event's page, with its linked vendors and checklists.
    // Emits null if the event doesn't exist (e.g. after it is deleted).
    @Transaction
    @Query("SELECT * FROM events WHERE id = :id")
    fun observeEventWithLinks(id: String): Flow<EventWithLinks?>

    // IDs of the vendors / checklists linked to one event (for the editor).
    @Query("SELECT vendor_id FROM event_vendor_cross_ref WHERE event_id = :eventId")
    suspend fun findLinkedVendorIds(eventId: String): List<String>

    @Query("SELECT checklist_id FROM event_checklist_cross_ref WHERE event_id = :eventId")
    suspend fun findLinkedChecklistIds(eventId: String): List<String>

    // Inserts or updates in place. (Not REPLACE: that deletes the row first,
    // which would CASCADE and wipe the event's links.)
    @Upsert
    suspend fun save(event: Event)

    // SRS R3.1. Links are removed automatically by ForeignKey.CASCADE (SRS R8.4).
    @Delete
    suspend fun delete(event: Event)

    @Query("DELETE FROM event_vendor_cross_ref WHERE event_id = :eventId")
    suspend fun unlinkAllVendors(eventId: String)

    @Query("DELETE FROM event_checklist_cross_ref WHERE event_id = :eventId")
    suspend fun unlinkAllChecklists(eventId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkVendors(links: List<EventVendorCrossRef>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkChecklists(links: List<EventChecklistCrossRef>)

    // SAFETY: links are only saved to items that still exist. A link to a
    // deleted item would break its foreign key, which "INSERT OR IGNORE" does
    // not ignore, and the app would crash. (This could happen if an item is
    // deleted while an editor that offered it is still open.)
    @Query("SELECT id FROM vendors WHERE id IN (:ids)")
    suspend fun findExistingVendorIds(ids: Collection<String>): List<String>

    @Query("SELECT id FROM checklists WHERE id IN (:ids)")
    suspend fun findExistingChecklistIds(ids: Collection<String>): List<String>

    /**
     * Saves an event and replaces all of its links in one transaction.
     * The ID sets are the complete list of links the event should have.
     */
    @Transaction
    suspend fun saveEventWithLinks(
        event: Event,
        vendorIds: Set<String>,
        checklistIds: Set<String>
    ) {
        save(event)

        unlinkAllVendors(event.id)
        linkVendors(
            findExistingVendorIds(vendorIds).map { EventVendorCrossRef(eventId = event.id, vendorId = it) }
        )

        unlinkAllChecklists(event.id)
        linkChecklists(
            findExistingChecklistIds(checklistIds).map {
                EventChecklistCrossRef(eventId = event.id, checklistId = it)
            }
        )
    }
}
