package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTimelineContentTypeTest {
    @Test
    fun `conversationTimelineListItems emits distinct non-null content types for all item variants`() {
        val scope = RecordingConversationLazyListScope()
        val timelineItems =
            listOf(
                ConversationTimelineItem.MessageItem(sampleMessageEntry("m1", outgoing = false, mms = false)),
                ConversationTimelineItem.MessageItem(sampleMessageEntry("m2", outgoing = true, mms = false)),
                ConversationTimelineItem.MessageItem(sampleMessageEntry("m3", outgoing = false, mms = true)),
                ConversationTimelineItem.MessageItem(sampleMessageEntry("m4", outgoing = true, mms = true)),
                ConversationTimelineItem.UnreadDivider(unreadCount = 2),
                ConversationTimelineItem.DayHeader(dateKey = "2026-04-01", label = "Today", isFirst = true),
            )

        scope.conversationTimelineListItems(
            reversedPendingScheduledMessages =
                listOf(
                    InlineScheduledMessageUiModel(
                        scheduleUuid = "sched-1",
                        bodyText = "Reminder",
                        scheduledForEpochMillis = 1_700_000_000_000L,
                    ),
                ),
            reversedTimelineItems = timelineItems,
            hasPhishingBanner = true,
            hasDatePill = true,
            slots = noopSlots(),
        )

        assertTrue(scope.recordedContentTypes.all { it != null })
        assertEquals(
            listOf(
                ConversationTimelineContentType.INLINE_SCHEDULED_MESSAGE,
                ConversationTimelineContentType.MESSAGE_INCOMING,
                ConversationTimelineContentType.MESSAGE_OUTGOING,
                ConversationTimelineContentType.MESSAGE_INCOMING_MMS,
                ConversationTimelineContentType.MESSAGE_OUTGOING_MMS,
                ConversationTimelineContentType.UNREAD_DIVIDER,
                ConversationTimelineContentType.DAY_HEADER,
                ConversationTimelineContentType.PHISHING_BANNER,
                ConversationTimelineContentType.DATE_PILL,
            ),
            scope.recordedContentTypes,
        )
        assertEquals(
            listOf(
                "inline_scheduled_sched-1",
                "m1",
                "m2",
                "m3",
                "m4",
                "unread_messages_divider",
                "day_header_2026-04-01",
                "conversation_phishing_banner",
                "conversation_date_pill",
            ),
            scope.recordedKeys,
        )
    }

    @Test
    fun `conversationTimelineListItems omits optional scheduled, banner, and date pill slots when absent`() {
        val scope = RecordingConversationLazyListScope()

        scope.conversationTimelineListItems(
            reversedPendingScheduledMessages = emptyList(),
            reversedTimelineItems =
                listOf(
                    ConversationTimelineItem.MessageItem(sampleMessageEntry("m1", outgoing = false, mms = false)),
                ),
            hasPhishingBanner = false,
            hasDatePill = false,
            slots = noopSlots(),
        )

        assertEquals(listOf(ConversationTimelineContentType.MESSAGE_INCOMING), scope.recordedContentTypes)
        assertEquals(listOf("m1"), scope.recordedKeys)
    }

    private fun sampleMessageEntry(
        id: String,
        outgoing: Boolean,
        mms: Boolean,
    ): ConversationMessageEntry =
        ConversationMessageEntry(
            item =
                EvaluatedSmsMessage(
                    sms = IncomingSms(messageId = id, sender = "+919999999999", body = "Hello $id"),
                    decision =
                        ClassificationDecision(
                            messageId = id,
                            category = SmsCategory.PERSONAL,
                            labels = emptySet(),
                            transactionScore = 0.0,
                            promotionScore = 0.0,
                            confidence = 1.0,
                            traiHeader =
                                TraiHeaderInfo(
                                    rawSender = "+919999999999",
                                    normalizedSender = "+919999999999",
                                    suffix = TraiSuffix.NONE,
                                    senderKind = SenderKind.PERSONAL_NUMBER,
                                ),
                            normalizedTemplateHash = "hash-$id",
                            winningRuleId = "rule-personal",
                            rulePackVersion = "1",
                            whyIsThisHere =
                                WhyIsThisHereInfo(
                                    traiSuffix = TraiSuffix.NONE,
                                    traiSignalSummary = "Personal",
                                    traiPriorWeight = 0.0,
                                    winningRuleId = "rule-personal",
                                    winningSignalSummary = "Personal",
                                    compactCardSummary = "Personal",
                                    passbookNote = "",
                                ),
                        ),
                    financialTransaction = null,
                ),
            outboundMeta =
                if (outgoing) {
                    OutboundMessageMeta(providerUri = "content://sms/$id", status = OutboundMessageStatus.SENT)
                } else {
                    null
                },
            mmsMeta = if (mms) MmsMessageMeta(mmsId = 42L) else null,
            dateSeparatorLabel = null,
            isFirstMessage = false,
            topGapDp = 4,
            isFirstInGroup = true,
        )

    private fun noopSlots(): ConversationTimelineListSlots =
        ConversationTimelineListSlots(
            scheduledMessageContent = {},
            timelineItemContent = {},
            phishingBannerContent = {},
            datePillContent = {},
        )
}

private class RecordingConversationLazyListScope : LazyListScope {
    val recordedKeys = mutableListOf<Any?>()
    val recordedContentTypes = mutableListOf<Any?>()

    override fun item(
        key: Any?,
        contentType: Any?,
        content: @Composable LazyItemScope.() -> Unit,
    ) {
        recordedKeys += key
        recordedContentTypes += contentType
    }

    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        contentType: (index: Int) -> Any?,
        itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
    ) {
        for (index in 0 until count) {
            recordedKeys += key?.invoke(index)
            recordedContentTypes += contentType(index)
        }
    }
}
