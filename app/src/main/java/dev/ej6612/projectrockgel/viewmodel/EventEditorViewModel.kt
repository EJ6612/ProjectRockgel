package dev.ej6612.projectrockgel.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.local.dao.CategoryDao
import dev.ej6612.projectrockgel.data.local.dao.ChecklistDao
import dev.ej6612.projectrockgel.data.local.dao.EventDao
import dev.ej6612.projectrockgel.data.local.dao.VendorDao
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.checklists.Checklist
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * The editable values on the add/edit event screen (SRS 2.2.4).
 * Nothing is written to Room until the user taps Save.
 */
data class EventForm(
    val title: String = "",
    val categoryId: String = Category.OTHER_ID,
    val start: LocalDateTime,
    val end: LocalDateTime,
    // At most one of these two is set: a preset reminder, or a custom one.
    val reminderMinutesBefore: Int? = null,
    val customReminderAt: LocalDateTime? = null,
    val location: String = "",
    val notes: String = "",
    val linkedVendorIds: Set<String> = emptySet(),
    val linkedChecklistIds: Set<String> = emptySet()
) {
    val endsAfterStart: Boolean
        get() = end.isAfter(start)

    // An event needs a title and must end after it starts.
    val isValid: Boolean
        get() = title.isNotBlank() && endsAfterStart
}

/** Whether the event editor has its data ready to show. */
enum class EventEditorLoadState { Loading, Ready, NotFound }

/**
 * Drives the dedicated "add event" and "edit event" screen.
 * One instance is created per visit (scoped to the navigation back stack entry).
 *
 * @param eventId null when adding a new event; the event's ID when editing.
 * @param initialDate for a new event, the day it starts on (usually the day
 *   being viewed on the calendar).
 */
