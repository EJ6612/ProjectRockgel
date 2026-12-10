package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.data.local.relation.ChecklistReminder
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.ui.calendar.CalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.calendar.CategoriesDialog
import dev.ej6612.projectrockgel.ui.calendar.EventDatePickerDialog
import dev.ej6612.projectrockgel.ui.calendar.MINUTES_PER_DAY
import dev.ej6612.projectrockgel.ui.calendar.PlacedChecklistReminder
import dev.ej6612.projectrockgel.ui.calendar.PlacedEvent
import dev.ej6612.projectrockgel.ui.calendar.buildDaySchedule
import dev.ej6612.projectrockgel.ui.calendar.formatEditorDate
import dev.ej6612.projectrockgel.ui.calendar.formatShortDate
import dev.ej6612.projectrockgel.ui.calendar.readableTextColorOn
import dev.ej6612.projectrockgel.ui.calendar.rememberCalendarTimeFormatter
import dev.ej6612.projectrockgel.viewmodel.CalendarUiState
import dev.ej6612.projectrockgel.viewmodel.CalendarViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

// Day view sizing. One hour is HOUR_HEIGHT tall; time labels sit in a
// column of TIME_LABEL_WIDTH on the left (SRS 2.3.1.1).
private val HOUR_HEIGHT = 64.dp
private val TIME_LABEL_WIDTH = 64.dp

// Dragging snaps to this many minutes, so events land on tidy times.
private const val DRAG_SNAP_MINUTES = 15

// Tapping an empty spot in the day view offers a new event there, starting
// on the nearest earlier quarter hour and lasting an hour.
private const val NEW_EVENT_SNAP_MINUTES = 15
private const val NEW_EVENT_MINUTES = 60

// Blocks are never drawn shorter than this, so short events stay readable.
// Must match the default minVisibleMinutes in buildDaySchedule.
private const val MIN_BLOCK_MINUTES = 30

// The day pager has one page per day. The calendar opens on the middle page
// (the day it was first shown) and can be swiped about 27 years either way.
private const val PAGE_COUNT = 20_001
private const val START_PAGE = PAGE_COUNT / 2

// Jumps of up to this many days slide across; longer ones jump straight
// there, rather than flicking through weeks of pages.
private const val MAX_ANIMATED_JUMP_DAYS = 7

// Dragging an event within this distance of the left or right edge of the
// screen moves it to the previous or next day. The first day changes after
// EDGE_FIRST_DELAY_MS there, then another every EDGE_REPEAT_DELAY_MS.
private val EDGE_ZONE_WIDTH = 40.dp
private const val EDGE_FIRST_DELAY_MS = 500L
private const val EDGE_REPEAT_DELAY_MS = 800L

/**
 * The Calendar tab (SRS 2.3): a normal day-by-day calendar. It opens on
 * today, and the user swipes left and right to move between days. Each day
 * shows its checklist reminders and all-day events at the top, then a
 * scrollable day view from 00:00 to 23:59 with the day's events.
 *
 * The top strip shows a countdown to the wedding in place of a title, and
 * buttons that jump back to today and to the wedding day.
 *
 * @param onAddEvent opens the "add event" screen, starting on the given day,
 *   at the given time (null for the editor's default).
 * @param onOpenEvent opens the page for the event with the given ID.
 * @param onOpenChecklist opens the page for the checklist with the given ID.
 * @param onSetWeddingDate opens the profile editor, for when the wedding
 *   day button is tapped before a wedding date is set.
 */
