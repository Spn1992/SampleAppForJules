package com.mysmsapp.privatesms.core.notifications

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationActionContractSnoozeDurationTest {
    @Test
    fun `resolveSnoozeDurationMillis accepts boundary and in-range durations`() {
        assertEquals(
            NotificationActionContract.MIN_REMINDER_SNOOZE_MILLIS,
            NotificationActionContract.resolveSnoozeDurationMillis(
                NotificationActionContract.MIN_REMINDER_SNOOZE_MILLIS,
            ),
        )
        assertEquals(
            NotificationActionContract.MAX_REMINDER_SNOOZE_MILLIS,
            NotificationActionContract.resolveSnoozeDurationMillis(
                NotificationActionContract.MAX_REMINDER_SNOOZE_MILLIS,
            ),
        )
        val thirtyMinutesMillis = 30L * 60L * 1000L
        assertEquals(
            thirtyMinutesMillis,
            NotificationActionContract.resolveSnoozeDurationMillis(thirtyMinutesMillis),
        )
    }

    @Test
    fun `resolveSnoozeDurationMillis falls back to default for out-of-range durations`() {
        assertEquals(
            NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
            NotificationActionContract.resolveSnoozeDurationMillis(-1L),
        )
        assertEquals(
            NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
            NotificationActionContract.resolveSnoozeDurationMillis(0L),
        )
        assertEquals(
            NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
            NotificationActionContract.resolveSnoozeDurationMillis(
                NotificationActionContract.MIN_REMINDER_SNOOZE_MILLIS - 1L,
            ),
        )
        assertEquals(
            NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
            NotificationActionContract.resolveSnoozeDurationMillis(
                NotificationActionContract.MAX_REMINDER_SNOOZE_MILLIS + 1L,
            ),
        )
    }
}