class EventEditorViewModel(
    private val eventDao: EventDao,
    categoryDao: CategoryDao,
    vendorDao: VendorDao,
    checklistDao: ChecklistDao,
    preferencesRepository: UserPreferencesRepository,
    private val eventId: String?,
    initialDate: LocalDate?
) : ViewModel() {

    val isNewEvent: Boolean = eventId == null

    var loadState by mutableStateOf(
        if (isNewEvent) EventEditorLoadState.Ready else EventEditorLoadState.Loading
    )
        private set

    // A new event starts as 09:00 to 10:00 on the given day (or today).
    private val newEventForm = (initialDate ?: LocalDate.now()).atTime(DEFAULT_START_TIME).let {
        EventForm(start = it, end = it.plusHours(1))
    }

    var form by mutableStateOf(newEventForm)
        private set

    // The form as it was when the screen opened, used to spot unsaved changes.
    private var initialForm by mutableStateOf(newEventForm)

    // True while saving or deleting, so double taps are ignored.
    var isBusy by mutableStateOf(false)
        private set

    // The event being edited; kept so the saved copy keeps the same ID.
    private var originalEvent: Event? = null

    val hasUnsavedChanges: Boolean
        get() = loadState == EventEditorLoadState.Ready && form != initialForm

    // Choices for the pickers on the screen.
    val categories: StateFlow<List<Category>> = categoryDao.observeCategories()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val vendors: StateFlow<List<Vendor>> = vendorDao.observeVendors()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val checklists: StateFlow<List<Checklist>> = checklistDao.observeAllChecklists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // Used to warn when an event starts on a day the calendar doesn't show.
    val weddingDates: StateFlow<List<LocalDate>> = preferencesRepository.profile
        .map { it.weddingDates }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // When editing, copy the stored event and its links into the form once.
        if (eventId != null) {
            viewModelScope.launch {
                val event = eventDao.findEvent(eventId)

                if (event == null) {
                    loadState = EventEditorLoadState.NotFound
                } else {
                    originalEvent = event

                    val loadedForm = EventForm(
                        title = event.title,
                        categoryId = event.categoryId,
                        start = event.start,
                        end = event.end,
                        reminderMinutesBefore = event.reminderMinutesBefore,
                        customReminderAt = event.customReminderAt,
                        location = event.location,
                        notes = event.notes,
                        linkedVendorIds = eventDao.findLinkedVendorIds(eventId).toSet(),
                        linkedChecklistIds = eventDao.findLinkedChecklistIds(eventId).toSet()
                    )

                    form = loadedForm
                    initialForm = loadedForm
                    loadState = EventEditorLoadState.Ready
                }
            }
        }
    }

    /** Applies a change to the form, e.g. `updateForm { it.copy(title = x) }`. */
    fun updateForm(transform: (EventForm) -> EventForm) {
        form = transform(form)
    }

    /**
     * Changes the start date. The end moves by the same amount, so the
     * event keeps its length (the usual calendar-app behaviour).
     */
    fun setStartDate(date: LocalDate) = moveStartTo(date.atTime(form.start.toLocalTime()))

    /** Changes the start time; the end moves with it, keeping the length. */
    fun setStartTime(time: LocalTime) = moveStartTo(form.start.toLocalDate().atTime(time))

    private fun moveStartTo(newStart: LocalDateTime) {
        val length = Duration.between(form.start, form.end)
        form = form.copy(start = newStart, end = newStart.plus(length))
    }

    // Changing the end only moves the end. If it ends up before the start,
    // the screen shows an error and Save is blocked.
    fun setEndDate(date: LocalDate) {
        form = form.copy(end = date.atTime(form.end.toLocalTime()))
    }

    fun setEndTime(time: LocalTime) {
        form = form.copy(end = form.end.toLocalDate().atTime(time))
    }

    /**
     * Chooses a preset reminder, e.g. 15 minutes before, or null for none
     * (SRS 2.2.4.5). Replaces any custom reminder.
     */
    fun setPresetReminder(minutesBefore: Int?) {
        form = form.copy(reminderMinutesBefore = minutesBefore, customReminderAt = null)
    }

    /** Sets a custom reminder date and time, replacing any preset reminder. */
    fun setCustomReminder(at: LocalDateTime) {
        form = form.copy(reminderMinutesBefore = null, customReminderAt = at)
    }

    fun toggleVendorLink(vendorId: String) {
        val ids = form.linkedVendorIds
        form = form.copy(linkedVendorIds = if (vendorId in ids) ids - vendorId else ids + vendorId)
    }

    fun toggleChecklistLink(checklistId: String) {
        val ids = form.linkedChecklistIds
        form = form.copy(
            linkedChecklistIds = if (checklistId in ids) ids - checklistId else ids + checklistId
        )
    }

    /**
     * Writes the event and its links to Room, then calls [onSaved].
     * Does nothing if the form is invalid or a save is already running.
     */
    fun save(onSaved: () -> Unit) {
        val current = form
        if (!current.isValid || isBusy) return

        // Reuse the original ID when editing; a new event gets a new random ID.
        val baseEvent = originalEvent ?: Event(title = "", start = current.start, end = current.end)

        val eventToSave = baseEvent.copy(
            title = current.title.trim(),
            categoryId = current.categoryId,
            start = current.start,
            end = current.end,
            reminderMinutesBefore = current.reminderMinutesBefore,
            customReminderAt = current.customReminderAt,
            location = current.location.trim(),
            notes = current.notes.trim()
        )

        isBusy = true
        viewModelScope.launch {
            eventDao.saveEventWithLinks(
                event = eventToSave,
                vendorIds = current.linkedVendorIds,
                checklistIds = current.linkedChecklistIds
            )
            onSaved()
        }
    }

    /** Deletes the event being edited (links are removed by CASCADE), then calls [onDeleted]. */
    fun delete(onDeleted: () -> Unit) {
        val event = originalEvent ?: return
        if (isBusy) return

        isBusy = true
        viewModelScope.launch {
            eventDao.delete(event)
            onDeleted()
        }
    }

    private companion object {
        val DEFAULT_START_TIME: LocalTime = LocalTime.of(9, 0)
    }
}

class EventEditorViewModelFactory(
    private val eventDao: EventDao,
    private val categoryDao: CategoryDao,
    private val vendorDao: VendorDao,
    private val checklistDao: ChecklistDao,
    private val preferencesRepository: UserPreferencesRepository,
    private val eventId: String?,
    private val initialDate: LocalDate?
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(EventEditorViewModel::class.java)) {
            return EventEditorViewModel(
                eventDao, categoryDao, vendorDao, checklistDao,
                preferencesRepository, eventId, initialDate
            ) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
