package com.mysmsapp.privatesms.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduleTimeFormatterTest {
    @Test
    fun `formatTimeOnly formats AM and PM timestamps using US locale and requested zone`() {
        val utc = ZoneId.of("UTC")
        val morningMillis = ZonedDateTime.of(2026, 3, 5, 6, 0, 0, 0, utc).toInstant().toEpochMilli()
        val afternoonMillis = ZonedDateTime.of(2026, 3, 5, 18, 45, 0, 0, utc).toInstant().toEpochMilli()
        val midnightMillis = ZonedDateTime.of(2026, 3, 5, 0, 5, 0, 0, utc).toInstant().toEpochMilli()

        assertEquals("6:00 AM", ScheduleTimeFormatter.formatTimeOnly(morningMillis, utc))
        assertEquals("6:45 PM", ScheduleTimeFormatter.formatTimeOnly(afternoonMillis, utc))
        assertEquals("12:05 AM", ScheduleTimeFormatter.formatTimeOnly(midnightMillis, utc))
    }

    @Test
    fun `formatDateTime formats month day and time across time zones`() {
        val utc = ZoneId.of("UTC")
        val kolkata = ZoneId.of("Asia/Kolkata")
        val epochMillis = ZonedDateTime.of(2026, 11, 9, 14, 30, 0, 0, utc).toInstant().toEpochMilli()

        assertEquals("Nov 9, 2:30 PM", ScheduleTimeFormatter.formatDateTime(epochMillis, utc))
        assertEquals("Nov 9, 8:00 PM", ScheduleTimeFormatter.formatDateTime(epochMillis, kolkata))
    }

    @Test
    fun `default zone overload matches explicit systemDefault zone`() {
        val epochMillis = 1_765_000_000_000L
        val systemZone = ZoneId.systemDefault()

        assertEquals(
            ScheduleTimeFormatter.formatTimeOnly(epochMillis, systemZone),
            ScheduleTimeFormatter.formatTimeOnly(epochMillis),
        )
        assertEquals(
            ScheduleTimeFormatter.formatDateTime(epochMillis, systemZone),
            ScheduleTimeFormatter.formatDateTime(epochMillis),
        )
    }
}
