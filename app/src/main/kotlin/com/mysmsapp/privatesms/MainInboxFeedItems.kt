package com.mysmsapp.privatesms

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.core.model.InboxThreadSummary

internal enum class MainInboxContentType {
    SIM_FILTER_ROW,
    LOST_DEFAULT_SMS_BANNER,
    DEFAULT_SMS_ROLE_BANNER,
    RECENT_OTPS_STRIP,
    CLEANUP_BANNER,
    SORTING_STATUS_CARD,
    EMPTY_THREADS_CARD,
    STARRED_SECTION_HEADER,
    STARRED_MESSAGE_ROW,
    THREAD_ROW,
}

internal data class MainInboxFeedConfig(
    val showLostDefaultSmsBanner: Boolean,
    val showHiddenRoleBanner: Boolean,
    val shouldShowOtpStrip: Boolean,
    val showSortingStatusCard: Boolean,
    val isEmptyList: Boolean,
    val isStarredTabActive: Boolean,
    val visibleStarredMessages: List<InboxStarredMessageItem>,
    val displayedThreads: List<InboxThreadSummary>,
    val showCleanupBanner: Boolean = false,
)

@Suppress("LongParameterList")
internal class MainInboxFeedSlots(
    val lostDefaultSmsBanner: @Composable LazyItemScope.() -> Unit,
    val defaultSmsRoleBanner: @Composable LazyItemScope.() -> Unit,
    val recentOtpsStrip: @Composable LazyItemScope.() -> Unit,
    val sortingStatusCard: @Composable LazyItemScope.() -> Unit,
    val emptyThreadsCard: @Composable LazyItemScope.() -> Unit,
    val starredMessagesHeader: @Composable LazyItemScope.() -> Unit,
    val starredMessageRow: @Composable LazyItemScope.(Int, InboxStarredMessageItem) -> Unit,
    val starredConversationsHeader: @Composable LazyItemScope.() -> Unit,
    val threadRow: @Composable LazyItemScope.(Int, InboxThreadSummary) -> Unit,
    val cleanupBanner: @Composable LazyItemScope.() -> Unit = {},
)

internal fun LazyListScope.mainInboxFeedItems(
    config: MainInboxFeedConfig,
    slots: MainInboxFeedSlots,
) {
    if (config.showLostDefaultSmsBanner) {
        item(
            key = "lost_default_sms_banner",
            contentType = MainInboxContentType.LOST_DEFAULT_SMS_BANNER,
            content = slots.lostDefaultSmsBanner,
        )
    }
    if (config.showHiddenRoleBanner) {
        item(
            key = "default_sms_role_banner",
            contentType = MainInboxContentType.DEFAULT_SMS_ROLE_BANNER,
            content = slots.defaultSmsRoleBanner,
        )
    }
    if (config.shouldShowOtpStrip) {
        item(
            key = "recent_otps_strip",
            contentType = MainInboxContentType.RECENT_OTPS_STRIP,
            content = slots.recentOtpsStrip,
        )
    }
    if (config.showCleanupBanner) {
        item(
            key = "inbox_cleanup_banner",
            contentType = MainInboxContentType.CLEANUP_BANNER,
            content = slots.cleanupBanner,
        )
    }
    if (config.showSortingStatusCard) {
        item(
            key = "sorting_status_card",
            contentType = MainInboxContentType.SORTING_STATUS_CARD,
            content = slots.sortingStatusCard,
        )
    }
    if (config.isEmptyList) {
        item(
            key = "empty_threads_card",
            contentType = MainInboxContentType.EMPTY_THREADS_CARD,
            content = slots.emptyThreadsCard,
        )
        return
    }
    mainInboxListBodyItems(config = config, slots = slots)
}

private fun LazyListScope.mainInboxListBodyItems(
    config: MainInboxFeedConfig,
    slots: MainInboxFeedSlots,
) {
    if (config.isStarredTabActive && config.visibleStarredMessages.isNotEmpty()) {
        item(
            key = "starred_messages_section_header",
            contentType = MainInboxContentType.STARRED_SECTION_HEADER,
            content = slots.starredMessagesHeader,
        )
        itemsIndexed(
            items = config.visibleStarredMessages,
            key = { _, item -> "starred_msg_${item.messageId}" },
            contentType = { _, _ -> MainInboxContentType.STARRED_MESSAGE_ROW },
            itemContent = slots.starredMessageRow,
        )
    }
    if (config.isStarredTabActive && config.visibleStarredMessages.isNotEmpty() && config.displayedThreads.isNotEmpty()) {
        item(
            key = "starred_conversations_section_header",
            contentType = MainInboxContentType.STARRED_SECTION_HEADER,
            content = slots.starredConversationsHeader,
        )
    }
    itemsIndexed(
        items = config.displayedThreads,
        key = { _, item -> item.threadKey },
        contentType = { _, _ -> MainInboxContentType.THREAD_ROW },
        itemContent = slots.threadRow,
    )
}
