// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import android.database.SQLException
import androidx.room.withTransaction
import dev.ej6612.projectrockgel.backup.BackupCategory
import dev.ej6612.projectrockgel.backup.BackupChecklist
import dev.ej6612.projectrockgel.backup.BackupChecklistDate
import dev.ej6612.projectrockgel.backup.BackupChecklistItem
import dev.ej6612.projectrockgel.backup.BackupEvent
import dev.ej6612.projectrockgel.backup.BackupEventChecklistLink
import dev.ej6612.projectrockgel.backup.BackupEventVendorLink
import dev.ej6612.projectrockgel.backup.BackupVendor
import dev.ej6612.projectrockgel.backup.BackupVendorChecklistLink
import dev.ej6612.projectrockgel.backup.BackupWeddingColour
import dev.ej6612.projectrockgel.backup.toBackup
import dev.ej6612.projectrockgel.backup.toCategory
import dev.ej6612.projectrockgel.backup.toChecklist
import dev.ej6612.projectrockgel.backup.toChecklistDate
import dev.ej6612.projectrockgel.backup.toCrossRef
import dev.ej6612.projectrockgel.backup.toEvent
import dev.ej6612.projectrockgel.backup.toItem
import dev.ej6612.projectrockgel.backup.toVendor
import dev.ej6612.projectrockgel.backup.toWeddingColour
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.data.local.dao.SyncDao
import dev.ej6612.projectrockgel.data.local.sync.SyncMeta
import dev.ej6612.projectrockgel.data.local.sync.SyncTable
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.model.Category
import kotlinx.coroutines.flow.first
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * Works out what to send the partner's phone, and merges in what it sent
 * (partner sync). Knows nothing about the network: the same engine will
 * work over a relay server.
 *
 * Merging is per row, "last writer wins": for each row, the version
 * changed most recently is kept, whichever phone it came from. Changes to
 * different rows never clash, so one partner can add a vendor while the
 * other ticks off checklist items. A tie (the same millisecond) goes to
 * the phone with the higher ID, so both phones still agree.
 */
