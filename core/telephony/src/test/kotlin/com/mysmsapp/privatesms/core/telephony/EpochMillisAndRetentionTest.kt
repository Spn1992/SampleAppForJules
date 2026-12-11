package com.mysmsapp.privatesms.core.telephony

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EpochMillisAndRetentionTest {
    @Test
    fun `fromMmsProvider multiplies positive epoch seconds below 10_000_000_000L by 1000L`() {
        val mmsSeconds = 1_796_485_331L
        val normalized = EpochMillis.fromMmsProvider(mmsSeconds)

        assertEquals(1_796_485_331_000L, normalized.value)
        assertEquals(mmsSeconds, normalized.toMmsProviderSeconds())
        assertTrue(normalized.isPresent)
    }

    @Test
    fun `fromMmsProvider enforces exact 10_000_000_000L guard and preserves zero or negative sentinels`() {
        assertEquals(0L, EpochMillis.fromMmsProvider(0L).value)
        assertFalse(EpochMillis.fromMmsProvider(0L).isPresent)
        assertEquals(-1L, EpochMillis.fromMmsProvider(-1L).value)
        assertEquals(1_000L, EpochMillis.fromMmsProvider(1L).value)

        // Highest value treated as epoch seconds (2286-11-20T17:46:39Z)
        assertEquals(
            9_999_999_999_000L,
            EpochMillis.fromMmsProvider(9_999_999_999L).value,
        )

        // Values >= 10_000_000_000L (legacy/OEM millisecond rows) skip * 1000L
        assertEquals(
            10_000_000_000L,
            EpochMillis.fromMmsProvider(10_000_000_000L).value,
        )
        assertEquals(
            1_796_485_331_456L,
            EpochMillis.fromMmsProvider(1_796_485_331_456L).value,
        )
    }

    @Test
    fun `toMmsProviderSeconds divides EpochMillis by 1000L matching MmsProvider`() {
        assertEquals(1_796_485_331L, EpochMillis(1_796_485_331_456L).toMmsProviderSeconds())
        assertEquals(1_796_485_331L, EpochMillis(1_796_485_331_999L).toMmsProviderSeconds())
        assertEquals(0L, EpochMillis.ZERO.toMmsProviderSeconds())
    }

    @Test
    fun `fromSmsProvider preserves exact millisecond timestamps`() {
        val rawSmsMillis = 1_796_485_331_456L
        assertEquals(rawSmsMillis, EpochMillis.fromSmsProvider(rawSmsMillis).value)
    }

    @Test
    fun `retention cutoff prevents 56_87-year age miscalculation on fresh MMS rows`() {
        val now = EpochMillis(1_796_485_331_000L) // 2026-12-05T15:42:11Z
        val freshMmsNormalized = EpochMillis.fromMmsProvider(1_796_485_031L) // 5 minutes earlier
        val expiredMmsNormalized = EpochMillis.fromMmsProvider(1_793_800_000L) // ~31 days earlier
        val starredOldMms = EpochMillis.fromMmsProvider(1_760_000_000L) // >1 year old, starred

        val thirtyDaysMillis = 30L * RetentionPolicy.MILLIS_PER_DAY

        // Fresh MMS must NOT be deleted under 1-day, 3-day, 7-day, or 30-day retention windows
        assertFalse(
            RetentionPolicy.isEligibleForCleanup(
                messageTimestamp = freshMmsNormalized,
                now = now,
                retentionWindowMillis = RetentionPolicy.MILLIS_PER_DAY,
            ),
        )
        assertFalse(
            RetentionPolicy.isEligibleForCleanup(
                messageTimestamp = freshMmsNormalized,
                now = now,
                retentionWindowMillis = 3L * RetentionPolicy.MILLIS_PER_DAY,
            ),
        )

        // Truly expired unstarred MMS (> 30 days) IS selected for cleanup
        assertTrue(
            RetentionPolicy.isEligibleForCleanup(
                messageTimestamp = expiredMmsNormalized,
                now = now,
                retentionWindowMillis = thirtyDaysMillis,
            ),
        )

        // Starred messages are never auto-deleted (SPEC.md Sections 4.4 and 4.9)
        assertFalse(
            RetentionPolicy.isEligibleForCleanup(
                messageTimestamp = starredOldMms,
                now = now,
                retentionWindowMillis = thirtyDaysMillis,
                isStarred = true,
            ),
        )

        // Disabled retention (<= 0) never deletes anything and returns null cutoff
        assertNull(RetentionPolicy.computeCutoff(now, 0L))
        assertFalse(
            RetentionPolicy.isEligibleForCleanup(
                messageTimestamp = expiredMmsNormalized,
                now = now,
                retentionWindowMillis = 0L,
            ),
        )

        // Provider query cutoff in whole seconds matches normalized cutoff / 1000L
        assertEquals(
            (now.value - thirtyDaysMillis) / 1_000L,
            RetentionPolicy.computeMmsProviderCutoffSeconds(now, thirtyDaysMillis),
        )
    }

    @Test
    fun `sortInboxDescending orders mixed SMS and normalized MMS chronologically`() {
        val olderSms =
            TimestampedMessageRef(
                id = "sms-1",
                timestamp = EpochMillis.fromSmsProvider(1_796_485_100_500L),
            )
        val middleMms =
            TimestampedMessageRef(
                id = "mms-2",
                timestamp = EpochMillis.fromMmsProvider(1_796_485_200L),
            )
        val newestSms =
            TimestampedMessageRef(
                id = "sms-3",
                timestamp = EpochMillis.fromSmsProvider(1_796_485_300_250L),
            )

        val sorted = RetentionPolicy.sortInboxDescending(listOf(olderSms, newestSms, middleMms))
        assertEquals(listOf("sms-3", "mms-2", "sms-1"), sorted.map { it.id })
    }
}
