package com.mysmsapp.privatesms.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InboxThreadSnoozeTest {
    @Test
    fun `isSnoozeActiveAt evaluates strictly future timestamps`() {
        val now = 1_766_000_000_000L
        assertFalse(isSnoozeActiveAt(null, now))
        assertFalse(isSnoozeActiveAt(0L, now))
        assertFalse(isSnoozeActiveAt(-1L, now))
        assertFalse(isSnoozeActiveAt(now - 1L, now))
        assertFalse(isSnoozeActiveAt(now, now))
        assertTrue(isSnoozeActiveAt(now + 1L, now))
    }

    @Test
    fun `computeRemainingSnoozeDelayMillis guards against past timestamps and overflow`() {
        val now = 1_766_000_000_000L
        assertEquals(0L, computeRemainingSnoozeDelayMillis(now - 5_000L, now))
        assertEquals(0L, computeRemainingSnoozeDelayMillis(now, now))
        assertEquals(60_000L, computeRemainingSnoozeDelayMillis(now + 60_000L, now))
        assertEquals(0L, computeRemainingSnoozeDelayMillis(Long.MIN_VALUE, now))
        assertEquals(Long.MAX_VALUE, computeRemainingSnoozeDelayMillis(Long.MAX_VALUE, -10L))
    }

    @Test
    fun `InboxThreadSummary evaluates timed snooze before, at, and after expiration while preserving permanent mute`() {
        val snoozeUntil = 1_766_003_600_000L
        val timedSnoozed =
            sampleThread(threadId = 1L).copy(
                isMuted = true,
                snoozedUntilEpochMillis = snoozeUntil,
            )
        val permanentMuted =
            sampleThread(threadId = 2L).copy(
                isMuted = true,
                snoozedUntilEpochMillis = null,
            )
        val unmuted =
            sampleThread(threadId = 3L).copy(
                isMuted = false,
                snoozedUntilEpochMillis = null,
            )

        // Before expiration
        val beforeExpiry = snoozeUntil - 1_000L
        assertTrue(timedSnoozed.isSnoozedAt(beforeExpiry))
        assertTrue(timedSnoozed.isEffectivelyMutedAt(beforeExpiry))
        assertFalse(permanentMuted.isSnoozedAt(beforeExpiry))
        assertTrue(permanentMuted.isEffectivelyMutedAt(beforeExpiry))
        assertFalse(unmuted.isSnoozedAt(beforeExpiry))
        assertFalse(unmuted.isEffectivelyMutedAt(beforeExpiry))

        // Exactly at expiration
        assertFalse(timedSnoozed.isSnoozedAt(snoozeUntil))
        assertFalse(timedSnoozed.isEffectivelyMutedAt(snoozeUntil))
        assertTrue(permanentMuted.isEffectivelyMutedAt(snoozeUntil))

        // After expiration
        val afterExpiry = snoozeUntil + 60_000L
        assertFalse(timedSnoozed.isSnoozedAt(afterExpiry))
        assertFalse(timedSnoozed.isEffectivelyMutedAt(afterExpiry))
        assertFalse(permanentMuted.isSnoozedAt(afterExpiry))
        assertTrue(permanentMuted.isEffectivelyMutedAt(afterExpiry))
    }

    private fun sampleThread(threadId: Long): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = "+91982014400$threadId",
            displayTitle = "Contact $threadId",
            avatarInitials = "C",
            snippet = "Hello",
            isMms = false,
            timestampEpochMs = 1_766_000_000_000L,
            formattedTimestamp = "10:00 AM",
            unreadCount = 0,
        )
}