@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel,
    onAddEvent: (day: LocalDate, time: LocalTime?) -> Unit,
    onOpenEvent: (eventId: String) -> Unit,
    onOpenChecklist: (checklistId: String) -> Unit,
    onSetWeddingDate: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showCategories by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    val today = rememberToday()
    val scope = rememberCoroutineScope()

    // The day on START_PAGE: the day the calendar was first opened. Fixed
    // (and kept across screen rotation) so each page always means the same day.
    val startDateText = rememberSaveable { LocalDate.now().toString() }
    val startDate = remember(startDateText) { LocalDate.parse(startDateText) }
    val pagerState = rememberPagerState(initialPage = START_PAGE) { PAGE_COUNT }

    fun dateForPage(page: Int): LocalDate = startDate.plusDays((page - START_PAGE).toLong())

    // The day being shown. settledPage would lag behind during a swipe;
    // currentPage switches over halfway, which suits the date header.
    val shownDate = dateForPage(pagerState.currentPage)

    /** Shows [date]: slides there if it's close, otherwise jumps straight there. */
    fun goTo(date: LocalDate) {
        val page = (START_PAGE + ChronoUnit.DAYS.between(startDate, date))
            .coerceIn(0L, PAGE_COUNT - 1L).toInt()
        scope.launch {
            if (abs(page - pagerState.currentPage) <= MAX_ANIMATED_JUMP_DAYS) {
                pagerState.animateScrollToPage(page)
            } else {
                pagerState.scrollToPage(page)
            }
        }
    }

    Scaffold(
        floatingActionButton = {
            // SRS 2.3.1.2 and 2.3.2.4: floating "create new event" button
            // (SRS 2.2.1: add a new event), starting on the day being shown.
            FloatingActionButton(onClick = { onAddEvent(shownDate, null) }) {
                Icon(Icons.Filled.Add, contentDescription = "Add event")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Top strip: the wedding countdown on the left; the today,
            // wedding day, filter and category buttons on the right
            // (SRS 2.3.1.4, 2.4.5.1).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp)
            ) {
                // e.g. "132 days to go". Says "Schedule" until a wedding
                // date is set.
                Text(
                    text = weddingCountdownText(uiState.weddingDate, today),
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() }
                )
                // Back to today, from wherever the user has swiped to.
                IconButton(onClick = { goTo(today) }) {
                    Icon(Icons.Filled.Today, contentDescription = "Go to today")
                }
                // Jumps to the wedding day, or asks for the date if it isn't
                // set yet. A plain circle for now; a proper icon comes later.
                IconButton(
                    onClick = {
                        val weddingDate = uiState.weddingDate
                        if (weddingDate == null) onSetWeddingDate() else goTo(weddingDate)
                    }
                ) {
                    Icon(Icons.Outlined.Circle, contentDescription = "Go to wedding day")
                }
                // SRS 2.3.1.4: choose which categories (and whether
                // checklist reminders) to show.
                FilterButton(
                    uiState = uiState,
                    onSetCategoryShown = viewModel::setCategoryShown,
                    onSetChecklistRemindersShown = viewModel::setChecklistRemindersShown,
                    onShowEverything = viewModel::showEverything
                )
                // SRS 2.4.5.2: opens the floating categories window.
                IconButton(onClick = { showCategories = true }) {
                    Icon(Icons.Filled.Category, contentDescription = "Categories")
                }
            }

            DateHeader(
                date = shownDate,
                today = today,
                weddingDate = uiState.weddingDate,
                onPrevious = { goTo(shownDate.minusDays(1)) },
                onNext = { goTo(shownDate.plusDays(1)) },
                onPickDate = { showDatePicker = true }
            )

            HorizontalDivider()

            if (uiState.isLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                DayPager(
                    pagerState = pagerState,
                    uiState = uiState,
                    dateForPage = ::dateForPage,
                    onOpenEvent = onOpenEvent,
                    onOpenChecklist = onOpenChecklist,
                    onMoveEvent = viewModel::moveEvent,
                    onAddEvent = onAddEvent
                )
            }
        }
    }

    // SRS 2.4.5: floating categories window.
    if (showCategories) {
        CategoriesDialog(
            categories = uiState.categories,
            onSave = viewModel::saveCategory,
            onDelete = viewModel::deleteCategory,
            onDismiss = { showCategories = false }
        )
    }

    // Tapping the date header picks a day to jump to.
    if (showDatePicker) {
        EventDatePickerDialog(
            initialDate = shownDate,
            onDateSelected = ::goTo,
            onDismiss = { showDatePicker = false }
        )
    }
}

/**
 * The filter button (SRS 2.3.1.4) and its menu: a tick box for each
 * category and one for checklist reminders, so the user can hide what they
 * don't need to see. The menu stays open while ticking, so several can be
 * changed at once. A dot on the button shows when something is hidden.
 */
