package com.mysmsapp.privatesms.feature.compose

import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import java.util.Locale

internal sealed interface AttachmentValidationResult {
    data object Valid : AttachmentValidationResult

    data class Invalid(
        val errorMessage: String,
    ) : AttachmentValidationResult
}

internal object ComposeAttachmentValidator {
    const val MAX_IMAGE_SOURCE_BYTES: Long = 25L * 1024L * 1024L

    private val exactSupportedMimes: Set<String> =
        setOf(
            "text/vcard",
            "text/x-vcard",
            "application/pdf",
        )

    fun isSupportedMimeType(contentType: String): Boolean {
        val normalized = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        return normalized.startsWith("image/") ||
            normalized.startsWith("video/") ||
            normalized.startsWith("audio/") ||
            normalized in exactSupportedMimes
    }

    fun validate(
        attachment: DraftMmsAttachment,
        maxMessageSizeBytes: Int = MmsCarrierConfig.DEFAULT_MAX_MESSAGE_SIZE_BYTES,
    ): AttachmentValidationResult {
        if (attachment.uri.isBlank()) {
            return AttachmentValidationResult.Invalid(
                "Could not stage shared attachment: invalid file reference.",
            )
        }
        val normalizedMime = attachment.contentType.trim().lowercase(Locale.ROOT)
        if (!isSupportedMimeType(normalizedMime)) {
            val mimeLabel = normalizedMime.ifBlank { "unknown" }
            return AttachmentValidationResult.Invalid(
                "Unsupported attachment type ($mimeLabel) for ${attachment.displayName}. " +
                    "Supported: images, video, audio, vCard, and PDF.",
            )
        }
        val effectiveCarrierMax = maxMessageSizeBytes.coerceAtLeast(1).toLong()
        val sizeBytes = attachment.sizeBytes.coerceAtLeast(0L)
        if (attachment.isImage) {
            if (sizeBytes > MAX_IMAGE_SOURCE_BYTES) {
                return AttachmentValidationResult.Invalid(
                    "Attachment ${attachment.displayName} (${formatBytes(
                        sizeBytes,
                    )}) exceeds the maximum supported image size (${formatBytes(MAX_IMAGE_SOURCE_BYTES)}).",
                )
            }
        } else if (sizeBytes > effectiveCarrierMax) {
            return AttachmentValidationResult.Invalid(
                "Attachment ${attachment.displayName} (${formatBytes(
                    sizeBytes,
                )}) exceeds the carrier MMS size limit (${formatBytes(effectiveCarrierMax)}).",
            )
        }
        return AttachmentValidationResult.Valid
    }

    private fun formatBytes(bytes: Long): String {
        val oneMib = 1024L * 1024L
        return if (bytes >= oneMib) {
            String.format(Locale.US, "%.1f MB", bytes.toDouble() / oneMib.toDouble())
        } else {
            MmsDraftBudgetState.formatKiB(bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
    }
}

internal fun applyInitialComposeRouteInputs(
    viewModel: ComposeViewModel,
    uiState: ComposeUiState,
    initialRecipients: String,
    initialBody: String,
    initialAttachmentUris: List<String>,
) {
    val hasInitialText = initialRecipients.isNotEmpty() || initialBody.isNotEmpty()
    val isComposeEmpty = uiState.recipients.isEmpty() && uiState.body.isEmpty() && !uiState.isEditingScheduledSms
    if (hasInitialText && isComposeEmpty) {
        viewModel.applyDraft(initialRecipients, initialBody, initialAttachmentUris)
    } else if (initialAttachmentUris.isNotEmpty() && uiState.pendingAttachments.isEmpty()) {
        viewModel.stageSharedAttachmentUriStrings(initialAttachmentUris)
    }
}
