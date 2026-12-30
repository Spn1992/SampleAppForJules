package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.provider.Telephony
import androidx.compose.runtime.Immutable
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState

private const val GROUP_MMS_FALLBACK_ADDRESS = "Group MMS"

/**
 * Delivery and radio transmission status for a message inside a Private Vault conversation thread.
 */
enum class VaultMessageSendStatus {
    INBOUND,
    SENDING,
    SENT,
    DELIVERED,
    FAILED,
}

/**
 * Maps an encrypted [ArchivedSmsEnvelopeEntity] to its user-visible [VaultMessageSendStatus].
 */
fun ArchivedSmsEnvelopeEntity.toVaultSendStatus(): VaultMessageSendStatus =
    when (smsType) {
        Telephony.Sms.MESSAGE_TYPE_INBOX -> VaultMessageSendStatus.INBOUND
        Telephony.Sms.MESSAGE_TYPE_FAILED -> VaultMessageSendStatus.FAILED
        Telephony.Sms.MESSAGE_TYPE_OUTBOX,
        Telephony.Sms.MESSAGE_TYPE_QUEUED,
        -> VaultMessageSendStatus.SENDING
        Telephony.Sms.MESSAGE_TYPE_SENT ->
            if (status == Telephony.Sms.STATUS_COMPLETE) {
                VaultMessageSendStatus.DELIVERED
            } else {
                VaultMessageSendStatus.SENT
            }
        else -> VaultMessageSendStatus.SENT
    }

/**
 * Maps an encrypted [ArchivedMmsPduEntity] to its user-visible [VaultMessageSendStatus].
 */
fun ArchivedMmsPduEntity.toVaultSendStatus(): VaultMessageSendStatus =
    when (msgBox) {
        Telephony.Mms.MESSAGE_BOX_INBOX -> VaultMessageSendStatus.INBOUND
        Telephony.Mms.MESSAGE_BOX_FAILED -> VaultMessageSendStatus.FAILED
        Telephony.Mms.MESSAGE_BOX_OUTBOX -> VaultMessageSendStatus.SENDING
        Telephony.Mms.MESSAGE_BOX_SENT -> VaultMessageSendStatus.SENT
        else -> VaultMessageSendStatus.SENT
    }

/**
 * Conversation-level summary displayed on the Private Vault home screen.
 */
@Immutable
data class PrivateVaultThreadSummary(
    val threadKey: String,
    val threadId: Long,
    val address: String,
    val normalizedAddress: String,
    val displayTitle: String,
    val latestMessage: MessageMetaRecord? = null,
    val messages: List<MessageMetaRecord> = emptyList(),
    val replyAddress: String? = resolveSingleSmsReplyAddress(address),
) {
    val messageCount: Int
        get() = messages.size

    val latestTimestampMillis: Long
        get() = latestMessage?.timestampMillis ?: 0L

    val latestPreview: String
        get() = latestMessage?.previewSummary.orEmpty()

    val messageIds: List<Long>
        get() = messages.map { it.messageMetaId }
}

/**
 * Hydrated chronological message item rendered inside [PrivateVaultConversationScreen].
 */
@Immutable
data class PrivateVaultConversationItem(
    val meta: MessageMetaRecord,
    val bodyText: String,
    val subject: String? = null,
    val attachments: List<VaultAttachmentMetadata> = emptyList(),
    val isOutbound: Boolean = meta.isOutbound == true,
    val sendStatus: VaultMessageSendStatus =
        if (meta.isOutbound == true) VaultMessageSendStatus.SENT else VaultMessageSendStatus.INBOUND,
    val timestampMillis: Long = meta.timestampMillis,
    val subscriptionId: Int? = meta.subscriptionId,
    val simSlot: Int? = meta.simSlot,
    val failureDetails: SmsSendFailureDetails? = null,
    val mmsFailureState: MmsUiErrorState? = null,
)

internal fun resolveVaultSmsFailureDetailsMessage(
    context: Context,
    details: SmsSendFailureDetails?,
): String? {
    val failure = details ?: return null
    if (failure.messageResId == 0) return null
    return runCatching { failure.resolveMessage(context) }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
}

internal fun resolveVaultSmsFailureMessage(
    context: Context,
    details: SmsSendFailureDetails?,
    fallbackReason: String?,
    defaultMessage: String,
    mmsFailureState: MmsUiErrorState? = null,
): String =
    mmsFailureState?.let { mmsFailure ->
        runCatching { MmsErrorMapper.localize(context, mmsFailure).userMessage }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: mmsFailure.userMessage.takeIf { it.isNotBlank() }
    } ?: resolveVaultSmsFailureDetailsMessage(context, details)
        ?: fallbackReason?.trim()?.takeIf { it.isNotBlank() }
        ?: defaultMessage

@Volatile
internal var onGroupVaultMessagesByThreadInvokedForTest: ((List<MessageMetaRecord>) -> Unit)? = null

/**
 * Groups flat vaulted [MessageMetaRecord] rows into conversation threads ordered by latest
 * message timestamp descending, while preserving chronological order within each thread.
 */
