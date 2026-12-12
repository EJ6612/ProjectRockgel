// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.calendar

import dev.ej6612.projectrockgel.data.local.relation.ChecklistReminder
import dev.ej6612.projectrockgel.model.Event
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/*
 * Works out where each event, and each checklist reminder with a time, goes
 * in the day view. This is plain Kotlin with
 * no Android or Compose code, so it is covered by unit tests
 * (DayScheduleLayoutTest).
 *
 * Positions are in minutes from midnight (0 to 1440); the screen converts
 * minutes to pixels.
 */

/** Minutes in a day. An event that runs past midnight ends at this value. */
const val MINUTES_PER_DAY = 24 * 60

/**
 * One event's block in the day view.
 *
 * @property startMinute top of the block, in minutes from midnight.
 * @property endMinute bottom of the block. An event that continues into the
 *   next day ends at [MINUTES_PER_DAY] (drawn up to 23:59, SRS R4.8).
 * @property column which column this block sits in (0 = leftmost).
 * @property columnCount how many columns its overlapping group is split into.
 *   The block's width is 1 / columnCount of the day view (SRS R4.10).
 */
data class PlacedEvent(
    val event: Event,
    val startMinute: Int,
    val endMinute: Int,
    val column: Int,
    val columnCount: Int
)

/**
 * A checklist reminder with a time, placed in the day view at that time.
 * It has no length, so it is drawn (and takes up room) as a block of the
 * minimum height; it shares columns with events so neither covers the other.
 *
 * @property startMinute the reminder's time, in minutes from midnight.
 */
data class PlacedChecklistReminder(
    val reminder: ChecklistReminder,
    val startMinute: Int,
    val column: Int,
    val columnCount: Int
)

/**
 * Everything the day view shows for one day.
 *
 * @property fullDayEvents events that cover this whole day, shown as thin
 *   "sticky" bars above the time grid instead of a 24-hour block
 *   (SRS R4.9).
 * @property placedEvents every other event, positioned in the time grid.
 * @property untimedChecklistReminders checklist reminders with no time set,
 *   shown as bars above the time grid.
 * @property placedChecklistReminders checklist reminders with a time,
 *   positioned in the time grid.
 */
data class DaySchedule(
    val fullDayEvents: List<Event>,
    val placedEvents: List<PlacedEvent>,
    val untimedChecklistReminders: List<ChecklistReminder> = emptyList(),
    val placedChecklistReminders: List<PlacedChecklistReminder> = emptyList()
)

/**
 * Builds the day view for [day] from all [events] and
 * [checklistReminders] (other days' are skipped).
 *
 * @param minVisibleMinutes very short events are drawn at least this tall so
 *   they stay readable. The same minimum is used when deciding what overlaps,
 *   so a short block never covers the event that follows it.
 */
fun buildDaySchedule(
    events: List<Event>,
    day: LocalDate,
    checklistReminders: List<ChecklistReminder> = emptyList(),
    minVisibleMinutes: Int = 30
): DaySchedule {
    val dayStart = day.atStartOfDay()
    val nextDayStart = day.plusDays(1).atStartOfDay()

    // Keep only events that are on this day for at least part of it.
    val eventsOnDay = events.filter { it.start < nextDayStart && it.end > dayStart }

    // An event covers the whole day if it started by midnight and runs until
    // at least the next midnight.
    val (fullDay, partDay) = eventsOnDay.partition {
        it.start <= dayStart && it.end >= nextDayStart
    }

    // Cut each remaining event down to the part inside this day
    // (SRS R4.8: the first day shows until 23:59, the next from 00:00).
    val segments = partDay.map { event ->
        val start = minutesSinceStartOfDay(maxOf(event.start, dayStart), dayStart)
        val end = minutesSinceStartOfDay(minOf(event.end, nextDayStart), dayStart)
        Segment(TimelineItem.OfEvent(event), start, end)
    }

    // Checklist reminders on this day: those with a time go in the grid at
    // that time; the rest are shown above it.
    val (timedReminders, untimedReminders) = checklistReminders
        .filter { it.date == day }
        .partition { it.time != null }
    val reminderSegments = timedReminders.mapNotNull { reminder ->
        reminder.time?.let { time ->
            val minute = time.toSecondOfDay() / 60
            Segment(TimelineItem.OfChecklistReminder(reminder), minute, minute)
        }
    }

    val placedEvents = mutableListOf<PlacedEvent>()
    val placedReminders = mutableListOf<PlacedChecklistReminder>()
    assignColumns(segments + reminderSegments, minVisibleMinutes).forEach { placement ->
        val segment = placement.segment
        when (val item = segment.item) {
            is TimelineItem.OfEvent -> placedEvents += PlacedEvent(
                event = item.event,
                startMinute = segment.startMinute,
                endMinute = segment.endMinute,
                column = placement.column,
                columnCount = placement.columnCount
            )
            is TimelineItem.OfChecklistReminder -> placedReminders += PlacedChecklistReminder(
                reminder = item.reminder,
                startMinute = segment.startMinute,
                column = placement.column,
                columnCount = placement.columnCount
            )
        }
    }

    return DaySchedule(
        fullDayEvents = fullDay.sortedBy { it.start },
        placedEvents = placedEvents,
        untimedChecklistReminders = untimedReminders.sortedBy { it.title.lowercase() },
        placedChecklistReminders = placedReminders
    )
}