@Composable
private fun FilterButton(
    uiState: CalendarUiState,
    onSetCategoryShown: (categoryId: String, shown: Boolean) -> Unit,
    onSetChecklistRemindersShown: (Boolean) -> Unit,
    onShowEverything: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val filter = uiState.filter

    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics {
                if (uiState.isFiltering) stateDescription = "Some items hidden"
            }
        ) {
            BadgedBox(badge = { if (uiState.isFiltering) Badge() }) {
                Icon(Icons.Filled.FilterList, contentDescription = "Filter")
            }
        }

        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Text(
                text = "Show",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )

            uiState.categories.forEach { category ->
                val shown = category.id !in filter.hiddenCategoryIds
                FilterMenuItem(
                    label = "${category.emoji} ${category.name}",
                    checked = shown,
                    onCheckedChange = { onSetCategoryShown(category.id, it) }
                )
            }

            HorizontalDivider()

            FilterMenuItem(
                label = "Checklist reminders",
                checked = filter.showChecklistReminders,
                onCheckedChange = onSetChecklistRemindersShown
            )

            if (uiState.isFiltering) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Show everything") },
                    onClick = {
                        onShowEverything()
                        expanded = false
                    }
                )
            }
        }
    }
}

/** One tick box line in the filter menu. Tapping anywhere on it toggles it. */
@Composable
private fun FilterMenuItem(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    DropdownMenuItem(
        text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        // The whole line is the tap target, so the box itself only shows the state.
        leadingIcon = { Checkbox(checked = checked, onCheckedChange = null) },
        onClick = { onCheckedChange(!checked) },
        modifier = Modifier.semantics { stateDescription = if (checked) "Shown" else "Hidden" }
    )
}

/**
 * Today's date, updated when the day changes while the screen is open, so
 * the countdown and the "Today" label stay right past midnight.
 */
@Composable
private fun rememberToday(): LocalDate {
    val today by produceState(initialValue = LocalDate.now()) {
        while (true) {
            // Checking once a minute is cheap, and unlike waiting until
            // midnight it also notices the phone's date or time zone changing.
            delay(60_000)
            value = LocalDate.now()
        }
    }
    return today
}

/**
 * The day being shown, e.g. "Sat, Apr 17, 2027" over "Wedding day", with
 * arrows for the previous and next day (for those who can't swipe, e.g.
 * with a screen reader). Tap the date to pick a day to jump to.
 */
@Composable
private fun DateHeader(
    date: LocalDate,
    today: LocalDate,
    weddingDate: LocalDate?,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPickDate: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 4.dp)
    ) {
        IconButton(onClick = onPrevious) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous day")
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = "Pick a day", onClick = onPickDate)
                .padding(vertical = 4.dp)
        ) {
            Text(
                text = formatEditorDate(date),
                style = MaterialTheme.typography.titleMedium
            )
            // Always one line tall, so the day view doesn't shift up and
            // down while swiping.
            Text(
                text = dayLabel(date, today, weddingDate),
                style = MaterialTheme.typography.labelMedium,
                color = if (date == weddingDate) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1
            )
        }
        IconButton(onClick = onNext) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next day")
        }
    }
}

/**
 * Where [date] sits: "Today", "Wedding day" (or both), "Tomorrow",
 * "Yesterday", "In 5 days" or "5 days ago".
 */
private fun dayLabel(date: LocalDate, today: LocalDate, weddingDate: LocalDate?): String {
    val daysAway = ChronoUnit.DAYS.between(today, date)
    val relative = when {
        daysAway == 0L -> "Today"
        daysAway == 1L -> "Tomorrow"
        daysAway == -1L -> "Yesterday"
        daysAway > 0 -> "In $daysAway days"
        else -> "${-daysAway} days ago"
    }
    return when {
        date != weddingDate -> relative
        daysAway == 0L -> "Today · Wedding day"
        else -> "Wedding day"
    }
}

