package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable

internal enum class ConversationTimelineContentType {
    INLINE_SCHEDULED_MESSAGE,
    DAY_HEADER,
    UNREAD_DIVIDER,
    MESSAGE_INCOMING,
    MESSAGE_OUTGOING,
    MESSAGE_INCOMING_MMS,
    MESSAGE_OUTGOING_MMS,
    PHISHING_BANNER,
    DATE_PILL,
}

internal class ConversationTimelineListSlots(
    val scheduledMessageContent: @Composable LazyItemScope.(InlineScheduledMessageUiModel) -> Unit,
    val timelineItemContent: @Composable LazyItemScope.(ConversationTimelineItem) -> Unit,
    val phishingBannerContent: @Composable LazyItemScope.() -> Unit,
    val datePillContent: @Composable LazyItemScope.() -> Unit,
)

internal fun conversationTimelineContentType(item: ConversationTimelineItem): ConversationTimelineContentType =
    when (item) {
        is ConversationTimelineItem.DayHeader -> ConversationTimelineContentType.DAY_HEADER
        is ConversationTimelineItem.UnreadDivider -> ConversationTimelineContentType.UNREAD_DIVIDER
        is ConversationTimelineItem.MessageItem -> {
            val isOutgoing = item.entry.outboundMeta != null
            val hasMms = item.entry.mmsMeta != null
            when {
                isOutgoing && hasMms -> ConversationTimelineContentType.MESSAGE_OUTGOING_MMS
                isOutgoing -> ConversationTimelineContentType.MESSAGE_OUTGOING
                hasMms -> ConversationTimelineContentType.MESSAGE_INCOMING_MMS
                else -> ConversationTimelineContentType.MESSAGE_INCOMING
            }
        }
    }

internal fun LazyListScope.conversationTimelineListItems(
    reversedPendingScheduledMessages: List<InlineScheduledMessageUiModel>,
    reversedTimelineItems: List<ConversationTimelineItem>,
    hasPhishingBanner: Boolean,
    hasDatePill: Boolean,
    slots: ConversationTimelineListSlots,
) {
    if (reversedPendingScheduledMessages.isNotEmpty()) {
        items(
            items = reversedPendingScheduledMessages,
            key = { "inline_scheduled_${it.scheduleUuid}" },
            contentType = { ConversationTimelineContentType.INLINE_SCHEDULED_MESSAGE },
            itemContent = slots.scheduledMessageContent,
        )
    }

    items(
        items = reversedTimelineItems,
        key = { it.key },
        contentType = ::conversationTimelineContentType,
        itemContent = slots.timelineItemContent,
    )

    if (hasPhishingBanner) {
        item(
            key = "conversation_phishing_banner",
            contentType = ConversationTimelineContentType.PHISHING_BANNER,
            content = slots.phishingBannerContent,
        )
    }

    if (hasDatePill) {
        item(
            key = "conversation_date_pill",
            contentType = ConversationTimelineContentType.DATE_PILL,
            content = slots.datePillContent,
        )
    }
}
