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
        private val feedbackMessageFlow = MutableStateFlow<String?>(null)

        val uiState: StateFlow<PassbookReceiptUiState> =
            combine(
                repository.observeAllGroupedByTransaction(),
                isAttachingFlow,
                feedbackMessageFlow,
            ) { grouped, isAttaching, feedback ->
                PassbookReceiptUiState(
                    attachmentsByTransactionId = grouped,
                    isAttaching = isAttaching,
                    feedbackMessage = feedback,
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
                    feedbackMessageFlow.value = formatAttachResultMessage(result)
                } finally {
                    isAttachingFlow.value = false
                }
            }
        }

        fun deleteReceipt(attachmentId: String) {
            viewModelScope.launch {
                val deleted = repository.deleteAttachment(attachmentId)
                if (deleted) {
                    feedbackMessageFlow.value = context.getString(R.string.passbook_receipt_deleted_feedback)
                }
            }
        }

        suspend fun loadDecryptedReceiptBytes(attachment: PassbookReceiptAttachment): Result<ByteArray> =
            repository.decryptAttachmentBytes(attachment)

        fun dismissFeedback() {
            feedbackMessageFlow.value = null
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
