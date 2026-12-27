package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId

class WeeklyTimeWindowTest {
    private val utc: ZoneId = ZoneId.of("UTC")

    private fun epochUtc(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, minute)
            .atZone(utc)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `same-day window evaluates inclusive start, exclusive end, and active weekdays`() {
        // 2026-06-01 is Monday, 2026-06-02 is Tuesday.
        val window =
            WeeklyTimeWindow(
                startMinutesOfDay = 9 * 60,
                endMinutesOfDay = 17 * 60,
                activeDays = setOf(DayOfWeek.MONDAY),
            )

        assertFalse(window.crossesMidnight)
        assertEquals(9 * 60, window.normalizedStartMinutes)
        assertEquals(17 * 60, window.normalizedEndMinutes)

        assertFalse(window.isActiveAt(epochUtc(2026, 6, 1, 8, 59), utc))
        assertTrue(window.isActiveAt(epochUtc(2026, 6, 1, 9, 0), utc))
        assertTrue(window.isActiveAt(epochUtc(2026, 6, 1, 13, 30), utc))
        assertTrue(window.isActiveAt(epochUtc(2026, 6, 1, 16, 59), utc))
        assertFalse(window.isActiveAt(epochUtc(2026, 6, 1, 17, 0), utc))
        assertFalse(window.isActiveAt(epochUtc(2026, 6, 2, 12, 0), utc))
    }

    @Test
    fun `midnight rollover attributes post-midnight segment to preceding weekday including Sunday to Monday`() {
        // 2026-06-01 is Monday, 2026-06-02 is Tuesday, 2026-06-03 is Wednesday, 2026-06-07 is Sunday, 2026-06-08 is Monday.
        val mondayWindow =
            WeeklyTimeWindow(
                startMinutesOfDay = 22 * 60,
                endMinutesOfDay = 7 * 60,
                activeDays = setOf(DayOfWeek.MONDAY),
            )

        assertTrue(mondayWindow.crossesMidnight)
        assertFalse(mondayWindow.isActiveAt(epochUtc(2026, 6, 1, 21, 59), utc))
        assertTrue(mondayWindow.isActiveAt(epochUtc(2026, 6, 1, 22, 0), utc))
        assertTrue(mondayWindow.isActiveAt(epochUtc(2026, 6, 2, 0, 0), utc))
        assertTrue(mondayWindow.isActiveAt(epochUtc(2026, 6, 2, 6, 59), utc))
        assertFalse(mondayWindow.isActiveAt(epochUtc(2026, 6, 2, 7, 0), utc))
        assertFalse(mondayWindow.isActiveAt(epochUtc(2026, 6, 2, 22, 30), utc))
        assertFalse(mondayWindow.isActiveAt(epochUtc(2026, 6, 3, 2, 0), utc))

        val sundayWindow =
            WeeklyTimeWindow(
                startMinutesOfDay = 23 * 60,
                endMinutesOfDay = 6 * 60,
                activeDays = setOf(DayOfWeek.SUNDAY),
            )
        assertTrue(sundayWindow.isActiveAt(epochUtc(2026, 6, 7, 23, 30), utc))
        assertTrue(sundayWindow.isActiveAt(epochUtc(2026, 6, 8, 5, 59), utc))
        assertFalse(sundayWindow.isActiveAt(epochUtc(2026, 6, 8, 6, 0), utc))
    }

