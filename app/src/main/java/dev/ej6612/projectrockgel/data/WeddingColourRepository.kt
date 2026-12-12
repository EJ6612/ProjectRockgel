// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data

import android.content.Context
import dev.ej6612.projectrockgel.data.local.AppDatabase
import dev.ej6612.projectrockgel.data.local.dao.WeddingColourDao
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.model.WeddingColour
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first

/**
 * The couple's wedding colours (SRS S6.1) and this phone's accent colour
 * (S6.2).
 *
 * The colours are part of the plan, kept in the database, so they sync
 * like the checklists. The accent is an appearance setting, like the
 * theme: each phone chooses its own, by the colour's ID. If a partner
 * changes that colour, the accent follows; if they delete it, the usual
 * colours come back.
 */
class WeddingColourRepository(
    private val dao: WeddingColourDao,
    private val preferences: UserPreferencesRepository
) {
    /** Every colour, in the order they were added. */
    val colours: Flow<List<WeddingColour>> = dao.observeAll()

    /** The accent colour, or null for the usual colours. */
    val accent: Flow<WeddingColour?> = combine(colours, preferences.accentColourId) { colours, id ->
        colours.firstOrNull { it.id == id }
    }.distinctUntilChanged()

    /** Adds [colour], unless [WeddingColour.MAX] are already saved. Returns whether it was added. */
    suspend fun add(colour: WeddingColour): Boolean = dao.addIfRoom(colour)

    suspend fun update(colour: WeddingColour) = dao.update(colour)

    /** Deletes the colour [id]; if it was the accent, the usual colours come back. */
    suspend fun remove(id: String) {
        dao.delete(id)
        if (preferences.accentColourId.first() == id) preferences.setAccentColourId(null)
    }

    /** Makes the colour [id] the accent; null for the usual colours. */
    suspend fun setAccent(id: String?) = preferences.setAccentColourId(id)

    companion object {
        fun create(context: Context): WeddingColourRepository = WeddingColourRepository(
            AppDatabase.getInstance(context).weddingColourDao(),
            UserPreferencesRepository.getInstance(context)
        )
    }
}
