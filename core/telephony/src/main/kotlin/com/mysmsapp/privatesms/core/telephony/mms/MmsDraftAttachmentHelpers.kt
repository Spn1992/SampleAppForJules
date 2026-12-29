package com.mysmsapp.privatesms.core.telephony.mms

import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import java.util.Locale

/**
 * Result of strictly loading every staged [DraftMmsAttachment] before MMS dispatch.
 * Never silently drops unreadable attachments.
 */
sealed interface StrictMmsAttachmentBatchResult {
    data class Loaded(
        val inputs: List<MmsAttachmentInput>,
    ) : StrictMmsAttachmentBatchResult

    data class Failed(
        val unreadableAttachments: List<DraftMmsAttachment>,
    ) : StrictMmsAttachmentBatchResult {
        fun formatErrorMessage(): String {
            val names =
                unreadableAttachments
                    .map { sanitizeDraftAttachmentDisplayName(it.displayName) }
                    .distinct()
            return when (names.size) {
                0 -> "Could not read selected attachment. Please pick the file again."
                1 -> "Could not read attachment (${names.first()}). Remove or re-select it before sending."
                else ->
                    "Could not read ${names.size} attachments (${names.joinToString(", ")}). " +
                        "Remove or re-select them before sending."
            }
        }
    }
}

private fun sanitizeDraftAttachmentDisplayName(rawName: String): String {
    val trimmed = rawName.trim()
    if (trimmed.isEmpty()) return DEFAULT_FALLBACK_ATTACHMENT_NAME
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower.startsWith("content://") || lower.startsWith("file://")) {
        return DEFAULT_FALLBACK_ATTACHMENT_NAME
    }
    return trimmed
}

/**
 * Strictly loads every attachment in [attachments] via [attachmentUriLoader].
 * If any attachment cannot be parsed or read, returns [StrictMmsAttachmentBatchResult.Failed]
 * with all unreadable entries instead of silently dropping them.
 */
fun loadDraftMmsAttachmentsStrict(
    attachments: List<DraftMmsAttachment>,
    attachmentUriLoader: MmsAttachmentUriLoader?,
): StrictMmsAttachmentBatchResult {
    if (attachments.isEmpty()) {
        return StrictMmsAttachmentBatchResult.Loaded(emptyList())
    }
    if (attachmentUriLoader == null) {
        return StrictMmsAttachmentBatchResult.Failed(attachments)
    }
    val loaded = ArrayList<MmsAttachmentInput>(attachments.size)
    val unreadable = ArrayList<DraftMmsAttachment>()
    for (attachment in attachments) {
        val parsedUri = runCatching { attachment.uri.toUri() }.getOrNull()
        val input =
            parsedUri?.let { uri ->
                runCatching { attachmentUriLoader.readAttachmentInput(uri) }.getOrNull()
            }
        if (input != null) {
            loaded += input
        } else {
            unreadable += attachment
        }
    }
    return if (unreadable.isNotEmpty()) {
        StrictMmsAttachmentBatchResult.Failed(unreadable)
    } else {
        StrictMmsAttachmentBatchResult.Loaded(loaded)
    }
}

/**
 * Pure result of adding or removing a [DraftMmsAttachment] in a draft attachment list.
 */
data class MmsAttachmentListTransition(
    val attachments: List<DraftMmsAttachment>,
    val changed: Boolean,
    val shouldRecalculateBudget: Boolean,
)

/**
 * Inspects [uri] using [attachmentUriLoader] when available, falling back to a default
 * [DraftMmsAttachment] with `image/jpeg` and `"attachment"` when metadata is unavailable.
 */
fun inspectDraftAttachmentWithFallback(
    uri: Uri,
    attachmentUriLoader: MmsAttachmentUriLoader?,
): DraftMmsAttachment =
    attachmentUriLoader?.inspectUri(uri) ?: DraftMmsAttachment(
        uri = uri.toString(),
        contentType = DEFAULT_FALLBACK_ATTACHMENT_MIME,
        displayName =
            uri.lastPathSegment
                ?.substringAfterLast('/')
                .orEmpty()
                .ifBlank { DEFAULT_FALLBACK_ATTACHMENT_NAME },
    )

/**
 * Appends [attachment] to [current] only if no existing entry has the same [DraftMmsAttachment.uri].
 */
