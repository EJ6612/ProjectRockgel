// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.data.preferences.WeddingColour
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The couple's wedding colours and the accent colour (SRS S6), for the
 * Profile tab and the onboarding details page. Changes are saved at once;
 * the app's colours follow the accent straight away, because MainActivity
 * watches the same stored value.
 */
class WeddingColoursViewModel(private val repository: UserPreferencesRepository) : ViewModel() {

    /** The saved colours; null until they have been read. */
    val colours: StateFlow<List<WeddingColour>?> = repository.weddingColours
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The accent colour, as ARGB; null for the usual colours. */
    val accent: StateFlow<Int?> = repository.accentColour
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Adds [colour], and makes it the accent if [makeAccent]. Nothing is
     * added past [WeddingColour.MAX] (SRS S6.1).
     */
    fun add(colour: WeddingColour, makeAccent: Boolean) {
        viewModelScope.launch {
            if (repository.addWeddingColour(colour) && makeAccent) repository.setAccentColour(colour.color)
        }
    }

    /**
     * Changes the colour at [index]. [makeAccent] makes it the accent, and
     * turning it off for the accent brings back the usual colours.
     */
    fun update(index: Int, colour: WeddingColour, wasAccent: Boolean, makeAccent: Boolean) {
        viewModelScope.launch {
            repository.updateWeddingColour(index, colour)
            when {
                makeAccent -> repository.setAccentColour(colour.color)
                wasAccent -> repository.setAccentColour(null)
            }
        }
    }

    fun remove(index: Int) {
        viewModelScope.launch { repository.removeWeddingColour(index) }
    }

    /** Makes [color] the accent; null for the usual colours. */
    fun setAccent(color: Int?) {
        viewModelScope.launch { repository.setAccentColour(color) }
    }
}

class WeddingColoursViewModelFactory(
    private val repository: UserPreferencesRepository
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(WeddingColoursViewModel::class.java)) {
            return WeddingColoursViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
