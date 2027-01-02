package com.mysmsapp.privatesms.feature.backup.worker

import android.content.ContentResolver
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.Telephony
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsBatchQueryHelper
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

internal data class TelephonyQueryPredicate(
    val selection: String?,
    val selectionArgs: Array<String>?,
)

internal data class MutableMmsPartStats(
    var binaryPartCount: Int = 0,
    var measuredBytes: Long = 0L,
)

internal object BackupPreEstimatorSqlPredicates {
    private val SMS_EFFECTIVE_DATE_SQL: String =
        "CASE WHEN COALESCE(${Telephony.Sms.DATE}, 0) > 0 " +
            "THEN ${Telephony.Sms.DATE} " +
            "ELSE COALESCE(${Telephony.Sms.DATE_SENT}, 0) END"

    private val MMS_NORMALIZED_DATE_SQL: String =
        "CASE WHEN COALESCE(${Telephony.Mms.DATE}, 0) >= 1 " +
            "AND COALESCE(${Telephony.Mms.DATE}, 0) < ${EpochMillis.MMS_EPOCH_SECONDS_UPPER_BOUND} " +
            "THEN ${Telephony.Mms.DATE} * ${EpochMillis.MILLIS_PER_SECOND} " +
            "ELSE COALESCE(${Telephony.Mms.DATE}, 0) END"

    fun chunkedScopes(
        scopeFilter: BackupScopeFilter,
        maxThreadChunkSize: Int = MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE,
    ): List<BackupScopeFilter> {
        val threadIds = scopeFilter.includedThreadIds
        if (threadIds.size <= maxThreadChunkSize) {
            return listOf(scopeFilter)
        }
        return threadIds.toList().chunked(maxThreadChunkSize).map { chunk ->
            scopeFilter.copy(includedThreadIds = chunk.toSet())
        }
    }

    fun buildSmsPredicate(scopeFilter: BackupScopeFilter): TelephonyQueryPredicate =
        buildPredicate(
            scopeFilter = scopeFilter,
            dateExpressionSql = SMS_EFFECTIVE_DATE_SQL,
            threadIdColumn = Telephony.Sms.THREAD_ID,
        )

    fun buildMmsPredicate(scopeFilter: BackupScopeFilter): TelephonyQueryPredicate =
        buildPredicate(
            scopeFilter = scopeFilter,
            dateExpressionSql = MMS_NORMALIZED_DATE_SQL,
            threadIdColumn = Telephony.Mms.THREAD_ID,
        )

    private fun buildPredicate(
        scopeFilter: BackupScopeFilter,
        dateExpressionSql: String,
        threadIdColumn: String,
    ): TelephonyQueryPredicate {
        if (scopeFilter.isDatasetScopeUnfiltered) {
            return TelephonyQueryPredicate(selection = null, selectionArgs = null)
        }
        val clauses = ArrayList<String>(3)
        val args = ArrayList<String>(scopeFilter.includedThreadIds.size + 2)
        scopeFilter.startEpochMs?.let { startMs ->
            clauses.add("($dateExpressionSql) >= CAST(? AS INTEGER)")
            args.add(startMs.toString())
        }
        scopeFilter.endEpochMs?.let { endMs ->
            clauses.add("($dateExpressionSql) <= CAST(? AS INTEGER)")
            args.add(endMs.toString())
        }
        if (scopeFilter.includedThreadIds.isNotEmpty()) {
            val orderedThreadIds = scopeFilter.includedThreadIds.toList()
            val placeholders = orderedThreadIds.joinToString(",") { "?" }
            clauses.add("$threadIdColumn IN ($placeholders)")
            orderedThreadIds.forEach { threadId -> args.add(threadId.toString()) }
        }
        return TelephonyQueryPredicate(
            selection = clauses.joinToString(" AND "),
            selectionArgs = args.toTypedArray(),
        )
    }

