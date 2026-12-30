package com.mysmsapp.privatesms.core.common

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * Shared calendar date-conversion and locale-aware month-grid math utilities used by
 * interactive calendar views across feature modules.
 */
object CalendarGridMath {
    const val DAYS_PER_WEEK: Int = 7

    /**
     * Deterministic Sunday-first weekday ordering preserved for callers and unit tests
     * that explicitly assert Sunday-first calendar grids.
     */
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

    fun firstDayOfWeek(locale: Locale = Locale.getDefault()): DayOfWeek = WeekFields.of(locale).firstDayOfWeek

    fun weekdaysFor(firstDayOfWeek: DayOfWeek): List<DayOfWeek> = List(DAYS_PER_WEEK) { offset -> firstDayOfWeek.plus(offset.toLong()) }

    fun weekdaysFor(locale: Locale = Locale.getDefault()): List<DayOfWeek> = weekdaysFor(firstDayOfWeek(locale))

    fun localDateOf(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()

    /**
     * Returns the number of leading empty cells before day 1 of [yearMonth] for a week starting
     * on [firstDayOfWeek]. Defaults to [DayOfWeek.SUNDAY] so callers and tests that omit a locale
     * receive deterministic Sunday-first alignment.
     */
    fun leadingEmptyCellCount(
        yearMonth: YearMonth,
        firstDayOfWeek: DayOfWeek = DayOfWeek.SUNDAY,
    ): Int {
        val firstOfMonth = yearMonth.atDay(1).dayOfWeek
        return (firstOfMonth.value - firstDayOfWeek.value + DAYS_PER_WEEK) % DAYS_PER_WEEK
    }

    /**
     * Returns the number of leading empty cells before day 1 of [yearMonth] using the week-start
     * day defined by [locale] via [WeekFields.of].
     */
    fun leadingEmptyCellCount(
        yearMonth: YearMonth,
        locale: Locale,
    ): Int = leadingEmptyCellCount(yearMonth, firstDayOfWeek(locale))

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
