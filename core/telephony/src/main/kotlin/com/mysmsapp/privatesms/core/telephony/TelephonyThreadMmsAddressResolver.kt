package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.database.Cursor
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract

private const val MMS_MILLIS_PER_SECOND = 1_000L

internal fun floorToMmsSecondBoundary(timestampEpochMs: Long): Long =
    if (timestampEpochMs <= 0L) {
        timestampEpochMs
    } else {
        (timestampEpochMs / MMS_MILLIS_PER_SECOND) * MMS_MILLIS_PER_SECOND
    }

internal fun isMmsHeaderOutsideBounds(
    effectiveDate: Long,
    mmsId: Long,
    beforeTimestampEpochMs: Long?,
    beforeCursor: ThreadMessageCursor?,
    minTimestampEpochMs: Long?,
): Boolean {
    if (minTimestampEpochMs != null && effectiveDate < floorToMmsSecondBoundary(minTimestampEpochMs)) {
        return true
    }
    return when {
        beforeCursor != null -> !beforeCursor.isStrictlyAfter(effectiveDate, mmsId, isMms = true)
        beforeTimestampEpochMs != null -> effectiveDate >= beforeTimestampEpochMs
        else -> false
    }
}

@Suppress("LongParameterList")
internal fun buildMmsHeaderSelection(
    threadId: Long,
    beforeTimestampEpochMs: Long?,
    beforeCursor: ThreadMessageCursor? = null,
    minTimestampEpochMs: Long? = null,
    pendingOnly: Boolean,
    excludeDrafts: Boolean = false,
    failedOnly: Boolean = false,
): Pair<String?, Array<String>?> {
    val clauses = ArrayList<String>(6)
    val args = ArrayList<String>(10)
    if (threadId > 0L) {
        clauses += "${Telephony.Mms.THREAD_ID} = ?"
        args += threadId.toString()
    }
    if (excludeDrafts) {
        clauses += "${Telephony.Mms.MESSAGE_BOX} != ?"
        args += Telephony.Mms.MESSAGE_BOX_DRAFTS.toString()
    }
    if (failedOnly) {
        clauses += "${Telephony.Mms.MESSAGE_BOX} = ?"
        args += Telephony.Mms.MESSAGE_BOX_FAILED.toString()
    }
    if (pendingOnly) {
        clauses +=
            "${Telephony.Mms.MESSAGE_BOX} = ? AND " +
            "(${Telephony.Mms.MESSAGE_TYPE} = ? OR ${Telephony.Mms.STATUS} IN (?, ?))"
        args += Telephony.Mms.MESSAGE_BOX_INBOX.toString()
        args += TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND.toString()
        args += TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE.toString()
        args += TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE.toString()
    }
    appendMmsKeysetClause(
        clauses = clauses,
        args = args,
        beforeTimestampEpochMs = beforeTimestampEpochMs,
        beforeCursor = beforeCursor,
        minTimestampEpochMs = minTimestampEpochMs,
    )
    return clauses.takeIf { it.isNotEmpty() }?.joinToString(" AND ") to
        args.takeIf { it.isNotEmpty() }?.toTypedArray()
}

private fun matchesMmsAddress(
    candidateAddress: String,
    targetAddress: String,
    targetNormalizedKey: String,
    normalizeAddress: (String) -> String,
): Boolean {
    if (candidateAddress.equals(targetAddress, ignoreCase = true)) {
        return true
    }
    if (candidateAddress.isEmpty() || targetNormalizedKey.isBlank()) {
        return false
    }
    return normalizeAddress(candidateAddress) == targetNormalizedKey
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
        matchesMmsAddress(
            candidateAddress = resolvedAddress,
            targetAddress = normalizedFallback,
            targetNormalizedKey = targetNormalizedKey,
            normalizeAddress = normalizeAddress,
        )
    }
}

internal fun resolveThreadIdFromMmsAddress(
    context: Context,
    address: String,
    normalizeAddress: (String) -> String,
    singleAddrLookup: (Long) -> String,
): Long? {
    val exactBatchMmsIds =
        queryMmsIdsByAddressBatch(
            context = context,
            selection = "${Telephony.Mms.Addr.ADDRESS} = ?",
            selectionArgs = arrayOf(address),
        ) { rowAddr ->
            rowAddr.equals(address, ignoreCase = true)
        }
    if (exactBatchMmsIds != null) {
        if (exactBatchMmsIds.isNotEmpty()) {
            return queryLatestThreadIdForMmsIds(context, exactBatchMmsIds)
        }
        val targetNormalizedKey = normalizeAddress(address)
        if (targetNormalizedKey.isBlank()) {
            return null
        }
        val normalizedBatchMmsIds =
            queryMmsIdsByAddressBatch(
                context = context,
                selection = null,
                selectionArgs = null,
            ) { rowAddr ->
                matchesMmsAddress(
                    candidateAddress = rowAddr,
                    targetAddress = address,
                    targetNormalizedKey = targetNormalizedKey,
                    normalizeAddress = normalizeAddress,
                )
            }
        if (normalizedBatchMmsIds != null) {
            return if (normalizedBatchMmsIds.isEmpty()) {
                null
            } else {
                queryLatestThreadIdForMmsIds(context, normalizedBatchMmsIds)
            }
        }
    }
    return resolveThreadIdFromMmsFallback(
        context = context,
        address = address,
        normalizeAddress = normalizeAddress,
        singleAddrLookup = singleAddrLookup,
    )
}

private fun queryMmsIdsByAddressBatch(
    context: Context,
    selection: String?,
    selectionArgs: Array<String>?,
    matchesAddress: (String) -> Boolean,
): List<Long>? {
    val matchingIds = LinkedHashSet<Long>()
    var supported = false
    try {
        context.contentResolver
            .query(
                MmsUris.allAddrUri(),
                arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS),
                selection,
                selectionArgs,
                null,
            )?.use { cursor ->
                if (cursor.getColumnIndex(Telephony.Mms.Addr.MSG_ID) >= 0 &&
                    cursor.getColumnIndex(Telephony.Mms.Addr.ADDRESS) >= 0
                ) {
                    supported = true
                    collectMatchingMmsIds(cursor, matchesAddress, matchingIds)
                }
            }
    } catch (_: Exception) {
        return null
    }
    return if (supported) matchingIds.toList() else null
}

private fun collectMatchingMmsIds(
    cursor: Cursor,
    matchesAddress: (String) -> Boolean,
    matchingIds: MutableSet<Long>,
) {
    while (cursor.moveToNext()) {
        val rowAddr = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
        if (!matchesAddress(rowAddr)) continue
        val mmsId = cursor.getLongOrDefault(Telephony.Mms.Addr.MSG_ID, -1L)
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
                        val mmsId = cursor.getLongOrDefault(BaseColumns._ID, -1L)
                        val tid = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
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
    normalizeAddress: (String) -> String,
    singleAddrLookup: (Long) -> String,
): Long? =
    runCatching {
        val targetNormalizedKey = normalizeAddress(address)
        context.contentResolver
            .query(
                Telephony.Mms.CONTENT_URI,
                arrayOf(BaseColumns._ID, Telephony.Mms.THREAD_ID),
                null,
                null,
                "${Telephony.Mms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val mmsId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
                    val tid = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                    if (mmsId <= 0L || tid <= 0L) continue
                    if (
                        matchesMmsAddress(
                            candidateAddress = singleAddrLookup(mmsId),
                            targetAddress = address,
                            targetNormalizedKey = targetNormalizedKey,
                            normalizeAddress = normalizeAddress,
                        )
                    ) {
                        return@use tid
                    }
                }
                null
            }
    }.getOrNull()
