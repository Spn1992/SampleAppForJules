package com.mysmsapp.privatesms.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

class ExportDateRangeFilterTest {
    @Test
    fun `allMessages matches any timestamp and reports unfiltered`() {
        val filter = ExportDateRangeFilter.allMessages()
        assertTrue(filter.isUnfiltered)
        assertEquals(ExportDateRangePreset.ALL_MESSAGES, filter.preset)
        assertNull(filter.startEpochMs)
        assertNull(filter.endEpochMs)
        assertNull(filter.formatSummaryLabel())
        assertTrue(filter.matches(0L))
        assertTrue(filter.matches(1_765_000_000_000L))
    }

    @Test
    fun `preset helpers compute expected inclusive lower bounds`() {
        val now = 1_770_000_000_000L

        val last30 = ExportDateRangeFilter.last30Days(now)
        assertEquals(ExportDateRangePreset.LAST_30_DAYS, last30.preset)
        assertEquals(now - ExportDateRangeFilter.DAYS_30_MS, last30.startEpochMs)
        assertNull(last30.endEpochMs)
        assertTrue(last30.matches(now - ExportDateRangeFilter.DAYS_30_MS))
        assertFalse(last30.matches(now - ExportDateRangeFilter.DAYS_30_MS - 1L))
        assertTrue(last30.matches(now + 60_000L))

        val last90 = ExportDateRangeFilter.last90Days(now)
        assertEquals(now - ExportDateRangeFilter.DAYS_90_MS, last90.startEpochMs)
        assertTrue(last90.matches(now - ExportDateRangeFilter.DAYS_90_MS))
        assertFalse(last90.matches(now - ExportDateRangeFilter.DAYS_90_MS - 1L))

        val lastYear = ExportDateRangeFilter.lastYear(now)
        assertEquals(now - ExportDateRangeFilter.DAYS_365_MS, lastYear.startEpochMs)
        assertTrue(lastYear.matches(now - ExportDateRangeFilter.DAYS_365_MS))
        assertFalse(lastYear.matches(now - ExportDateRangeFilter.DAYS_365_MS - 1L))
    }

    @Test
    fun `custom range matches inclusive start and end boundaries and normalizes inverted bounds`() {
        val start = 1_765_000_000_000L
        val end = 1_766_000_000_000L

        val filter = ExportDateRangeFilter.custom(start, end)
        assertEquals(ExportDateRangePreset.CUSTOM, filter.preset)
        assertFalse(filter.isUnfiltered)
        assertFalse(filter.matches(start - 1L))
        assertTrue(filter.matches(start))
        assertTrue(filter.matches((start + end) / 2L))
        assertTrue(filter.matches(end))
        assertFalse(filter.matches(end + 1L))

        val inverted = ExportDateRangeFilter.custom(startEpochMs = end, endEpochMs = start)
        assertEquals(start, inverted.startEpochMs)
        assertEquals(end, inverted.endEpochMs)
        assertTrue(inverted.matches(start))
        assertTrue(inverted.matches(end))
        assertFalse(inverted.matches(start - 1L))
        assertFalse(inverted.matches(end + 1L))
    }

    @Test
    fun `utc day boundary helpers normalize start and end of day cleanly`() {
        val midDay =
            LocalDate
                .of(2026, 3, 15)
                .atTime(14, 30, 0)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()

        val startOfDay = ExportDateRangeFilter.normalizeToUtcStartOfDay(midDay)
        val endOfDay = ExportDateRangeFilter.toUtcEndOfDay(midDay)

        assertEquals(
            LocalDate
                .of(2026, 3, 15)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli(),
            startOfDay,
        )
        assertEquals(
            LocalDate
                .of(2026, 3, 16)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli() - 1L,
            endOfDay,
        )
        assertEquals("Mar 15, 2026", ExportDateRangeFilter.formatUtcDate(midDay, Locale.US))
    }

    @Test
    fun `utcDateFormatter caches instances per locale and formats identically across locales`() {
        val sampleEpochMs =
            LocalDate
                .of(2026, 3, 15)
                .atTime(14, 30, 0)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()

        assertSame(
            ExportDateRangeFilter.utcDateFormatter(Locale.US),
            ExportDateRangeFilter.utcDateFormatter(Locale.US),
        )
        assertSame(
            ExportDateRangeFilter.utcDateFormatter(Locale.FRANCE),
            ExportDateRangeFilter.utcDateFormatter(Locale.FRANCE),
        )
        assertNotSame(
            ExportDateRangeFilter.utcDateFormatter(Locale.US),
            ExportDateRangeFilter.utcDateFormatter(Locale.FRANCE),
        )

        val expectedDate = Instant.ofEpochMilli(sampleEpochMs).atZone(ZoneOffset.UTC).toLocalDate()
        for (locale in listOf(Locale.US, Locale.FRANCE, Locale.GERMANY)) {
            val expected = expectedDate.format(DateTimeFormatter.ofPattern("MMM d, yyyy", locale))
            assertEquals(expected, ExportDateRangeFilter.formatUtcDate(sampleEpochMs, locale))
        }
    }

