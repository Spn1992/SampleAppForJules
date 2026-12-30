package com.mysmsapp.privatesms.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

class CalendarGridMathTest {
    @Test
    fun sundayFirstWeekdays_hasSevenDaysStartingSundayThroughSaturday() {
        assertEquals(7, CalendarGridMath.DAYS_PER_WEEK)
        assertEquals(
            listOf(
                DayOfWeek.SUNDAY,
                DayOfWeek.MONDAY,
                DayOfWeek.TUESDAY,
                DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY,
                DayOfWeek.FRIDAY,
                DayOfWeek.SATURDAY,
            ),
            CalendarGridMath.SUNDAY_FIRST_WEEKDAYS,
        )
    }

    @Test
    fun localDateOf_respectsTimezoneBoundaries() {
        // 2026-03-31T19:00:00Z is Mar 31 in UTC, Apr 1 in Asia/Kolkata (+05:30), Mar 31 in America/Los_Angeles (-07:00)
        val epochMillis = Instant.parse("2026-03-31T19:00:00Z").toEpochMilli()

        assertEquals(
            LocalDate.of(2026, 3, 31),
            CalendarGridMath.localDateOf(epochMillis, ZoneId.of("UTC")),
        )
        assertEquals(
            LocalDate.of(2026, 4, 1),
            CalendarGridMath.localDateOf(epochMillis, ZoneId.of("Asia/Kolkata")),
        )
        assertEquals(
            LocalDate.of(2026, 3, 31),
            CalendarGridMath.localDateOf(epochMillis, ZoneId.of("America/Los_Angeles")),
        )
    }

    @Test
    fun localDateOf_handlesLeapDayAndMonthRollover() {
        val leapDayUtcMillis = Instant.parse("2024-02-29T23:30:00Z").toEpochMilli()

        assertEquals(
            LocalDate.of(2024, 2, 29),
            CalendarGridMath.localDateOf(leapDayUtcMillis, ZoneId.of("UTC")),
        )
        assertEquals(
            LocalDate.of(2024, 3, 1),
            CalendarGridMath.localDateOf(leapDayUtcMillis, ZoneId.of("Asia/Kolkata")),
        )
    }

    @Test
    fun leadingEmptyCellCount_coversSundayThroughSaturday() {
        // 2026-02-01 is Sunday -> 0
        assertEquals(0, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 2)))
        // 2026-06-01 is Monday -> 1
        assertEquals(1, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 6)))
        // 2026-09-01 is Tuesday -> 2
        assertEquals(2, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 9)))
        // 2026-04-01 is Wednesday -> 3
        assertEquals(3, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 4)))
        // 2026-01-01 is Thursday -> 4
        assertEquals(4, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 1)))
        // 2026-05-01 is Friday -> 5
        assertEquals(5, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 5)))
        // 2026-08-01 is Saturday -> 6
        assertEquals(6, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 8)))
    }

    @Test
    fun leadingEmptyCellCount_handlesLeapYearFebruary() {
        // 2024-02-01 is Thursday -> 4, length 29 -> 5 rows
        val leapFeb = YearMonth.of(2024, 2)
        val leading = CalendarGridMath.leadingEmptyCellCount(leapFeb)
        assertEquals(4, leading)
        assertEquals(5, CalendarGridMath.weekRowCount(leading, leapFeb.lengthOfMonth()))
    }

    @Test
    fun weekRowCount_computesFourFiveSixAndZeroRows() {
        // Non-leap Feb starting Sunday (2026-02): 0 + 28 = 28 -> 4 rows
        assertEquals(4, CalendarGridMath.weekRowCount(leadingEmptyCellCount = 0, dayCount = 28))
        // Leap Feb starting Sunday: 0 + 29 = 29 -> 5 rows
        assertEquals(5, CalendarGridMath.weekRowCount(leadingEmptyCellCount = 0, dayCount = 29))
        // 31-day month starting Friday (2026-05): 5 + 31 = 36 -> 6 rows
        assertEquals(6, CalendarGridMath.weekRowCount(leadingEmptyCellCount = 5, dayCount = 31))
        // 31-day month starting Saturday (2026-08): 6 + 31 = 37 -> 6 rows
        assertEquals(6, CalendarGridMath.weekRowCount(leadingEmptyCellCount = 6, dayCount = 31))
        // Empty grid -> 0 rows
        assertEquals(0, CalendarGridMath.weekRowCount(leadingEmptyCellCount = 0, dayCount = 0))
    }

    @Test
    fun weekRowCount_rejectsNegativeInputs() {
        assertThrows(IllegalArgumentException::class.java) {
            CalendarGridMath.weekRowCount(leadingEmptyCellCount = -1, dayCount = 30)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CalendarGridMath.weekRowCount(leadingEmptyCellCount = 0, dayCount = -1)
        }
    }

    @Test
    fun firstDayOfWeek_andWeekdaysFor_matchSundayFirstAndMondayFirstLocales() {
        assertEquals(DayOfWeek.SUNDAY, CalendarGridMath.firstDayOfWeek(Locale.US))
        assertEquals(CalendarGridMath.SUNDAY_FIRST_WEEKDAYS, CalendarGridMath.weekdaysFor(Locale.US))

        val expectedMondayFirst =
            listOf(
                DayOfWeek.MONDAY,
                DayOfWeek.TUESDAY,
                DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY,
                DayOfWeek.FRIDAY,
                DayOfWeek.SATURDAY,
                DayOfWeek.SUNDAY,
            )
        assertEquals(DayOfWeek.MONDAY, CalendarGridMath.firstDayOfWeek(Locale.UK))
        assertEquals(expectedMondayFirst, CalendarGridMath.weekdaysFor(Locale.UK))
        assertEquals(DayOfWeek.MONDAY, CalendarGridMath.firstDayOfWeek(Locale.FRANCE))
        assertEquals(expectedMondayFirst, CalendarGridMath.weekdaysFor(Locale.FRANCE))

        assertEquals(
            listOf(
                DayOfWeek.SATURDAY,
                DayOfWeek.SUNDAY,
                DayOfWeek.MONDAY,
                DayOfWeek.TUESDAY,
                DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY,
                DayOfWeek.FRIDAY,
            ),
            CalendarGridMath.weekdaysFor(DayOfWeek.SATURDAY),
        )
    }

    @Test
    fun leadingEmptyCellCount_withLocale_alignsSundayFirstMondayFirstAndSaturdayFirst() {
        // 2026-02-01 is Sunday: 0 for Sunday-first (en-US), 6 for Monday-first (en-GB / fr-FR), 1 for Saturday-first
        assertEquals(0, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 2), Locale.US))
        assertEquals(6, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 2), Locale.UK))
        assertEquals(6, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 2), Locale.FRANCE))
        assertEquals(1, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 2), DayOfWeek.SATURDAY))

        // 2026-06-01 is Monday: 1 for Sunday-first (en-US), 0 for Monday-first (en-GB / fr-FR)
        assertEquals(1, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 6), Locale.US))
        assertEquals(0, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 6), Locale.UK))
        assertEquals(0, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 6), Locale.FRANCE))

        // 2026-05-01 is Friday: 5 for Sunday-first (en-US), 4 for Monday-first (en-GB / fr-FR)
        assertEquals(5, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 5), Locale.US))
        assertEquals(4, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 5), Locale.UK))
        assertEquals(4, CalendarGridMath.leadingEmptyCellCount(YearMonth.of(2026, 5), Locale.FRANCE))
    }
}
