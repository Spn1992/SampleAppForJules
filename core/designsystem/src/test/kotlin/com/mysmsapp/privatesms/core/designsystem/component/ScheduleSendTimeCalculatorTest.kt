package com.mysmsapp.privatesms.core.designsystem.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class ScheduleSendTimeCalculatorTest {
    @Test
    fun `formatDateTime, formatTimeOnly, and formatDateOnly match exact patterns across locales`() {
        val utc = ZoneId.of("UTC")
        val newYork = ZoneId.of("America/New_York")
        val epochMillis = ZonedDateTime.of(2026, 2, 11, 18, 30, 0, 0, utc).toInstant().toEpochMilli()
        val locales = listOf(Locale.US, Locale.FRANCE, Locale.JAPAN)

        for (zoneId in listOf(utc, newYork)) {
            val zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
            for (locale in locales) {
                assertEquals(
                    zoned.format(DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", locale)),
                    ScheduleSendTimeCalculator.formatDateTime(epochMillis, zoneId, locale),
                )
                assertEquals(
                    zoned.format(DateTimeFormatter.ofPattern("h:mm a", locale)),
                    ScheduleSendTimeCalculator.formatTimeOnly(epochMillis, zoneId, locale),
                )
                assertEquals(
                    zoned.format(DateTimeFormatter.ofPattern("MMM d, yyyy", locale)),
                    ScheduleSendTimeCalculator.formatDateOnly(epochMillis, zoneId, locale),
                )
            }
        }
    }

    @Test
    fun `cached formatters reuse the same instance per Locale and isolate distinct locales`() {
        val usDateTimeFirst = ScheduleSendTimeCalculator.dateTimeFormatter(Locale.US)
        val usDateTimeSecond = ScheduleSendTimeCalculator.dateTimeFormatter(Locale.US)
        val frDateTime = ScheduleSendTimeCalculator.dateTimeFormatter(Locale.FRANCE)
        assertSame(usDateTimeFirst, usDateTimeSecond)
        assertNotSame(usDateTimeFirst, frDateTime)

        val usTimeFirst = ScheduleSendTimeCalculator.timeOnlyFormatter(Locale.US)
        val usTimeSecond = ScheduleSendTimeCalculator.timeOnlyFormatter(Locale.US)
        val ukTime = ScheduleSendTimeCalculator.timeOnlyFormatter(Locale.UK)
        assertSame(usTimeFirst, usTimeSecond)
        assertNotSame(usTimeFirst, ukTime)

        val usDateFirst = ScheduleSendTimeCalculator.dateOnlyFormatter(Locale.US)
        val usDateSecond = ScheduleSendTimeCalculator.dateOnlyFormatter(Locale.US)
        val frDate = ScheduleSendTimeCalculator.dateOnlyFormatter(Locale.FRANCE)
        assertSame(usDateFirst, usDateSecond)
        assertNotSame(usDateFirst, frDate)
    }

    @Test
    fun `defaulted locale parameters dynamically follow Locale setDefault switches`() {
        val originalLocale = Locale.getDefault()
        val utc = ZoneId.of("UTC")
        val epochMillis = ZonedDateTime.of(2026, 2, 11, 18, 30, 0, 0, utc).toInstant().toEpochMilli()
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(utc)

        try {
            Locale.setDefault(Locale.US)
            val usDateTime = ScheduleSendTimeCalculator.formatDateTime(epochMillis, utc)
            val usTimeOnly = ScheduleSendTimeCalculator.formatTimeOnly(epochMillis, utc)
            val usDateOnly = ScheduleSendTimeCalculator.formatDateOnly(epochMillis, utc)

            assertEquals(zoned.format(DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.US)), usDateTime)
            assertEquals(zoned.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US)), usTimeOnly)
            assertEquals(zoned.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)), usDateOnly)

            Locale.setDefault(Locale.FRANCE)
            val frDateTime = ScheduleSendTimeCalculator.formatDateTime(epochMillis, utc)
            val frTimeOnly = ScheduleSendTimeCalculator.formatTimeOnly(epochMillis, utc)
            val frDateOnly = ScheduleSendTimeCalculator.formatDateOnly(epochMillis, utc)

            assertEquals(zoned.format(DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.FRANCE)), frDateTime)
            assertEquals(zoned.format(DateTimeFormatter.ofPattern("h:mm a", Locale.FRANCE)), frTimeOnly)
            assertEquals(zoned.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.FRANCE)), frDateOnly)

            assertNotEquals(usDateTime, frDateTime)
            assertNotEquals(usDateOnly, frDateOnly)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
