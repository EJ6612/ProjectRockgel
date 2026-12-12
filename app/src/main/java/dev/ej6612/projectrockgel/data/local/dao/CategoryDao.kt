// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import dev.ej6612.projectrockgel.model.Category
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {

    // Alphabetical (ignoring case), with the built-in "Other" always last.
    @Query(
        """
        SELECT * FROM categories
        ORDER BY CASE WHEN id = '${Category.OTHER_ID}' THEN 1 ELSE 0 END,
                 name COLLATE NOCASE ASC
        """
    )
    fun observeCategories(): Flow<List<Category>>

    @Upsert
    suspend fun save(category: Category)

    @Query("UPDATE events SET category_id = '${Category.OTHER_ID}' WHERE category_id = :categoryId")
    suspend fun moveEventsToOther(categoryId: String)

    @Query("DELETE FROM categories WHERE id = :categoryId")
    suspend fun deleteById(categoryId: String)

    /**
     * Deletes a category and moves its events to "Other" (SRS R5.4,
     * test T-R5). The built-in "Other" category itself is never deleted.
     */
    @Transaction
    suspend fun deleteCategory(categoryId: String) {
        if (categoryId == Category.OTHER_ID) return

        moveEventsToOther(categoryId)
        deleteById(categoryId)
    }
}
