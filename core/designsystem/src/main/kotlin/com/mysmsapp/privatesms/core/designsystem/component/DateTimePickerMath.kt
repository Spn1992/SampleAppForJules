package com.mysmsapp.privatesms.core.designsystem.component

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Local calendar date (as epoch day) and wall-clock time components produced by
 * [DateTimePickerMath.adjustMinutes].
 */
data class LocalDateTimeParts(
    val epochDay: Long,
    val hour: Int,
    val minute: Int,
)

/**
 * Shared date/time conversion and adjustment helpers for Material 3 `DatePicker`
 * (which operates on UTC midnight epoch millis) and `TimePicker` modals.
 */
object DateTimePickerMath {
    private const val MIN_HOUR = 0
    private const val MAX_HOUR = 23
    private const val MIN_MINUTE = 0
    private const val MAX_MINUTE = 59

    fun epochDayToUtcDatePickerMillis(epochDay: Long): Long =
        LocalDate
            .ofEpochDay(epochDay)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()

    fun utcDatePickerMillisToEpochDay(utcDateMillis: Long): Long =
        Instant
            .ofEpochMilli(utcDateMillis)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
            .toEpochDay()

    fun toUtcDatePickerInitialMillis(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val localDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
        return localDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }

    fun combinePickedDateUtcMillisWithTime(
        pickedUtcDateMillis: Long,
        baseEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val pickedDate = Instant.ofEpochMilli(pickedUtcDateMillis).atZone(ZoneOffset.UTC).toLocalDate()
        val existingTime = Instant.ofEpochMilli(baseEpochMillis).atZone(zoneId).toLocalTime()
        return pickedDate
            .atTime(existingTime)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()
    }

    fun combineDateWithPickedTime(
        baseEpochMillis: Long,
        hour: Int,
        minute: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val existingDate = Instant.ofEpochMilli(baseEpochMillis).atZone(zoneId).toLocalDate()
        val clampedTime = LocalTime.of(hour.coerceIn(MIN_HOUR, MAX_HOUR), minute.coerceIn(MIN_MINUTE, MAX_MINUTE))
        return existingDate
            .atTime(clampedTime)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()
    }

    fun adjustMinutes(
        epochDay: Long,
        hour: Int,
        minute: Int,
        deltaMinutes: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): LocalDateTimeParts {
        val clampedTime = LocalTime.of(hour.coerceIn(MIN_HOUR, MAX_HOUR), minute.coerceIn(MIN_MINUTE, MAX_MINUTE))
        val adjusted =
            LocalDate
                .ofEpochDay(epochDay)
                .atTime(clampedTime)
                .atZone(zoneId)
                .plusMinutes(deltaMinutes.toLong())
        return LocalDateTimeParts(
            epochDay = adjusted.toLocalDate().toEpochDay(),
            hour = adjusted.hour,
            minute = adjusted.minute,
        )
    }
}
