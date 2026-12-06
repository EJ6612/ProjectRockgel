package dev.ej6612.projectrockgel.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Category
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.ui.calendar.CalendarTimeFormatter
import dev.ej6612.projectrockgel.ui.calendar.CategoriesDialog
import dev.ej6612.projectrockgel.ui.calendar.MINUTES_PER_DAY
import dev.ej6612.projectrockgel.ui.calendar.PlacedEvent
import dev.ej6612.projectrockgel.ui.calendar.formatDayButtonLabel
import dev.ej6612.projectrockgel.ui.calendar.readableTextColorOn
import dev.ej6612.projectrockgel.ui.calendar.rememberCalendarTimeFormatter
import dev.ej6612.projectrockgel.viewmodel.CalendarUiState
import dev.ej6612.projectrockgel.viewmodel.CalendarViewModel
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

// Day view sizing. One hour is HOUR_HEIGHT tall; time labels sit in a
// column of TIME_LABEL_WIDTH on the left (SRS 2.3.1.1).
private val HOUR_HEIGHT = 64.dp
private val TIME_LABEL_WIDTH = 64.dp

// Dragging snaps to this many minutes, so events land on tidy times.
private const val DRAG_SNAP_MINUTES = 15

// Blocks are never drawn shorter than this, so short events stay readable.
// Must match the default minVisibleMinutes in buildDaySchedule.
private const val MIN_BLOCK_MINUTES = 30

/**
 * The Calendar tab (SRS 2.3): day buttons for each wedding day, and a
 * scrollable day view from 00:00 to 23:59 with the day's events.
 *
 * @param onAddEvent opens the "add event" screen, starting on the given day.
 * @param onOpenEvent opens the page for the event with the given ID.
 * @param onSetWeddingDates opens the profile editor, for when no wedding
 *   dates are set yet.
 */
