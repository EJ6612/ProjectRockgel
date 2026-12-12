// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.LocalDateTime
import java.util.UUID

/**
 * A scheduled event on the calendar (SRS R3).
 *
 * Times are stored without a time zone: an event at 15:00 stays at 15:00
 * wherever the phone is, which is what a wedding schedule should do.
 *
 * Links to vendors and checklists live in their own tables
 * (EventVendorCrossRef, EventChecklistCrossRef).
 *
 * @property categoryId the event's category; [Category.OTHER_ID] by default.
 *   There is deliberately no foreign key: deleting a category moves its
 *   events to "Other" (see CategoryDao.deleteCategory) instead.
 * @property reminderMinutesBefore when to remind the user, in minutes before
 *   [start] (0 = at the start time), or null for no reminder (SRS R3.2d).
 * @property customReminderAt a custom reminder date and time the user picked
 *   instead. It stays put if the event moves. When set,
 *   [reminderMinutesBefore] is null; only one of the two is used.
 */
@Entity(
    tableName = "events",
    indices = [Index("category_id")]
)
data class Event(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "title") val title: String,
    // Column names avoid "end", which is a reserved word in SQL.
    @ColumnInfo(name = "start_time") val start: LocalDateTime,
    @ColumnInfo(name = "end_time") val end: LocalDateTime,
    @ColumnInfo(name = "category_id") val categoryId: String = Category.OTHER_ID,
    @ColumnInfo(name = "reminder_minutes_before") val reminderMinutesBefore: Int? = null,
    // Added in database version 6.
    @ColumnInfo(name = "custom_reminder_at") val customReminderAt: LocalDateTime? = null,
    @ColumnInfo(name = "location") val location: String = "",
    @ColumnInfo(name = "notes") val notes: String = ""
)
