// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.WeddingColourRepository
import dev.ej6612.projectrockgel.model.WeddingColour
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The couple's wedding colours and this phone's accent colour (SRS S6),
 * for the Profile tab and the onboarding details page. Changes are saved
 * at once, and sync like the rest of the plan; the app's colours follow
 * the accent straight away, because MainActivity watches the same values.
 */
class WeddingColoursViewModel(private val repository: WeddingColourRepository) : ViewModel() {

    /**
     * The saved colours and the accent's ID (null for the usual colours),
     * read together so neither shows before the other; null until read.
     */
    val state: StateFlow<WeddingColoursState?> = combine(repository.colours, repository.accent) { colours, accent ->
        WeddingColoursState(colours, accent?.id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Adds [colour], and makes it the accent if [makeAccent]. Nothing is
     * added past [WeddingColour.MAX] (SRS S6.1).
     */
    fun add(colour: WeddingColour, makeAccent: Boolean) {
        viewModelScope.launch {
            if (repository.add(colour) && makeAccent) repository.setAccent(colour.id)
        }
    }

    /**
     * Saves the changed [colour]. [makeAccent] makes it the accent, and
     * turning it off for the accent brings back the usual colours.
     */
    fun update(colour: WeddingColour, wasAccent: Boolean, makeAccent: Boolean) {
        viewModelScope.launch {
            repository.update(colour)
            when {
                makeAccent -> repository.setAccent(colour.id)
                wasAccent -> repository.setAccent(null)
            }
        }
    }

    fun remove(id: String) {
        viewModelScope.launch { repository.remove(id) }
    }

    /** Makes the colour [id] the accent; null for the usual colours. */
    fun setAccent(id: String?) {
        viewModelScope.launch { repository.setAccent(id) }
    }
}

data class WeddingColoursState(val colours: List<WeddingColour>, val accentId: String?)

class WeddingColoursViewModelFactory(
    private val repository: WeddingColourRepository
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(WeddingColoursViewModel::class.java)) {
            return WeddingColoursViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
