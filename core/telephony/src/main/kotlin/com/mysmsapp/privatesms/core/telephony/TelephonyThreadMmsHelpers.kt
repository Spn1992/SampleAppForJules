package com.mysmsapp.privatesms.core.telephony

import android.database.Cursor
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import java.util.Locale

internal const val MMS_MAX_IN_CLAUSE_CHUNK_SIZE = MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE
internal const val MMS_INSERT_ADDRESS_TOKEN = "insert-address-token"
internal const val MMS_MIME_SMIL = "application/smil"
internal const val MMS_MIME_TEXT_PLAIN = "text/plain"
internal const val MMS_ADDR_TYPE_BCC = 129 // PduHeaders.BCC (0x81)
internal const val MMS_ADDR_TYPE_CC = 130 // PduHeaders.CC (0x82)
internal const val MMS_ADDR_TYPE_FROM = 137 // PduHeaders.FROM (0x89)
internal const val MMS_ADDR_TYPE_TO = 151 // PduHeaders.TO (0x97)

internal data class QueriedMmsAddresses(
    val primaryAddress: String,
    val fromAddress: String?,
    val recipientAddresses: List<String>,
    val participantAddresses: List<String>,
)

internal class BatchAddrAccumulators(
    initialCapacity: Int,
) {
    val fromById: MutableMap<Long, String> = HashMap(initialCapacity)
    val recipientsById: MutableMap<Long, MutableList<String>> = HashMap(initialCapacity)
    val fallbackById: MutableMap<Long, String> = HashMap(initialCapacity)
}

internal const val MMS_MESSAGE_TYPE_NOTIFICATION_IND = 130 // 0x82
internal const val MMS_STATUS_DOWNLOADING = 129 // 0x81
internal const val MMS_STATUS_TRANSIENT_FAILURE = 130 // 0x82
internal const val MMS_STATUS_PERMANENT_FAILURE = 135 // 0x87
private const val MILLIS_PER_SECOND = 1_000L
private val OUTBOUND_MMS_BOXES =
    intArrayOf(
        Telephony.Mms.MESSAGE_BOX_SENT,
        Telephony.Mms.MESSAGE_BOX_OUTBOX,
        Telephony.Mms.MESSAGE_BOX_FAILED,
    )

internal fun appendMmsKeysetClause(
    clauses: MutableList<String>,
    args: MutableList<String>,
    beforeTimestampEpochMs: Long?,
    beforeCursor: ThreadMessageCursor?,
    minTimestampEpochMs: Long? = null,
) {
    if (minTimestampEpochMs != null) {
        val minSeconds = EpochMillis(minTimestampEpochMs.coerceAtLeast(0L)).toMmsProviderSeconds()
        clauses += "${Telephony.Mms.DATE} >= ?"
        args += minSeconds.toString()
    }
    if (beforeCursor != null) {
        val cursorSeconds = EpochMillis(beforeCursor.timestampEpochMs).toMmsProviderSeconds()
        if (beforeCursor.timestampEpochMs % MILLIS_PER_SECOND != 0L) {
            clauses += "${Telephony.Mms.DATE} <= ?"
            args += cursorSeconds.toString()
        } else {
            clauses += "(${Telephony.Mms.DATE} < ? OR (${Telephony.Mms.DATE} = ? AND ${BaseColumns._ID} < ?))"
            args += cursorSeconds.toString()
            args += cursorSeconds.toString()
            args += beforeCursor.providerId.toString()
        }
        return
    }
    if (beforeTimestampEpochMs != null) {
        val beforeSeconds = EpochMillis(beforeTimestampEpochMs).toMmsProviderSeconds()
        val op = if (beforeTimestampEpochMs % MILLIS_PER_SECOND == 0L) "<" else "<="
        clauses += "${Telephony.Mms.DATE} $op ?"
        args += beforeSeconds.toString()
    }
}

