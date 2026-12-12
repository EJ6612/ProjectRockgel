// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.calendar

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import dev.ej6612.projectrockgel.model.Event
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/*
 * Formatting and colour helpers shared by the Calendar screens.
 */

/**
 * Formats times the way the user's phone does: "15:30" if the phone uses
 * 24-hour time, otherwise "3:30 PM".
 */
class CalendarTimeFormatter(is24Hour: Boolean) {

    private val timeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h:mm a")

    // Labels down the side of the day view: "09:00" or "9 AM".
    private val hourLabelFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h a")

    /** e.g. "15:30" or "3:30 PM". */
    fun formatTime(time: java.time.LocalTime): String = time.format(timeFormatter)

    /** Label for an hour line in the day view, e.g. "09:00" or "9 AM". */
    fun formatHourLabel(hour: Int): String =
        java.time.LocalTime.of(hour, 0).format(hourLabelFormatter)

    /**
     * An event's timing as "[Start Time] – [End Time]" (SRS R4.6c).
     * If it ends on a later day, the number of days is added, e.g.
     * "22:00 – 02:00 (+1)".
     */
    fun formatEventTiming(event: Event): String {
        val start = formatTime(event.start.toLocalTime())
        val end = formatTime(event.end.toLocalTime())
        val extraDays = ChronoUnit.DAYS.between(event.start.toLocalDate(), event.end.toLocalDate())

        return if (extraDays > 0) "$start – $end (+$extraDays)" else "$start – $end"
    }
}

/** A [CalendarTimeFormatter] that follows the phone's 12/24-hour setting. */
@Composable
fun rememberCalendarTimeFormatter(): CalendarTimeFormatter {
    val context = LocalContext.current
    val is24Hour = DateFormat.is24HourFormat(context)
    return remember(is24Hour) { CalendarTimeFormatter(is24Hour) }
}

/** Short date without the year, e.g. "Sat, Apr 17". */
fun formatShortDate(date: LocalDate): String =
    date.format(DateTimeFormatter.ofPattern("EEE, MMM d"))

/** Medium date for the event editor, e.g. "Sat, Apr 17, 2027". */
fun formatEditorDate(date: LocalDate): String =
    date.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy"))

/**
 * Black or white, whichever is easier to read on [background].
 * Event blocks use their category's colour, which the user picks.
 */
fun readableTextColorOn(background: Color): Color =
    if (background.luminance() > 0.5f) Color.Black else Color.White

/**
 * Colours offered when creating or editing a category. Each has a name so
 * screen readers can describe it.
 */
val CategoryColorChoices: List<Pair<String, Color>> = listOf(
    "Red" to Color(0xFFE57373),
    "Pink" to Color(0xFFF06292),
    "Purple" to Color(0xFFBA68C8),
    "Deep purple" to Color(0xFF9575CD),
    "Indigo" to Color(0xFF7986CB),
    "Blue" to Color(0xFF64B5F6),
    "Teal" to Color(0xFF4DB6AC),
    "Green" to Color(0xFF81C784),
    "Lime" to Color(0xFFDCE775),
    "Amber" to Color(0xFFFFD54F),
    "Orange" to Color(0xFFFFB74D),
    "Brown" to Color(0xFFA1887F),
    "Grey" to Color(0xFF9E9E9E),
    "Blue grey" to Color(0xFF90A4AE)
)

/** Reminder choices for an event (SRS R3.2d): minutes before, or null for none. */
val ReminderChoices: List<Pair<Int?, String>> = listOf(
    null to "No reminder",
    0 to "At start time",
    5 to "5 minutes before",
    15 to "15 minutes before",
    30 to "30 minutes before",
    60 to "1 hour before",
    24 * 60 to "1 day before"
)

/**
 * The label for an event's reminder: a preset like "15 minutes before", or
 * a custom date and time like "Sat, Apr 17, 2027, 2:00 PM".
 */
fun eventReminderLabel(
    minutesBefore: Int?,
    customReminderAt: LocalDateTime?,
    timeFormatter: CalendarTimeFormatter
): String =
    customReminderAt?.let {
        "${formatEditorDate(it.toLocalDate())}, ${timeFormatter.formatTime(it.toLocalTime())}"
    } ?: reminderLabel(minutesBefore)

/** The label for a preset reminder setting, e.g. "15 minutes before". */
fun reminderLabel(minutesBefore: Int?): String =
    ReminderChoices.firstOrNull { it.first == minutesBefore }?.second
        ?: "$minutesBefore minutes before"