    @Test
    fun `pickerDayToLocalStartOfDay and pickerDayToLocalEndOfDay respect positive and negative timezone offsets`() {
        val pickerMar15Utc =
            LocalDate
                .of(2026, 3, 15)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()

        val kolkata = ZoneId.of("Asia/Kolkata")
        val kolkataStart = ExportDateRangeFilter.pickerDayToLocalStartOfDay(pickerMar15Utc, kolkata)
        val kolkataEnd = ExportDateRangeFilter.pickerDayToLocalEndOfDay(pickerMar15Utc, kolkata)
        assertEquals(
            LocalDate
                .of(2026, 3, 15)
                .atStartOfDay(kolkata)
                .toInstant()
                .toEpochMilli(),
            kolkataStart,
        )
        assertEquals(
            LocalDate
                .of(2026, 3, 16)
                .atStartOfDay(kolkata)
                .toInstant()
                .toEpochMilli() - 1L,
            kolkataEnd,
        )
        val kolkataFilter = ExportDateRangeFilter.custom(kolkataStart, kolkataEnd)
        assertTrue(kolkataFilter.matches(kolkataStart))
        assertTrue(kolkataFilter.matches(kolkataEnd))
        assertFalse(kolkataFilter.matches(kolkataStart - 1L))
        assertFalse(kolkataFilter.matches(kolkataEnd + 1L))

        val losAngeles = ZoneId.of("America/Los_Angeles")
        val laStart = ExportDateRangeFilter.pickerDayToLocalStartOfDay(pickerMar15Utc, losAngeles)
        val laEnd = ExportDateRangeFilter.pickerDayToLocalEndOfDay(pickerMar15Utc, losAngeles)
        assertEquals(
            LocalDate
                .of(2026, 3, 15)
                .atStartOfDay(losAngeles)
                .toInstant()
                .toEpochMilli(),
            laStart,
        )
        assertEquals(
            LocalDate
                .of(2026, 3, 16)
                .atStartOfDay(losAngeles)
                .toInstant()
                .toEpochMilli() - 1L,
            laEnd,
        )
        assertEquals(24L * 60L * 60L * 1000L, laEnd - laStart + 1L)
    }

    @Test
    fun `pickerDayToLocalEndOfDay handles 23-hour spring-forward and 25-hour fall-back DST days`() {
        val losAngeles = ZoneId.of("America/Los_Angeles")

        val springForwardPickerUtc =
            LocalDate
                .of(2026, 3, 8)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        val springStart = ExportDateRangeFilter.pickerDayToLocalStartOfDay(springForwardPickerUtc, losAngeles)
        val springEnd = ExportDateRangeFilter.pickerDayToLocalEndOfDay(springForwardPickerUtc, losAngeles)
        assertEquals(23L * 60L * 60L * 1000L, springEnd - springStart + 1L)

        val fallBackPickerUtc =
            LocalDate
                .of(2026, 11, 1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        val fallStart = ExportDateRangeFilter.pickerDayToLocalStartOfDay(fallBackPickerUtc, losAngeles)
        val fallEnd = ExportDateRangeFilter.pickerDayToLocalEndOfDay(fallBackPickerUtc, losAngeles)
        assertEquals(25L * 60L * 60L * 1000L, fallEnd - fallStart + 1L)
    }

    @Test
    fun `formatDate and formatSummaryLabel format bounds in the requested zoneId`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val pickerMar15Utc =
            LocalDate
                .of(2026, 3, 15)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        val kolkataStart = ExportDateRangeFilter.pickerDayToLocalStartOfDay(pickerMar15Utc, kolkata)
        val kolkataEnd = ExportDateRangeFilter.pickerDayToLocalEndOfDay(pickerMar15Utc, kolkata)

        // kolkataStart is 2026-03-14T18:30:00Z in UTC, so UTC formatting would wrongly show Mar 14, 2026.
        assertEquals("Mar 14, 2026", ExportDateRangeFilter.formatUtcDate(kolkataStart, Locale.US))
        assertEquals("Mar 15, 2026", ExportDateRangeFilter.formatDate(kolkataStart, Locale.US, kolkata))

        val filter = ExportDateRangeFilter.custom(kolkataStart, kolkataEnd)
        assertEquals(
            "Mar 15, 2026 – Mar 15, 2026",
            filter.formatSummaryLabel(locale = Locale.US, zoneId = kolkata),
        )

        val losAngeles = ZoneId.of("America/Los_Angeles")
        val laStart = ExportDateRangeFilter.pickerDayToLocalStartOfDay(pickerMar15Utc, losAngeles)
        val laEnd = ExportDateRangeFilter.pickerDayToLocalEndOfDay(pickerMar15Utc, losAngeles)
        // laEnd is 2026-03-16T06:59:59.999Z in UTC, so UTC formatting would wrongly show Mar 16, 2026.
        assertEquals("Mar 16, 2026", ExportDateRangeFilter.formatUtcDate(laEnd, Locale.US))
        assertEquals("Mar 15, 2026", ExportDateRangeFilter.formatDate(laEnd, Locale.US, losAngeles))
        assertEquals(
            "Mar 15, 2026 – Mar 15, 2026",
            ExportDateRangeFilter.custom(laStart, laEnd).formatSummaryLabel(locale = Locale.US, zoneId = losAngeles),
        )
    }
}
