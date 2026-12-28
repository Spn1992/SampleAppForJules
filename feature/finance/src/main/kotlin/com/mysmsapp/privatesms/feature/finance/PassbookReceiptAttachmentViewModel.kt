package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.InputStream
import javax.inject.Inject

/**
 * Dedicated Hilt ViewModel for encrypted Passbook receipt attachments.
 *
 * Kept decoupled from [PassbookViewModel] to isolate receipt vault I/O and state transitions.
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

        val uiState: StateFlow<PassbookReceiptUiState> =
            combine(
                repository.observeAllGroupedByTransaction(),
                isAttachingFlow,
                feedbackFlow,
            ) { grouped, isAttaching, feedback ->
                PassbookReceiptUiState(
                    attachmentsByTransactionId = grouped,
                    isAttaching = isAttaching,
                    feedback = feedback,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = PassbookReceiptUiState(),
            )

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
                val targetTransactionId =
                    findTransactionIdForAttachment(uiState.value.attachmentsByTransactionId, attachmentId)
                        ?: findTransactionIdForAttachment(
                            repository.observeAllGroupedByTransaction().first(),
                            attachmentId,
                        )
                val deleted = repository.deleteAttachment(attachmentId)
                if (deleted && !targetTransactionId.isNullOrBlank()) {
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

        private fun findTransactionIdForAttachment(
            grouped: Map<String, List<PassbookReceiptAttachment>>,
            attachmentId: String,
        ): String? =
            grouped.entries
                .firstOrNull { (_, attachments) -> attachments.any { it.attachmentId == attachmentId } }
                ?.key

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
