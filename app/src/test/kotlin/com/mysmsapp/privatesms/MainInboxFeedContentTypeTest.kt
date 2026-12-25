package com.mysmsapp.privatesms

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MainInboxFeedContentTypeTest {
    @Test
    fun `mainInboxFeedItems emits distinct non-null content types across banners, starred section, and threads`() {
        val scope = RecordingMainInboxLazyListScope()
        val config =
            MainInboxFeedConfig(
                showLostDefaultSmsBanner = true,
                showHiddenRoleBanner = true,
                shouldShowOtpStrip = true,
                showSortingStatusCard = true,
                isEmptyList = false,
                isStarredTabActive = true,
                visibleStarredMessages =
                    listOf(
                        InboxStarredMessageItem(
                            messageId = "msg-1",
                            threadId = 10L,
                            senderAddress = "AD-HDFCBK",
                            timestampEpochMs = 1_700_000_000_000L,
                        ),
                    ),
                displayedThreads =
                    listOf(
                        sampleThread("thread-1", 1L),
                        sampleThread("thread-2", 2L),
                    ),
            )

        scope.mainInboxFeedItems(config = config, slots = noopSlots())

        assertTrue(scope.recordedContentTypes.all { it != null })
        assertEquals(
            listOf(
                MainInboxContentType.LOST_DEFAULT_SMS_BANNER,
                MainInboxContentType.DEFAULT_SMS_ROLE_BANNER,
                MainInboxContentType.RECENT_OTPS_STRIP,
                MainInboxContentType.SORTING_STATUS_CARD,
                MainInboxContentType.STARRED_SECTION_HEADER,
                MainInboxContentType.STARRED_MESSAGE_ROW,
                MainInboxContentType.STARRED_SECTION_HEADER,
                MainInboxContentType.THREAD_ROW,
                MainInboxContentType.THREAD_ROW,
            ),
            scope.recordedContentTypes,
        )
        assertEquals(
            listOf(
                "lost_default_sms_banner",
                "default_sms_role_banner",
                "recent_otps_strip",
                "sorting_status_card",
                "starred_messages_section_header",
                "starred_msg_msg-1",
                "starred_conversations_section_header",
                "thread-1",
                "thread-2",
            ),
            scope.recordedKeys,
        )
    }

    @Test
    fun `mainInboxFeedItems emits empty threads card content type when feed is empty`() {
        val scope = RecordingMainInboxLazyListScope()
        val config =
            MainInboxFeedConfig(
                showLostDefaultSmsBanner = false,
                showHiddenRoleBanner = false,
                shouldShowOtpStrip = false,
                showSortingStatusCard = false,
                isEmptyList = true,
                isStarredTabActive = false,
                visibleStarredMessages = emptyList(),
                displayedThreads = emptyList(),
            )

        scope.mainInboxFeedItems(config = config, slots = noopSlots())

        assertEquals(listOf(MainInboxContentType.EMPTY_THREADS_CARD), scope.recordedContentTypes)
        assertEquals(listOf("empty_threads_card"), scope.recordedKeys)
    }

    private fun sampleThread(
        key: String,
        threadId: Long,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = key,
            threadId = threadId,
            senderAddress = "+91999999999$threadId",
            displayTitle = "Contact $threadId",
            avatarInitials = "C$threadId",
            snippet = "Latest snippet $threadId",
            isMms = false,
            timestampEpochMs = 1_700_000_000_000L + threadId,
            formattedTimestamp = "10:0$threadId AM",
            unreadCount = 0,
        )

    private fun noopSlots(): MainInboxFeedSlots =
        MainInboxFeedSlots(
            lostDefaultSmsBanner = {},
            defaultSmsRoleBanner = {},
            recentOtpsStrip = {},
            sortingStatusCard = {},
            emptyThreadsCard = {},
            starredMessagesHeader = {},
            starredMessageRow = { _, _ -> },
            starredConversationsHeader = {},
            threadRow = { _, _ -> },
        )
}

private class RecordingMainInboxLazyListScope : LazyListScope {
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