class SyncEngine(
    private val database: AppDatabase,
    private val preferences: UserPreferencesRepository
) {
    private val dao: SyncDao = database.syncDao()

    suspend fun deviceId(): String = dao.deviceId()

    /** The name of the person using this phone (the profile's "your name"). */
    suspend fun yourName(): String = preferences.profile.first().yourName

    /**
     * Saves the partner's own name (from their phone) as this phone's
     * partner name: each person sets their own name while paired.
     */
    suspend fun applyPartnersOwnName(name: String) = preferences.applyPartnersOwnName(name)

    /** Everything that changed here after [sinceSeq], except what [peerId] itself sent. */
    suspend fun collectChanges(sinceSeq: Long, peerId: String): SyncChangeSet =
        collect { dao.changesSince(sinceSeq, exceptDevice = peerId) }

    /** The changes made on this phone after [sinceSeq] (group sync). */
    suspend fun collectOwnChanges(sinceSeq: Long): SyncChangeSet =
        collect { dao.changesBy(sinceSeq, dao.deviceId()) }

    /** Every row, with who changed it last and when (a group sync snapshot). */
    suspend fun collectAll(): SyncChangeSet =
        collect { dao.changesSince(0, exceptDevice = "") }

    private suspend fun collect(metas: suspend () -> List<SyncMeta>): SyncChangeSet =
        database.withTransaction {
            val upTo = dao.latestSeq()
            val changes = metas().mapNotNull { meta ->
                val table = SyncTable.byTableName(meta.tableName) ?: return@mapNotNull null
                val row = if (meta.deleted) null else readRow(table, meta.rowKey)
                SyncChange(
                    table = meta.tableName,
                    key = meta.rowKey,
                    updatedAt = meta.updatedAt,
                    deviceId = meta.deviceId,
                    // A row missing without a deletion recorded counts as deleted.
                    deleted = row == null,
                    row = row
                )
            }
            val (profile, dateUpdatedAt) = preferences.timedProfile.first()
            SyncChangeSet(
                changes = changes,
                upToSeq = upTo,
                weddingDate = SyncWeddingDate(profile.weddingDate?.toString(), dateUpdatedAt)
            )
        }

    /**
     * Saves the partner's changes that are newer than this phone's, in one
     * transaction. A row that can't be saved (such as a checklist item
     * whose checklist was deleted here) is skipped.
     *
     * @param isNewer whether a change replaces this phone's version (null if
     *   none). Group sync breaks ties its own way (see RoomPlanData).
     * @return how many rows changed here.
     */
    suspend fun applyChanges(
        changeSet: SyncChangeSet,
        isNewer: (SyncChange, SyncMeta?) -> Boolean = ::lastWriterWins
    ): Int {
        // Parents first when saving; children first when deleting.
        val ordered = changeSet.changes
            .mapNotNull { change -> SyncTable.byTableName(change.table)?.let { it to change } }
            .sortedWith(
                compareBy<Pair<SyncTable, SyncChange>> { (_, change) -> change.deleted }
                    .thenBy { (table, change) -> if (change.deleted) -table.ordinal else table.ordinal }
            )

        var applied = 0
        database.withTransaction {
            dao.setApplying(true)
            for ((table, change) in ordered) {
                if (!isNewer(change, dao.meta(change.table, change.key))) continue
                val saved = try {
                    if (change.deleted || change.row == null) {
                        deleteRow(table, change.key)
                    } else {
                        writeRow(table, change.row)
                    }
                    true
                } catch (e: SQLException) {
                    false // e.g. its parent is gone
                } catch (e: SerializationException) {
                    false
                } catch (e: IllegalArgumentException) {
                    false // includes dates that can't be read
                } catch (e: DateTimeParseException) {
                    false
                }
                if (saved) {
                    dao.recordRemoteChange(change.table, change.key, change.updatedAt, change.deviceId, change.deleted || change.row == null)
                    applied++
                }
            }
            dao.moveEventsWithMissingCategoryToOther()
            dao.setApplying(false)
        }

        changeSet.weddingDate?.let { synced ->
            // A missing date, or one that can't be read, is ignored rather than
            // clearing this phone's: the profile needs one (SRS R2.1).
            val date = synced.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            if (date != null) preferences.applySyncedWeddingDate(date, synced.updatedAt)
        }
        return applied
    }

    /** True if [change] should replace this phone's version ([local], null if none). */
    private fun lastWriterWins(change: SyncChange, local: SyncMeta?): Boolean {
        if (local == null) return true
        if (change.updatedAt != local.updatedAt) return change.updatedAt > local.updatedAt
        return change.deviceId > local.deviceId
    }

    private suspend fun readRow(table: SyncTable, key: String): JsonObject? {
        val parts = key.split(SyncTable.KEY_SEPARATOR)
        return when (table) {
            SyncTable.Categories -> dao.category(key)?.toBackup()?.encode(BackupCategory.serializer())
            SyncTable.Vendors -> dao.vendor(key)?.toBackup()?.encode(BackupVendor.serializer())
            SyncTable.Checklists -> dao.checklist(key)?.toBackup()?.encode(BackupChecklist.serializer())
            SyncTable.ChecklistItems -> dao.checklistItem(key)?.toBackup()?.encode(BackupChecklistItem.serializer())
            SyncTable.Events -> dao.event(key)?.toBackup()?.encode(BackupEvent.serializer())
            SyncTable.ChecklistDates -> {
                val date = parts.getOrNull(1)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                    ?: return null
                dao.checklistDate(parts[0], date)?.toBackup()?.encode(BackupChecklistDate.serializer())
            }
            SyncTable.EventVendorLinks -> parts.pair()?.let { (a, b) ->
                dao.eventVendorLink(a, b)?.toBackup()?.encode(BackupEventVendorLink.serializer())
            }
            SyncTable.EventChecklistLinks -> parts.pair()?.let { (a, b) ->
                dao.eventChecklistLink(a, b)?.toBackup()?.encode(BackupEventChecklistLink.serializer())
            }
            SyncTable.VendorChecklistLinks -> parts.pair()?.let { (a, b) ->
                dao.vendorChecklistLink(a, b)?.toBackup()?.encode(BackupVendorChecklistLink.serializer())
            }
            SyncTable.WeddingColours -> dao.weddingColour(key)?.toBackup()?.encode(BackupWeddingColour.serializer())
        }
    }

    private suspend fun writeRow(table: SyncTable, row: JsonObject) {
        when (table) {
            SyncTable.Categories -> dao.upsertCategory(row.decode(BackupCategory.serializer()).toCategory())
            SyncTable.Vendors -> dao.upsertVendor(row.decode(BackupVendor.serializer()).toVendor())
            SyncTable.Checklists -> dao.upsertChecklist(row.decode(BackupChecklist.serializer()).toChecklist())
            SyncTable.ChecklistItems -> dao.upsertChecklistItem(row.decode(BackupChecklistItem.serializer()).toItem())
            SyncTable.ChecklistDates -> dao.upsertChecklistDate(row.decode(BackupChecklistDate.serializer()).toChecklistDate())
            SyncTable.Events -> dao.upsertEvent(row.decode(BackupEvent.serializer()).toEvent())
            SyncTable.EventVendorLinks -> dao.insertEventVendorLink(row.decode(BackupEventVendorLink.serializer()).toCrossRef())
            SyncTable.EventChecklistLinks -> dao.insertEventChecklistLink(row.decode(BackupEventChecklistLink.serializer()).toCrossRef())
            SyncTable.VendorChecklistLinks -> dao.insertVendorChecklistLink(row.decode(BackupVendorChecklistLink.serializer()).toCrossRef())
            SyncTable.WeddingColours -> dao.upsertWeddingColour(row.decode(BackupWeddingColour.serializer()).toWeddingColour())
        }
    }

    private suspend fun deleteRow(table: SyncTable, key: String) {
        val parts = key.split(SyncTable.KEY_SEPARATOR)
        when (table) {
            // The built-in "Other" category is never deleted (SRS R5.4).
            SyncTable.Categories -> if (key != Category.OTHER_ID) dao.deleteCategory(key)
            SyncTable.Vendors -> dao.deleteVendor(key)
            SyncTable.Checklists -> dao.deleteChecklist(key)
            SyncTable.ChecklistItems -> dao.deleteChecklistItem(key)
            SyncTable.Events -> dao.deleteEvent(key)
            SyncTable.ChecklistDates -> parts.pair()?.let { (a, b) -> dao.deleteChecklistDate(a, b) }
            SyncTable.EventVendorLinks -> parts.pair()?.let { (a, b) -> dao.deleteEventVendorLink(a, b) }
            SyncTable.EventChecklistLinks -> parts.pair()?.let { (a, b) -> dao.deleteEventChecklistLink(a, b) }
            SyncTable.VendorChecklistLinks -> parts.pair()?.let { (a, b) -> dao.deleteVendorChecklistLink(a, b) }
            SyncTable.WeddingColours -> dao.deleteWeddingColour(key)
        }
    }

    private fun List<String>.pair(): Pair<String, String>? = if (size == 2) this[0] to this[1] else null

    private fun <T> T.encode(serializer: KSerializer<T>): JsonObject =
        syncJson.encodeToJsonElement(serializer, this).jsonObject

    private fun <T> JsonObject.decode(serializer: KSerializer<T>): T =
        syncJson.decodeFromJsonElement(serializer, this)
}
