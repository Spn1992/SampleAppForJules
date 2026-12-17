package com.mysmsapp.privatesms.feature.compose

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.telephony.SubscriptionManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

internal object ComposeSignatureResolver {
    const val KEY_SIGNATURE_ENABLED = "sms_signature_enabled"
    const val KEY_GLOBAL_SIGNATURE = "sms_signature_global"
    const val KEY_SIM_SIGNATURE_PREFIX = "sms_signature_sim_"

    fun simSignatureKey(subscriptionId: Int): String = "$KEY_SIM_SIGNATURE_PREFIX$subscriptionId"

    fun resolveActiveSignature(
        isSignatureEnabled: Boolean,
        globalSignature: String,
        perSimSignatures: Map<Int, String>,
        selectedSubscriptionId: Int,
    ): String? {
        if (!isSignatureEnabled) return null
        val simSpecific =
            if (selectedSubscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                perSimSignatures[selectedSubscriptionId]?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return simSpecific ?: globalSignature.trim().takeIf { it.isNotEmpty() }
    }

    fun applySignatureToBody(
        body: String,
        activeSignature: String?,
    ): String {
        val cleanSig = activeSignature?.trim().orEmpty()
        if (body.isBlank() || cleanSig.isEmpty()) return body
        val trimmedEnd = body.trimEnd()
        if (trimmedEnd == cleanSig || trimmedEnd.endsWith("\n$cleanSig")) {
            return body
        }
        return "$body\n$cleanSig"
    }
}

object ComposeQuickReplyDefaults {
    val DEFAULT_TEMPLATES: List<String> =
        listOf(
            "On my way",
            "Call you back shortly",
            "Running a few minutes late",
            "Sounds good, thanks!",
            "Can't talk right now",
        )

    fun insertTemplate(
        currentBody: String,
        template: String,
    ): String {
        val cleanTemplate = template.trim()
        if (cleanTemplate.isEmpty()) return currentBody
        return when {
            currentBody.isBlank() -> cleanTemplate
            currentBody.endsWith(" ") || currentBody.endsWith("\n") -> currentBody + cleanTemplate
            else -> "$currentBody $cleanTemplate"
        }
    }
}

object ComposeVoiceTypingSupport {
    fun buildRecognizeSpeechIntent(prompt: String): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        }

    fun isRecognizerAvailable(
        context: Context,
        intent: Intent = buildRecognizeSpeechIntent(""),
    ): Boolean =
        runCatching {
            intent.resolveActivity(context.packageManager) != null
        }.getOrDefault(false)

    fun launchVoiceTyping(
        context: Context,
        prompt: String,
        launchIntent: (Intent) -> Unit,
        onUnavailable: () -> Unit,
    ) {
        val speechIntent = buildRecognizeSpeechIntent(prompt)
        if (!isRecognizerAvailable(context, speechIntent)) {
            onUnavailable()
            return
        }
        try {
            launchIntent(speechIntent)
        } catch (_: ActivityNotFoundException) {
            onUnavailable()
        } catch (_: SecurityException) {
            onUnavailable()
        }
    }

    fun extractSpokenText(
        resultCode: Int,
        data: Intent?,
    ): String? {
        if (resultCode != Activity.RESULT_OK || data == null) return null
        return data
            .getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun appendSpokenText(
        currentBody: String,
        spokenText: String,
    ): String = ComposeQuickReplyDefaults.insertTemplate(currentBody, spokenText)
}

@Composable
internal fun ComposeSignaturePreviewRow(
    activeSignature: String,
    onDisableSignatureClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(ComposeTestTags.SIGNATURE_PREVIEW),
        shape = RoundedCornerShape(10.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Draw,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.compose_signature_preview_format, activeSignature),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onDisableSignatureClick != null) {
                TextButton(
                    onClick = onDisableSignatureClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SIGNATURE_TOGGLE_BUTTON),
                ) {
                    Text(stringResource(R.string.compose_signature_hide_cta))
                }
            }
        }
    }
}

@Composable
internal fun ComposeQuickReplyTemplateStrip(
    templates: List<String>,
    onSelectTemplate: (String) -> Unit,
) {
    if (templates.isEmpty()) return
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag(ComposeTestTags.QUICK_REPLY_STRIP),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        templates.forEachIndexed { index, template ->
            AssistChip(
                onClick = { onSelectTemplate(template) },
                label = {
                    Text(
                        text = template,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.quickReplyChip(index)),
            )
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
