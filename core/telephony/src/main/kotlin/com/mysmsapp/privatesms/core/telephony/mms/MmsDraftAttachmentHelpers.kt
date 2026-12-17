package com.mysmsapp.privatesms.core.telephony.mms

import android.net.Uri
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver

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
