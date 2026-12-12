// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.sync

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * When each row was last changed, and by which phone, for partner sync.
 *
 * One entry per row of every synced table, kept up to date by database
 * triggers (see [SyncTriggers]), so the rest of the app doesn't need to
 * know about sync. A deleted row keeps its entry, marked [deleted], so the
 * deletion reaches the partner's phone too.
 *
 * @property tableName the table, e.g. "events".
 * @property rowKey the row's ID, or its columns joined with "|" for tables
 *   keyed on two columns, e.g. "<checklist id>|2027-04-16".
 * @property updatedAt when it changed, in milliseconds since 1970 (UTC).
 *   Always later than the previous value, even if the phone's clock is behind.
 * @property deviceId the phone that made the change.
 * @property seq this phone's own running count of changes, used to send a
 *   partner only what changed since their last sync.
 */
@Entity(
    tableName = "sync_meta",
    primaryKeys = ["table_name", "row_key"],
    indices = [Index("seq")]
)
data class SyncMeta(
    @ColumnInfo(name = "table_name") val tableName: String,
    @ColumnInfo(name = "row_key") val rowKey: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "deleted") val deleted: Boolean,
    @ColumnInfo(name = "seq") val seq: Long
)

/**
 * A single row (id 1) with this phone's sync ID and a switch the triggers
 * read.
 *
 * @property deviceId random, made when the database is created; never
 *   leaves the phone except to a paired partner, or as this phone's member
 *   id in a sharing group (see RoomPlanData).
 * @property applying true while changes from the partner are being saved,
 *   so the triggers don't record them as this phone's own changes.
 */
@Entity(tableName = "sync_state")
data class SyncState(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "applying") val applying: Boolean = false
)