/** The swipeable days: one page per day, each with its own day view. */
@Composable
private fun DayPager(
    pagerState: PagerState,
    uiState: CalendarUiState,
    dateForPage: (Int) -> LocalDate,
    onOpenEvent: (String) -> Unit,
    onOpenChecklist: (String) -> Unit,
    onMoveEvent: (Event, Long) -> Unit,
    onAddEvent: (LocalDate, LocalTime) -> Unit
) {
    val timeFormatter = rememberCalendarTimeFormatter()
    val scope = rememberCoroutineScope()

    HorizontalPager(
        state = pagerState,
        // Lays out the days on either side too, so a swipe shows them ready.
        beyondViewportPageCount = 1,
        modifier = Modifier.fillMaxSize()
    ) { page ->
        val day = dateForPage(page)
        // Only what the filter lets through. Recalculated when the data or
        // the filter change, not on every swipe.
        val schedule = remember(uiState, day) {
            buildDaySchedule(uiState.visibleEvents, day, uiState.checklistRemindersOn(day))
        }
        // While an event is held at the edge of the screen: how many days
        // it will move if dropped there (negative = earlier), else 0.
        var dayShiftHint by remember { mutableIntStateOf(0) }

        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                // Checklists with a reminder due this day but no time set. They
                // stay at the top while the day view scrolls. (Those with a time
                // are placed in the day view at that time.)
                schedule.untimedChecklistReminders.forEach { reminder ->
                    ChecklistReminderBar(
                        reminder = reminder,
                        onClick = { onOpenChecklist(reminder.checklistId) }
                    )
                }

                // SRS 2.3.2.5.2: events covering this whole day appear as thin
                // bars that stay at the top while the day view scrolls.
                schedule.fullDayEvents.forEach { event ->
                    FullDayEventBar(
                        event = event,
                        category = uiState.categoryFor(event),
                        onClick = { onOpenEvent(event.id) }
                    )
                }

                DayTimeline(
                    selectedDate = day,
                    // Only the day settled on screen keeps a "Create new event" block.
                    isShown = pagerState.settledPage == page,
                    placedEvents = schedule.placedEvents,
                    placedChecklistReminders = schedule.placedChecklistReminders,
                    categoryFor = uiState::categoryFor,
                    timeFormatter = timeFormatter,
                    onOpenEvent = onOpenEvent,
                    onOpenChecklist = onOpenChecklist,
                    onMoveEvent = onMoveEvent,
                    onAddEvent = { time -> onAddEvent(day, time) },
                    onDayShiftHint = { dayShiftHint = it },
                    // After an event is dropped on another day, show that day.
                    onShowDay = { days ->
                        val target = (page + days).coerceIn(0, PAGE_COUNT - 1)
                        scope.launch {
                            if (abs(days) <= MAX_ANIMATED_JUMP_DAYS) {
                                pagerState.animateScrollToPage(target)
                            } else {
                                pagerState.scrollToPage(target)
                            }
                        }
                    },
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            // The day the held event will move to, on the side it's held at.
            if (dayShiftHint != 0) {
                DayShiftHint(
                    targetDate = day.plusDays(dayShiftHint.toLong()),
                    isEarlier = dayShiftHint < 0,
                    modifier = Modifier
                        .align(if (dayShiftHint < 0) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 8.dp)
                )
            }
        }
    }
}

/**
 * The label shown while an event is held at the edge of the screen, naming
 * the day it will move to if dropped, e.g. "← Tue, Dec 8".
 */
