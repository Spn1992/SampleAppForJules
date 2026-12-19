package com.mysmsapp.privatesms.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class ScheduleTimeFormatterTest {
    @Test
    fun `formatTimeOnly formats AM and PM timestamps using system default locale and requested zone`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val utc = ZoneId.of("UTC")
            val morningMillis = ZonedDateTime.of(2026, 3, 5, 6, 0, 0, 0, utc).toInstant().toEpochMilli()
            val afternoonMillis = ZonedDateTime.of(2026, 3, 5, 18, 45, 0, 0, utc).toInstant().toEpochMilli()
            val midnightMillis = ZonedDateTime.of(2026, 3, 5, 0, 5, 0, 0, utc).toInstant().toEpochMilli()

            assertEquals("6:00 AM", ScheduleTimeFormatter.formatTimeOnly(morningMillis, utc))
            assertEquals("6:45 PM", ScheduleTimeFormatter.formatTimeOnly(afternoonMillis, utc))
            assertEquals("12:05 AM", ScheduleTimeFormatter.formatTimeOnly(midnightMillis, utc))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `formatDateTime formats month day and time across time zones`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val utc = ZoneId.of("UTC")
            val kolkata = ZoneId.of("Asia/Kolkata")
            val epochMillis = ZonedDateTime.of(2026, 11, 9, 14, 30, 0, 0, utc).toInstant().toEpochMilli()

            assertEquals("Nov 9, 2:30 PM", ScheduleTimeFormatter.formatDateTime(epochMillis, utc))
            assertEquals("Nov 9, 8:00 PM", ScheduleTimeFormatter.formatDateTime(epochMillis, kolkata))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `formatDateTime respects non-US system default locale dynamically`() {
        val originalLocale = Locale.getDefault()
        val utc = ZoneId.of("UTC")
        val epochMillis = ZonedDateTime.of(2026, 2, 11, 14, 30, 0, 0, utc).toInstant().toEpochMilli()
        try {
            Locale.setDefault(Locale.US)
            val usFormatted = ScheduleTimeFormatter.formatDateTime(epochMillis, utc)

            Locale.setDefault(Locale.FRANCE)
            val frFormatted = ScheduleTimeFormatter.formatDateTime(epochMillis, utc)
            val expectedFr =
                Instant
                    .ofEpochMilli(epochMillis)
                    .atZone(utc)
                    .format(DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.FRANCE))

            assertEquals(expectedFr, frFormatted)
            assertNotEquals(usFormatted, frFormatted)
        } finally {
            Locale.setDefault(originalLocale)
        }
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

    @Test
    fun `caches DateTimeFormatter instances per locale and isolates distinct locales`() {
        val usTime1 = ScheduleTimeFormatter.timeOnlyFormatters.forLocale(Locale.US)
        val usTime2 = ScheduleTimeFormatter.timeOnlyFormatters.forLocale(Locale.US)
        val frTime = ScheduleTimeFormatter.timeOnlyFormatters.forLocale(Locale.FRANCE)
        assertSame(usTime1, usTime2)
        assertNotSame(usTime1, frTime)

        val usDateTime1 = ScheduleTimeFormatter.dateTimeFormatters.forLocale(Locale.US)
        val usDateTime2 = ScheduleTimeFormatter.dateTimeFormatters.forLocale(Locale.US)
        val frDateTime = ScheduleTimeFormatter.dateTimeFormatters.forLocale(Locale.FRANCE)
        assertSame(usDateTime1, usDateTime2)
        assertNotSame(usDateTime1, frDateTime)
    }
}