fun appendDraftAttachmentIfAbsent(
    current: List<DraftMmsAttachment>,
    attachment: DraftMmsAttachment,
): MmsAttachmentListTransition =
    if (current.any { it.uri == attachment.uri }) {
        MmsAttachmentListTransition(
            attachments = current,
            changed = false,
            shouldRecalculateBudget = false,
        )
    } else {
        MmsAttachmentListTransition(
            attachments = current + attachment,
            changed = true,
            shouldRecalculateBudget = true,
        )
    }

/**
 * Removes any entry matching [uriString] from [current] and signals whether budget
 * recalculation is needed for remaining attachments.
 */
fun removeDraftAttachmentByUri(
    current: List<DraftMmsAttachment>,
    uriString: String,
): MmsAttachmentListTransition {
    val remaining = current.filterNot { it.uri == uriString }
    return MmsAttachmentListTransition(
        attachments = remaining,
        changed = remaining.size != current.size,
        shouldRecalculateBudget = remaining.isNotEmpty(),
    )
}

/**
 * Atomically replaces the first entry matching [oldUri] in [current] with [replacement] while
 * preserving attachment order. Returns `changed = false` if [oldUri] is no longer present.
 */
fun replaceDraftAttachmentByUri(
    current: List<DraftMmsAttachment>,
    oldUri: String,
    replacement: DraftMmsAttachment,
): MmsAttachmentListTransition {
    val targetIndex = current.indexOfFirst { it.uri == oldUri }
    if (targetIndex < 0) {
        return MmsAttachmentListTransition(
            attachments = current,
            changed = false,
            shouldRecalculateBudget = false,
        )
    }
    val updated = current.toMutableList()
    updated[targetIndex] = replacement
    return MmsAttachmentListTransition(
        attachments = updated,
        changed = true,
        shouldRecalculateBudget = true,
    )
}

/**
 * Returns `true` when [oldUri] is an encrypted staged draft token URI that is no longer
 * referenced by any entry in [remainingAttachments] and is therefore safe to delete.
 */
fun shouldDeleteSupersededStagedAttachment(
    oldUri: String,
    remainingAttachments: List<DraftMmsAttachment>,
): Boolean =
    MmsDraftAttachmentCodec.isStagedDraftTokenUri(oldUri) &&
        remainingAttachments.none { it.uri == oldUri }

/**
 * Stateless carrier MMS draft budget estimation shared by compose and conversation reply.
 * Uses [MmsDraftBudgetEstimator.estimateBudget] when both [carrierConfigResolver] and
 * [attachmentUriLoader] are present; otherwise resolves `maxMessageSizeBytes` using
 * [SubscriptionManager.DEFAULT_SUBSCRIPTION_ID] for negative [subscriptionId] values and
 * falls back to [MmsDraftBudgetState.fromFallbackSizes].
 */
@Suppress("LongParameterList")
fun estimateDraftMmsBudget(
    attachments: List<DraftMmsAttachment>,
    textBody: String,
    subscriptionId: Int,
    carrierConfigResolver: MmsCarrierConfigResolver?,
    attachmentUriLoader: MmsAttachmentUriLoader?,
    attachmentPreparer: MmsAttachmentPreparer,
): MmsDraftBudgetState {
    if (carrierConfigResolver != null && attachmentUriLoader != null) {
        return MmsDraftBudgetEstimator(
            attachmentPreparer = attachmentPreparer,
            carrierConfigResolver = carrierConfigResolver,
            attachmentUriLoader = attachmentUriLoader,
        ).estimateBudget(
            attachments = attachments,
            textBody = textBody,
            subscriptionId = subscriptionId,
        )
    }
    val maxBytes =
        carrierConfigResolver?.let { resolver ->
            val effectiveSubId =
                if (subscriptionId >= 0) {
                    subscriptionId
                } else {
                    SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
                }
            runCatching { resolver.resolveForSubscription(effectiveSubId).maxMessageSizeBytes }.getOrNull()
        } ?: MmsCarrierConfig.DEFAULT_MAX_MESSAGE_SIZE_BYTES
    return MmsDraftBudgetState.fromFallbackSizes(
        attachments = attachments,
        textBody = textBody,
        maxMessageSizeBytes = maxBytes,
    )
}

private const val DEFAULT_FALLBACK_ATTACHMENT_MIME = "image/jpeg"
private const val DEFAULT_FALLBACK_ATTACHMENT_NAME = "attachment"
