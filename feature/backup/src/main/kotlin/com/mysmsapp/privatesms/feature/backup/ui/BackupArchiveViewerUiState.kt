package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerConversation
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerSearchHit

data class BackupArchiveViewerUiState(
    val archiveDisplayName: String,
    val isIndexing: Boolean = false,
    val errorMessage: String? = null,
    val isVaultUnlocked: Boolean = false,
    val showVaultUnlockBanner: Boolean = false,
    val hiddenProtectedMessageCount: Int = 0,
    val totalConversations: Int = 0,
    val totalMessages: Int = 0,
    val conversations: List<ArchiveViewerConversation> = emptyList(),
    val hasMoreConversations: Boolean = false,
    val isLoadingMoreConversations: Boolean = false,
    val searchQuery: String = "",
    val searchHits: List<ArchiveViewerSearchHit> = emptyList(),
    val searchTotalCount: Int = 0,
    val hasMoreSearchHits: Boolean = false,
    val isSearching: Boolean = false,
    val selectedConversationKey: String? = null,
    val selectedConversationLabel: String = "",
    val threadHighlightQuery: String = "",
    val threadMessages: List<ArchiveViewerMessage> = emptyList(),
    val threadTotalMessageCount: Int = 0,
    val hasMoreThreadMessages: Boolean = false,
    val isLoadingMoreMessages: Boolean = false,
    val canRestoreConversation: Boolean = true,
) {
    val isInThreadReader: Boolean
        get() = selectedConversationKey != null

    fun withQueryFailure(message: String): BackupArchiveViewerUiState =
        copy(
            errorMessage = message,
            isSearching = false,
            isLoadingMoreConversations = false,
            isLoadingMoreMessages = false,
        )

    fun clearingError(): BackupArchiveViewerUiState = if (errorMessage == null) this else copy(errorMessage = null)
}
