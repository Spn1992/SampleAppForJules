package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.io.InputStream
import javax.inject.Inject

/**
 * Dedicated Hilt ViewModel for encrypted Passbook receipt attachments.
 *
 * Kept decoupled from [PassbookViewModel] to isolate receipt vault I/O and state transitions.
 * Observes receipt rows strictly on demand for the active transaction detail sheet without
 * holding a full-table map in memory.
 */
@HiltViewModel
class PassbookReceiptAttachmentViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val repository: PassbookReceiptAttachmentRepository,
    ) : ViewModel() {
        private val isAttachingFlow = MutableStateFlow(false)
        private val feedbackFlow = MutableStateFlow<PassbookReceiptFeedback?>(null)

        val isAttaching: StateFlow<Boolean> = isAttachingFlow.asStateFlow()
        val feedback: StateFlow<PassbookReceiptFeedback?> = feedbackFlow.asStateFlow()

        fun observeTransactionUiState(transactionId: String): Flow<PassbookReceiptUiState> {
            val cleanTransactionId = transactionId.trim()
            val attachmentsFlow =
                if (cleanTransactionId.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    repository.observeByTransactionId(cleanTransactionId)
                }
            return combine(
                attachmentsFlow,
                isAttachingFlow,
                feedbackFlow,
            ) { attachments, isAttaching, feedback ->
                PassbookReceiptUiState(
                    transactionId = cleanTransactionId.ifEmpty { null },
                    attachments = attachments,
                    isAttaching = isAttaching,
                    feedback = feedback?.takeIf { it.transactionId == cleanTransactionId },
                )
            }.distinctUntilChanged()
        }

        fun attachReceipt(
            transactionId: String,
            displayName: String,
            mimeType: String,
            openInputStream: () -> InputStream?,
        ) {
            if (isAttachingFlow.value) return
            viewModelScope.launch {
                isAttachingFlow.value = true
                try {
                    val result =
                        repository.attachFromStream(
                            transactionId = transactionId,
                            displayName = displayName,
                            mimeType = mimeType,
                            openInputStream = openInputStream,
                        )
                    val cleanTransactionId = transactionId.trim()
                    if (cleanTransactionId.isNotEmpty()) {
                        feedbackFlow.value =
                            PassbookReceiptFeedback(
                                transactionId = cleanTransactionId,
                                message = formatAttachResultMessage(result),
                            )
                    }
                } finally {
                    isAttachingFlow.value = false
                }
            }
        }

        fun deleteReceipt(attachmentId: String) {
            viewModelScope.launch {
                val targetTransactionId = repository.deleteAttachmentAndReturnTransactionId(attachmentId)
                if (!targetTransactionId.isNullOrBlank()) {
                    feedbackFlow.value =
                        PassbookReceiptFeedback(
                            transactionId = targetTransactionId,
                            message = context.getString(R.string.passbook_receipt_deleted_feedback),
                        )
                }
            }
        }

        suspend fun loadDecryptedReceiptBytes(attachment: PassbookReceiptAttachment): Result<ByteArray> =
            repository.decryptAttachmentBytes(attachment)

        fun dismissFeedback() {
            feedbackFlow.value = null
        }

        private fun formatAttachResultMessage(result: PassbookReceiptAttachResult): String =
            when (result) {
                is PassbookReceiptAttachResult.Success ->
                    context.getString(R.string.passbook_receipt_attached_feedback, result.attachment.displayName)
                is PassbookReceiptAttachResult.UnsupportedFormat ->
                    context.getString(R.string.passbook_receipt_error_unsupported_format)
                PassbookReceiptAttachResult.EmptyFile ->
                    context.getString(R.string.passbook_receipt_error_empty_file)
                is PassbookReceiptAttachResult.FileTooLarge ->
                    context.getString(
                        R.string.passbook_receipt_error_file_too_large,
                        formatReceiptByteSize(result.maxBytes.toLong()),
                    )
                is PassbookReceiptAttachResult.TransactionCountLimitReached ->
                    context.getString(R.string.passbook_receipt_error_count_limit, result.maxCount)
                is PassbookReceiptAttachResult.TransactionSizeLimitReached ->
                    context.getString(
                        R.string.passbook_receipt_error_transaction_size_limit,
                        formatReceiptByteSize(result.maxTotalBytes),
                    )
                PassbookReceiptAttachResult.ReadOrWriteFailed ->
                    context.getString(R.string.passbook_receipt_error_save_failed)
            }
    }
