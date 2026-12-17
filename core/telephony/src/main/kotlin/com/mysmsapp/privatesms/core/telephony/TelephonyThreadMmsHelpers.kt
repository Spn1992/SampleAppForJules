package com.mysmsapp.privatesms.core.telephony

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import java.util.Locale

internal const val MMS_MAX_IN_CLAUSE_CHUNK_SIZE = 200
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

internal class MmsBatchQuerySpec(
    val uri: Uri,
    val msgIdColumn: String,
    val projection: Array<String>,
    val requiredColumns: List<String>,
    val sortOrder: String? = null,
    val chunkSize: Int = MMS_MAX_IN_CLAUSE_CHUNK_SIZE,
) {
    fun <T> queryWithFallback(
        contentResolver: ContentResolver,
        mmsIds: Collection<Long>,
        readChunk: (cursor: Cursor, chunk: List<Long>, idSet: Set<Long>, resolved: MutableMap<Long, T>) -> Boolean,
        fallbackForMessage: (mmsId: Long) -> T,
    ): Map<Long, T> {
        val distinctIds = mmsIds.distinct()
        if (distinctIds.isEmpty()) return emptyMap()

        val resolved = HashMap<Long, T>(distinctIds.size)
        var collectionSupported = true

        for (chunk in distinctIds.chunked(chunkSize)) {
            if (collectionSupported && tryQueryChunk(contentResolver, chunk, resolved, readChunk)) {
                continue
            }
            collectionSupported = false
            for (mmsId in chunk) {
                resolved[mmsId] = fallbackForMessage(mmsId)
            }
        }
        return resolved
    }

    private fun <T> tryQueryChunk(
        contentResolver: ContentResolver,
        chunk: List<Long>,
        resolved: MutableMap<Long, T>,
        readChunk: (cursor: Cursor, chunk: List<Long>, idSet: Set<Long>, resolved: MutableMap<Long, T>) -> Boolean,
    ): Boolean {
        val idSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "$msgIdColumn IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()

        return try {
            var chunkSucceeded = false
            contentResolver
                .query(
                    uri,
                    projection,
                    selection,
                    selectionArgs,
                    sortOrder,
                )?.use { cursor ->
                    if (requiredColumns.all { cursor.getColumnIndex(it) >= 0 }) {
                        chunkSucceeded = readChunk(cursor, chunk, idSet, resolved)
                    }
                }
            chunkSucceeded
        } catch (_: Exception) {
            false
        }
    }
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
) {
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

internal fun readMmsHeaderRow(
    cursor: Cursor,
    threadIdFilter: Long,
    beforeTimestampEpochMs: Long?,
    beforeCursor: ThreadMessageCursor? = null,
    pendingOnly: Boolean,
): RawThreadMmsHeader? {
    val mmsId = cursor.getMmsLongOrDefault(BaseColumns._ID, 0L)
    val rowThreadId = cursor.getMmsLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
    if (mmsId <= 0L || (threadIdFilter > 0L && rowThreadId != threadIdFilter)) return null

    val timestamps = cursor.readMmsTimestamps()
    val effectiveDate = if (timestamps.date.value > 0L) timestamps.date.value else timestamps.dateSent.value
    val outsideKeyset =
        when {
            beforeCursor != null -> !beforeCursor.isStrictlyAfter(effectiveDate, mmsId, isMms = true)
            beforeTimestampEpochMs != null -> effectiveDate >= beforeTimestampEpochMs
            else -> false
        }
    if (outsideKeyset) return null

    val msgBox = cursor.getMmsIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
    val mmsType = cursor.getMmsIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
    val status = cursor.getMmsIntOrDefault(Telephony.Mms.STATUS, 0)
    val isOutboundBox = msgBox in OUTBOUND_MMS_BOXES
    val contentLocation = cursor.getMmsStringOrEmpty(Telephony.Mms.CONTENT_LOCATION).trim().takeIf { it.isNotEmpty() }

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
        subId = cursor.getMmsIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1),
        isRead = cursor.getMmsIntOrDefault(Telephony.Mms.READ, 1) != 0,
        subject = cursor.getMmsStringOrEmpty(Telephony.Mms.SUBJECT).trim().takeIf { it.isNotEmpty() },
        messageSize = cursor.getMmsLongOrDefault(Telephony.Mms.MESSAGE_SIZE, 0L),
        contentLocation = contentLocation,
        transactionId = cursor.getMmsStringOrEmpty(Telephony.Mms.TRANSACTION_ID).trim().takeIf { it.isNotEmpty() },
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
        val mmsId = cursor.getMmsLongOrDefault(Telephony.Mms.Addr.MSG_ID, -1L)
        if (mmsId !in idSet) continue
        sawMatchingRow = true
        val addr = cursor.getMmsStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
        if (addr.isEmpty() || addr.equals(MMS_INSERT_ADDRESS_TOKEN, ignoreCase = true)) continue
        val type = cursor.getMmsIntOrDefault(Telephony.Mms.Addr.TYPE, 0)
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
        if (preferRecipient) {
            dedupedRecipients.firstOrNull()
                ?: fromAddress
                ?: fallbackAddress.orEmpty()
        } else {
            fromAddress
                ?: dedupedRecipients.firstOrNull()
                ?: fallbackAddress.orEmpty()
        }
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
    attachmentsById: MutableMap<Long, MutableList<ThreadMmsPart>>,
) {
    while (cursor.moveToNext()) {
        val mmsId = cursor.getMmsLongOrDefault(Telephony.Mms.Part.MSG_ID, -1L)
        if (mmsId !in idSet) continue
        val partId = cursor.getMmsLongOrDefault(BaseColumns._ID, 0L)
        val contentType =
            cursor.getMmsStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE).trim().lowercase(Locale.ROOT)
        if (contentType.isEmpty() || contentType == MMS_MIME_SMIL) continue

        if (contentType == MMS_MIME_TEXT_PLAIN) {
            val txt = cursor.getMmsStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
            if (txt.isNotEmpty()) {
                textById.getOrPut(mmsId) { ArrayList() } += txt
            }
        } else if (partId > 0L) {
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

internal fun readMmsPartFilename(cursor: Cursor): String? =
    cursor
        .getMmsStringOrEmpty(Telephony.Mms.Part.FILENAME)
        .trim()
        .ifEmpty { cursor.getMmsStringOrEmpty(Telephony.Mms.Part.NAME).trim() }
        .ifEmpty { cursor.getMmsStringOrEmpty(Telephony.Mms.Part.CONTENT_LOCATION).trim() }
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
