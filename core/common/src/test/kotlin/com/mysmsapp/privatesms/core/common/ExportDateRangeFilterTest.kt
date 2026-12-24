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
}
