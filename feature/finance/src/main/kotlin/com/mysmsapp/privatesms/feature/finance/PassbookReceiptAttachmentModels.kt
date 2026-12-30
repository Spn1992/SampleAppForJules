package com.mysmsapp.privatesms.feature.finance

import androidx.compose.runtime.staticCompositionLocalOf
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import kotlinx.coroutines.flow.Flow
import java.util.Locale

data class PassbookReceiptAttachment(
    val attachmentId: String,
    val transactionId: String,
    val displayName: String,
    val mimeType: String,
    val relativeFilePath: String,
    val plaintextByteSize: Long,
    val encryptedByteSize: Long,
    val sha256Hex: String,
    val imageWidth: Int? = null,
    val imageHeight: Int? = null,
    val pageCount: Int? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
) {
    val isPdf: Boolean
        get() = mimeType.equals(PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF, ignoreCase = true)

    val isImage: Boolean
        get() = PassbookReceiptVaultCrypto.isSupportedImageMimeType(mimeType)
}

fun PassbookReceiptAttachmentEntity.toDomain(): PassbookReceiptAttachment =
    PassbookReceiptAttachment(
        attachmentId = attachmentId,
        transactionId = transactionId,
        displayName = displayName,
        mimeType = mimeType,
        relativeFilePath = relativeFilePath,
        plaintextByteSize = plaintextByteSize,
        encryptedByteSize = encryptedByteSize,
        sha256Hex = sha256Hex,
        imageWidth = imageWidth,
        imageHeight = imageHeight,
        pageCount = pageCount,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

sealed interface PassbookReceiptAttachResult {
    data class Success(
        val attachment: PassbookReceiptAttachment,
    ) : PassbookReceiptAttachResult

    data class UnsupportedFormat(
        val mimeType: String,
    ) : PassbookReceiptAttachResult

    data object EmptyFile : PassbookReceiptAttachResult

    data class FileTooLarge(
        val maxBytes: Int,
    ) : PassbookReceiptAttachResult

    data class TransactionCountLimitReached(
        val maxCount: Int,
    ) : PassbookReceiptAttachResult

    data class TransactionSizeLimitReached(
        val maxTotalBytes: Long,
    ) : PassbookReceiptAttachResult

    data object ReadOrWriteFailed : PassbookReceiptAttachResult
}

data class PassbookReceiptFeedback(
    val transactionId: String,
    val message: String,
)

data class PassbookReceiptUiState(
    val transactionId: String? = null,
    val attachments: List<PassbookReceiptAttachment> = emptyList(),
    val isAttaching: Boolean = false,
    val feedback: PassbookReceiptFeedback? = null,
) {
    fun feedbackMessageFor(transactionId: String): String? = feedback?.takeIf { it.transactionId == transactionId }?.message
}

data class PassbookReceiptHostCallbacks(
    val attachmentsByTransactionId: Map<String, List<PassbookReceiptAttachment>> = emptyMap(),
    val isAttaching: Boolean = false,
    val feedback: PassbookReceiptFeedback? = null,
    val isFinanceLocked: Boolean = false,
    val observeTransactionUiState: ((String) -> Flow<PassbookReceiptUiState>)? = null,
    val onAttachReceipt: ((String, String, String, () -> java.io.InputStream?) -> Unit)? = null,
    val onDeleteReceipt: ((String) -> Unit)? = null,
    val onLoadReceiptBytes: (suspend (PassbookReceiptAttachment) -> Result<ByteArray>)? = null,
    val onDismissFeedback: (() -> Unit)? = null,
) {
    fun feedbackMessageFor(transactionId: String): String? = feedback?.takeIf { it.transactionId == transactionId }?.message
}

val LocalPassbookReceiptHostCallbacks = staticCompositionLocalOf<PassbookReceiptHostCallbacks?> { null }

internal fun formatReceiptByteSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.ROOT, "%.0f KB", kb)
    val mb = kb / 1024.0
    return String.format(Locale.ROOT, "%.2f MB", mb)
}
