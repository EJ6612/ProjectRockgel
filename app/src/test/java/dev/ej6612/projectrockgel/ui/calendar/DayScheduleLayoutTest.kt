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
    fun fifteenMinuteEventFollowedStraightAwayKeepsTheFullWidth() {
        // SRS Table 4.5: First dance (19:00–19:15), then Reception party.
        val schedule = buildDaySchedule(
            listOf(event("dance", "19:00", "19:15"), event("party", "19:15", "23:00")),
            day
        )

        assertEquals(1, schedule.placed("dance").columnCount)
        assertEquals(1, schedule.placed("party").columnCount)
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
        assertTrue(schedule.placedEvents.isEmpty())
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
    fun checklistDoesNotNarrowAnEventAtTheSameTime() {
        // SRS Table 4.5: Dinner keeps the full width with Hand to the DJ
        // due at 18:00.
        val schedule = buildDaySchedule(
            listOf(event("dinner", "17:30", "19:00")),
            day,
            listOf(reminder("dj", "18:00"))
        )

        assertEquals(1, schedule.placed("dinner").columnCount)
        assertEquals(listOf(18 * 60), schedule.placedChecklistReminders.map { it.startMinute })
    }

    @Test
    fun checklistRemindersOnOtherDaysAreNotShown() {
        val otherDay = reminder("florist", "08:15").copy(date = day.plusDays(1))

        val schedule = buildDaySchedule(emptyList(), day, listOf(otherDay))

        assertTrue(schedule.placedChecklistReminders.isEmpty())
        assertTrue(schedule.untimedChecklistReminders.isEmpty())
    }

    /** An event from full "yyyy-MM-ddTHH:mm" times. */
    private fun demoEvent(id: String, start: String, end: String) = Event(
        id = id,
        title = id,
        start = LocalDateTime.parse(start),
        end = LocalDateTime.parse(end)
    )

    @Test
    fun demoWeddingMatchesTheExpectedDayViews() {
        // SRS Table 4.1 and 4.4, checked against Table 4.5.
        val events = listOf(
            demoEvent("E1", "2027-04-16T17:00", "2027-04-16T18:00"),
            demoEvent("E2", "2027-04-16T18:30", "2027-04-16T20:30"),
            demoEvent("E3", "2027-04-16T14:00", "2027-04-18T11:00"),
            demoEvent("E4", "2027-04-17T09:00", "2027-04-17T11:00"),
            demoEvent("E5", "2027-04-17T10:00", "2027-04-17T11:00"),
            demoEvent("E6", "2027-04-17T15:00", "2027-04-17T15:30"),
            demoEvent("E7", "2027-04-17T15:45", "2027-04-17T16:30"),
            demoEvent("E8", "2027-04-17T15:30", "2027-04-17T16:30"),
            demoEvent("E9", "2027-04-17T17:30", "2027-04-17T19:00"),
            demoEvent("E10", "2027-04-17T19:00", "2027-04-17T19:15"),
            demoEvent("E11", "2027-04-17T19:15", "2027-04-18T00:30"),
            demoEvent("E12", "2027-04-18T00:30", "2027-04-18T01:30")
        )
        val checklists = listOf(
            reminder("C1", "20:00").copy(date = LocalDate.of(2027, 4, 16)),
            reminder("C2", "18:00"),
            reminder("C3", null).copy(date = LocalDate.of(2027, 4, 10))
        )
        fun on(date: LocalDate) = buildDaySchedule(events, date, checklists)

        // Sat 10 Apr: C3 on the day, with no time.
        val tenth = on(LocalDate.of(2027, 4, 10))
        assertEquals(listOf("C3"), tenth.untimedChecklistReminders.map { it.title })
        assertTrue(tenth.placedEvents.isEmpty())

        // Fri 16 Apr: E3 from 14:00 to the end of the day; E1 and E2 each
        // share the width with it in two columns. C1 at 20:00.
        val friday = on(LocalDate.of(2027, 4, 16))
        assertEquals(14 * 60, friday.placed("E3").startMinute)
        assertEquals(MINUTES_PER_DAY, friday.placed("E3").endMinute)
        listOf("E1", "E2", "E3").forEach { assertEquals(it, 2, friday.placed(it).columnCount) }
        assertEquals(listOf(20 * 60), friday.placedChecklistReminders.map { it.startMinute })

        // Sat 17 Apr: a sticky E3; E4 and E5 side by side; E6 full width;
        // E7 and E8 side by side; E9, E10 and E11 full width. C2 at 18:00.
        val saturday = on(day)
        assertEquals(listOf("E3"), saturday.fullDayEvents.map { it.id })
        mapOf(
            "E4" to 2, "E5" to 2, "E6" to 1, "E7" to 2, "E8" to 2,
            "E9" to 1, "E10" to 1, "E11" to 1
        ).forEach { (id, columns) -> assertEquals(id, columns, saturday.placed(id).columnCount) }
        assertEquals(19 * 60 + 15, saturday.placed("E11").startMinute)
        assertEquals(MINUTES_PER_DAY, saturday.placed("E11").endMinute)
        assertEquals(listOf(18 * 60), saturday.placedChecklistReminders.map { it.startMinute })

        // Sun 18 Apr: E3 from 00:00 to 11:00; E11 and E12 each share the
        // width with E3 in two columns.
        val sunday = on(day.plusDays(1))
        assertTrue(sunday.fullDayEvents.isEmpty())
        assertEquals(0, sunday.placed("E3").startMinute)
        assertEquals(11 * 60, sunday.placed("E3").endMinute)
        listOf("E3", "E11", "E12").forEach { assertEquals(it, 2, sunday.placed(it).columnCount) }
        assertEquals(30, sunday.placed("E11").endMinute)
    }
}