    fun isBinaryMmsPart(
        contentType: String,
        dataPath: String?,
        textContent: String?,
    ): Boolean {
        val isTextOrSmil =
            contentType.equals("application/smil", ignoreCase = true) ||
                contentType.startsWith("text/plain", ignoreCase = true)
        return !dataPath.isNullOrBlank() || (textContent == null && !isTextOrSmil)
    }

    fun safeFileLength(dataPath: String): Long =
        runCatching { File(dataPath).length() }
            .getOrDefault(0L)
            .coerceAtLeast(0L)

    fun resolveMmsAttachmentBytes(
        measuredBytes: Long,
        binaryPartCount: Int,
        pduMessageSize: Long,
    ): Long =
        when {
            measuredBytes > 0L -> measuredBytes
            binaryPartCount > 0 && pduMessageSize > 0L -> pduMessageSize
            else -> 0L
        }

    fun accumulateBatchPartCursor(
        cursor: Cursor,
        idSet: Set<Long>,
        partStatsByMmsId: MutableMap<Long, MutableMmsPartStats>,
        ensureActive: () -> Unit,
    ) {
        val msgIdCol = cursor.getColumnIndex(Telephony.Mms.Part.MSG_ID)
        val contentTypeCol = cursor.getColumnIndex(Telephony.Mms.Part.CONTENT_TYPE)
        val dataCol = cursor.getColumnIndex(Telephony.Mms.Part._DATA)
        val textCol = cursor.getColumnIndex(Telephony.Mms.Part.TEXT)
        while (cursor.moveToNext()) {
            ensureActive()
            val msgId = BackupPreEstimatorCursorSupport.longOrNull(cursor, msgIdCol) ?: continue
            if (msgId !in idSet) continue
            val contentType = BackupPreEstimatorCursorSupport.stringOrNull(cursor, contentTypeCol).orEmpty()
            val dataPath = BackupPreEstimatorCursorSupport.stringOrNull(cursor, dataCol)
            val textContent = BackupPreEstimatorCursorSupport.stringOrNull(cursor, textCol)
            if (!isBinaryMmsPart(contentType, dataPath, textContent)) continue
            val stats = partStatsByMmsId.getOrPut(msgId) { MutableMmsPartStats() }
            stats.binaryPartCount++
            if (!dataPath.isNullOrBlank()) {
                stats.measuredBytes += safeFileLength(dataPath)
            }
        }
    }

    fun accumulateSinglePartCursor(
        cursor: Cursor,
        pduMessageSize: Long,
        acc: MutableEstimateAccumulator,
        ensureActive: () -> Unit,
    ) {
        var binaryPartCount = 0
        var measuredBytes = 0L
        val contentTypeCol = cursor.getColumnIndex(Telephony.Mms.Part.CONTENT_TYPE)
        val dataCol = cursor.getColumnIndex(Telephony.Mms.Part._DATA)
        val textCol = cursor.getColumnIndex(Telephony.Mms.Part.TEXT)
        while (cursor.moveToNext()) {
            ensureActive()
            val contentType = BackupPreEstimatorCursorSupport.stringOrNull(cursor, contentTypeCol).orEmpty()
            val dataPath = BackupPreEstimatorCursorSupport.stringOrNull(cursor, dataCol)
            val textContent = BackupPreEstimatorCursorSupport.stringOrNull(cursor, textCol)
            if (!isBinaryMmsPart(contentType, dataPath, textContent)) continue
            binaryPartCount++
            if (!dataPath.isNullOrBlank()) {
                measuredBytes += safeFileLength(dataPath)
            }
        }
        acc.mmsAttachmentCount += binaryPartCount
        acc.attachmentBytes += resolveMmsAttachmentBytes(measuredBytes, binaryPartCount, pduMessageSize)
    }

    fun queryFallback(
        contentResolver: ContentResolver,
        uri: Uri,
        projection: Array<String>,
        hadSelection: Boolean,
    ): Cursor? {
        if (hadSelection) {
            try {
                return contentResolver.query(uri, projection, null, null, null)
            } catch (_: IllegalArgumentException) {
                // Fall through to null projection fallback.
            } catch (_: SQLiteException) {
                // Fall through to null projection fallback.
            }
        }
        return try {
            contentResolver.query(uri, null, null, null, null)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SQLiteException) {
            null
        }
    }
}