@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel,
    onAddEvent: (day: LocalDate?) -> Unit,
    onOpenEvent: (eventId: String) -> Unit,
    onSetWeddingDates: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showCategories by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        floatingActionButton = {
            // SRS 2.3.1.2 and 2.3.2.4: floating "create new event" button
            // (SRS 2.2.1: add a new event).
            if (uiState.selectedDate != null) {
                ExtendedFloatingActionButton(
                    onClick = { onAddEvent(uiState.selectedDate) },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Add event") }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Top strip: title on the left, category button on the right
            // (SRS 2.3.1.4, 2.4.5.1).
            // TODO: SRS 2.3.1.4 also asks for a filter button here; what it
            //  filters still needs to be decided.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp)
            ) {
                Text(
                    text = "Schedule",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                // SRS 2.4.5.2: opens the floating categories window.
                IconButton(onClick = { showCategories = true }) {
                    Icon(Icons.Filled.Category, contentDescription = "Categories")
                }
            }

            when {
                uiState.isLoading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }

                // Nothing to show until the wedding date(s) are known.
                uiState.selectedDate == null -> {
                    NoWeddingDatesMessage(onSetWeddingDates = onSetWeddingDates)
                }

                else -> {
                    CalendarDayContent(
                        uiState = uiState,
                        selectedDate = uiState.selectedDate!!,
                        onSelectDate = viewModel::selectDate,
                        onOpenEvent = onOpenEvent,
                        onMoveEvent = viewModel::moveEvent
                    )
                }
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
}

// The longest run of missing days filled in between two wedding days on the
// day button row. Longer gaps get a small space instead, so a wedding split
// across distant dates doesn't fill the row with days that aren't part of it.
private const val MAX_GAP_DAYS_SHOWN = 3

// Extra space marking a longer gap in the day button row.
private val LONG_GAP_SPACE = 12.dp

/** One thing in the day button row: a day button, or the space for a long gap. */
private sealed interface DayRowItem {
    // Unique within the row, so the row can keep track of each item.
    val key: String

    /**
     * A day button.
     *
     * @property isWeddingDay false for a day filling a short gap between
     *   wedding days, shown faded and not tappable.
     */
    data class Day(val date: LocalDate, val isWeddingDay: Boolean) : DayRowItem {
        override val key: String get() = date.toString()
    }

    /** The space for a gap longer than [MAX_GAP_DAYS_SHOWN] days, ending at [before]. */
    data class LongGap(val before: LocalDate) : DayRowItem {
        override val key: String get() = "gap-$before"
    }
}

/**
 * The day button row's contents: every wedding day, with each gap between
 * two of them either filled with faded days ([MAX_GAP_DAYS_SHOWN] days or
 * fewer) or marked with a small space (longer).
 *
 * For example Dec 14 to 16, 19, 22 and 30 gives
 * 14, 15, 16, (17), (18), 19, (20), (21), 22, [space], 30,
 * where the days in brackets are faded gap days.
 *
 * @param weddingDates sorted earliest first, as the profile keeps them.
 */
private fun dayRowItems(weddingDates: List<LocalDate>): List<DayRowItem> {
    val items = mutableListOf<DayRowItem>()
    weddingDates.forEachIndexed { index, date ->
        val previous = weddingDates.getOrNull(index - 1)
        if (previous != null) {
            // The days strictly between the previous wedding day and this one.
            val missingDays = ChronoUnit.DAYS.between(previous, date).toInt() - 1
            if (missingDays in 1..MAX_GAP_DAYS_SHOWN) {
                for (offset in 1..missingDays) {
                    items += DayRowItem.Day(previous.plusDays(offset.toLong()), isWeddingDay = false)
                }
            } else if (missingDays > MAX_GAP_DAYS_SHOWN) {
                items += DayRowItem.LongGap(before = date)
            }
        }
        items += DayRowItem.Day(date, isWeddingDay = true)
    }
    return items
}

/** Day buttons, all-day bars, and the day view for the selected day. */
@Composable
private fun CalendarDayContent(
    uiState: CalendarUiState,
    selectedDate: LocalDate,
    onSelectDate: (LocalDate) -> Unit,
    onOpenEvent: (String) -> Unit,
    onMoveEvent: (Event, Long) -> Unit
) {
    val timeFormatter = rememberCalendarTimeFormatter()

    Column {
        // SRS 2.3.1.3: one button per wedding day, above the day view.
        // Short gaps between wedding days are filled with faded buttons that
        // can't be tapped, so the row reads like a calendar. Longer gaps get
        // a small space instead.
        val dayRowItems = remember(uiState.weddingDates) {
            dayRowItems(uiState.weddingDates)
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 10.dp)
        ) {
            items(dayRowItems, key = { it.key }) { item ->
                when (item) {
                    is DayRowItem.Day -> FilterChip(
                        selected = item.date == selectedDate,
                        onClick = { onSelectDate(item.date) },
                        label = { Text(formatDayButtonLabel(item.date)) },
                        // A gap day: drawn faded by Material and can't be tapped.
                        enabled = item.isWeddingDay
                    )

                    // Added to the row's usual 8dp spacing on each side.
                    is DayRowItem.LongGap -> Spacer(Modifier.width(LONG_GAP_SPACE))
                }
            }
        }

        // SRS 2.3.2.5.2: events covering this whole day appear as thin
        // bars that stay at the top while the day view scrolls.
        uiState.schedule.fullDayEvents.forEach { event ->
            FullDayEventBar(
                event = event,
                category = uiState.categoryFor(event),
                onClick = { onOpenEvent(event.id) }
            )
        }

        HorizontalDivider(modifier = Modifier.padding(top = 8.dp))

        DayTimeline(
            selectedDate = selectedDate,
            placedEvents = uiState.schedule.placedEvents,
            categoryFor = uiState::categoryFor,
            timeFormatter = timeFormatter,
            onOpenEvent = onOpenEvent,
            onMoveEvent = onMoveEvent
        )
    }
}

/**
 * The scrollable 24-hour "day view" (SRS 2.3.1, 2.3.1.1, test d.c): hour
 * labels down the left, events as tappable blocks positioned by their start
 * and end times (SRS 2.3.2.1).
 */
@Composable
private fun DayTimeline(
    selectedDate: LocalDate,
    placedEvents: List<PlacedEvent>,
    categoryFor: (Event) -> Category,
    timeFormatter: CalendarTimeFormatter,
    onOpenEvent: (String) -> Unit,
    onMoveEvent: (Event, Long) -> Unit
) {
    val density = LocalDensity.current
    val pxPerMinute = with(density) { HOUR_HEIGHT.toPx() } / 60f
    val scrollState = rememberScrollState()

    // When the day changes, scroll to its first event (or 08:00 if it has
    // none), so the user doesn't land on an empty midnight.
    ScrollToFirstEvent(selectedDate, placedEvents, pxPerMinute, scrollState)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            // Extra space at the bottom so late-evening events can be
            // scrolled above the floating "Add event" button.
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
                            onClick = { onOpenEvent(placed.event.id) },
                            onMove = { minutes -> onMoveEvent(placed.event, minutes) },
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
            }
        }
    }
}

