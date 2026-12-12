// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * One of the couple's wedding colours (SRS S6.1). Part of the plan, so it
 * syncs with a partner or wedding team like the checklists do. Which one
 * is the app's accent colour (S6.2) is each phone's own choice.
 *
 * @property color the colour as opaque ARGB, e.g. 0xFF9CAF88.
 * @property name what the couple calls it, e.g. "Sage"; may be blank.
 * @property position where it goes in the list: colours are shown in
 *   increasing order, ties by [id]. The time it was added, so colours
 *   added on two phones before they sync still get a fixed order.
 */
@Entity(tableName = "wedding_colours")
data class WeddingColour(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "color") val color: Int,
    @ColumnInfo(name = "name") val name: String = "",
    @ColumnInfo(name = "position") val position: Long = System.currentTimeMillis()
) {
    /** The colour as "#RRGGBB", as backups and the colour form show it. */
    val hex: String get() = ColourHex.format(color)

    /** The name, or the hex code when there is none, e.g. for a screen reader. */
    val label: String get() = name.ifBlank { hex }

    companion object {
        /**
         * The most wedding colours that can be added (SRS S6.1). Colours
         * added on two phones at once can take the plan past it after they
         * sync: all are kept, and no more can be added.
         */
        const val MAX = 10

        /** The longest name a colour can have. */
        const val MAX_NAME_LENGTH = 30
    }
}
