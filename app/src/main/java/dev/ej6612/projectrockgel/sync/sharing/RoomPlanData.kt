// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.sharing

import dev.ej6612.projectrockgel.data.local.sync.SyncMeta
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.sync.SyncChange
import dev.ej6612.projectrockgel.sync.SyncChangeSet
import dev.ej6612.projectrockgel.sync.SyncEngine
import dev.ej6612.projectrockgel.sync.SyncWeddingDate
import dev.ej6612.projectrockgel.sync.group.GroupCrypto
import dev.ej6612.projectrockgel.sync.group.GroupProtocolException
import dev.ej6612.projectrockgel.sync.group.ID_BYTES
import dev.ej6612.projectrockgel.sync.group.ItemChange
import dev.ej6612.projectrockgel.sync.group.LocalChanges
import dev.ej6612.projectrockgel.sync.group.PlanData
import dev.ej6612.projectrockgel.sync.group.Stamp
import dev.ej6612.projectrockgel.sync.group.WeddingDateValue
import kotlinx.coroutines.flow.first

/**
 * The plan in Room and DataStore, as group sync sees it.
 *
 * It reuses partner sync's [SyncEngine]: the same change records
 * (SyncMeta), the same row format, the same saving. Two things differ:
 *
 * - IDs: the change records name phones by a hex ID; a group names the
 *   same 16 bytes in base64url, as the device id.
 * - Ties: two changes stamped in the same millisecond are ordered by
 *   device id in base64url, as every member's device does (Stamp), not by
 *   the hex ID, which can sort differently.
 */
class RoomPlanData(
    private val engine: SyncEngine,
    private val preferences: UserPreferencesRepository
) : PlanData {

    override suspend fun deviceId(): String = toGroupId(engine.deviceId())

    override suspend fun localChanges(afterSeq: Long): LocalChanges =
        engine.collectOwnChanges(afterSeq).toLocal()

    override suspend fun snapshot(): LocalChanges = engine.collectAll().toLocal()

    private suspend fun SyncChangeSet.toLocal(): LocalChanges {
        val me = deviceId()
        return LocalChanges(
            changes = changes.mapNotNull { it.toItem() },
            // Stamped with this phone's id: a member sends only their own
            // stamps, and the date it got from others was already marked sent.
            weddingDate = weddingDate?.let { WeddingDateValue(it.date, Stamp(it.updatedAt, 0, me)) },
            upToSeq = upToSeq
        )
    }

    override suspend fun apply(changes: List<ItemChange>, weddingDate: WeddingDateValue?): Int {
        val converted = changes.mapNotNull { it.toSyncChange() }
        val set = SyncChangeSet(
            changes = converted,
            upToSeq = 0,
            weddingDate = weddingDate?.let { SyncWeddingDate(it.date, it.stamp.wallMillis) }
        )
        return engine.applyChanges(set) { change, local -> isNewer(change, local) }
    }

    override suspend fun myName(): String = preferences.profile.first().yourName

    override suspend fun setPartnerName(name: String) = preferences.applyPartnersOwnName(name)

    override suspend fun fillMyName(name: String) {
        if (name.isNotBlank() && preferences.profile.first().yourName.isBlank()) preferences.setYourName(name)
    }

    companion object {
        /** True if [change] should replace this phone's version, ordered as group Stamps. */
        fun isNewer(change: SyncChange, local: SyncMeta?): Boolean {
            if (local == null) return true
            val theirs = Stamp(change.updatedAt, 0, toGroupIdOrHex(change.deviceId))
            val mine = Stamp(local.updatedAt, 0, toGroupIdOrHex(local.deviceId))
            return theirs > mine
        }

        /** A change record's hex phone ID as a group device id. */
        fun toGroupId(deviceId: String): String = GroupCrypto.b64(fromHex(deviceId))

        private fun toGroupIdOrHex(deviceId: String): String =
            runCatching { toGroupId(deviceId) }.getOrDefault(deviceId)

        /** A group device id as a change record's hex phone ID; null if it isn't one. */
        fun toDeviceId(groupId: String): String? = try {
            GroupCrypto.unb64(groupId, ID_BYTES).joinToString("") { "%02x".format(it) }
        } catch (e: GroupProtocolException) {
            null
        }

        private fun fromHex(hex: String): ByteArray {
            require(hex.length == ID_BYTES * 2) { "Not a phone ID" }
            return ByteArray(ID_BYTES) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }

        private fun SyncChange.toItem(): ItemChange? {
            val groupId = runCatching { toGroupId(deviceId) }.getOrNull() ?: return null
            val gone = deleted || row == null
            return ItemChange(
                op = if (gone) ItemChange.OP_DELETE else ItemChange.OP_UPSERT,
                table = table,
                key = key,
                stamp = Stamp(updatedAt, 0, groupId),
                row = if (gone) null else row
            )
        }

        private fun ItemChange.toSyncChange(): SyncChange? {
            val device = toDeviceId(stamp.deviceId) ?: return null
            if (op != ItemChange.OP_UPSERT && op != ItemChange.OP_DELETE) return null
            return SyncChange(
                table = table,
                key = key,
                updatedAt = stamp.wallMillis,
                deviceId = device,
                deleted = deleted || row == null,
                row = if (deleted) null else row
            )
        }
    }
}
