package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerConversation
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerSearchHit

internal enum class BackupArchiveViewerContentType {
    CONVERSATION_ROW,
    SEARCH_HIT_CARD,
    MESSAGE_BUBBLE,
    PAGINATION_LOADING_FOOTER,
}

internal fun LazyListScope.backupArchiveConversationItems(
    conversations: List<ArchiveViewerConversation>,
    isLoadingMore: Boolean,
    rowContent: @Composable LazyItemScope.(Int, ArchiveViewerConversation) -> Unit,
    loadingFooterContent: @Composable LazyItemScope.() -> Unit,
) {
    itemsIndexed(
        items = conversations,
        key = { _, item -> item.conversationKey },
        contentType = { _, _ -> BackupArchiveViewerContentType.CONVERSATION_ROW },
    ) { index, conversation ->
        rowContent(index, conversation)
    }
    if (isLoadingMore) {
        item(
            key = "conversations_loading_footer",
            contentType = BackupArchiveViewerContentType.PAGINATION_LOADING_FOOTER,
        ) {
            loadingFooterContent()
        }
    }
}

internal fun LazyListScope.backupArchiveSearchHitItems(
    searchHits: List<ArchiveViewerSearchHit>,
    isSearching: Boolean,
    hitContent: @Composable LazyItemScope.(Int, ArchiveViewerSearchHit) -> Unit,
    loadingFooterContent: @Composable LazyItemScope.() -> Unit,
) {
    itemsIndexed(
        items = searchHits,
        key = { _, hit -> hit.messageId },
        contentType = { _, _ -> BackupArchiveViewerContentType.SEARCH_HIT_CARD },
    ) { index, hit ->
        hitContent(index, hit)
    }
    if (isSearching) {
        item(
            key = "search_loading_footer",
            contentType = BackupArchiveViewerContentType.PAGINATION_LOADING_FOOTER,
        ) {
            loadingFooterContent()
        }
    }
}

internal fun LazyListScope.backupArchiveThreadMessageItems(
    threadMessages: List<ArchiveViewerMessage>,
    isLoadingMore: Boolean,
    messageContent: @Composable LazyItemScope.(Int, ArchiveViewerMessage) -> Unit,
    loadingFooterContent: @Composable LazyItemScope.() -> Unit,
) {
    itemsIndexed(
        items = threadMessages,
        key = { _, msg -> msg.id },
        contentType = { _, _ -> BackupArchiveViewerContentType.MESSAGE_BUBBLE },
    ) { index, message ->
        messageContent(index, message)
    }
    if (isLoadingMore) {
        item(
            key = "thread_loading_footer",
            contentType = BackupArchiveViewerContentType.PAGINATION_LOADING_FOOTER,
        ) {
            loadingFooterContent()
        }
    }
}
