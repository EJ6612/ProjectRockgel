package dev.ej6612.projectrockgel.data.local

import androidx.room.TypeConverter
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Tells Room how to store java.time values. They are saved as ISO-8601 text,
 * e.g. "2027-04-17" and "2027-04-17T15:30", which is readable and sorts
 * in date order.
 */
class DateConverters {
    @TypeConverter
    fun fromLocalDate(date: LocalDate?): String? = date?.toString()

    @TypeConverter
    fun toLocalDate(value: String?): LocalDate? =
        value?.let(LocalDate::parse)

    @TypeConverter
    fun fromLocalDateTime(dateTime: LocalDateTime?): String? = dateTime?.toString()

    @TypeConverter
    fun toLocalDateTime(value: String?): LocalDateTime? =
        value?.let(LocalDateTime::parse)
}
