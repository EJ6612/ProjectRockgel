package dev.ej6612.projectrockgel.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * A category for schedule events, e.g. "Ceremony 💒" in pink (SRS 2.4).
 * Event blocks are drawn in their category's colour with its emoji.
 *
 * @property color ARGB colour, as produced by Compose's Color.toArgb().
 */
@Entity(tableName = "categories")
data class Category(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "color") val color: Int,
    @ColumnInfo(name = "emoji") val emoji: String
) {
    val isBuiltInOther: Boolean
        get() = id == OTHER_ID

    companion object {
        /**
         * ID of the built-in "Other" category. Events without a category use
         * it (test d.b.b), and events whose category is deleted move to it.
         * It is created with the database and cannot be deleted.
         */
        const val OTHER_ID = "other"

        /** The "Other" category as first created. The user can recolour it. */
        val OTHER_DEFAULT = Category(
            id = OTHER_ID,
            name = "Other",
            color = 0xFF9E9E9E.toInt(), // Grey
            emoji = "📌"
        )
    }
}
