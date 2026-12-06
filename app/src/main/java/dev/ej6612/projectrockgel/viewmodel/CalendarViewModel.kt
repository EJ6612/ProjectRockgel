package dev.ej6612.projectrockgel.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.local.dao.CategoryDao
import dev.ej6612.projectrockgel.data.local.dao.ChecklistDao
import dev.ej6612.projectrockgel.data.local.dao.EventDao
import dev.ej6612.projectrockgel.data.local.relation.ChecklistReminder
import dev.ej6612.projectrockgel.data.local.relation.EventWithLinks
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.Event
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime

/**
 * Everything the Calendar tab shows.
 *
 * @property isLoading true until stored data has been read for the first time.
 * @property events every event; the screen lays out each day's own.
 * @property categories every category, "Other" last.
 * @property weddingDate the wedding day, or null if not set yet.
 * @property checklistReminders every checklist date with its reminder on,
 *   shown on its day.
 */
data class CalendarUiState(
    val isLoading: Boolean = true,
    val events: List<Event> = emptyList(),
    val categories: List<Category> = emptyList(),
    val weddingDate: LocalDate? = null,
    val checklistReminders: List<ChecklistReminder> = emptyList()
) {
    private val categoriesById: Map<String, Category> = categories.associateBy { it.id }

    // Grouped by day once, so each day's page finds its own quickly.
    // Within a day: those without a time (00:00) first, then by time.
    private val remindersByDate: Map<LocalDate, List<ChecklistReminder>> =
        checklistReminders
            .sortedWith(compareBy({ it.time ?: LocalTime.MIDNIGHT }, { it.title.lowercase() }))
            .groupBy { it.date }

    /**
     * The category to draw an event with. Falls back to "Other" if the
     * event's category can't be found.
     */
    fun categoryFor(event: Event): Category =
        categoriesById[event.categoryId]
            ?: categoriesById[Category.OTHER_ID]
            ?: Category.OTHER_DEFAULT

    /** The checklist reminders due on [day], earliest first. */
    fun checklistRemindersOn(day: LocalDate): List<ChecklistReminder> =
        remindersByDate[day].orEmpty()
}

/**
 * What an event's page should show. Separate from a plain nullable value so
 * the screen can tell "still loading" apart from "deleted".
 */
sealed interface EventDetailState {
    data object Loading : EventDetailState
    data object NotFound : EventDetailState

    /** @property category the event's category, or "Other" if it can't be found. */
    data class Loaded(val details: EventWithLinks, val category: Category) : EventDetailState
}

/**
 * Backs the Calendar tab: the day view, moving events by dragging, and
 * managing categories.
 * Adding and editing events is handled by [EventEditorViewModel].
 */
class CalendarViewModel(
    private val eventDao: EventDao,
    private val categoryDao: CategoryDao,
    checklistDao: ChecklistDao,
    preferencesRepository: UserPreferencesRepository
) : ViewModel() {

    // Rebuilt whenever events, categories, checklist reminders, or the
    // wedding date change. Which day is shown is up to the screen.
    val uiState: StateFlow<CalendarUiState> = combine(
        eventDao.observeEvents(),
        categoryDao.observeCategories(),
        checklistDao.observeChecklistReminders(),
        preferencesRepository.profile
    ) { events, categories, checklistReminders, profile ->
        CalendarUiState(
            isLoading = false,
            events = events,
            categories = categories,
            weddingDate = profile.weddingDate,
            checklistReminders = checklistReminders
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = CalendarUiState()
    )

    /**
     * Live data for one event's page: the event, its links, and its category.
     * Collect with an initial value of [EventDetailState.Loading].
     */
    fun observeEventDetail(eventId: String): Flow<EventDetailState> = combine(
        eventDao.observeEventWithLinks(eventId),
        categoryDao.observeCategories()
    ) { details, categories ->
        if (details == null) {
            EventDetailState.NotFound
        } else {
            val category = categories.firstOrNull { it.id == details.event.categoryId }
                ?: categories.firstOrNull { it.id == Category.OTHER_ID }
                ?: Category.OTHER_DEFAULT
            EventDetailState.Loaded(details, category)
        }
    }

    /**
     * Moves an event earlier (negative) or later (positive) by [minutes],
     * keeping its length the same (SRS 2.3.2.2).
     */
    fun moveEvent(event: Event, minutes: Long) {
        if (minutes == 0L) return

        viewModelScope.launch {
            eventDao.save(
                event.copy(
                    start = event.start.plusMinutes(minutes),
                    end = event.end.plusMinutes(minutes)
                )
            )
        }
    }

    /** Adds a new category or updates an existing one (SRS 2.4.2, 2.4.4). */
    fun saveCategory(category: Category) {
        viewModelScope.launch {
            categoryDao.save(category)
        }
    }

    /** Deletes a category; its events move to "Other" (SRS 2.4.3). */
    fun deleteCategory(categoryId: String) {
        viewModelScope.launch {
            categoryDao.deleteCategory(categoryId)
        }
    }
}

class CalendarViewModelFactory(
    private val eventDao: EventDao,
    private val categoryDao: CategoryDao,
    private val checklistDao: ChecklistDao,
    private val preferencesRepository: UserPreferencesRepository
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(CalendarViewModel::class.java)) {
            return CalendarViewModel(eventDao, categoryDao, checklistDao, preferencesRepository) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
