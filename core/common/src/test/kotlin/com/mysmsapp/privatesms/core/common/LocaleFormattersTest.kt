package com.mysmsapp.privatesms.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class LocaleFormattersTest {
    @Test
    fun `formatStorageSize respects active default locale dynamically`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("0 B", LocaleFormatters.formatStorageSize(0L))
            assertEquals("512 B", LocaleFormatters.formatStorageSize(512L))
            assertEquals("1.5 KB", LocaleFormatters.formatStorageSize(1_536L))
            assertEquals("1.5 MB", LocaleFormatters.formatStorageSize(1_572_864L))
            assertEquals("1.50 GB", LocaleFormatters.formatStorageSize(1_610_612_736L))

            Locale.setDefault(Locale.FRANCE)
            assertEquals("1,5 KB", LocaleFormatters.formatStorageSize(1_536L))
            assertEquals("1,5 MB", LocaleFormatters.formatStorageSize(1_572_864L))
            assertEquals("1,50 GB", LocaleFormatters.formatStorageSize(1_610_612_736L))

            Locale.setDefault(Locale.GERMANY)
            assertEquals("1,5 MB", LocaleFormatters.formatStorageSize(1_572_864L))
            assertEquals("1,50 GB", LocaleFormatters.formatStorageSize(1_610_612_736L))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `formatDate and formatLocalDate reflect runtime default locale changes`() {
        val original = Locale.getDefault()
        val utc = ZoneId.of("UTC")
        val date = LocalDate.of(2026, 2, 11)
        val epochMillis = ZonedDateTime.of(2026, 2, 11, 14, 30, 0, 0, utc).toInstant().toEpochMilli()
        try {
            Locale.setDefault(Locale.US)
            val usDate = LocaleFormatters.formatDate(epochMillis, "d MMM yyyy", utc)
            assertEquals(date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)), usDate)

            Locale.setDefault(Locale.FRANCE)
            val frDate = LocaleFormatters.formatDate(epochMillis, "d MMM yyyy", utc)
            assertEquals(date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.FRANCE)), frDate)
            assertNotEquals(usDate, frDate)

            Locale.setDefault(Locale.GERMANY)
            val deLocalDate = LocaleFormatters.formatLocalDate(date, "d MMM yyyy")
            assertEquals(date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.GERMANY)), deLocalDate)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `formatThreadDateSeparator uses localized today, yesterday, and dynamic month names`() {
        val original = Locale.getDefault()
        val utc = ZoneId.of("UTC")
        val nowMillis = ZonedDateTime.of(2026, 5, 10, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        val yesterdayMillis = ZonedDateTime.of(2026, 5, 9, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        val earlierSameYearMillis = ZonedDateTime.of(2026, 2, 14, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        val previousYearMillis = ZonedDateTime.of(2025, 2, 14, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        try {
            Locale.setDefault(Locale.FRANCE)
            assertEquals(
                "Aujourd'hui",
                LocaleFormatters.formatThreadDateSeparator(nowMillis, nowMillis, "Aujourd'hui", "Hier", utc),
            )
            assertEquals(
                "Hier",
                LocaleFormatters.formatThreadDateSeparator(yesterdayMillis, nowMillis, "Aujourd'hui", "Hier", utc),
            )
            val frSameYear =
                LocaleFormatters.formatThreadDateSeparator(
                    earlierSameYearMillis,
                    nowMillis,
                    "Aujourd'hui",
                    "Hier",
                    utc,
                )
            val frPrevYear =
                LocaleFormatters.formatThreadDateSeparator(
                    previousYearMillis,
                    nowMillis,
                    "Aujourd'hui",
                    "Hier",
                    utc,
                )
            assertEquals(
                LocalDate.of(2026, 2, 14).format(DateTimeFormatter.ofPattern("d MMM", Locale.FRANCE)),
                frSameYear,
            )
            assertTrue(frPrevYear.contains("2025"))
        } finally {
            Locale.setDefault(original)
        }
    }
}