fun groupVaultMessagesByThread(messages: List<MessageMetaRecord>): List<PrivateVaultThreadSummary> {
    onGroupVaultMessagesByThreadInvokedForTest?.invoke(messages)
    if (messages.isEmpty()) return emptyList()

    val normalizedAddressCache = HashMap<String, String>()
    val normalizeAddress: (String) -> String = { rawAddress ->
        normalizedAddressCache.getOrPut(rawAddress) {
            SenderAddressNormalizer.DEFAULT.normalize(rawAddress)
        }
    }

    val canonicalThreadIdByAddress = buildCanonicalThreadIdMap(messages, normalizeAddress)
    val grouped = LinkedHashMap<String, MutableList<MessageMetaRecord>>()
    for (msg in messages) {
        val key = resolveVaultThreadKey(msg, canonicalThreadIdByAddress, normalizeAddress)
        grouped.getOrPut(key) { ArrayList() }.add(msg)
    }

    return grouped.entries
        .map { (key, threadMessages) -> buildPrivateVaultThreadSummary(key, threadMessages, normalizeAddress) }
        .sortedWith(
            compareByDescending<PrivateVaultThreadSummary> { it.latestTimestampMillis }
                .thenByDescending { it.latestMessage?.messageMetaId ?: 0L },
        )
}

private fun buildCanonicalThreadIdMap(
    messages: List<MessageMetaRecord>,
    normalizeAddress: (String) -> String,
): Map<String, Long> {
    val map = HashMap<String, Long>()
    for (msg in messages) {
        if (msg.threadId <= 0L) continue
        val normalized = normalizeAddress(msg.address)
        if (normalized.isNotEmpty() && !map.containsKey(normalized)) {
            map[normalized] = msg.threadId
        }
    }
    return map
}

private fun resolveVaultThreadKey(
    msg: MessageMetaRecord,
    canonicalThreadIdByAddress: Map<String, Long>,
    normalizeAddress: (String) -> String,
): String {
    val normalized = normalizeAddress(msg.address)
    val effectiveThreadId =
        when {
            msg.threadId > 0L -> msg.threadId
            normalized.isNotEmpty() -> canonicalThreadIdByAddress[normalized] ?: 0L
            else -> 0L
        }
    return when {
        effectiveThreadId > 0L -> "thread:$effectiveThreadId"
        normalized.isNotEmpty() -> "addr:$normalized"
        else -> "meta:${msg.messageMetaId}"
    }
}

private fun buildPrivateVaultThreadSummary(
    key: String,
    threadMessages: List<MessageMetaRecord>,
    normalizeAddress: (String) -> String,
): PrivateVaultThreadSummary {
    val chronological =
        threadMessages.sortedWith(
            compareBy<MessageMetaRecord> { it.timestampMillis }.thenBy { it.messageMetaId },
        )
    val latest = chronological.last()
    val resolvedThreadId =
        chronological.lastOrNull { it.threadId > 0L }?.threadId ?: latest.threadId
    val resolvedAddress =
        chronological.lastOrNull { it.address.isNotBlank() }?.address ?: latest.address
    val resolvedReplyAddress = resolveVaultThreadReplyAddress(chronological, normalizeAddress)
    val normalized = normalizeAddress(resolvedAddress)
    val resolvedTitle =
        chronological
            .lastOrNull { it.displayTitle.isNotBlank() && it.displayTitle != it.address }
            ?.displayTitle
            ?: chronological.lastOrNull { it.displayTitle.isNotBlank() }?.displayTitle
            ?: resolvedAddress
    return PrivateVaultThreadSummary(
        threadKey = key,
        threadId = resolvedThreadId,
        address = resolvedAddress,
        normalizedAddress = normalized,
        displayTitle = resolvedTitle,
        latestMessage = latest,
        messages = chronological,
        replyAddress = resolvedReplyAddress,
    )
}

internal fun resolveSingleSmsReplyAddress(rawAddress: String): String? {
    val trimmed = rawAddress.trim()
    if (trimmed.isEmpty()) return null
    if (',' in trimmed || ';' in trimmed) return null
    if (trimmed.contains(GROUP_MMS_FALLBACK_ADDRESS, ignoreCase = true)) return null
    if (SenderAddressNormalizer.DEFAULT.normalize(trimmed).isEmpty()) return null
    return trimmed
}

private fun resolveVaultThreadReplyAddress(
    chronological: List<MessageMetaRecord>,
    normalizeAddress: (String) -> String,
): String? {
    var fallbackReplyAddress: String? = null
    for (index in chronological.lastIndex downTo 0) {
        val message = chronological[index]
        val trimmed = message.address.trim()
        val isSingleAddress =
            trimmed.isNotEmpty() &&
                ',' !in trimmed &&
                ';' !in trimmed &&
                !trimmed.contains(GROUP_MMS_FALLBACK_ADDRESS, ignoreCase = true) &&
                normalizeAddress(message.address).isNotEmpty()
        if (!isSingleAddress) continue
        if (message.protocol == MessageProtocol.SMS) {
            return trimmed
        }
        if (fallbackReplyAddress == null) {
            fallbackReplyAddress = trimmed
        }
    }
    return fallbackReplyAddress
}