/** Something drawn in the day view's time grid. */
private sealed interface TimelineItem {
    data class OfEvent(val event: Event) : TimelineItem
    data class OfChecklistReminder(val reminder: ChecklistReminder) : TimelineItem
}

/**
 * An event cut down to the part shown on one day, or a checklist reminder
 * (which starts and ends at its time), before columns are assigned.
 */
private data class Segment(val item: TimelineItem, val startMinute: Int, val endMinute: Int)

/** Where a segment goes: its column, out of [columnCount] side by side. */
private data class Placement(val segment: Segment, val column: Int, val columnCount: Int)

private fun minutesSinceStartOfDay(time: LocalDateTime, dayStart: LocalDateTime): Int =
    Duration.between(dayStart, time).toMinutes().toInt()

/**
 * Splits overlapping events and checklist reminders into side-by-side
 * columns (SRS R4.10).
 *
 * Events are grouped into "clusters": events that overlap each other,
 * directly or through a chain of overlaps. Within a cluster each event goes
 * in the leftmost column that is free at its start time. Every event in a
 * cluster gets the same width, so the blocks line up neatly.
 */
private fun assignColumns(segments: List<Segment>, minVisibleMinutes: Int): List<Placement> {
    // Earliest first; for equal starts, put longer events on the left
    // (checklist reminders have no length, so they go right of events).
    val sorted = segments.sortedWith(
        compareBy<Segment> { it.startMinute }.thenByDescending { it.endMinute }
    )

    // The bottom of a block as drawn (short events are drawn taller).
    fun visibleEnd(segment: Segment): Int =
        maxOf(segment.endMinute, segment.startMinute + minVisibleMinutes)

    val result = mutableListOf<Placement>()

    // The cluster being built: each event with its column, and the bottom of
    // the lowest block drawn in each column so far.
    val clusterEvents = mutableListOf<Pair<Segment, Int>>()
    val columnBottoms = mutableListOf<Int>()
    var clusterBottom = Int.MIN_VALUE

    // Saves the finished cluster: every event in it gets the cluster's
    // final column count.
    fun closeCluster() {
        val columnCount = columnBottoms.size
        clusterEvents.forEach { (segment, column) ->
            result += Placement(segment, column, columnCount)
        }
        clusterEvents.clear()
        columnBottoms.clear()
    }

    for (segment in sorted) {
        // Nothing in the current cluster reaches this event: start a new one.
        if (segment.startMinute >= clusterBottom) {
            closeCluster()
        }

        // Leftmost column whose last block has ended by this event's start.
        var column = columnBottoms.indexOfFirst { bottom -> bottom <= segment.startMinute }
        if (column == -1) {
            column = columnBottoms.size
            columnBottoms += visibleEnd(segment)
        } else {
            columnBottoms[column] = visibleEnd(segment)
        }

        clusterEvents += segment to column
        clusterBottom = maxOf(clusterBottom, visibleEnd(segment))
    }
    closeCluster()

    return result
}
