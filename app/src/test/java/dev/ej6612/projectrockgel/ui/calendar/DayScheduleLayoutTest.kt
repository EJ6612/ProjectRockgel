// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.calendar

import dev.ej6612.projectrockgel.data.local.relation.ChecklistReminder
import dev.ej6612.projectrockgel.model.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Tests for [buildDaySchedule]: which events appear on a day, how multi-day
 * events are split, how overlapping events are put into columns, and where
 * checklist reminders go.
 */
class DayScheduleLayoutTest {

    private val day: LocalDate = LocalDate.of(2027, 4, 17)

    /** Makes an event on [day] from "HH:mm" times. */
    private fun event(id: String, start: String, end: String) = Event(
        id = id,
        title = id,
        start = LocalDateTime.parse("${day}T$start"),
        end = LocalDateTime.parse("${day}T$end")
    )

    private fun DaySchedule.placed(id: String): PlacedEvent =
        placedEvents.single { it.event.id == id }

    @Test
    fun eventsOnOtherDaysAreNotShown() {
        val otherDay = Event(
            id = "other",
            title = "other",
            start = LocalDateTime.parse("2027-04-18T10:00"),
            end = LocalDateTime.parse("2027-04-18T11:00")
        )

        val schedule = buildDaySchedule(listOf(otherDay), day)

        assertTrue(schedule.placedEvents.isEmpty())
        assertTrue(schedule.fullDayEvents.isEmpty())
    }

    @Test
    fun separateEventsEachUseFullWidth() {
        val schedule = buildDaySchedule(
            listOf(event("a", "09:00", "10:00"), event("b", "10:00", "11:00")),
            day
        )

        assertEquals(1, schedule.placed("a").columnCount)
        assertEquals(1, schedule.placed("b").columnCount)
        assertEquals(9 * 60, schedule.placed("a").startMinute)
        assertEquals(10 * 60, schedule.placed("a").endMinute)
    }

    @Test
    fun overlappingEventsSplitIntoColumns() {
        val schedule = buildDaySchedule(
            listOf(event("a", "09:00", "11:00"), event("b", "10:00", "12:00")),
            day
        )

        assertEquals(2, schedule.placed("a").columnCount)
        assertEquals(2, schedule.placed("b").columnCount)
        assertEquals(0, schedule.placed("a").column)
        assertEquals(1, schedule.placed("b").column)
    }

    @Test
    fun threeEventsOverlappingAtOnceUseThreeColumns() {
        val schedule = buildDaySchedule(
            listOf(
                event("a", "09:00", "12:00"),
                event("b", "09:30", "12:00"),
                event("c", "10:00", "12:00")
            ),
            day
        )

        schedule.placedEvents.forEach { assertEquals(3, it.columnCount) }
        assertEquals(setOf(0, 1, 2), schedule.placedEvents.map { it.column }.toSet())
    }

    @Test
    fun freedColumnIsReusedWithinAGroup() {
        // a overlaps b, b overlaps c, but a ends before c starts,
        // so c can go back into a's column: 2 columns, not 3.
        val schedule = buildDaySchedule(
            listOf(
                event("a", "09:00", "10:00"),
                event("b", "09:30", "11:00"),
                event("c", "10:00", "11:00")
            ),
            day
        )

        schedule.placedEvents.forEach { assertEquals(2, it.columnCount) }
        assertEquals(0, schedule.placed("c").column)
    }

    @Test
    fun shortEventsAreTreatedAsTallerWhenCheckingOverlap() {
        // a is only 10 minutes, but drawn 30 minutes tall,
        // so it would cover b if they shared a column.
        val schedule = buildDaySchedule(
            listOf(event("a", "09:00", "09:10"), event("b", "09:15", "10:00")),
            day,
            minVisibleMinutes = 30
        )

        assertEquals(2, schedule.placed("a").columnCount)
    }

    @Test
    fun eventIntoNextDayIsCutAtMidnight() {
        val lateNight = Event(
            id = "party",
            title = "party",
            start = LocalDateTime.parse("2027-04-17T22:00"),
            end = LocalDateTime.parse("2027-04-18T02:00")
        )

        val firstDay = buildDaySchedule(listOf(lateNight), day)
        assertEquals(22 * 60, firstDay.placed("party").startMinute)
        assertEquals(MINUTES_PER_DAY, firstDay.placed("party").endMinute)

        val secondDay = buildDaySchedule(listOf(lateNight), day.plusDays(1))
        assertEquals(0, secondDay.placed("party").startMinute)
        assertEquals(2 * 60, secondDay.placed("party").endMinute)
    }

    @Test
    fun fullyCoveredDayShowsStickyEventInstead() {
        val threeDays = Event(
            id = "festival",
            title = "festival",
            start = LocalDateTime.parse("2027-04-16T18:00"),
            end = LocalDateTime.parse("2027-04-18T12:00")
        )

        // The middle day is covered in full: sticky bar, no block.
        val middleDay = buildDaySchedule(listOf(threeDays), day)
        assertEquals(listOf(threeDays), middleDay.fullDayEvents)
        assertTrue(middleDay.placedEvents.isEmpty())

        // The first and last days are only partly covered: normal blocks.
        val firstDay = buildDaySchedule(listOf(threeDays), day.minusDays(1))
        assertTrue(firstDay.fullDayEvents.isEmpty())
        assertEquals(1, firstDay.placedEvents.size)
    }

    /** Makes a checklist reminder on [day], at "HH:mm" or with no time. */
    private fun reminder(id: String, time: String?) = ChecklistReminder(
        checklistId = id,
        title = id,
        date = day,
        time = time?.let(LocalTime::parse)
    )

    @Test
    fun checklistReminderWithTimeIsPlacedAtThatTime() {
        val schedule = buildDaySchedule(emptyList(), day, listOf(reminder("florist", "08:15")))

        val placed = schedule.placedChecklistReminders.single()
        assertEquals(8 * 60 + 15, placed.startMinute)
        assertEquals(1, placed.columnCount)
        assertTrue(schedule.untimedChecklistReminders.isEmpty())
    }

    @Test
    fun checklistReminderWithoutTimeStaysAboveTheGrid() {
        val untimed = reminder("cake", null)

        val schedule = buildDaySchedule(emptyList(), day, listOf(untimed))

        assertEquals(listOf(untimed), schedule.untimedChecklistReminders)
        assertTrue(schedule.placedChecklistReminders.isEmpty())
    }

    @Test
    fun checklistReminderSharesColumnsWithOverlappingEvent() {
        val schedule = buildDaySchedule(
            listOf(event("ceremony", "08:00", "09:00")),
            day,
            listOf(reminder("florist", "08:15"))
        )

        val placedReminder = schedule.placedChecklistReminders.single()
        assertEquals(2, schedule.placed("ceremony").columnCount)
        assertEquals(0, schedule.placed("ceremony").column)
        assertEquals(2, placedReminder.columnCount)
        assertEquals(1, placedReminder.column)
    }

    @Test
    fun checklistRemindersOnOtherDaysAreNotShown() {
        val otherDay = reminder("florist", "08:15").copy(date = day.plusDays(1))

        val schedule = buildDaySchedule(emptyList(), day, listOf(otherDay))

        assertTrue(schedule.placedChecklistReminders.isEmpty())
        assertTrue(schedule.untimedChecklistReminders.isEmpty())
    }
}
