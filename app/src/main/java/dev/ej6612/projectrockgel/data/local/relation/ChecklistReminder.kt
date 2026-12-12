// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.relation

import java.time.LocalDate
import java.time.LocalTime

/**
 * A checklist date with its reminder switched on, with the checklist's title,
 * for showing on the calendar. Read by ChecklistDao.observeChecklistReminders.
 *
 * @property time the reminder's time that day, or null for 00:00 (no time set).
 */
data class ChecklistReminder(
    val checklistId: String,
    val title: String,
    val date: LocalDate,
    val time: LocalTime?
)
