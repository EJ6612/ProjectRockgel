package dev.ej6612.projectrockgel.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.data.preferences.UserProfile
import dev.ej6612.projectrockgel.ui.theme.ThemeMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Backs the Profile tab: shows the couple's info and the theme setting.
 * Editing the info happens on a dedicated screen, see [ProfileEditViewModel].
 */
class ProfileViewModel(
    private val repository: UserPreferencesRepository
) : ViewModel() {

    // null until the profile has been read from storage for the first time.
    val profile: StateFlow<UserProfile?> =
        repository.profile.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null
        )

    val themeMode: StateFlow<ThemeMode> =
        repository.themeMode.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = ThemeMode.System
        )

    // Saving the theme also re-themes the app straight away, because
    // MainActivity observes the same stored value.
    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            repository.setThemeMode(mode)
        }
    }
}

class ProfileViewModelFactory(
    private val repository: UserPreferencesRepository
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ProfileViewModel::class.java)) {
            return ProfileViewModel(repository) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

/**
 * Drives the dedicated "edit profile" screen (SRS 6.1).
 *
 * Works like the vendor editor: the stored profile is copied into [form]
 * once, the user edits the copy, and nothing is saved until [save] is called.
 * One instance is created per visit to the screen.
 */
class ProfileEditViewModel(
    private val repository: UserPreferencesRepository
) : ViewModel() {

    // False until the stored profile has been loaded into the form.
    var isLoaded by mutableStateOf(false)
        private set

    // What the user currently has on screen.
    var form by mutableStateOf(UserProfile())
        private set

    // The profile as it was when the screen opened, used to spot unsaved changes.
    private var initialForm by mutableStateOf(UserProfile())

    // True while saving, so a double tap on Save is ignored.
    var isSaving by mutableStateOf(false)
        private set

    val hasUnsavedChanges: Boolean
        get() = isLoaded && form != initialForm

    init {
        // Read the current profile once. first() takes a single value
        // instead of observing, so later changes can't overwrite typing.
        viewModelScope.launch {
            val stored = repository.profile.first()
            form = stored
            initialForm = stored
            isLoaded = true
        }
    }

    fun updatePartnerOneName(name: String) {
        form = form.copy(partnerOneName = name)
    }

    fun updatePartnerTwoName(name: String) {
        form = form.copy(partnerTwoName = name)
    }

    /**
     * Adds wedding days, e.g. every day of a range picked in the calendar.
     * Days already in the list are ignored and the list stays sorted.
     */
    fun addWeddingDates(dates: List<LocalDate>) {
        form = form.copy(weddingDates = (form.weddingDates + dates).distinct().sorted())
    }

    /** Removes every wedding day in [days], e.g. a whole run like Dec 14–16. */
    fun removeWeddingDays(days: ClosedRange<LocalDate>) {
        form = form.copy(weddingDates = form.weddingDates.filterNot { it in days })
    }

    /**
     * Saves the form, then calls [onSaved] (usually to close the screen).
     * Does nothing if required information is missing or a save is running.
     */
    fun save(onSaved: () -> Unit) {
        val current = form
        if (!current.isComplete || isSaving) return

        isSaving = true
        viewModelScope.launch {
            repository.updateProfile(current)
            onSaved()
        }
    }
}

class ProfileEditViewModelFactory(
    private val repository: UserPreferencesRepository
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ProfileEditViewModel::class.java)) {
            return ProfileEditViewModel(repository) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
