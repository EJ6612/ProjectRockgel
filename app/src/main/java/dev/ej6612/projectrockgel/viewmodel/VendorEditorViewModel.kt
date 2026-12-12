// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.local.dao.ChecklistDao
import dev.ej6612.projectrockgel.data.local.dao.EventDao
import dev.ej6612.projectrockgel.data.local.dao.VendorDao
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.checklists.Checklist
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Emoji used when the user does not pick a vendor type. Matches [Vendor]'s default. */
const val DEFAULT_VENDOR_EMOJI = "🏢"

/**
 * The editable values on the add/edit vendor screen.
 *
 * This is kept separate from the [Vendor] entity so the user can type freely
 * without anything being written to Room until they tap Save.
 */
data class VendorForm(
    val name: String = "",
    val emoji: String = DEFAULT_VENDOR_EMOJI,
    val phone: String = "",
    val textable: Boolean = false,
    val email: String = "",
    val address: String = "",
    val notes: String = "",
    // IDs of the checklists this vendor should be linked to (SRS R6.3f).
    val linkedChecklistIds: Set<String> = emptySet(),
    // IDs of the events this vendor should be linked to (SRS R6.3f).
    val linkedEventIds: Set<String> = emptySet()
) {
    // A vendor only needs a name to be saved; every other field is optional.
    val isValid: Boolean
        get() = name.isNotBlank()
}

/** Whether the editor has the vendor's data ready to show. */
enum class VendorEditorLoadState {
    Loading,

    // The form is ready to edit (always the case for a new vendor).
    Ready,

    // Editing was requested for a vendor that no longer exists.
    NotFound
}

/**
 * Drives the dedicated "add vendor" and "edit vendor" screen.
 *
 * One instance is created per screen visit (it is scoped to the navigation
 * back stack entry), so the form starts fresh every time the screen opens but
 * survives configuration changes such as screen rotation.
 *
 * @param vendorId null when adding a new vendor; the vendor's ID when editing.
 */
class VendorEditorViewModel(
    private val vendorDao: VendorDao,
    checklistDao: ChecklistDao,
    eventDao: EventDao,
    private val vendorId: String?
) : ViewModel() {

    val isNewVendor: Boolean = vendorId == null

    var loadState by mutableStateOf(
        if (isNewVendor) VendorEditorLoadState.Ready else VendorEditorLoadState.Loading
    )
        private set

    // What the user currently has on screen.
    var form by mutableStateOf(VendorForm())
        private set

    // The form as it was when the screen opened. Compared against [form] to
    // detect unsaved changes.
    private var initialForm by mutableStateOf(VendorForm())

    // True while a save or delete is running, so double taps are ignored.
    var isBusy by mutableStateOf(false)
        private set

    // The entity being edited. Kept so the saved copy keeps the same ID.
    private var originalVendor: Vendor? = null

    // Every checklist the user can link this vendor to.
    val availableChecklists: StateFlow<List<Checklist>> =
        checklistDao.observeAllChecklists()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = emptyList()
            )

    // Every event the user can link this vendor to, earliest first.
    val availableEvents: StateFlow<List<Event>> =
        eventDao.observeEvents()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = emptyList()
            )

    val hasUnsavedChanges: Boolean
        get() = loadState == VendorEditorLoadState.Ready && form != initialForm

    init {
        // When editing, load the vendor (and its links) once and copy
        // it into the form. Later database changes are not pushed into the
        // form, so they cannot overwrite what the user is typing.
        if (vendorId != null) {
            viewModelScope.launch {
                val details = vendorDao.findVendorWithLinks(vendorId)

                if (details == null) {
                    loadState = VendorEditorLoadState.NotFound
                } else {
                    val vendor = details.vendor
                    originalVendor = vendor

                    val loadedForm = VendorForm(
                        name = vendor.name,
                        emoji = vendor.emoji,
                        phone = vendor.phone,
                        textable = vendor.textable,
                        email = vendor.email,
                        address = vendor.address,
                        notes = vendor.notes,
                        linkedChecklistIds = details.checklists.map { it.id }.toSet(),
                        linkedEventIds = details.events.map { it.id }.toSet()
                    )

                    form = loadedForm
                    initialForm = loadedForm
                    loadState = VendorEditorLoadState.Ready
                }
            }
        }
    }

    /**
     * Applies a change to the form, e.g. `updateForm { it.copy(name = newName) }`.
     */
    fun updateForm(transform: (VendorForm) -> VendorForm) {
        form = transform(form)
    }

    /** Links the vendor to the checklist if unlinked, or unlinks it if linked. */
    fun toggleChecklistLink(checklistId: String) {
        updateForm { current ->
            val ids = current.linkedChecklistIds
            current.copy(
                linkedChecklistIds = if (checklistId in ids) ids - checklistId else ids + checklistId
            )
        }
    }

    /** Links the vendor to the event if unlinked, or unlinks it if linked. */
    fun toggleEventLink(eventId: String) {
        updateForm { current ->
            val ids = current.linkedEventIds
            current.copy(linkedEventIds = if (eventId in ids) ids - eventId else ids + eventId)
        }
    }

    /**
     * Writes the form to Room, then calls [onSaved] (usually to close the screen).
     * Does nothing if the form is invalid or a save is already running.
     */
    fun save(onSaved: () -> Unit) {
        val current = form
        if (!current.isValid || isBusy) return

        // Reuse the original entity when editing so the ID stays the same.
        // For a new vendor, a fresh entity (with a new random ID) is created.
        val baseVendor = originalVendor ?: Vendor(name = "")

        val vendorToSave = baseVendor.copy(
            name = current.name.trim(),
            emoji = current.emoji.ifBlank { DEFAULT_VENDOR_EMOJI },
            phone = current.phone.trim(),
            // Texting needs a phone number, so it is switched off without one.
            textable = current.textable && current.phone.isNotBlank(),
            email = current.email.trim(),
            address = current.address.trim(),
            notes = current.notes.trim()
        )

        isBusy = true
        viewModelScope.launch {
            vendorDao.saveVendorWithLinks(
                vendor = vendorToSave,
                checklistIds = current.linkedChecklistIds,
                eventIds = current.linkedEventIds
            )
            onSaved()
        }
    }

    /**
     * Deletes the vendor being edited, then calls [onDeleted].
     * Its checklist and event links are removed automatically by ForeignKey.CASCADE
     * (SRS R8.4).
     */
    fun delete(onDeleted: () -> Unit) {
        val vendor = originalVendor ?: return
        if (isBusy) return

        isBusy = true
        viewModelScope.launch {
            vendorDao.delete(vendor)
            onDeleted()
        }
    }
}

/**
 * Creates a [VendorEditorViewModel]. Pass vendorId = null to add a new vendor.
 */
class VendorEditorViewModelFactory(
    private val vendorDao: VendorDao,
    private val checklistDao: ChecklistDao,
    private val eventDao: EventDao,
    private val vendorId: String?
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(VendorEditorViewModel::class.java)) {
            return VendorEditorViewModel(vendorDao, checklistDao, eventDao, vendorId) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
