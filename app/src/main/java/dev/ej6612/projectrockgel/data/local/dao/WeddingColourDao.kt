// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import dev.ej6612.projectrockgel.model.WeddingColour
import kotlinx.coroutines.flow.Flow

/** The couple's wedding colours (SRS S6.1). */
@Dao
interface WeddingColourDao {

    /** Every colour, in the order they were added. */
    @Query("SELECT * FROM wedding_colours ORDER BY position, id")
    fun observeAll(): Flow<List<WeddingColour>>

    @Query("SELECT COUNT(*) FROM wedding_colours")
    suspend fun count(): Int

    /** Adds [colour], unless [WeddingColour.MAX] are already saved (SRS S6.1). */
    @Transaction
    suspend fun addIfRoom(colour: WeddingColour): Boolean {
        if (count() >= WeddingColour.MAX) return false
        insert(colour)
        return true
    }

    @Insert suspend fun insert(colour: WeddingColour)
    @Update suspend fun update(colour: WeddingColour)

    @Query("DELETE FROM wedding_colours WHERE id = :id")
    suspend fun delete(id: String)
}
