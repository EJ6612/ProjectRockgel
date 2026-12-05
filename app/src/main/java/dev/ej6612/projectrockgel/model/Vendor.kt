package dev.ej6612.projectrockgel.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * A wedding vendor, e.g. the florist or photographer (SRS 3.2).
 *
 * Holds the vendor properties from SRS 3.2.4: name (3.2.4.1), type emoji
 * (3.2.4.2), phone (3.2.4.3), email (3.2.4.4), address (3.2.4.5), and notes
 * (3.2.4.8). Links to events and checklists (3.2.4.6, 3.2.4.7) live in their
 * own tables (EventVendorCrossRef, VendorChecklistCrossRef).
 *
 * @property textable whether the vendor accepts text messages; controls the
 *   "Text vendor" button on the vendor card (SRS 3.1.3.1.4).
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
