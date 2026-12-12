// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * A category for schedule events, e.g. "Ceremony 💍" in pink (SRS R5).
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
         * it (SRS R5.4, test T-R5), and events whose category is deleted move to it.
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

        /**
         * Ready-made categories the app starts with, besides "Other". Unlike
         * "Other", the user can edit or delete them like their own. Fixed IDs
         * so adding them twice is harmless.
         */
        val STARTERS: List<Category> = listOf(
            starter("photoshoot", "Photoshoot", 0xFF7986CB, "📷"), // Indigo
            starter("ceremony", "Ceremony", 0xFFF06292, "💍"), // Pink
            starter("reception", "Reception", 0xFFFFD54F, "🎈"), // Amber
            starter("meal", "Meal", 0xFFFFB74D, "🍽️"), // Orange
            starter("dancing", "Dancing", 0xFFBA68C8, "💃"), // Purple
            starter("travel", "Travel", 0xFF64B5F6, "🚗"), // Blue
            starter("cleaning", "Cleaning", 0xFF4DB6AC, "🧹") // Teal
        )

        private fun starter(id: String, name: String, color: Long, emoji: String) =
            Category(id = "starter_$id", name = name, color = color.toInt(), emoji = emoji)
    }
}
