// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.local.dao.ChecklistDao
import dev.ej6612.projectrockgel.data.local.relation.ChecklistWithDetails
import dev.ej6612.projectrockgel.model.checklists.ChecklistItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What a checklist's page should show. Separate from a plain nullable value
 * so the screen can tell "still loading" apart from "deleted".
 */
sealed interface ChecklistDetailState {
    data object Loading : ChecklistDetailState
    data object NotFound : ChecklistDetailState
    data class Loaded(val details: ChecklistWithDetails) : ChecklistDetailState
}

/**
 * Backs the checklist list and each checklist's page, including everything
 * done to items: add, tick, rename, reorder, and delete (SRS R7.4).
 *
 * Item changes are saved straight away, like ticking a box on paper.
 * Changing a checklist's title, date, or links goes through the edit screen
 * instead (see [ChecklistEditorViewModel]).
 */
class ChecklistsViewModel(
    private val checklistDao: ChecklistDao
) : ViewModel() {

    // Every checklist with its details, for the list (SRS R7.1, test T-R7).
    val checklists: StateFlow<List<ChecklistWithDetails>> =
        checklistDao.observeChecklistsWithDetails()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = emptyList()
            )

    /** Live data for one checklist's page. Collect with an initial value of Loading. */
    fun observeChecklistDetail(checklistId: String): Flow<ChecklistDetailState> =
        checklistDao.observeChecklistWithDetails(checklistId).map { details ->
            if (details == null) {
                ChecklistDetailState.NotFound
            } else {
                ChecklistDetailState.Loaded(details)
            }
        }

    /** Adds an item at the bottom of the checklist (SRS R7.4a). */
    fun addItem(checklistId: String, title: String) {
        val cleanedTitle = title.trim()
        if (cleanedTitle.isEmpty()) return

        viewModelScope.launch {
            checklistDao.addItemAtEnd(checklistId, cleanedTitle)
        }
    }

    /** Marks an item complete, or incomplete if it already is (SRS R7.4d). */
    fun toggleItem(item: ChecklistItem) {
        viewModelScope.launch {
            checklistDao.updateItem(item.copy(checked = !item.checked))
        }
    }

    /** Changes an item's text (SRS R7.4b). Blank text is ignored. */
    fun renameItem(item: ChecklistItem, newTitle: String) {
        val cleanedTitle = newTitle.trim()
        if (cleanedTitle.isEmpty() || cleanedTitle == item.title) return

        viewModelScope.launch {
            checklistDao.updateItem(item.copy(title = cleanedTitle))
        }
    }

    /** Removes an item (SRS R7.4c). */
    fun deleteItem(item: ChecklistItem) {
        viewModelScope.launch {
            checklistDao.deleteItem(item)
        }
    }

    /**
     * Moves the item at [fromIndex] to [toIndex] in [items] (SRS R7.4e).
     *
     * @param items the checklist's items in their current display order.
     *
     * Every item is renumbered 0, 1, 2... so the order stays correct even if
     * earlier positions had gaps or duplicates.
     */
    fun moveItem(items: List<ChecklistItem>, fromIndex: Int, toIndex: Int) {
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) return

        val reordered = items.toMutableList().apply {
            add(toIndex, removeAt(fromIndex))
        }

        // Only write the items whose position actually changed.
        val changed = reordered
            .mapIndexed { index, item -> item.copy(position = index) }
            .filterIndexed { index, item -> reordered[index].position != item.position }

        viewModelScope.launch {
            checklistDao.updateItems(changed)
        }
    }
}

class ChecklistsViewModelFactory(
    private val checklistDao: ChecklistDao
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ChecklistsViewModel::class.java)) {
            return ChecklistsViewModel(checklistDao) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
