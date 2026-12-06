package dev.ej6612.projectrockgel.ui.screens

import android.icu.text.DateIntervalFormat
import android.icu.util.DateInterval
import android.text.format.DateFormat
import java.text.FieldPosition
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Showing wedding dates: grouping back-to-back days into ranges and
 * formatting them. Used by the Profile tab and the profile form (onboarding
 * and Edit profile).
 */

/**
 * Groups wedding days into runs of back-to-back days, so they can be shown
 * as ranges. For example Dec 14, 15, 16 and 18 become Dec 14–16 and Dec 18.
 * A day on its own becomes a run of one (start and end are the same day).
 *
 * @param dates sorted earliest first, as UserProfile keeps them.
 */
internal fun groupConsecutiveDays(dates: List<LocalDate>): List<ClosedRange<LocalDate>> {
    val runs = mutableListOf<ClosedRange<LocalDate>>()
    for (date in dates) {
        val last = runs.lastOrNull()
        if (last != null && date == last.endInclusive.plusDays(1)) {
            // The day right after the current run: extend the run.
            runs[runs.lastIndex] = last.start..date
        } else {
            runs += date..date
        }
    }
    return runs
}

/**
 * Formats a run of wedding days in the user's language, e.g.
 * "Dec 14 – 16, 2026", or "Dec 18, 2026" for a single day.
 *
 * Android's ICU interval formatter leaves out whatever the two ends share
 * (here the month and year) and orders the parts correctly for each language.
 */
internal fun formatWeddingDays(days: ClosedRange<LocalDate>): String {
    // The formatter works in milliseconds in the phone's time zone. Noon is
    // used so a daylight-saving change can't shift either end to another day.
    fun LocalDate.toMillis(): Long =
        atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    // "yMMMd" asks for year, short month and day, e.g. "Dec 14, 2026".
    val formatter = DateIntervalFormat.getInstance("yMMMd", Locale.getDefault())
    val interval = DateInterval(days.start.toMillis(), days.endInclusive.toMillis())
    return formatter.format(interval, StringBuffer(), FieldPosition(0)).toString()
}

/**
 * One day with its weekday, in the user's language, e.g. "Mon, Dec 14".
 * The year is left out: the range above already shows it.
 */
internal fun formatSingleDay(date: LocalDate): String {
    // Android picks the right order and punctuation for the language.
    val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEMMMd")
    return date.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
}