@Composable
private fun DayShiftHint(targetDate: LocalDate, isEarlier: Boolean, modifier: Modifier = Modifier) {
    val date = formatShortDate(targetDate)
    Surface(
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shape = RoundedCornerShape(50),
        shadowElevation = 4.dp,
        modifier = modifier
    ) {
        Text(
            text = if (isEarlier) "← $date" else "$date →",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

/**
 * The scrollable 24-hour "day view" (SRS 2.3.1, 2.3.1.1, test d.c): hour
 * labels down the left, events as tappable blocks positioned by their start
 * and end times (SRS 2.3.2.1), and checklist reminders at their time.
 *
 * Tapping an empty spot shows a "Create new event" block there, an hour
 * long. Tapping that block opens the "add event" screen at its time
 * ([onAddEvent]); tapping anywhere else removes it.
 *
 * Holding an event at the left or right edge of the screen moves it to an
 * earlier or later day when dropped (see [EventBlock]).
 *
 * @param isShown false while this day is swiped away, which removes the block.
 * @param onDayShiftHint told how many days a held event will move if dropped
 *   now (0 when it isn't at an edge).
 * @param onShowDay called with the number of days an event was moved by,
 *   so that day can be shown.
 */
@Composable
private fun DayTimeline(
    selectedDate: LocalDate,
    isShown: Boolean,
    placedEvents: List<PlacedEvent>,
    placedChecklistReminders: List<PlacedChecklistReminder>,
    categoryFor: (Event) -> Category,
    timeFormatter: CalendarTimeFormatter,
    onOpenEvent: (String) -> Unit,
    onOpenChecklist: (String) -> Unit,
    onMoveEvent: (Event, Long) -> Unit,
    onAddEvent: (LocalTime) -> Unit,
    onDayShiftHint: (Int) -> Unit,
    onShowDay: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val pxPerMinute = with(density) { HOUR_HEIGHT.toPx() } / 60f
    val scrollState = rememberScrollState()

    // Where the "Create new event" block starts, in minutes from midnight;
    // null when there isn't one.
    var newEventMinute by remember(selectedDate) { mutableStateOf<Int?>(null) }
    LaunchedEffect(isShown) {
        if (!isShown) newEventMinute = null
    }
    // Tapping an event or a checklist reminder also removes the block.
    val openEvent: (String) -> Unit = { id ->
        newEventMinute = null
        onOpenEvent(id)
    }
    val openChecklist: (String) -> Unit = { id ->
        newEventMinute = null
        onOpenChecklist(id)
    }

    // When the day changes, scroll to its first event or checklist reminder
    // (or 08:00 if it has none), so the user doesn't land on an empty midnight.
    val firstMinute = (placedEvents.map { it.startMinute } +
            placedChecklistReminders.map { it.startMinute }).minOrNull()
    ScrollToFirstItem(selectedDate, firstMinute, pxPerMinute, scrollState)

    Box(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            // Extra space at the bottom so late-evening events can be
            // scrolled above the floating "+" (add event) button.
            .padding(bottom = 88.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(HOUR_HEIGHT * 24)
        ) {
            // Hour lines and labels, top to bottom. Each line sits exactly
            // on its hour, so blocks line up with it; the label sits just below.
            for (hour in 0 until 24) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier
                        .offset(y = HOUR_HEIGHT * hour)
                        .padding(start = TIME_LABEL_WIDTH)
                )
                Text(
                    text = timeFormatter.formatHourLabel(hour),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    modifier = Modifier
                        .offset(y = HOUR_HEIGHT * hour + 2.dp)
                        .width(TIME_LABEL_WIDTH)
                        .padding(end = 8.dp)
                )
            }

            // Event area, to the right of the labels.
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    // Taps on empty space. Event and reminder blocks handle
                    // their own taps first, so these are only the gaps.
                    .pointerInput(selectedDate, pxPerMinute) {
                        detectTapGestures { offset ->
                            newEventMinute = if (newEventMinute != null) {
                                null // a tap outside the block removes it
                            } else {
                                val minute = (offset.y / pxPerMinute).toInt()
                                (minute / NEW_EVENT_SNAP_MINUTES * NEW_EVENT_SNAP_MINUTES)
                                    .coerceIn(0, MINUTES_PER_DAY - NEW_EVENT_SNAP_MINUTES)
                            }
                        }
                    }
                    .padding(start = TIME_LABEL_WIDTH, end = 8.dp)
            ) {
                placedEvents.forEach { placed ->
                    // SRS 2.3.2.6: overlapping events share the width equally.
                    val columnWidth = maxWidth / placed.columnCount
                    val visibleMinutes = maxOf(
                        placed.endMinute - placed.startMinute,
                        MIN_BLOCK_MINUTES
                    )

                    // key() keeps each block's drag state with its own event.
                    androidx.compose.runtime.key(placed.event.id) {
                        EventBlock(
                            placed = placed,
                            category = categoryFor(placed.event),
                            timing = timeFormatter.formatEventTiming(placed.event),
                            pxPerMinute = pxPerMinute,
                            onClick = { openEvent(placed.event.id) },
                            onMove = { minutes -> onMoveEvent(placed.event, minutes) },
                            onDayShiftHint = onDayShiftHint,
                            onShowDay = onShowDay,
                            modifier = Modifier
                                .offset(
                                    x = columnWidth * placed.column,
                                    y = HOUR_HEIGHT * (placed.startMinute / 60f)
                                )
                                .width(columnWidth)
                                .height(HOUR_HEIGHT * (visibleMinutes / 60f))
                                .padding(1.dp)
                        )
                    }
                }

                // Checklist reminders with a time, as short blocks at that
                // time. They share columns with events, so neither covers
                // the other.
                placedChecklistReminders.forEach { placed ->
                    val columnWidth = maxWidth / placed.columnCount
                    ChecklistReminderBlock(
                        reminder = placed.reminder,
                        timeFormatter = timeFormatter,
                        onClick = { openChecklist(placed.reminder.checklistId) },
                        modifier = Modifier
                            .offset(
                                x = columnWidth * placed.column,
                                y = HOUR_HEIGHT * (placed.startMinute / 60f)
                            )
                            .width(columnWidth)
                            .height(HOUR_HEIGHT * (MIN_BLOCK_MINUTES / 60f))
                            .padding(1.dp)
                    )
                }

                // The "Create new event" block, on top of anything it overlaps.
                newEventMinute?.let { startMinute ->
                    val start = LocalTime.of(startMinute / 60, startMinute % 60)
                    // Drawn no further than the end of the day.
                    val visibleMinutes = minOf(NEW_EVENT_MINUTES, MINUTES_PER_DAY - startMinute)
                    NewEventBlock(
                        timing = "${timeFormatter.formatTime(start)} – " +
                                timeFormatter.formatTime(start.plusMinutes(NEW_EVENT_MINUTES.toLong())),
                        onClick = {
                            newEventMinute = null
                            onAddEvent(start)
                        },
                        modifier = Modifier
                            .zIndex(2f)
                            .offset(y = HOUR_HEIGHT * (startMinute / 60f))
                            .fillMaxWidth()
                            .height(HOUR_HEIGHT * (visibleMinutes / 60f))
                            .padding(1.dp)
                    )
                }
            }
        }
    }
}

