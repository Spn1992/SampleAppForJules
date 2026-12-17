package com.mysmsapp.privatesms.feature.search

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class FormatSearchTimestampTest {
    private val utc: ZoneId = ZoneId.of("UTC")
    private val kolkata: ZoneId = ZoneId.of("Asia/Kolkata")

    @Test
    fun `zero and negative timestamps return empty string`() {
        val nowMillis = Instant.parse("2026-06-15T12:00:00Z").toEpochMilli()

        assertEquals("", formatSearchTimestamp(timestampMillis = 0L, nowMillis = nowMillis, zoneId = utc))
        assertEquals("", formatSearchTimestamp(timestampMillis = -1L, nowMillis = nowMillis, zoneId = utc))
        assertEquals("", formatSearchTimestamp(timestampMillis = -86_400_000L, nowMillis = nowMillis, zoneId = utc))
    }

    @Test
    fun `same day timestamps format with non zero padded hour and am pm`() {
        val nowMillis = Instant.parse("2026-06-15T18:00:00Z").toEpochMilli()

        assertEquals(
            "12:00 AM",
            formatSearchTimestamp(
                timestampMillis = Instant.parse("2026-06-15T00:00:00Z").toEpochMilli(),
                nowMillis = nowMillis,
                zoneId = utc,
            ),
        )
        assertEquals(
            "9:05 AM",
            formatSearchTimestamp(
                timestampMillis = Instant.parse("2026-06-15T09:05:00Z").toEpochMilli(),
                nowMillis = nowMillis,
                zoneId = utc,
            ),
        )
        assertEquals(
            "12:30 PM",
            formatSearchTimestamp(
                timestampMillis = Instant.parse("2026-06-15T12:30:00Z").toEpochMilli(),
                nowMillis = nowMillis,
                zoneId = utc,
            ),
        )
        assertEquals(
            "11:59 PM",
            formatSearchTimestamp(
                timestampMillis = Instant.parse("2026-06-15T23:59:00Z").toEpochMilli(),
                nowMillis = nowMillis,
                zoneId = utc,
            ),
        )
    }

    @Test
    fun `cross day timestamps in fixed time zone format as month and day`() {
        val nowMillis = Instant.parse("2026-06-16T00:01:00Z").toEpochMilli()
        val previousDayMillis = Instant.parse("2026-06-15T23:59:00Z").toEpochMilli()

        assertEquals(
            "Jun 15",
            formatSearchTimestamp(
                timestampMillis = previousDayMillis,
                nowMillis = nowMillis,
                zoneId = utc,
            ),
        )
    }

    @Test
    fun `time zone offset determines same day versus cross day boundary`() {
        // 18:00Z is 23:30 IST (Jun 15); 18:45Z is 00:15 IST (Jun 16)
        val messageMillis = Instant.parse("2026-06-15T18:00:00Z").toEpochMilli()
        val nowMillis = Instant.parse("2026-06-15T18:45:00Z").toEpochMilli()

        assertEquals(
            "6:00 PM",
            formatSearchTimestamp(
                timestampMillis = messageMillis,
                nowMillis = nowMillis,
                zoneId = utc,
            ),
        )
        assertEquals(
            "Jun 15",
            formatSearchTimestamp(
                timestampMillis = messageMillis,
                nowMillis = nowMillis,
                zoneId = kolkata,
            ),
        )
    }

    @Test
    fun `year rollover formats previous year timestamp as month and day`() {
        val dec31Millis = Instant.parse("2025-12-31T23:59:00Z").toEpochMilli()
        val jan1Millis = Instant.parse("2026-01-01T00:01:00Z").toEpochMilli()

        assertEquals(
            "Dec 31",
            formatSearchTimestamp(
                timestampMillis = dec31Millis,
                nowMillis = jan1Millis,
                zoneId = utc,
            ),
        )
    }

    @Test
    fun `same calendar day in different year formats as month and day`() {
        val previousYearMillis = Instant.parse("2025-06-15T09:05:00Z").toEpochMilli()
        val currentYearMillis = Instant.parse("2026-06-15T09:05:00Z").toEpochMilli()

        assertEquals(
            "Jun 15",
            formatSearchTimestamp(
                timestampMillis = previousYearMillis,
                nowMillis = currentYearMillis,
                zoneId = utc,
            ),
        )
    }
}
