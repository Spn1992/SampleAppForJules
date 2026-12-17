package com.mysmsapp.privatesms.feature.inbox

import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AllMessagesOrderingTest {
    private fun record(
        id: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = id,
            senderAddress = "AD-HDFCBK-S",
            body = "Message $id",
            timestampEpochMillis = timestampEpochMillis,
            category = "Transactions",
        )

    @Test
    fun emptyAndSingleItemLists_returnInputWithoutReallocating() {
        val empty = emptyList<PassbookSmsRecord>()
        assertSame(empty, orderAllMessagesForDisplay(empty, highlightedSmsId = null))
        assertSame(empty, orderAllMessagesForDisplay(empty, highlightedSmsId = "sms-1"))

        val single = listOf(record("sms-1", 1_000L))
        assertSame(single, orderAllMessagesForDisplay(single, highlightedSmsId = null))
        assertSame(single, orderAllMessagesForDisplay(single, highlightedSmsId = "sms-1"))
    }

    @Test
    fun alreadySortedDescending_returnsSameListWhenNoPromotionNeeded() {
        val messages =
            listOf(
                record("sms-3", 3_000L),
                record("sms-2", 2_000L),
                record("sms-1", 1_000L),
            )

        assertSame(messages, orderAllMessagesForDisplay(messages, highlightedSmsId = null))
        assertSame(messages, orderAllMessagesForDisplay(messages, highlightedSmsId = "sms-missing"))
        assertSame(messages, orderAllMessagesForDisplay(messages, highlightedSmsId = "sms-3"))
    }

    @Test
    fun alreadySortedDescending_promotesHighlightedItemToFrontPreservingDescendingOrder() {
        val messages =
            listOf(
                record("sms-4", 4_000L),
                record("sms-3", 3_000L),
                record("sms-2", 2_000L),
                record("sms-1", 1_000L),
            )

        val orderedMiddle = orderAllMessagesForDisplay(messages, highlightedSmsId = "sms-2")
        assertEquals(listOf("sms-2", "sms-4", "sms-3", "sms-1"), orderedMiddle.map { it.smsId })

        val orderedLast = orderAllMessagesForDisplay(messages, highlightedSmsId = "sms-1")
        assertEquals(listOf("sms-1", "sms-4", "sms-3", "sms-2"), orderedLast.map { it.smsId })
    }

    @Test
    fun unsortedInput_fallsBackToHighlightedFirstThenNewestDescending() {
        val messages =
            listOf(
                record("sms-oldest", 1_000L),
                record("sms-newest", 5_000L),
                record("sms-highlighted", 3_000L),
                record("sms-mid", 2_000L),
            )

        val orderedWithHighlight = orderAllMessagesForDisplay(messages, highlightedSmsId = "sms-highlighted")
        assertEquals(
            listOf("sms-highlighted", "sms-newest", "sms-mid", "sms-oldest"),
            orderedWithHighlight.map { it.smsId },
        )

        val orderedWithoutHighlight = orderAllMessagesForDisplay(messages, highlightedSmsId = null)
        assertEquals(
            listOf("sms-newest", "sms-highlighted", "sms-mid", "sms-oldest"),
            orderedWithoutHighlight.map { it.smsId },
        )
    }
}