internal object BackupPreEstimatorCursorSupport {
    fun accumulateSmsCursor(
        cursor: Cursor,
        scopeFilter: BackupScopeFilter,
        acc: MutableEstimateAccumulator,
        ensureActive: () -> Unit,
        suppressionFilter: TelephonySuppressionFilter = TelephonySuppressionFilter.EMPTY,
    ) {
        if (suppressionFilter.failClosed) return
        val idCol = cursor.getColumnIndex(Telephony.Sms._ID)
        val threadIdCol = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
        val addressCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
        val dateCol = cursor.getColumnIndex(Telephony.Sms.DATE)
        val dateSentCol = cursor.getColumnIndex(Telephony.Sms.DATE_SENT)
        while (cursor.moveToNext()) {
            ensureActive()
            val smsId = longOrNull(cursor, idCol)
            val threadId = longOrNull(cursor, threadIdCol)?.takeIf { it > 0L }
            val address = stringOrNull(cursor, addressCol)?.trim()
            if (suppressionFilter.isSmsSuppressed(smsId, threadId, address)) continue
            val date = longOrNull(cursor, dateCol) ?: 0L
            val effectiveDate = if (date > 0L) date else (longOrNull(cursor, dateSentCol) ?: 0L)
            if (scopeFilter.matchesMessage(effectiveDate, threadId)) {
                acc.smsCount++
            }
        }
    }

    @Suppress("LongParameterList")
    suspend fun accumulateMmsCursor(
        cursor: Cursor,
        scopeFilter: BackupScopeFilter,
        includeMmsAttachments: Boolean,
        acc: MutableEstimateAccumulator,
        suppressionFilter: TelephonySuppressionFilter = TelephonySuppressionFilter.EMPTY,
        onMatchingMms: suspend (mmsId: Long, pduMessageSize: Long) -> Unit,
    ) {
        if (suppressionFilter.failClosed) return
        val context = currentCoroutineContext()
        val idCol = cursor.getColumnIndex(Telephony.Mms._ID)
        val threadIdCol = cursor.getColumnIndex(Telephony.Mms.THREAD_ID)
        val dateCol = cursor.getColumnIndex(Telephony.Mms.DATE)
        val msgSizeCol = cursor.getColumnIndex(Telephony.Mms.MESSAGE_SIZE)
        val deferMmsCountForAddressCheck = suppressionFilter.hasVaultedAddresses
        while (cursor.moveToNext()) {
            context.ensureActive()
            val mmsId = longOrNull(cursor, idCol) ?: continue
            val threadId = longOrNull(cursor, threadIdCol)?.takeIf { it > 0L }
            if (suppressionFilter.isMmsHeaderSuppressed(mmsId, threadId)) continue
            val dateSeconds = longOrNull(cursor, dateCol) ?: 0L
            val timestampMs = EpochMillis.fromMmsProvider(dateSeconds).value
            if (!scopeFilter.matchesMessage(timestampMs, threadId)) continue
            if (!deferMmsCountForAddressCheck) {
                acc.mmsCount++
            }
            if (includeMmsAttachments || deferMmsCountForAddressCheck) {
                val pduMessageSize = (longOrNull(cursor, msgSizeCol) ?: 0L).coerceAtLeast(0L)
                onMatchingMms(mmsId, pduMessageSize)
            }
        }
    }

    fun longOrNull(
        cursor: Cursor,
        idx: Int,
    ): Long? = if (idx < 0 || cursor.isNull(idx)) null else cursor.getLong(idx)

    fun stringOrNull(
        cursor: Cursor,
        idx: Int,
    ): String? = if (idx < 0 || cursor.isNull(idx)) null else cursor.getString(idx)
}
