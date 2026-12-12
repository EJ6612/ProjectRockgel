// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.data.preferences.UserProfile
import dev.ej6612.projectrockgel.sync.SyncPairing
import dev.ej6612.projectrockgel.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
 * Drives the dedicated "edit profile" screen (SRS R2.5).
 *
 * Works like the vendor editor: the stored profile is copied into [form]
 * once, the user edits the copy, and nothing is saved until [save] is called.
 * One instance is created per visit to the screen.
 *
 * @param pairing the partner sync pairing. While paired, the partner's name
 *   comes from their own phone and can't be changed here.
 */
class ProfileEditViewModel(
    private val repository: UserPreferencesRepository,
    private val pairing: StateFlow<SyncPairing?> = MutableStateFlow(null),
    /** True for a coordinator or viewer in a wedding team, who only give their own name. */
    val nameOnly: StateFlow<Boolean> = MutableStateFlow(false)
) : ViewModel() {

    /**
     * The partner's name can't be edited: while paired it comes from their
     * phone. Editable if their phone hasn't sent a name (they never set one).
     */
    val partnerNameLocked: StateFlow<Boolean> = pairing
        .map(::isLocked)
        .stateIn(viewModelScope, SharingStarted.Eagerly, isLocked(pairing.value))

    private fun isLocked(pairing: SyncPairing?) = pairing != null && pairing.partner.name.isNotBlank()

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

    /** True if the form has everything required (only a name, for [nameOnly]). */
    val isFormComplete: Boolean
        get() = form.isCompleteFor(nameOnly.value)

    init {
        // Read the current profile once. first() takes a single value
        // instead of observing, so later changes can't overwrite typing.
        viewModelScope.launch {
            val stored = repository.profile.first()
            form = stored
            initialForm = stored
            isLoaded = true

            // While paired, partner sync can change the partner's name while
            // this screen is open: keep showing (and saving) theirs.
            repository.profile.collect { latest ->
                if (partnerNameLocked.value) {
                    form = form.copy(partnerName = latest.partnerName)
                    initialForm = initialForm.copy(partnerName = latest.partnerName)
                }
            }
        }
    }

    fun updateYourName(name: String) {
        form = form.copy(yourName = name)
    }

    fun updatePartnerName(name: String) {
        if (partnerNameLocked.value) return
        form = form.copy(partnerName = name)
    }

    /**
     * Fills the form with details restored from a backup during onboarding
     * (SRS R2.2). Saved like typed details, by [save].
     */
    fun fillFrom(profile: UserProfile) {
        form = profile
    }

    private var followingTeam = false

    /**
     * After joining a wedding team: the team's first sync saves the
     * user's own name (if this phone has none), the partner's name and the
     * wedding date, a moment later. Fills them into
     * the form as they arrive, unless the user has typed them already.
     */
    fun followTeamDetails() {
        if (followingTeam) return
        followingTeam = true
        viewModelScope.launch {
            repository.profile.collect { stored ->
                form = form.copy(
                    yourName = form.yourName.ifBlank { stored.yourName },
                    partnerName = form.partnerName.ifBlank { stored.partnerName },
                    weddingDate = form.weddingDate ?: stored.weddingDate
                )
            }
        }
    }

    /** Sets the wedding day (SRS R2.1, R2.5c). */
    fun setWeddingDate(date: LocalDate) {
        form = form.copy(weddingDate = date)
    }

    /**
     * Saves the form, then calls [onSaved] (usually to close the screen).
     * Does nothing if required information is missing or a save is running.
     */
    fun save(onSaved: () -> Unit) {
        val current = form
        if (!isFormComplete || isSaving) return

        isSaving = true
        viewModelScope.launch {
            if (nameOnly.value) {
                repository.setYourName(current.yourName)
            } else {
                repository.updateProfile(current)
            }
            onSaved()
        }
    }
}

class ProfileEditViewModelFactory(
    private val repository: UserPreferencesRepository,
    private val pairing: StateFlow<SyncPairing?> = MutableStateFlow(null),
    private val nameOnly: StateFlow<Boolean> = MutableStateFlow(false)
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ProfileEditViewModel::class.java)) {
            return ProfileEditViewModel(repository, pairing, nameOnly) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
