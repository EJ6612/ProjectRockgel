// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * A wedding vendor, e.g. the florist or photographer (SRS R6).
 *
 * Holds the vendor properties from SRS R6.3: name (a), type emoji (b),
 * phone (c), email (d), address (e), and notes (g). Links to events and
 * checklists (f) live in their
 * own tables (EventVendorCrossRef, VendorChecklistCrossRef).
 *
 * @property textable whether the vendor accepts text messages; controls the
 *   "Text vendor" button on the vendor card (SRS R6.2d).
 */
@Entity(tableName = "vendors")
data class Vendor(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "emoji") val emoji: String = "🏢",
    @ColumnInfo(name = "phone") val phone: String = "",
    @ColumnInfo(name = "is_textable") val textable: Boolean = false,
    @ColumnInfo(name = "email") val email: String = "",
    @ColumnInfo(name = "address") val address: String = "",
    @ColumnInfo(name = "notes") val notes: String = ""
)
