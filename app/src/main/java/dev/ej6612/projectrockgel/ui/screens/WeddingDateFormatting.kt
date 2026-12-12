// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

/*
 * Showing the wedding date: the full date, and the countdown on the
 * Schedule tab.
 */

/**
 * The wedding date in the user's language, e.g. "Saturday, April 17, 2027".
 * Used by the Profile tab and the profile form (onboarding and Edit profile).
 */
internal fun formatWeddingDate(date: LocalDate): String =
    date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))

/**
 * The countdown to the wedding, in days, shown at the top of the Schedule:
 * "120 days to go", "1 day to go", "Today's the day!", or afterwards
 * "3 days since the wedding". Just "Schedule" if no date is set.
 */
internal fun weddingCountdownText(weddingDate: LocalDate?, today: LocalDate): String {
    if (weddingDate == null) return "Schedule"
    val daysLeft = ChronoUnit.DAYS.between(today, weddingDate)
    return when {
        daysLeft == 0L -> "Today's the day!"
        daysLeft == 1L -> "1 day to go"
        daysLeft > 1L -> "$daysLeft days to go"
        daysLeft == -1L -> "1 day since the wedding"
        else -> "${-daysLeft} days since the wedding"
    }
}