    @Test
    fun `equal start and end minutes represent a full 24-hour window on active days only`() {
        // 2026-06-01 is Monday, 2026-06-02 is Tuesday.
        val fullDayWindow =
            WeeklyTimeWindow(
                startMinutesOfDay = 8 * 60,
                endMinutesOfDay = 8 * 60,
                activeDays = setOf(DayOfWeek.MONDAY),
            )

        assertFalse(fullDayWindow.crossesMidnight)
        assertTrue(fullDayWindow.isActiveAt(epochUtc(2026, 6, 1, 0, 0), utc))
        assertTrue(fullDayWindow.isActiveAt(epochUtc(2026, 6, 1, 8, 0), utc))
        assertTrue(fullDayWindow.isActiveAt(epochUtc(2026, 6, 1, 23, 59), utc))
        assertFalse(fullDayWindow.isActiveAt(epochUtc(2026, 6, 2, 0, 0), utc))
        assertFalse(fullDayWindow.isActiveAt(epochUtc(2026, 6, 2, 12, 0), utc))

        val emptyDaysWindow = fullDayWindow.copy(activeDays = emptySet())
        assertFalse(emptyDaysWindow.isActiveAt(epochUtc(2026, 6, 1, 12, 0), utc))
    }

    @Test
    fun `normalizeMinutesOfDay wraps negative and overflow minutes into 0 until 1440`() {
        assertEquals(0, WeeklyTimeWindow.normalizeMinutesOfDay(0))
        assertEquals(0, WeeklyTimeWindow.normalizeMinutesOfDay(WeeklyTimeWindow.MINUTES_PER_DAY))
        assertEquals(0, WeeklyTimeWindow.normalizeMinutesOfDay(-WeeklyTimeWindow.MINUTES_PER_DAY))
        assertEquals(1439, WeeklyTimeWindow.normalizeMinutesOfDay(-1))
        assertEquals(1380, WeeklyTimeWindow.normalizeMinutesOfDay(-60))
        assertEquals(1380, WeeklyTimeWindow.normalizeMinutesOfDay(-60 - WeeklyTimeWindow.MINUTES_PER_DAY))
        assertEquals(90, WeeklyTimeWindow.normalizeMinutesOfDay(WeeklyTimeWindow.MINUTES_PER_DAY + 90))

        // -120 normalizes to 22:00 (1320), 1440 + 420 normalizes to 07:00 (420).
        val wrappedWindow =
            WeeklyTimeWindow(
                startMinutesOfDay = -120,
                endMinutesOfDay = WeeklyTimeWindow.MINUTES_PER_DAY + 7 * 60,
                activeDays = setOf(DayOfWeek.MONDAY),
            )
        assertEquals(22 * 60, wrappedWindow.normalizedStartMinutes)
        assertEquals(7 * 60, wrappedWindow.normalizedEndMinutes)
        assertTrue(wrappedWindow.crossesMidnight)
        assertTrue(wrappedWindow.isActiveAt(epochUtc(2026, 6, 1, 22, 0), utc))
        assertTrue(wrappedWindow.isActiveAt(epochUtc(2026, 6, 2, 6, 30), utc))
        assertFalse(wrappedWindow.isActiveAt(epochUtc(2026, 6, 2, 7, 0), utc))
    }

    @Test
    fun `serializeDays and parseDays round-trip canonically and honor null defaults`() {
        val unsorted = setOf(DayOfWeek.FRIDAY, DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY)
        val serialized = WeeklyTimeWindow.serializeDays(unsorted)
        assertEquals("MONDAY,WEDNESDAY,FRIDAY", serialized)
        assertEquals(unsorted, WeeklyTimeWindow.parseDays(serialized))

        assertEquals("", WeeklyTimeWindow.serializeDays(emptySet()))
        assertEquals(emptySet<DayOfWeek>(), WeeklyTimeWindow.parseDays(""))
        assertEquals(emptySet<DayOfWeek>(), WeeklyTimeWindow.parseDays("   ", defaultWhenNull = DayOfWeek.entries.toSet()))

        assertEquals(emptySet<DayOfWeek>(), WeeklyTimeWindow.parseDays(null))
        assertEquals(
            DayOfWeek.entries.toSet(),
            WeeklyTimeWindow.parseDays(null, defaultWhenNull = DayOfWeek.entries.toSet()),
        )

        assertEquals(
            setOf(DayOfWeek.TUESDAY, DayOfWeek.SUNDAY),
            WeeklyTimeWindow.parseDays(" tuesday , INVALID , , sunday "),
        )
    }
}
