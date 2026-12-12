// SPDX-License-Identifier: GPL-3.0-or-later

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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * What the calendar's filter hides (SRS R4.4). Everything is shown by
 * default.
 *
 * @property hiddenCategoryIds categories whose events are hidden.
 * @property showChecklistReminders false to hide checklist reminders.
 */
data class CalendarFilter(
    val hiddenCategoryIds: Set<String> = emptySet(),
    val showChecklistReminders: Boolean = true
)

/**
 * Everything the Calendar tab shows.
 *
 * @property isLoading true until stored data has been read for the first time.
 * @property events every event; the screen lays out each day's own.
 * @property categories every category, "Other" last.
 * @property weddingDate the wedding day, or null if not set yet.
 * @property checklistReminders every checklist date with its reminder on,
 *   shown on its day.
 * @property filter what the user has chosen to hide.
 */
data class CalendarUiState(
    val isLoading: Boolean = true,
    val events: List<Event> = emptyList(),
    val categories: List<Category> = emptyList(),
    val weddingDate: LocalDate? = null,
    val checklistReminders: List<ChecklistReminder> = emptyList(),
    val filter: CalendarFilter = CalendarFilter()
) {
    private val categoriesById: Map<String, Category> = categories.associateBy { it.id }

    /** The events the filter lets through, judged by the category they're drawn with. */
    val visibleEvents: List<Event> =
        events.filter { categoryFor(it).id !in filter.hiddenCategoryIds }

    /**
     * True if the filter hides anything. A hidden category that has since
     * been deleted doesn't count (its events have moved to "Other").
     */
    val isFiltering: Boolean =
        !filter.showChecklistReminders || filter.hiddenCategoryIds.any { it in categoriesById }

    // The reminders the filter lets through, grouped by day once, so each
    // day's page finds its own quickly.
    private val remindersByDate: Map<LocalDate, List<ChecklistReminder>> =
        if (filter.showChecklistReminders) checklistReminders.groupBy { it.date } else emptyMap()

    /**
     * The category to draw an event with. Falls back to "Other" if the
     * event's category can't be found.
     */
    fun categoryFor(event: Event): Category =
        categoriesById[event.categoryId]
            ?: categoriesById[Category.OTHER_ID]
            ?: Category.OTHER_DEFAULT

    /** The checklist reminders due on [day], or none if the filter hides them. */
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

    // The filter's choices. Kept while the app is open, and reset to show
    // everything the next time it starts, so nothing stays hidden by surprise.
    private val filter = MutableStateFlow(CalendarFilter())

    // Rebuilt whenever events, categories, checklist reminders, the wedding
    // date, or the filter change. Which day is shown is up to the screen.
    val uiState: StateFlow<CalendarUiState> = combine(
        eventDao.observeEvents(),
        categoryDao.observeCategories(),
        checklistDao.observeChecklistReminders(),
        preferencesRepository.profile,
        filter
    ) { events, categories, checklistReminders, profile, filter ->
        CalendarUiState(
            isLoading = false,
            events = events,
            categories = categories,
            weddingDate = profile.weddingDate,
            checklistReminders = checklistReminders,
            filter = filter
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

    /** Shows or hides the events in one category (SRS R4.4a). */
    fun setCategoryShown(categoryId: String, shown: Boolean) {
        filter.update {
            val hidden = if (shown) {
                it.hiddenCategoryIds - categoryId
            } else {
                it.hiddenCategoryIds + categoryId
            }
            it.copy(hiddenCategoryIds = hidden)
        }
    }

    /** Shows or hides checklist reminders. */
    fun setChecklistRemindersShown(shown: Boolean) {
        filter.update { it.copy(showChecklistReminders = shown) }
    }

    /** Clears the filter, showing everything again. */
    fun showEverything() {
        filter.value = CalendarFilter()
    }

    /**
     * Moves an event earlier (negative) or later (positive) by [minutes],
     * keeping its length the same (SRS R4.7).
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

    /** Adds a new category or updates an existing one (SRS R5.2). */
    fun saveCategory(category: Category) {
        viewModelScope.launch {
            categoryDao.save(category)
        }
    }

    /** Deletes a category; its events move to "Other" (SRS R5.4). */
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
            return CalendarViewModel(
                eventDao, categoryDao, checklistDao, preferencesRepository
            ) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
