package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import java.util.Locale

internal data class RawThreadMmsHeader(
    val mmsId: Long,
    val threadId: Long,
    val msgBox: Int,
    val mmsType: Int,
    val status: Int,
    val isOutboundBox: Boolean,
    val effectiveDate: Long,
    val subId: Int,
    val isRead: Boolean,
    val subject: String?,
    val messageSize: Long,
    val contentLocation: String?,
    val transactionId: String?,
)

internal data class QueriedMmsParts(
    val captionText: String?,
    val attachments: List<ThreadMmsPart>,
)

/**
 * Encapsulates batched MMS header, `content://mms/addr`, and `content://mms/part` queries
 * with `msg_id IN (...)` chunking (at most 200 IDs per query) and automatic per-message fallback
 * when a custom provider omits `msg_id` or rejects collection URIs.
 */
@Suppress("TooManyFunctions")
internal class TelephonyThreadMmsBatcher(
    private val context: Context,
    private val normalizeAddress: (String) -> String,
) {
    @Suppress("LongParameterList")
    fun queryMmsHeaders(
        threadId: Long,
        beforeTimestampEpochMs: Long? = null,
        beforeCursor: ThreadMessageCursor? = null,
        limit: Int? = null,
        descending: Boolean = false,
        pendingOnly: Boolean = false,
        excludeDrafts: Boolean = false,
    ): List<RawThreadMmsHeader> {
        val (selection, selectionArgs) =
            buildMmsHeaderSelection(
                threadId = threadId,
                beforeTimestampEpochMs = beforeTimestampEpochMs,
                beforeCursor = beforeCursor,
                pendingOnly = pendingOnly,
                excludeDrafts = excludeDrafts,
            )
        val baseSort =
            if (descending) {
                "${Telephony.Mms.DATE} DESC, ${BaseColumns._ID} DESC"
            } else {
                "${Telephony.Mms.DATE} ASC, ${BaseColumns._ID} ASC"
            }
        val sortOrder = if (limit != null && limit > 0) "$baseSort LIMIT $limit" else baseSort

        val headers = ArrayList<RawThreadMmsHeader>()
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Mms.CONTENT_URI,
                    MMS_PROJECTION,
                    selection,
                    selectionArgs,
                    sortOrder,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val header =
                            readMmsHeaderRow(
                                cursor = cursor,
                                threadIdFilter = threadId,
                                beforeTimestampEpochMs = beforeTimestampEpochMs,
                                beforeCursor = beforeCursor,
                                pendingOnly = pendingOnly,
                            ) ?: continue
                        if (excludeDrafts && header.msgBox == Telephony.Mms.MESSAGE_BOX_DRAFTS) continue
                        headers += header
                    }
                }
        }
        return headers
    }

    fun hydrateHeaders(
        headers: List<RawThreadMmsHeader>,
        normalizedFallback: String,
        filterByFallbackAddress: Boolean = false,
    ): List<ThreadSmsRecord> {
        if (headers.isEmpty()) return emptyList()

        val preferRecipientById = headers.associate { it.mmsId to it.isOutboundBox }
        val addressesById = queryMmsAddressesBatch(preferRecipientById)
        val matchingHeaders =
            if (filterByFallbackAddress) {
                filterMmsHeadersByFallbackAddress(
                    headers = headers,
                    addressesById = addressesById.mapValues { it.value.primaryAddress },
                    normalizedFallback = normalizedFallback,
                    normalizeAddress = normalizeAddress,
                )
            } else {
                headers
            }
        if (matchingHeaders.isEmpty()) return emptyList()

        val partsById = queryMmsPartsBatch(matchingHeaders.map { it.mmsId })
        return matchingHeaders.map { header ->
            buildHydratedMmsRecord(
                header = header,
                resolvedAddresses = addressesById[header.mmsId],
                normalizedFallback = normalizedFallback,
                partsResult = partsById[header.mmsId] ?: QueriedMmsParts(null, emptyList()),
            )
        }
    }

    fun queryMmsAddressesBatch(preferRecipientByMmsId: Map<Long, Boolean>): Map<Long, QueriedMmsAddresses> =
        MmsBatchQueryHelper.queryChunkedWithFallback(
            mmsIds = preferRecipientByMmsId.keys.toList(),
            tryQueryChunk = { chunk, resolved ->
                tryQueryMmsAddressesBatchChunk(chunk, preferRecipientByMmsId, resolved)
            },
            fallbackSingle = { mmsId ->
                queryMmsAddressesForMessage(
                    mmsId = mmsId,
                    preferRecipient = preferRecipientByMmsId[mmsId] ?: false,
                )
            },
        )

    fun queryMmsPartsBatch(mmsIds: List<Long>): Map<Long, QueriedMmsParts> =
        MmsBatchQueryHelper.queryChunkedWithFallback(
            mmsIds = mmsIds,
            tryQueryChunk = ::tryQueryMmsPartsBatchChunk,
            fallbackSingle = ::queryMmsParts,
        )

    fun queryMmsTextCaptionsBatch(mmsIds: List<Long>): Map<Long, String?> =
        MmsBatchQueryHelper.queryChunkedWithFallback(
            mmsIds = mmsIds,
            tryQueryChunk = ::tryQueryMmsTextCaptionsBatchChunk,
            fallbackSingle = ::queryMmsTextCaption,
        )

    fun resolveThreadIdFromMms(address: String): Long? =
        resolveThreadIdFromMmsAddress(context = context, address = address) { mmsId ->
            queryMmsAddressesForMessage(mmsId = mmsId, preferRecipient = false).primaryAddress
        }

    fun resolveMmsDownloadState(
        messageType: Int,
        status: Int,
    ): MmsDownloadState = resolveMmsDownloadStateModel(messageType, status)

    private fun tryQueryMmsAddressesBatchChunk(
        chunk: List<Long>,
        preferRecipientByMmsId: Map<Long, Boolean>,
        resolved: MutableMap<Long, QueriedMmsAddresses>,
    ): Boolean {
        val accumulators = BatchAddrAccumulators(chunk.size)
        val batchReturnedRows =
            MmsBatchQueryHelper.queryAddrBatchChunk(
                contentResolver = context.contentResolver,
                chunk = chunk,
            ) { cursor, idSet ->
                readBatchAddrRowsInto(
                    cursor = cursor,
                    idSet = idSet,
                    accumulators = accumulators,
                )
            }
        if (!batchReturnedRows) return false
        for (mmsId in chunk) {
            resolved[mmsId] =
                buildQueriedMmsAddresses(
                    fromAddress = accumulators.fromById[mmsId],
                    recipientAddresses = accumulators.recipientsById[mmsId].orEmpty(),
                    fallbackAddress = accumulators.fallbackById[mmsId],
                    preferRecipient = preferRecipientByMmsId[mmsId] ?: false,
                    normalizeAddress = normalizeAddress,
                )
        }
        return true
    }

    private fun tryQueryMmsPartsBatchChunk(
        chunk: List<Long>,
        resolved: MutableMap<Long, QueriedMmsParts>,
    ): Boolean {
        val textById = HashMap<Long, MutableList<String>>(chunk.size)
        val attachmentsById = HashMap<Long, MutableList<ThreadMmsPart>>(chunk.size)
        val chunkSucceeded =
            MmsBatchQueryHelper.queryPartBatchChunk(
                contentResolver = context.contentResolver,
                chunk = chunk,
                projection = MMS_BATCH_PART_PROJECTION,
            ) { cursor, idSet ->
                readBatchPartRowsInto(cursor, idSet, textById, attachmentsById)
            }
        if (!chunkSucceeded) return false
        for (mmsId in chunk) {
            val caption = textById[mmsId]?.takeIf { it.isNotEmpty() }?.joinToString("\n")
            val attachments = attachmentsById[mmsId]?.toList().orEmpty()
            resolved[mmsId] = QueriedMmsParts(captionText = caption, attachments = attachments)
        }
        return true
    }

    private fun tryQueryMmsTextCaptionsBatchChunk(
        chunk: List<Long>,
        resolved: MutableMap<Long, String?>,
    ): Boolean {
        val textById = HashMap<Long, MutableList<String>>(chunk.size)
        val chunkSucceeded =
            MmsBatchQueryHelper.queryPartBatchChunk(
                contentResolver = context.contentResolver,
                chunk = chunk,
                projection = MMS_TEXT_ONLY_BATCH_PART_PROJECTION,
                extraFilter = "${Telephony.Mms.Part.CONTENT_TYPE} = ?" to arrayOf(MMS_MIME_TEXT_PLAIN),
            ) { cursor, idSet ->
                readBatchPartRowsInto(cursor, idSet, textById, attachmentsById = null)
            }
        if (!chunkSucceeded) return false
        for (mmsId in chunk) {
            resolved[mmsId] = textById[mmsId]?.takeIf { it.isNotEmpty() }?.joinToString("\n")
        }
        return true
    }

    private fun queryMmsAddressesForMessage(
        mmsId: Long,
        preferRecipient: Boolean,
    ): QueriedMmsAddresses {
        var fromAddress: String? = null
        val recipients = ArrayList<String>()
        var fallbackAddress: String? = null
        runCatching {
            context.contentResolver
                .query(
                    MmsUris.addrUriForMessage(mmsId),
                    arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val addr = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
                        if (addr.isEmpty() || addr.equals(MMS_INSERT_ADDRESS_TOKEN, ignoreCase = true)) continue
                        when (cursor.getIntOrDefault(Telephony.Mms.Addr.TYPE, 0)) {
                            MMS_ADDR_TYPE_FROM -> if (fromAddress == null) fromAddress = addr
                            MMS_ADDR_TYPE_TO,
                            MMS_ADDR_TYPE_CC,
                            MMS_ADDR_TYPE_BCC,
                            -> recipients += addr
                            else -> if (fallbackAddress == null) fallbackAddress = addr
                        }
                    }
                }
        }
        return buildQueriedMmsAddresses(
            fromAddress = fromAddress,
            recipientAddresses = recipients,
            fallbackAddress = fallbackAddress,
            preferRecipient = preferRecipient,
            normalizeAddress = normalizeAddress,
        )
    }

    private fun queryMmsParts(mmsId: Long): QueriedMmsParts {
        val textSegments = ArrayList<String>()
        val attachments = ArrayList<ThreadMmsPart>()

        runCatching {
            context.contentResolver
                .query(
                    MmsUris.partUriForMessage(mmsId),
                    MMS_PART_PROJECTION,
                    null,
                    null,
                    "${Telephony.Mms.Part.SEQ} ASC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val partId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
                        val contentType =
                            cursor.getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE).trim().lowercase(Locale.ROOT)
                        if (contentType.isEmpty() || contentType == MMS_MIME_SMIL) continue
                        if (contentType == MMS_MIME_TEXT_PLAIN) {
                            val txt = cursor.getStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
                            if (txt.isNotEmpty()) textSegments += txt
                        } else if (partId > 0L) {
                            attachments +=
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
        return QueriedMmsParts(
            captionText = textSegments.takeIf { it.isNotEmpty() }?.joinToString("\n"),
            attachments = attachments,
        )
    }

    private fun queryMmsTextCaption(mmsId: Long): String? {
        val textSegments = ArrayList<String>()
        runCatching {
            context.contentResolver
                .query(
                    MmsUris.partUriForMessage(mmsId),
                    MMS_TEXT_ONLY_PART_PROJECTION,
                    "${Telephony.Mms.Part.CONTENT_TYPE} = ?",
                    arrayOf(MMS_MIME_TEXT_PLAIN),
                    "${Telephony.Mms.Part.SEQ} ASC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val contentType =
                            cursor.getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE).trim().lowercase(Locale.ROOT)
                        if (contentType != MMS_MIME_TEXT_PLAIN) continue
                        val txt = cursor.getStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
                        if (txt.isNotEmpty()) textSegments += txt
                    }
                }
        }
        return textSegments.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    companion object {
        private val MMS_PROJECTION =
            arrayOf(
                BaseColumns._ID,
                Telephony.Mms.THREAD_ID,
                Telephony.Mms.DATE,
                Telephony.Mms.DATE_SENT,
                Telephony.Mms.READ,
                Telephony.Mms.MESSAGE_BOX,
                Telephony.Mms.MESSAGE_TYPE,
                Telephony.Mms.SUBJECT,
                Telephony.Mms.MESSAGE_SIZE,
                Telephony.Mms.STATUS,
                Telephony.Mms.SUBSCRIPTION_ID,
                Telephony.Mms.CONTENT_LOCATION,
                Telephony.Mms.TRANSACTION_ID,
            )

        private val MMS_PART_PROJECTION =
            arrayOf(
                BaseColumns._ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
                Telephony.Mms.Part.NAME,
                Telephony.Mms.Part.FILENAME,
                Telephony.Mms.Part.CONTENT_LOCATION,
            )

        private val MMS_BATCH_PART_PROJECTION =
            arrayOf(
                BaseColumns._ID,
                Telephony.Mms.Part.MSG_ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
                Telephony.Mms.Part.NAME,
                Telephony.Mms.Part.FILENAME,
                Telephony.Mms.Part.CONTENT_LOCATION,
            )

        private val MMS_TEXT_ONLY_PART_PROJECTION =
            arrayOf(
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
            )

        private val MMS_TEXT_ONLY_BATCH_PART_PROJECTION =
            arrayOf(
                Telephony.Mms.Part.MSG_ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
            )
    }
}
