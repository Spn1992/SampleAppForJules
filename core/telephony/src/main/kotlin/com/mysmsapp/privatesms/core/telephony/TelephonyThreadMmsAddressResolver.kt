package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.database.Cursor
import android.provider.BaseColumns
import android.provider.Telephony

internal fun buildMmsHeaderSelection(
    threadId: Long,
    beforeTimestampEpochMs: Long?,
    beforeCursor: ThreadMessageCursor? = null,
    pendingOnly: Boolean,
): Pair<String?, Array<String>?> {
    val clauses = ArrayList<String>(4)
    val args = ArrayList<String>(8)
    if (threadId > 0L) {
        clauses += "${Telephony.Mms.THREAD_ID} = ?"
        args += threadId.toString()
    }
    if (pendingOnly) {
        clauses +=
            "${Telephony.Mms.MESSAGE_BOX} = ? AND " +
            "(${Telephony.Mms.MESSAGE_TYPE} = ? OR ${Telephony.Mms.STATUS} IN (?, ?))"
        args += Telephony.Mms.MESSAGE_BOX_INBOX.toString()
        args += MMS_MESSAGE_TYPE_NOTIFICATION_IND.toString()
        args += MMS_STATUS_TRANSIENT_FAILURE.toString()
        args += MMS_STATUS_PERMANENT_FAILURE.toString()
    }
    appendMmsKeysetClause(
        clauses = clauses,
        args = args,
        beforeTimestampEpochMs = beforeTimestampEpochMs,
        beforeCursor = beforeCursor,
    )
    return clauses.takeIf { it.isNotEmpty() }?.joinToString(" AND ") to
        args.takeIf { it.isNotEmpty() }?.toTypedArray()
}

internal fun filterMmsHeadersByFallbackAddress(
    headers: List<RawThreadMmsHeader>,
    addressesById: Map<Long, String>,
    normalizedFallback: String,
    normalizeAddress: (String) -> String,
): List<RawThreadMmsHeader> {
    val targetNormalizedKey = normalizeAddress(normalizedFallback)
    return headers.filter { header ->
        val resolvedAddress = addressesById[header.mmsId].orEmpty()
        resolvedAddress.equals(normalizedFallback, ignoreCase = true) ||
            (
                resolvedAddress.isNotEmpty() &&
                    targetNormalizedKey.isNotEmpty() &&
                    normalizeAddress(resolvedAddress) == targetNormalizedKey
            )
    }
}

internal fun resolveThreadIdFromMmsAddress(
    context: Context,
    address: String,
    singleAddrLookup: (Long) -> String,
): Long? {
    val batchMmsIds = queryMmsIdsByAddressBatch(context, address)
    if (batchMmsIds != null) {
        return if (batchMmsIds.isEmpty()) null else queryLatestThreadIdForMmsIds(context, batchMmsIds)
    }
    return resolveThreadIdFromMmsFallback(context, address, singleAddrLookup)
}

private fun queryMmsIdsByAddressBatch(
    context: Context,
    address: String,
): List<Long>? {
    val matchingIds = LinkedHashSet<Long>()
    var supported = false
    try {
        context.contentResolver
            .query(
                MmsUris.allAddrUri(),
                arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS),
                "${Telephony.Mms.Addr.ADDRESS} = ?",
                arrayOf(address),
                null,
            )?.use { cursor ->
                if (cursor.getColumnIndex(Telephony.Mms.Addr.MSG_ID) >= 0 &&
                    cursor.getColumnIndex(Telephony.Mms.Addr.ADDRESS) >= 0
                ) {
                    supported = true
                    collectMatchingMmsIds(cursor, address, matchingIds)
                }
            }
    } catch (_: Exception) {
        return null
    }
    return if (supported) matchingIds.toList() else null
}

private fun collectMatchingMmsIds(
    cursor: Cursor,
    address: String,
    matchingIds: MutableSet<Long>,
) {
    while (cursor.moveToNext()) {
        val rowAddr = cursor.getMmsStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
        if (!rowAddr.equals(address, ignoreCase = true)) continue
        val mmsId = cursor.getMmsLongOrDefault(Telephony.Mms.Addr.MSG_ID, -1L)
        if (mmsId > 0L) {
            matchingIds += mmsId
        }
    }
}

private fun queryLatestThreadIdForMmsIds(
    context: Context,
    mmsIds: List<Long>,
): Long? {
    var bestThreadId: Long? = null
    var bestDate = Long.MIN_VALUE
    for (chunk in mmsIds.chunked(MMS_MAX_IN_CLAUSE_CHUNK_SIZE)) {
        val idSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "${BaseColumns._ID} IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Mms.CONTENT_URI,
                    arrayOf(BaseColumns._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE),
                    selection,
                    selectionArgs,
                    "${Telephony.Mms.DATE} DESC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val mmsId = cursor.getMmsLongOrDefault(BaseColumns._ID, -1L)
                        val tid = cursor.getMmsLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                        if (mmsId !in idSet || tid <= 0L) continue
                        val date = cursor.readMmsDate().value
                        if (bestThreadId == null || date > bestDate) {
                            bestDate = date
                            bestThreadId = tid
                        }
                    }
                }
        }
    }
    return bestThreadId
}

private fun resolveThreadIdFromMmsFallback(
    context: Context,
    address: String,
    singleAddrLookup: (Long) -> String,
): Long? =
    runCatching {
        context.contentResolver
            .query(
                Telephony.Mms.CONTENT_URI,
                arrayOf(BaseColumns._ID, Telephony.Mms.THREAD_ID),
                null,
                null,
                "${Telephony.Mms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val mmsId = cursor.getMmsLongOrDefault(BaseColumns._ID, 0L)
                    val tid = cursor.getMmsLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                    if (mmsId <= 0L || tid <= 0L) continue
                    if (singleAddrLookup(mmsId).equals(address, ignoreCase = true)) {
                        return@use tid
                    }
                }
                null
            }
    }.getOrNull()

internal fun Cursor.getMmsLongOrDefault(
    columnName: String,
    defaultValue: Long,
): Long {
    val idx = getColumnIndex(columnName)
    return if (idx >= 0 && !isNull(idx)) getLong(idx) else defaultValue
}

internal fun Cursor.getMmsIntOrDefault(
    columnName: String,
    defaultValue: Int,
): Int {
    val idx = getColumnIndex(columnName)
    return if (idx >= 0 && !isNull(idx)) getInt(idx) else defaultValue
}

internal fun Cursor.getMmsStringOrEmpty(columnName: String): String {
    val idx = getColumnIndex(columnName)
    return if (idx >= 0 && !isNull(idx)) getString(idx).orEmpty() else ""
}
