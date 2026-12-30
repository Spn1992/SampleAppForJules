package com.mysmsapp.privatesms.core.common

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * Shared calendar date-conversion and Sunday-first month-grid math utilities used by
 * interactive calendar views across feature modules.
 */
object CalendarGridMath {
    const val DAYS_PER_WEEK: Int = 7

    val SUNDAY_FIRST_WEEKDAYS: List<DayOfWeek> =
        listOf(
            DayOfWeek.SUNDAY,
            DayOfWeek.MONDAY,
            DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY,
            DayOfWeek.THURSDAY,
            DayOfWeek.FRIDAY,
            DayOfWeek.SATURDAY,
        )

    fun localDateOf(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()

    fun leadingEmptyCellCount(yearMonth: YearMonth): Int = yearMonth.atDay(1).dayOfWeek.value % DAYS_PER_WEEK

    fun weekRowCount(
        leadingEmptyCellCount: Int,
        dayCount: Int,
    ): Int {
        require(leadingEmptyCellCount >= 0) {
            "leadingEmptyCellCount must be non-negative, was $leadingEmptyCellCount"
        }
        require(dayCount >= 0) {
            "dayCount must be non-negative, was $dayCount"
        }
        val totalSlots = leadingEmptyCellCount + dayCount
        return if (totalSlots == 0) 0 else (totalSlots + DAYS_PER_WEEK - 1) / DAYS_PER_WEEK
    }
}