@Suppress("LongParameterList")
internal fun readMmsHeaderRow(
    cursor: Cursor,
    threadIdFilter: Long,
    beforeTimestampEpochMs: Long?,
    beforeCursor: ThreadMessageCursor? = null,
    minTimestampEpochMs: Long? = null,
    pendingOnly: Boolean,
): RawThreadMmsHeader? {
    val mmsId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
    val rowThreadId = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
    if (mmsId <= 0L || (threadIdFilter > 0L && rowThreadId != threadIdFilter)) return null

    val timestamps = cursor.readMmsTimestamps()
    val effectiveDate = if (timestamps.date.value > 0L) timestamps.date.value else timestamps.dateSent.value
    if (isMmsHeaderOutsideBounds(effectiveDate, mmsId, beforeTimestampEpochMs, beforeCursor, minTimestampEpochMs)) {
        return null
    }

    val msgBox = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
    val mmsType = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
    val status = cursor.getIntOrDefault(Telephony.Mms.STATUS, 0)
    val isOutboundBox = msgBox in OUTBOUND_MMS_BOXES
    val contentLocation = cursor.getStringOrEmpty(Telephony.Mms.CONTENT_LOCATION).trim().takeIf { it.isNotEmpty() }

    if (pendingOnly) {
        val state = resolveMmsDownloadStateModel(mmsType, status)
        val isPending =
            !isOutboundBox &&
                !contentLocation.isNullOrBlank() &&
                (state == MmsDownloadState.RETRYABLE_FAILURE || state == MmsDownloadState.DOWNLOADING)
        if (!isPending) return null
    }

    return RawThreadMmsHeader(
        mmsId = mmsId,
        threadId = rowThreadId,
        msgBox = msgBox,
        mmsType = mmsType,
        status = status,
        isOutboundBox = isOutboundBox,
        effectiveDate = effectiveDate,
        subId = cursor.getIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1),
        isRead = cursor.getIntOrDefault(Telephony.Mms.READ, 1) != 0,
        subject = cursor.getStringOrEmpty(Telephony.Mms.SUBJECT).trim().takeIf { it.isNotEmpty() },
        messageSize = cursor.getLongOrDefault(Telephony.Mms.MESSAGE_SIZE, 0L),
        contentLocation = contentLocation,
        transactionId = cursor.getStringOrEmpty(Telephony.Mms.TRANSACTION_ID).trim().takeIf { it.isNotEmpty() },
    )
}

internal fun buildHydratedMmsRecord(
    header: RawThreadMmsHeader,
    resolvedAddresses: QueriedMmsAddresses?,
    normalizedFallback: String,
    partsResult: QueriedMmsParts,
): ThreadSmsRecord {
    val downloadState =
        if (header.isOutboundBox) {
            MmsDownloadState.NOT_APPLICABLE
        } else {
            resolveMmsDownloadStateModel(header.mmsType, header.status)
        }
    val bodyText =
        when {
            !partsResult.captionText.isNullOrBlank() && !header.subject.isNullOrBlank() ->
                "${header.subject} · ${partsResult.captionText}"
            !partsResult.captionText.isNullOrBlank() -> partsResult.captionText
            !header.subject.isNullOrBlank() -> header.subject
            else -> ""
        }
    val primaryAddress = resolvedAddresses?.primaryAddress?.ifEmpty { normalizedFallback } ?: normalizedFallback
    val participants = resolvedAddresses?.participantAddresses.orEmpty()
    return ThreadSmsRecord(
        providerId = header.mmsId,
        threadId = header.threadId,
        address = primaryAddress,
        participantAddresses = participants,
        body = bodyText,
        timestampEpochMs = header.effectiveDate,
        smsType = mapMmsMessageBoxToSmsType(header.msgBox),
        subId = header.subId,
        isRead = header.isRead,
        isMms = true,
        mmsParts = partsResult.attachments,
        mmsDownloadState = downloadState,
        mmsContentLocation = header.contentLocation,
        mmsTransactionId = header.transactionId,
        mmsMessageSizeBytes = header.messageSize,
        mmsSubject = header.subject,
    )
}

internal fun readBatchAddrRowsInto(
    cursor: Cursor,
    idSet: Set<Long>,
    accumulators: BatchAddrAccumulators,
): Boolean {
    var sawMatchingRow = false
    while (cursor.moveToNext()) {
        val mmsId = cursor.getLongOrDefault(Telephony.Mms.Addr.MSG_ID, -1L)
        if (mmsId !in idSet) continue
        sawMatchingRow = true
        val addr = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
        if (addr.isEmpty() || addr.equals(MMS_INSERT_ADDRESS_TOKEN, ignoreCase = true)) continue
        val type = cursor.getIntOrDefault(Telephony.Mms.Addr.TYPE, 0)
        when (type) {
            MMS_ADDR_TYPE_FROM -> accumulators.fromById.putIfAbsent(mmsId, addr)
            MMS_ADDR_TYPE_TO,
            MMS_ADDR_TYPE_CC,
            MMS_ADDR_TYPE_BCC,
            -> accumulators.recipientsById.getOrPut(mmsId) { ArrayList() } += addr
            else -> accumulators.fallbackById.putIfAbsent(mmsId, addr)
        }
    }
    return sawMatchingRow
}

