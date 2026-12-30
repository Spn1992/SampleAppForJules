package com.mysmsapp.privatesms.feature.backup.viewer

import kotlinx.serialization.Serializable

enum class ArchiveMessageScope(
    val dbValue: String,
) {
    INBOX("INBOX"),
    VAULT("VAULT"),
    TRASH("TRASH"),
    ;

    val isProtected: Boolean
        get() = this != INBOX

    companion object {
        fun fromDbValue(value: String): ArchiveMessageScope = entries.firstOrNull { it.dbValue == value } ?: INBOX
    }
}

enum class ArchiveMessageProtocol(
    val dbValue: String,
) {
    SMS("SMS"),
    MMS("MMS"),
    ;

    companion object {
        fun fromDbValue(value: String): ArchiveMessageProtocol = entries.firstOrNull { it.dbValue == value } ?: SMS
    }
}

@Serializable
data class ArchiveAttachmentMetadata(
    val contentType: String,
    val fileName: String = "",
    val byteSize: Long = 0L,
    val previewMediaKey: String? = null,
)

data class ArchiveMediaBlob(
    val mediaKey: String,
    val contentType: String,
    val previewBytes: ByteArray,
    val isProtectedOnly: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ArchiveMediaBlob) return false
        return mediaKey == other.mediaKey &&
            contentType == other.contentType &&
            isProtectedOnly == other.isProtectedOnly &&
            previewBytes.contentEquals(other.previewBytes)
    }

    override fun hashCode(): Int {
        var result = mediaKey.hashCode()
        result = 31 * result + contentType.hashCode()
        result = 31 * result + isProtectedOnly.hashCode()
        result = 31 * result + previewBytes.contentHashCode()
        return result
    }
}

data class ArchiveViewerConversation(
    val conversationKey: String,
    val displayLabel: String,
    val senderAddress: String,
    val messageCount: Int,
    val latestTimestampEpochMs: Long,
    val latestSnippet: String,
    val hasVaultMessages: Boolean = false,
    val hasTrashMessages: Boolean = false,
)

data class ArchiveViewerMessage(
    val id: Long,
    val conversationKey: String,
    val senderLabel: String,
    val senderAddress: String,
    val timestampEpochMs: Long,
    val isIncoming: Boolean,
    val protocol: ArchiveMessageProtocol,
    val body: String,
    val subject: String? = null,
    val simSlot: Int? = null,
    val simLabel: String? = null,
    val storageScope: ArchiveMessageScope = ArchiveMessageScope.INBOX,
    val attachments: List<ArchiveAttachmentMetadata> = emptyList(),
)

data class ArchiveViewerSearchHit(
    val messageId: Long,
    val conversationKey: String,
    val senderLabel: String,
    val senderAddress: String,
    val timestampEpochMs: Long,
    val body: String,
    val storageScope: ArchiveMessageScope = ArchiveMessageScope.INBOX,
    val senderMatchRanges: List<IntRange> = emptyList(),
    val bodyMatchRanges: List<IntRange> = emptyList(),
)

data class ArchiveViewerPage<T>(
    val items: List<T>,
    val hasMore: Boolean,
    val nextOffset: Int,
    val totalCount: Int,
)

data class ArchiveViewerStats(
    val totalConversations: Int,
    val totalMessages: Int,
    val protectedMessageCount: Int,
)

internal data class ArchiveMessageInsertRow(
    val conversationKey: String,
    val senderLabel: String,
    val senderAddress: String,
    val timestampEpochMs: Long,
    val isIncoming: Boolean,
    val protocol: ArchiveMessageProtocol,
    val body: String,
    val subject: String? = null,
    val simSlot: Int? = null,
    val simLabel: String? = null,
    val storageScope: ArchiveMessageScope = ArchiveMessageScope.INBOX,
    val attachments: List<ArchiveAttachmentMetadata> = emptyList(),
)
