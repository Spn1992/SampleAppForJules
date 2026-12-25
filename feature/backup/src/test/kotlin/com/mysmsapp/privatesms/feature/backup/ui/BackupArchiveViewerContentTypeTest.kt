package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerConversation
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerSearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class BackupArchiveViewerContentTypeTest {
    private data class RecordedSlot(
        val key: Any?,
        val contentType: Any?,
    )

    private class RecordingLazyListScope : LazyListScope {
        val slots = mutableListOf<RecordedSlot>()

        override fun item(
            key: Any?,
            contentType: Any?,
            content: @Composable LazyItemScope.() -> Unit,
        ) {
            slots.add(RecordedSlot(key = key, contentType = contentType))
        }

        override fun items(
            count: Int,
            key: ((index: Int) -> Any)?,
            contentType: (index: Int) -> Any?,
            itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
        ) {
            repeat(count) { index ->
                slots.add(
                    RecordedSlot(
                        key = key?.invoke(index),
                        contentType = contentType(index),
                    ),
                )
            }
        }
    }

    @Test
    fun backupArchiveConversationItems_emitNonNullLayoutMatchedContentTypes() {
        val convScope = RecordingLazyListScope()
        convScope.backupArchiveConversationItems(
            conversations =
                listOf(
                    ArchiveViewerConversation(
                        conversationKey = "conv-1",
                        displayLabel = "Alice",
                        senderAddress = "+15550001",
                        messageCount = 2,
                        latestTimestampEpochMs = 1_700_000_000_000L,
                        latestSnippet = "Hello",
                    ),
                ),
            isLoadingMore = true,
            rowContent = { _, _ -> },
            loadingFooterContent = {},
        )
        convScope.slots.forEach { assertNotNull("Null contentType for ${it.key}", it.contentType) }
        assertEquals(
            listOf(
                RecordedSlot("conv-1", BackupArchiveViewerContentType.CONVERSATION_ROW),
                RecordedSlot("conversations_loading_footer", BackupArchiveViewerContentType.PAGINATION_LOADING_FOOTER),
            ),
            convScope.slots,
        )
    }

    @Test
    fun backupArchiveSearchHitItems_emitNonNullLayoutMatchedContentTypes() {
        val searchScope = RecordingLazyListScope()
        searchScope.backupArchiveSearchHitItems(
            searchHits =
                listOf(
                    ArchiveViewerSearchHit(
                        messageId = 42L,
                        conversationKey = "conv-1",
                        senderLabel = "Alice",
                        senderAddress = "+15550001",
                        timestampEpochMs = 1_700_000_000_000L,
                        body = "Hello",
                    ),
                ),
            isSearching = true,
            hitContent = { _, _ -> },
            loadingFooterContent = {},
        )
        searchScope.slots.forEach { assertNotNull("Null contentType for ${it.key}", it.contentType) }
        assertEquals(
            listOf(
                RecordedSlot(42L, BackupArchiveViewerContentType.SEARCH_HIT_CARD),
                RecordedSlot("search_loading_footer", BackupArchiveViewerContentType.PAGINATION_LOADING_FOOTER),
            ),
            searchScope.slots,
        )
    }

    @Test
    fun backupArchiveThreadMessageItems_emitNonNullLayoutMatchedContentTypes() {
        val threadScope = RecordingLazyListScope()
        threadScope.backupArchiveThreadMessageItems(
            threadMessages =
                listOf(
                    ArchiveViewerMessage(
                        id = 100L,
                        conversationKey = "conv-1",
                        senderLabel = "Alice",
                        senderAddress = "+15550001",
                        timestampEpochMs = 1_700_000_000_000L,
                        isIncoming = true,
                        protocol = ArchiveMessageProtocol.SMS,
                        body = "Hi",
                    ),
                ),
            isLoadingMore = true,
            messageContent = { _, _ -> },
            loadingFooterContent = {},
        )
        threadScope.slots.forEach { assertNotNull("Null contentType for ${it.key}", it.contentType) }
        assertEquals(
            listOf(
                RecordedSlot(100L, BackupArchiveViewerContentType.MESSAGE_BUBBLE),
                RecordedSlot("thread_loading_footer", BackupArchiveViewerContentType.PAGINATION_LOADING_FOOTER),
            ),
            threadScope.slots,
        )
    }
}