internal fun buildQueriedMmsAddresses(
    fromAddress: String?,
    recipientAddresses: List<String>,
    fallbackAddress: String?,
    preferRecipient: Boolean,
    normalizeAddress: (String) -> String,
): QueriedMmsAddresses {
    val dedupedRecipients = deduplicateAddresses(recipientAddresses, normalizeAddress)
    val primary =
        MmsBatchQueryHelper.selectPreferredMmsAddress(
            fromAddress = fromAddress,
            recipientAddress = dedupedRecipients.firstOrNull(),
            fallbackAddress = fallbackAddress,
            preferRecipient = preferRecipient,
        )
    val allCandidates = ArrayList<String>(dedupedRecipients.size + 2)
    if (!fromAddress.isNullOrBlank()) allCandidates += fromAddress
    allCandidates += dedupedRecipients
    if (!fallbackAddress.isNullOrBlank()) allCandidates += fallbackAddress
    return QueriedMmsAddresses(
        primaryAddress = primary,
        fromAddress = fromAddress,
        recipientAddresses = dedupedRecipients,
        participantAddresses = deduplicateAddresses(allCandidates, normalizeAddress),
    )
}

internal fun deduplicateAddresses(
    addresses: List<String>,
    normalizeAddress: (String) -> String,
): List<String> {
    if (addresses.isEmpty()) return emptyList()
    val seenKeys = LinkedHashSet<String>(addresses.size)
    val result = ArrayList<String>(addresses.size)
    for (raw in addresses) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals(MMS_INSERT_ADDRESS_TOKEN, ignoreCase = true)) continue
        val key = normalizeAddress(trimmed).ifEmpty { trimmed.uppercase(Locale.ROOT) }
        if (seenKeys.add(key)) {
            result += trimmed
        }
    }
    return result
}

internal fun readBatchPartRowsInto(
    cursor: Cursor,
    idSet: Set<Long>,
    textById: MutableMap<Long, MutableList<String>>,
    attachmentsById: MutableMap<Long, MutableList<ThreadMmsPart>>? = null,
) {
    while (cursor.moveToNext()) {
        val mmsId = cursor.getLongOrDefault(Telephony.Mms.Part.MSG_ID, -1L)
        if (mmsId !in idSet) continue
        val contentType =
            cursor.getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE).trim().lowercase(Locale.ROOT)
        if (contentType.isEmpty() || contentType == MMS_MIME_SMIL) continue

        if (contentType == MMS_MIME_TEXT_PLAIN) {
            val txt = cursor.getStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
            if (txt.isNotEmpty()) {
                textById.getOrPut(mmsId) { ArrayList() } += txt
            }
        } else if (attachmentsById != null) {
            val partId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
            if (partId > 0L) {
                attachmentsById.getOrPut(mmsId) { ArrayList() } +=
                    ThreadMmsPart(
                        partId = partId,
                        partUri = MmsUris.singlePartUri(partId),
                        contentType = contentType,
                        filename = readMmsPartFilename(cursor),
                        text = null,
                    )
            }
        }
    }
}

internal fun readMmsPartFilename(cursor: Cursor): String? =
    cursor
        .getStringOrEmpty(Telephony.Mms.Part.FILENAME)
        .trim()
        .ifEmpty { cursor.getStringOrEmpty(Telephony.Mms.Part.NAME).trim() }
        .ifEmpty { cursor.getStringOrEmpty(Telephony.Mms.Part.CONTENT_LOCATION).trim() }
        .takeIf { it.isNotEmpty() }

internal fun mapMmsMessageBoxToSmsType(messageBox: Int): Int =
    when (messageBox) {
        Telephony.Mms.MESSAGE_BOX_SENT -> Telephony.Sms.MESSAGE_TYPE_SENT
        Telephony.Mms.MESSAGE_BOX_OUTBOX -> Telephony.Sms.MESSAGE_TYPE_OUTBOX
        Telephony.Mms.MESSAGE_BOX_FAILED -> Telephony.Sms.MESSAGE_TYPE_FAILED
        Telephony.Mms.MESSAGE_BOX_DRAFTS -> Telephony.Sms.MESSAGE_TYPE_DRAFT
        else -> Telephony.Sms.MESSAGE_TYPE_INBOX
    }

internal fun resolveMmsDownloadStateModel(
    messageType: Int,
    status: Int,
): MmsDownloadState =
    when {
        status == MMS_STATUS_TRANSIENT_FAILURE || status == MMS_STATUS_PERMANENT_FAILURE ->
            MmsDownloadState.RETRYABLE_FAILURE
        messageType == MMS_MESSAGE_TYPE_NOTIFICATION_IND && status == MMS_STATUS_DOWNLOADING ->
            MmsDownloadState.DOWNLOADING
        messageType == MMS_MESSAGE_TYPE_NOTIFICATION_IND ->
            MmsDownloadState.RETRYABLE_FAILURE
        else -> MmsDownloadState.DOWNLOADED
    }