/** Scrolls the day view to the first event (or 08:00) whenever the day changes. */
@Composable
private fun ScrollToFirstEvent(
    selectedDate: LocalDate,
    placedEvents: List<PlacedEvent>,
    pxPerMinute: Float,
    scrollState: ScrollState
) {
    // Keyed on the day only, so moving an event doesn't jump the view.
    LaunchedEffect(selectedDate) {
        // Wait until the day view has been measured; before that it can't scroll.
        snapshotFlow { scrollState.maxValue }.first { it > 0 }

        val firstMinute = placedEvents.minOfOrNull { it.startMinute } ?: (8 * 60)
        // Leave half an hour of room above the first event.
        val target = ((firstMinute - 30).coerceAtLeast(0) * pxPerMinute).roundToInt()
        scrollState.scrollTo(target)
    }
}

/**
 * One event in the day view (SRS 2.3.2.3): the whole block in the
 * category's colour, showing the emoji, title, and "[Start] – [End]".
 *
 * Tap to open the event's page. Press and hold until the block lifts, then drag up or down to
 * change its time (SRS 2.3.2.2, test d.a.e). Screen reader users get
 * "move earlier/later" actions instead of dragging.
 */
@Composable
private fun EventBlock(
    placed: PlacedEvent,
    category: Category,
    timing: String,
    pxPerMinute: Float,
    onClick: () -> Unit,
    onMove: (minutes: Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val event = placed.event
    val haptics = LocalHapticFeedback.current

    // The drag gesture below is set up once per event and keeps running
    // across redraws. These always point at the latest event and callback,
    // so a drag after (say) renaming the event never saves the old title.
    val currentPlaced by rememberUpdatedState(placed)
    val currentOnMove by rememberUpdatedState(onMove)
    val blockColor = Color(category.color)
    val textColor = readableTextColorOn(blockColor)

    // How far the block has been dragged, in pixels. Reset when the event's
    // start time changes, i.e. once the move has been saved.
    var dragOffsetPx by remember(event.start) { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }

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
            .offset { IntOffset(0, dragOffsetPx.roundToInt()) }
            .pointerInput(event.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        isDragging = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragOffsetPx += dragAmount.y
                    },
                    onDragEnd = {
                        isDragging = false
                        val minutes = snappedMinutes(dragOffsetPx)
                        if (minutes == 0L) {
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

/** Shown instead of the day view until the wedding date(s) are set. */
@Composable
private fun NoWeddingDatesMessage(onSetWeddingDates: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Add your wedding date(s) to start building your schedule.",
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge
        )
        Button(
            onClick = onSetWeddingDates,
            modifier = Modifier.padding(top = 16.dp)
        ) {
            Text("Set wedding date(s)")
        }
    }
}
