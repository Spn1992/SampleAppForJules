package com.mysmsapp.privatesms.core.telephony

import android.content.ContentResolver
import android.database.Cursor
import android.provider.Telephony
import kotlin.coroutines.cancellation.CancellationException

internal data class ParsedMmsAddresses(
    val fromAddress: String?,
    val recipientAddresses: List<String>,
    val fallbackAddress: String?,
)

/**
 * Shared chunked `content://mms/addr` and `content://mms/part` batch query helper with
 * reconciled SQLite `IN (...)` chunk limits, defensive cursor column checks, and automatic
 * per-message fallback when a custom provider rejects collection URIs or omits required columns.
 */
object MmsBatchQueryHelper {
    const val MMS_IN_CLAUSE_CHUNK_SIZE: Int = 200

    val MMS_BATCH_ADDR_PROJECTION: Array<String> =
        arrayOf(
            Telephony.Mms.Addr.MSG_ID,
            Telephony.Mms.Addr.TYPE,
            Telephony.Mms.Addr.ADDRESS,
        )

    private val MMS_SINGLE_ADDR_PROJECTION: Array<String> =
        arrayOf(
            Telephony.Mms.Addr.TYPE,
            Telephony.Mms.Addr.ADDRESS,
        )

    inline fun <T> queryChunkedWithFallback(
        mmsIds: List<Long>,
        chunkSize: Int = MMS_IN_CLAUSE_CHUNK_SIZE,
        tryQueryChunk: (chunk: List<Long>, resolved: MutableMap<Long, T>) -> Boolean,
        fallbackSingle: (mmsId: Long) -> T,
    ): Map<Long, T> {
        val distinctIds = mmsIds.distinct()
        if (distinctIds.isEmpty()) return emptyMap()

        val resolved = HashMap<Long, T>(distinctIds.size)
        var collectionSupported = true

        for (chunk in distinctIds.chunked(chunkSize)) {
            if (collectionSupported && tryQueryChunk(chunk, resolved)) {
                continue
            }
            collectionSupported = false
            for (mmsId in chunk) {
                resolved[mmsId] = fallbackSingle(mmsId)
            }
        }
        return resolved
    }

    inline fun queryAddrBatchChunk(
        contentResolver: ContentResolver,
        chunk: List<Long>,
        readRows: (cursor: Cursor, idSet: Set<Long>) -> Boolean,
    ): Boolean {
        val idSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "${Telephony.Mms.Addr.MSG_ID} IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()

        return try {
            var batchReturnedRows = false
            contentResolver
                .query(
                    MmsUris.allAddrUri(),
                    MMS_BATCH_ADDR_PROJECTION,
                    selection,
                    selectionArgs,
                    null,
                )?.use { cursor ->
                    if (cursor.getColumnIndex(Telephony.Mms.Addr.MSG_ID) >= 0 &&
                        cursor.getColumnIndex(Telephony.Mms.Addr.ADDRESS) >= 0
                    ) {
                        batchReturnedRows = readRows(cursor, idSet)
                    }
                }
            batchReturnedRows
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    inline fun queryPartBatchChunk(
        contentResolver: ContentResolver,
        chunk: List<Long>,
        projection: Array<String>,
        extraFilter: Pair<String, Array<String>>? = null,
        readRows: (cursor: Cursor, idSet: Set<Long>) -> Unit,
    ): Boolean {
        val idSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val baseSelection = "${Telephony.Mms.Part.MSG_ID} IN ($placeholders)"
        val selection =
            if (extraFilter == null || extraFilter.first.isBlank()) {
                baseSelection
            } else {
                "$baseSelection AND ${extraFilter.first}"
            }
        val extraArgs = extraFilter?.second.orEmpty()
        val selectionArgs =
            if (extraArgs.isEmpty()) {
                chunk.map { it.toString() }.toTypedArray()
            } else {
                Array(chunk.size + extraArgs.size) { index ->
                    if (index < chunk.size) {
                        chunk[index].toString()
                    } else {
                        extraArgs[index - chunk.size]
                    }
                }
            }

        return try {
            var chunkSucceeded = false
            contentResolver
                .query(
                    MmsUris.allPartUri(),
                    projection,
                    selection,
                    selectionArgs,
                    "${Telephony.Mms.Part.SEQ} ASC",
                )?.use { cursor ->
                    if (cursor.getColumnIndex(Telephony.Mms.Part.MSG_ID) >= 0 &&
                        cursor.getColumnIndex(Telephony.Mms.Part.CONTENT_TYPE) >= 0
                    ) {
                        chunkSucceeded = true
                        readRows(cursor, idSet)
                    }
                }
            chunkSucceeded
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    internal inline fun <T> tryQueryAddrBatchChunkMapped(
        contentResolver: ContentResolver,
        chunk: List<Long>,
        resolved: MutableMap<Long, T>,
        mapMessage: (mmsId: Long, parsed: ParsedMmsAddresses) -> T,
    ): Boolean {
        val accumulators = BatchAddrAccumulators(chunk.size)
        val batchReturnedRows =
            queryAddrBatchChunk(
                contentResolver = contentResolver,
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
                mapMessage(
                    mmsId,
                    ParsedMmsAddresses(
                        fromAddress = accumulators.fromById[mmsId],
                        recipientAddresses = accumulators.recipientsById[mmsId].orEmpty(),
                        fallbackAddress = accumulators.fallbackById[mmsId],
                    ),
                )
        }
        return true
    }

    internal fun queryAddressesForMessage(
        contentResolver: ContentResolver,
        mmsId: Long,
    ): ParsedMmsAddresses =
        try {
            contentResolver
                .query(
                    MmsUris.addrUriForMessage(mmsId),
                    MMS_SINGLE_ADDR_PROJECTION,
                    null,
                    null,
                    null,
                )?.use(::parseSingleMessageAddrCursor)
                ?: ParsedMmsAddresses(
                    fromAddress = null,
                    recipientAddresses = emptyList(),
                    fallbackAddress = null,
                )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ParsedMmsAddresses(
                fromAddress = null,
                recipientAddresses = emptyList(),
                fallbackAddress = null,
            )
        }

    private fun parseSingleMessageAddrCursor(cursor: Cursor): ParsedMmsAddresses {
        var fromAddress: String? = null
        val recipientAddresses = ArrayList<String>()
        var fallbackAddress: String? = null
        while (cursor.moveToNext()) {
            val addr = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
            if (addr.isEmpty() || addr.equals(MMS_INSERT_ADDRESS_TOKEN, ignoreCase = true)) {
                continue
            }
            when (cursor.getIntOrDefault(Telephony.Mms.Addr.TYPE, 0)) {
                MMS_ADDR_TYPE_FROM -> if (fromAddress == null) fromAddress = addr
                MMS_ADDR_TYPE_TO,
                MMS_ADDR_TYPE_CC,
                MMS_ADDR_TYPE_BCC,
                -> recipientAddresses += addr
                else -> if (fallbackAddress == null) fallbackAddress = addr
            }
        }
        return ParsedMmsAddresses(
            fromAddress = fromAddress,
            recipientAddresses = recipientAddresses,
            fallbackAddress = fallbackAddress,
        )
    }

    internal fun selectPreferredMmsAddress(
        fromAddress: String?,
        recipientAddress: String?,
        fallbackAddress: String?,
        preferRecipient: Boolean,
    ): String =
        if (preferRecipient) {
            recipientAddress ?: fromAddress ?: fallbackAddress.orEmpty()
        } else {
            fromAddress ?: recipientAddress ?: fallbackAddress.orEmpty()
        }
}
