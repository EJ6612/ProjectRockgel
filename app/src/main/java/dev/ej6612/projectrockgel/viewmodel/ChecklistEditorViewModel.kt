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
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime

/**
 * The editable values on the add/edit checklist screen (SRS 4.2.4).
 * Items are not here: they are edited on the checklist's own page.
 */
data class ChecklistForm(
    val title: String = "",
    // Each with its optional time and reminder switch. Kept sorted, earliest
    // first. The checklistId inside is filled in when saving.
    val dates: List<ChecklistDate> = emptyList(),
    val linkedEventIds: Set<String> = emptySet(),
    val linkedVendorIds: Set<String> = emptySet()
) {
    val isValid: Boolean
        get() = title.isNotBlank()
}

/** Whether the checklist editor has its data ready to show. */
enum class ChecklistEditorLoadState { Loading, Ready, NotFound }

/**
 * Drives the dedicated "add checklist" and "edit checklist" screen.
 * Works like the vendor and event editors: the form is a copy, nothing is
 * saved until [save], and one instance is created per visit.
 *
 * @param checklistId null when adding a new checklist; its ID when editing.
 */
class ChecklistEditorViewModel(
    private val checklistDao: ChecklistDao,
    eventDao: EventDao,
    vendorDao: VendorDao,
    private val checklistId: String?
) : ViewModel() {

    val isNewChecklist: Boolean = checklistId == null

    var loadState by mutableStateOf(
        if (isNewChecklist) ChecklistEditorLoadState.Ready else ChecklistEditorLoadState.Loading
    )
        private set

    var form by mutableStateOf(ChecklistForm())
        private set

    // The form as it was when the screen opened, used to spot unsaved changes.
    private var initialForm by mutableStateOf(ChecklistForm())

    // True while saving or deleting, so double taps are ignored.
    var isBusy by mutableStateOf(false)
        private set

    // The checklist being edited; kept so the saved copy keeps the same ID.
    private var originalChecklist: Checklist? = null

    val hasUnsavedChanges: Boolean
        get() = loadState == ChecklistEditorLoadState.Ready && form != initialForm

    // Choices for linking (SRS 4.2.4.4, 4.2.4.5). Events are earliest first.
    val events: StateFlow<List<Event>> = eventDao.observeEvents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val vendors: StateFlow<List<Vendor>> = vendorDao.observeVendors()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // When editing, copy the stored checklist into the form once.
        if (checklistId != null) {
            viewModelScope.launch {
                val details = checklistDao.findChecklistWithDetails(checklistId)

                if (details == null) {
                    loadState = ChecklistEditorLoadState.NotFound
                } else {
                    originalChecklist = details.checklist

                    val loadedForm = ChecklistForm(
                        title = details.checklist.title,
                        dates = details.sortedDates,
                        linkedEventIds = details.events.map { it.id }.toSet(),
                        linkedVendorIds = details.vendors.map { it.id }.toSet()
                    )

                    form = loadedForm
                    initialForm = loadedForm
                    loadState = ChecklistEditorLoadState.Ready
                }
            }
        }
    }

    fun updateTitle(title: String) {
        form = form.copy(title = title)
    }

    /**
     * Assigns a date (SRS 4.2.4.3), with no time and no reminder yet.
     * A date already assigned is ignored; the list stays sorted.
     */
    fun addDate(date: LocalDate) {
        if (form.dates.any { it.date == date }) return
        val added = ChecklistDate(checklistId = checklistId.orEmpty(), date = date)
        form = form.copy(dates = (form.dates + added).sortedBy { it.date })
    }

    fun removeDate(date: LocalDate) {
        form = form.copy(dates = form.dates.filterNot { it.date == date })
    }

    /** Sets the time on [date], or clears it with null (the day starts at 00:00). */
    fun setDateTime(date: LocalDate, time: LocalTime?) {
        updateDate(date) { it.copy(time = time) }
    }

    /** Turns the reminder for [date] on or off. */
    fun setDateReminder(date: LocalDate, remind: Boolean) {
        updateDate(date) { it.copy(remind = remind) }
    }

    private fun updateDate(date: LocalDate, change: (ChecklistDate) -> ChecklistDate) {
        form = form.copy(dates = form.dates.map { if (it.date == date) change(it) else it })
    }

    fun toggleEventLink(eventId: String) {
        val ids = form.linkedEventIds
        form = form.copy(linkedEventIds = if (eventId in ids) ids - eventId else ids + eventId)
    }

    fun toggleVendorLink(vendorId: String) {
        val ids = form.linkedVendorIds
        form = form.copy(linkedVendorIds = if (vendorId in ids) ids - vendorId else ids + vendorId)
    }

    /**
     * Saves the checklist, then calls [onSaved] with its ID (so a new
     * checklist's page can be opened). Does nothing if the form is invalid
     * or a save is already running.
     */
    fun save(onSaved: (checklistId: String) -> Unit) {
        val current = form
        if (!current.isValid || isBusy) return

        // Reuse the original ID when editing; a new checklist gets a new random ID.
        val checklist = (originalChecklist ?: Checklist(title = ""))
            .copy(title = current.title.trim())

        isBusy = true
        viewModelScope.launch {
            checklistDao.saveChecklistWithDetails(
                checklist = checklist,
                dates = current.dates,
                vendorIds = current.linkedVendorIds,
                eventIds = current.linkedEventIds
            )
            onSaved(checklist.id)
        }
    }

    /**
     * Deletes the checklist with its items, dates, and links (all removed by
     * ForeignKey.CASCADE, SRS 1.4.1), then calls [onDeleted].
     */
    fun delete(onDeleted: () -> Unit) {
        val checklist = originalChecklist ?: return
        if (isBusy) return

        isBusy = true
        viewModelScope.launch {
            checklistDao.deleteChecklist(checklist)
            onDeleted()
        }
    }
}

class ChecklistEditorViewModelFactory(
    private val checklistDao: ChecklistDao,
    private val eventDao: EventDao,
    private val vendorDao: VendorDao,
    private val checklistId: String?
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ChecklistEditorViewModel::class.java)) {
            return ChecklistEditorViewModel(checklistDao, eventDao, vendorDao, checklistId) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