/**
 * The temporary "Create new event" block shown where the user tapped the
 * day view: a plain, slightly grey block with an outline, so it reads as a
 * placeholder rather than an event. Tapping it opens the "add event" screen.
 */
@Composable
private fun NewEventBlock(timing: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Text(
                text = "Create new event",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = timing,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Scrolls the day view to [firstMinute] (or 08:00 if null) whenever the day
 * changes.
 */
@Composable
private fun ScrollToFirstItem(
    selectedDate: LocalDate,
    firstMinute: Int?,
    pxPerMinute: Float,
    scrollState: ScrollState
) {
    // Keyed on the day only, so moving an event doesn't jump the view.
    LaunchedEffect(selectedDate) {
        // Wait until the day view has been measured; before that it can't scroll.
        snapshotFlow { scrollState.maxValue }.first { it > 0 }

        // Leave half an hour of room above the first item.
        val minute = firstMinute ?: (8 * 60)
        val target = ((minute - 30).coerceAtLeast(0) * pxPerMinute).roundToInt()
        scrollState.scrollTo(target)
    }
}

/**
 * One event in the day view (SRS 2.3.2.3): the whole block in the
 * category's colour, showing the emoji, title, and "[Start] – [End]".
 *
 * Tap to open the event's page. Press and hold until the block lifts, then drag up or down to
 * change its time (SRS 2.3.2.2, test d.a.e). Holding it at the left or
 * right edge of the screen moves it a day earlier or later, one more day
 * for each moment it stays there; dropping it there moves it, keeping the
 * time it was dragged to. Screen reader users get "move earlier/later" and
 * "move to previous/next day" actions instead of dragging.
 */
@Composable
private fun EventBlock(
    placed: PlacedEvent,
    category: Category,
    timing: String,
    pxPerMinute: Float,
    onClick: () -> Unit,
    onMove: (minutes: Long) -> Unit,
    onDayShiftHint: (days: Int) -> Unit,
    onShowDay: (days: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val event = placed.event
    val haptics = LocalHapticFeedback.current

    // The drag gesture below is set up once per event and keeps running
    // across redraws. These always point at the latest event and callback,
    // so a drag after (say) renaming the event never saves the old title.
    val currentPlaced by rememberUpdatedState(placed)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnDayShiftHint by rememberUpdatedState(onDayShiftHint)
    val currentOnShowDay by rememberUpdatedState(onShowDay)
    val blockColor = Color(category.color)
    val textColor = readableTextColorOn(blockColor)

    // How far the block has been dragged, in pixels, and the start time it
    // was dragged from. These must stay the same state objects for the life
    // of the block: the drag gesture below is set up once and keeps writing
    // to them. (Remembering them per start time gave each saved move new
    // ones, so later drags wrote to the old ones: the block stopped
    // following the finger and landed in the wrong place.)
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    var draggedFrom by remember { mutableStateOf(event.start) }
    var isDragging by remember { mutableStateOf(false) }

    // Once the move is saved the event is drawn at its new time, so the
    // offset from its old time no longer applies.
    val shownOffsetPx = if (draggedFrom == event.start) dragOffsetPx else 0f
    LaunchedEffect(event.start) {
        if (draggedFrom != event.start) dragOffsetPx = 0f
    }

    // Moving to another day by holding the block at the edge of the screen.
    // edgeDirection is which edge the finger is at (-1 left, 1 right, 0
    // neither); dayShift is how many days the event will move if dropped.
    var edgeDirection by remember { mutableIntStateOf(0) }
    var dayShift by remember { mutableIntStateOf(0) }
    // Where the block's left side is on screen, and the screen's width, so
    // the finger's place on screen can be worked out while dragging.
    var blockLeftPx by remember { mutableFloatStateOf(0f) }
    var screenWidthPx by remember { mutableFloatStateOf(0f) }

    fun setDayShift(days: Int) {
        if (dayShift == days) return
        dayShift = days
        currentOnDayShiftHint(days)
    }

    // At an edge, count days in that direction after a short wait, with a
    // tick for each one. Leaving the edge puts the event back on this day.
    LaunchedEffect(edgeDirection) {
        setDayShift(0)
        if (edgeDirection == 0) return@LaunchedEffect
        delay(EDGE_FIRST_DELAY_MS)
        while (true) {
            setDayShift(dayShift + edgeDirection)
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            delay(EDGE_REPEAT_DELAY_MS)
        }
    }
    // If the block goes away mid-drag, don't leave the day label showing.
    DisposableEffect(Unit) {
        onDispose { if (dayShift != 0) currentOnDayShiftHint(0) }
    }

    // Snaps a drag distance to whole steps of DRAG_SNAP_MINUTES, keeping the
    // block's start within this day.
    fun snappedMinutes(offsetPx: Float): Long {
        val steps = (offsetPx / pxPerMinute / DRAG_SNAP_MINUTES).roundToInt()
        val minutes = steps * DRAG_SNAP_MINUTES
        val startMinute = currentPlaced.startMinute
        val newStart = (startMinute + minutes)
            .coerceIn(0, MINUTES_PER_DAY - DRAG_SNAP_MINUTES)
        return (newStart - startMinute).toLong()
    }

    // SRS 2.3.2.3.3: the entire block is the category's colour.
    Surface(
        color = blockColor,
        contentColor = textColor,
        shape = RoundedCornerShape(8.dp),
        // The block "lifts" while held, so the user can see dragging has started.
        shadowElevation = if (isDragging) 8.dp else 0.dp,
        tonalElevation = 0.dp,
        modifier = modifier
            // Draw the dragged block above its neighbours.
            .zIndex(if (isDragging) 1f else 0f)
            .offset { IntOffset(0, shownOffsetPx.roundToInt()) }
            .onGloballyPositioned { coordinates ->
                blockLeftPx = coordinates.positionInRoot().x
                screenWidthPx = coordinates.findRootCoordinates().size.width.toFloat()
            }
            .pointerInput(event.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        draggedFrom = currentPlaced.event.start
                        dragOffsetPx = 0f
                        isDragging = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragOffsetPx += dragAmount.y
                        val fingerX = blockLeftPx + change.position.x
                        val edgeZonePx = EDGE_ZONE_WIDTH.toPx()
                        edgeDirection = when {
                            fingerX < edgeZonePx -> -1
                            fingerX > screenWidthPx - edgeZonePx -> 1
                            else -> 0
                        }
                    },
                    onDragEnd = {
                        isDragging = false
                        val days = dayShift
                        edgeDirection = 0
                        setDayShift(0)
                        val minutes = snappedMinutes(dragOffsetPx)
                        if (days != 0) {
                            // Dropped at an edge: move it to that day, at the
                            // time it was dragged to, and show that day.
                            dragOffsetPx = 0f
                            currentOnMove(minutes + days * MINUTES_PER_DAY.toLong())
                            currentOnShowDay(days)
                        } else if (minutes == 0L) {
                            // Not moved far enough: snap back.
                            dragOffsetPx = 0f
                        } else {
                            // Leave the block where it was dropped until the
                            // saved event redraws it at its new time.
                            dragOffsetPx = minutes * pxPerMinute
                            currentOnMove(minutes)
                        }
                    },
                    onDragCancel = {
                        isDragging = false
                        edgeDirection = 0
                        setDayShift(0)
                        dragOffsetPx = 0f
                    }
                )
            }
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = "Open event", onClick = onClick)
            // TalkBack reads the block as one item (its emoji, title, and
            // time), plus the category name, with move actions in place of
            // dragging.
            .semantics(mergeDescendants = true) {
                stateDescription = "${category.name} category"
                customActions = listOf(
                    CustomAccessibilityAction("Move 15 minutes earlier") {
                        currentOnMove(-DRAG_SNAP_MINUTES.toLong())
                        true
                    },
                    CustomAccessibilityAction("Move 15 minutes later") {
                        currentOnMove(DRAG_SNAP_MINUTES.toLong())
                        true
                    },
                    CustomAccessibilityAction("Move to previous day") {
                        currentOnMove(-MINUTES_PER_DAY.toLong())
                        currentOnShowDay(-1)
                        true
                    },
                    CustomAccessibilityAction("Move to next day") {
                        currentOnMove(MINUTES_PER_DAY.toLong())
                        currentOnShowDay(1)
                        true
                    }
                )
            }
    ) {
        Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
            // SRS 2.3.2.3.1 and 2.3.2.3.2: category emoji and title.
            Text(
                text = "${category.emoji} ${event.title}",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            // SRS 2.3.2.3.4: "[Start Time] – [End Time]".
            Text(
                text = timing,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** A thin bar for an event that covers the whole day (SRS 2.3.2.5.2). */
@Composable
private fun FullDayEventBar(
    event: Event,
    category: Category,
    onClick: () -> Unit
) {
    val barColor = Color(category.color)

    Surface(
        color = barColor,
        contentColor = readableTextColorOn(barColor),
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = TIME_LABEL_WIDTH, end = 8.dp, top = 4.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = "Open event", onClick = onClick)
            // Read as the bar's text plus "all day".
            .semantics { stateDescription = "All day" }
    ) {
        Text(
            text = "${category.emoji} ${event.title}",
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

/**
 * A thin bar for a checklist with a reminder due this day but no time set,
 * e.g. "☐ Book the florist". Tap to open the checklist's page.
 */
@Composable
private fun ChecklistReminderBar(
    reminder: ChecklistReminder,
    onClick: () -> Unit
) {
    ChecklistReminderSurface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = TIME_LABEL_WIDTH, end = 8.dp, top = 4.dp)
    ) {
        ChecklistReminderLabel(title = reminder.title, time = null)
    }
}

/**
 * A checklist reminder in the day view, at its time, e.g.
 * "☐ Book the florist   8:15 AM". Tap to open the checklist's page.
 */
@Composable
private fun ChecklistReminderBlock(
    reminder: ChecklistReminder,
    timeFormatter: CalendarTimeFormatter,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    ChecklistReminderSurface(onClick = onClick, modifier = modifier) {
        ChecklistReminderLabel(
            title = reminder.title,
            time = reminder.time?.let(timeFormatter::formatTime)
        )
    }
}

/** The tappable background shared by checklist reminder bars and blocks. */
@Composable
private fun ChecklistReminderSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = "Open checklist", onClick = onClick)
            .semantics(mergeDescendants = true) { stateDescription = "Checklist reminder" },
        content = content
    )
}

/** A checkbox icon, the checklist's title, and its reminder [time] if given. */
@Composable
private fun ChecklistReminderLabel(title: String, time: String?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Icon(
            Icons.Outlined.CheckBox,
            contentDescription = null,
            modifier = Modifier
                .padding(end = 6.dp)
                .size(18.dp)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (time != null) {
            Text(
                text = time,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}
