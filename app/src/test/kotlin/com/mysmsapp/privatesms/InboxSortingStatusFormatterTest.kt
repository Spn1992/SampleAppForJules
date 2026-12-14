package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.model.InboxSortingState
import org.junit.Assert.assertEquals
import org.junit.Test

class InboxSortingStatusFormatterTest {

    @Test
    fun `formatInboxSortingStatusText throttles rapid SortingInBackground counts into coarse batches`() {
        assertEquals(
            "Sorting inbox on-device",
            formatInboxSortingStatusText(InboxSortingState.SortingInBackground(processedMessages = 1, totalMessages = 200)),
        )
        assertEquals(
            "Sorting inbox on-device",
            formatInboxSortingStatusText(InboxSortingState.SortingInBackground(processedMessages = 49, totalMessages = 200)),
        )
        assertEquals(
            "Sorting inbox on-device · 50+ SMS & MMS scanned",
            formatInboxSortingStatusText(InboxSortingState.SortingInBackground(processedMessages = 50, totalMessages = 200)),
        )
        assertEquals(
            "Sorting inbox on-device · 50+ SMS & MMS scanned",
            formatInboxSortingStatusText(InboxSortingState.SortingInBackground(processedMessages = 99, totalMessages = 200)),
        )
        assertEquals(
            "Sorting inbox on-device · 200 SMS & MMS scanned",
            formatInboxSortingStatusText(InboxSortingState.SortingInBackground(processedMessages = 200, totalMessages = 200)),
        )
        assertEquals(
            "Setup pending · Inbox sorting waits until default SMS setup completes.",
            formatInboxSortingStatusText(InboxSortingState.BlockedUntilOnboardingComplete),
        )
        assertEquals(
            "Background inbox sorting paused · Restore default SMS access in Settings.",
            formatInboxSortingStatusText(InboxSortingState.PausedDefaultSmsRoleLost),
        )
    }
}
