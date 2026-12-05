package dev.ej6612.projectrockgel.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ej6612.projectrockgel.data.local.dao.CategoryDao
import dev.ej6612.projectrockgel.data.local.dao.EventDao
import dev.ej6612.projectrockgel.data.local.relation.EventWithLinks
import dev.ej6612.projectrockgel.data.preferences.UserPreferencesRepository
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.ui.calendar.DaySchedule
import dev.ej6612.projectrockgel.ui.calendar.buildDaySchedule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Everything the Calendar tab shows.
 *
 * @property isLoading true until stored data has been read for the first time.
 * @property weddingDates the days the user can pick from (SRS 2.1.2).
 * @property selectedDate the day being shown, or null if no wedding dates are set.
 * @property schedule the selected day's events, laid out for the day view.
 * @property categories every category, "Other" last.
 */
data class CalendarUiState(
    val isLoading: Boolean = true,
    val weddingDates: List<LocalDate> = emptyList(),
    val selectedDate: LocalDate? = null,
    val schedule: DaySchedule = DaySchedule.EMPTY,
    val categories: List<Category> = emptyList()
) {
    private val categoriesById: Map<String, Category> = categories.associateBy { it.id }

    /**
     * The category to draw an event with. Falls back to "Other" if the
     * event's category can't be found.
     */
    fun categoryFor(event: Event): Category =
        categoriesById[event.categoryId]
            ?: categoriesById[Category.OTHER_ID]
            ?: Category.OTHER_DEFAULT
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
 * Backs the Calendar tab: the day view, day buttons, moving events by
 * dragging, and managing categories.
 * Adding and editing events is handled by [EventEditorViewModel].
 */
class CalendarViewModel(
    private val eventDao: EventDao,
    private val categoryDao: CategoryDao,
    preferencesRepository: UserPreferencesRepository
) : ViewModel() {

    // The day the user tapped, or null to use the default day.
    private val chosenDate = MutableStateFlow<LocalDate?>(null)

    // Rebuilt whenever events, categories, wedding dates, or the chosen day change.
    val uiState: StateFlow<CalendarUiState> = combine(
        eventDao.observeEvents(),
        categoryDao.observeCategories(),
        preferencesRepository.profile,
        chosenDate
    ) { events, categories, profile, chosen ->
        val weddingDates = profile.weddingDates

        // SRS 2.1.2: only the wedding day(s) are ever shown.
        // Show the chosen day if it's still a wedding day. Otherwise show
        // today if the wedding is today, or else the first wedding day.
        val selectedDate = chosen?.takeIf { it in weddingDates }
            ?: weddingDates.firstOrNull { it == LocalDate.now() }
            ?: weddingDates.firstOrNull()

        CalendarUiState(
            isLoading = false,
            weddingDates = weddingDates,
            selectedDate = selectedDate,
            schedule = selectedDate?.let { buildDaySchedule(events, it) } ?: DaySchedule.EMPTY,
            categories = categories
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

    /** Shows the given wedding day (SRS 2.3.1.3). */
    fun selectDate(date: LocalDate) {
        chosenDate.value = date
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
    private val preferencesRepository: UserPreferencesRepository
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(CalendarViewModel::class.java)) {
            return CalendarViewModel(eventDao, categoryDao, preferencesRepository) as T
        }

        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
