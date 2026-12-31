package com.mysmsapp.privatesms.feature.backup.worker

import android.content.ContentResolver
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.provider.Telephony
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.PlaintextExportQueryFilter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object StreamingDeviceBackupPlaintextSupport {
    private val SMS_COUNT_PROJECTION =
        arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
        )

    private val MMS_COUNT_PROJECTION =
        arrayOf(
            Telephony.Mms._ID,
            Telephony.Mms.THREAD_ID,
            Telephony.Mms.DATE,
        )

    /**
     * Resolves the effective thread ID set from [threadId] and [includedThreadIds]:
     * - Returns `null` when no thread filter is active.
     * - Returns an empty set when [threadId] contradicts [includedThreadIds] (guaranteed 0 matches).
     * - Returns a non-empty set of thread IDs to query otherwise.
     */
    fun resolveEffectiveThreadIds(
        threadId: Long?,
        includedThreadIds: Set<Long>,
    ): Set<Long>? =
        when {
            threadId != null && includedThreadIds.isNotEmpty() ->
                if (threadId in includedThreadIds) setOf(threadId) else emptySet()
            threadId != null -> setOf(threadId)
            includedThreadIds.isNotEmpty() -> includedThreadIds
            else -> null
        }

    fun toScopeFilter(
        dateRangeFilter: ExportDateRangeFilter?,
        effectiveThreadIds: Set<Long>?,
    ): BackupScopeFilter {
        val (startEpochMs, endEpochMs) = dateRangeFilter?.normalizedBounds ?: (null to null)
        return BackupScopeFilter(
            startEpochMs = startEpochMs,
            endEpochMs = endEpochMs,
            includedThreadIds = effectiveThreadIds.orEmpty(),
        )
    }

    @Suppress("LongParameterList")
    suspend fun countPlaintextExportMessages(
        contentResolver: ContentResolver,
        database: PrivateSmsDatabase,
        hasMmsGateway: Boolean,
        includeMms: Boolean,
        includeVaultAndTrash: Boolean,
        dateRangeFilter: ExportDateRangeFilter?,
        isRealVaultExportAuthorized: () -> Boolean,
        threadId: Long?,
        includedThreadIds: Set<Long>,
    ): Int {
        currentCoroutineContext().ensureActive()
        val effectiveThreadIds = resolveEffectiveThreadIds(threadId, includedThreadIds)
        if (effectiveThreadIds != null && effectiveThreadIds.isEmpty()) {
            return 0
        }
        val suppressionFilter = TelephonySuppressionFilter.loadFromDatabase(database)
        val scopeFilter = toScopeFilter(dateRangeFilter, effectiveThreadIds)
        var total = 0
        if (!suppressionFilter.failClosed) {
            total +=
                countTelephonySmsMessagesFiltered(
                    contentResolver = contentResolver,
                    scopeFilter = scopeFilter,
                    suppressionFilter = suppressionFilter,
                )
            if (includeMms && hasMmsGateway) {
                currentCoroutineContext().ensureActive()
                total +=
                    countTelephonyMmsMessagesFiltered(
                        contentResolver = contentResolver,
                        scopeFilter = scopeFilter,
                        suppressionFilter = suppressionFilter,
                    )
            }
        }
        if (includeVaultAndTrash && isRealVaultExportAuthorized()) {
            total +=
                countAuthorizedHiddenMessages(
                    database = database,
                    includeMms = includeMms,
                    dateRangeFilter = dateRangeFilter,
                    effectiveThreadIds = effectiveThreadIds,
                    isRealVaultExportAuthorized = isRealVaultExportAuthorized,
                )
        }
        return total
    }

    suspend fun loadFilteredHiddenSmsMetas(
        database: PrivateSmsDatabase,
        filter: PlaintextExportQueryFilter,
        pageSize: Int,
    ): List<MessageMetaEntity> {
        val effectiveThreadIds = resolveEffectiveThreadIds(filter.threadId, filter.includedThreadIds)
        if (effectiveThreadIds != null && effectiveThreadIds.isEmpty()) return emptyList()
        val (startEpochMs, endEpochMs) = filter.dateRangeFilter?.normalizedBounds ?: (null to null)
        val dao = database.vaultTrashDao()
        if (effectiveThreadIds != null) {
            currentCoroutineContext().ensureActive()
            return dao.getHiddenSmsMessageMetasForThreads(
                threadIds = effectiveThreadIds,
                startEpochMs = startEpochMs,
                endEpochMs = endEpochMs,
            )
        }
        val result = ArrayList<MessageMetaEntity>()
        var lastId = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val page =
                dao.getHiddenSmsMessageMetasFilteredPage(
                    afterMessageMetaId = lastId,
                    limit = pageSize,
                    startEpochMs = startEpochMs,
                    endEpochMs = endEpochMs,
                )
            if (page.isEmpty()) break
            result.addAll(page)
            lastId = page.last().messageMetaId
            if (page.size < pageSize) break
        }
        return result
    }

    suspend fun loadFilteredHiddenMmsMetas(
        database: PrivateSmsDatabase,
        filter: PlaintextExportQueryFilter,
        pageSize: Int,
    ): List<MessageMetaEntity> {
        val effectiveThreadIds = resolveEffectiveThreadIds(filter.threadId, filter.includedThreadIds)
        if (effectiveThreadIds != null && effectiveThreadIds.isEmpty()) return emptyList()
        val (startEpochMs, endEpochMs) = filter.dateRangeFilter?.normalizedBounds ?: (null to null)
        val dao = database.vaultTrashDao()
        if (effectiveThreadIds != null) {
            currentCoroutineContext().ensureActive()
            return dao.getHiddenMmsMessageMetasForThreads(
                threadIds = effectiveThreadIds,
                startEpochMs = startEpochMs,
                endEpochMs = endEpochMs,
            )
        }
        val result = ArrayList<MessageMetaEntity>()
        var lastId = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val page =
                dao.getHiddenMmsMessageMetasFilteredPage(
                    afterMessageMetaId = lastId,
                    limit = pageSize,
                    startEpochMs = startEpochMs,
                    endEpochMs = endEpochMs,
                )
            if (page.isEmpty()) break
            result.addAll(page)
            lastId = page.last().messageMetaId
            if (page.size < pageSize) break
        }
        return result
    }

    private suspend fun countTelephonySmsMessagesFiltered(
        contentResolver: ContentResolver,
        scopeFilter: BackupScopeFilter,
        suppressionFilter: TelephonySuppressionFilter,
    ): Int {
        var total = 0
        for (chunkScope in BackupPreEstimatorSqlPredicates.chunkedScopes(scopeFilter)) {
            currentCoroutineContext().ensureActive()
            val predicate = BackupPreEstimatorSqlPredicates.buildSmsPredicate(chunkScope)
            val cursor = querySmsCountCursor(contentResolver, predicate) ?: continue
            total += cursor.use { PlaintextCountCursorHelper.countSmsCursorRows(it, chunkScope, suppressionFilter) }
        }
        return total
    }

    private suspend fun countTelephonyMmsMessagesFiltered(
        contentResolver: ContentResolver,
        scopeFilter: BackupScopeFilter,
        suppressionFilter: TelephonySuppressionFilter,
    ): Int {
        var total = 0
        for (chunkScope in BackupPreEstimatorSqlPredicates.chunkedScopes(scopeFilter)) {
            currentCoroutineContext().ensureActive()
            val predicate = BackupPreEstimatorSqlPredicates.buildMmsPredicate(chunkScope)
            val cursor = queryMmsCountCursor(contentResolver, predicate) ?: continue
            total +=
                PlaintextCountCursorHelper.countMmsCursorChunk(
                    contentResolver = contentResolver,
                    cursor = cursor,
                    chunkScope = chunkScope,
                    suppressionFilter = suppressionFilter,
                )
        }
        return total
    }

    private suspend fun countAuthorizedHiddenMessages(
        database: PrivateSmsDatabase,
        includeMms: Boolean,
        dateRangeFilter: ExportDateRangeFilter?,
        effectiveThreadIds: Set<Long>?,
        isRealVaultExportAuthorized: () -> Boolean,
    ): Int {
        val (startEpochMs, endEpochMs) = dateRangeFilter?.normalizedBounds ?: (null to null)
        val vaultDao = database.vaultTrashDao()
        var total = 0
        currentCoroutineContext().ensureActive()
        if (isRealVaultExportAuthorized()) {
            total +=
                if (effectiveThreadIds == null) {
                    vaultDao.countHiddenSmsMessages(startEpochMs = startEpochMs, endEpochMs = endEpochMs)
                } else {
                    vaultDao.countHiddenSmsMessagesForThreads(
                        threadIds = effectiveThreadIds,
                        startEpochMs = startEpochMs,
                        endEpochMs = endEpochMs,
                    )
                }
        }
        if (includeMms && isRealVaultExportAuthorized()) {
            currentCoroutineContext().ensureActive()
            total +=
                if (effectiveThreadIds == null) {
                    vaultDao.countHiddenMmsMessages(startEpochMs = startEpochMs, endEpochMs = endEpochMs)
                } else {
                    vaultDao.countHiddenMmsMessagesForThreads(
                        threadIds = effectiveThreadIds,
                        startEpochMs = startEpochMs,
                        endEpochMs = endEpochMs,
                    )
                }
        }
        return total
    }

    private fun querySmsCountCursor(
        contentResolver: ContentResolver,
        predicate: TelephonyQueryPredicate,
    ): Cursor? =
        try {
            contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_COUNT_PROJECTION,
                predicate.selection,
                predicate.selectionArgs,
                null,
            )
        } catch (_: IllegalArgumentException) {
            BackupPreEstimatorSqlPredicates.queryFallback(
                contentResolver = contentResolver,
                uri = Telephony.Sms.CONTENT_URI,
                projection = SMS_COUNT_PROJECTION,
                hadSelection = predicate.selection != null,
            )
        } catch (_: SQLiteException) {
            BackupPreEstimatorSqlPredicates.queryFallback(
                contentResolver = contentResolver,
                uri = Telephony.Sms.CONTENT_URI,
                projection = SMS_COUNT_PROJECTION,
                hadSelection = predicate.selection != null,
            )
        }

    private fun queryMmsCountCursor(
        contentResolver: ContentResolver,
        predicate: TelephonyQueryPredicate,
    ): Cursor? =
        try {
            contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                MMS_COUNT_PROJECTION,
                predicate.selection,
                predicate.selectionArgs,
                null,
            )
        } catch (_: IllegalArgumentException) {
            BackupPreEstimatorSqlPredicates.queryFallback(
                contentResolver = contentResolver,
                uri = Telephony.Mms.CONTENT_URI,
                projection = MMS_COUNT_PROJECTION,
                hadSelection = predicate.selection != null,
            )
        } catch (_: SQLiteException) {
            BackupPreEstimatorSqlPredicates.queryFallback(
                contentResolver = contentResolver,
                uri = Telephony.Mms.CONTENT_URI,
                projection = MMS_COUNT_PROJECTION,
                hadSelection = predicate.selection != null,
            )
        }
}

private object PlaintextCountCursorHelper {
    suspend fun countSmsCursorRows(
        cursor: Cursor,
        chunkScope: BackupScopeFilter,
        suppressionFilter: TelephonySuppressionFilter,
    ): Int {
        val context = currentCoroutineContext()
        val idCol = cursor.getColumnIndex(Telephony.Sms._ID)
        val threadIdCol = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
        val addressCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
        val dateCol = cursor.getColumnIndex(Telephony.Sms.DATE)
        val dateSentCol = cursor.getColumnIndex(Telephony.Sms.DATE_SENT)
        var count = 0
        while (cursor.moveToNext()) {
            context.ensureActive()
            val smsId = BackupPreEstimatorCursorSupport.longOrNull(cursor, idCol)
            val rowThreadId = BackupPreEstimatorCursorSupport.longOrNull(cursor, threadIdCol)?.takeIf { it > 0L }
            val address = BackupPreEstimatorCursorSupport.stringOrNull(cursor, addressCol)?.trim()
            if (suppressionFilter.isSmsSuppressed(smsId, rowThreadId, address)) continue
            val date = BackupPreEstimatorCursorSupport.longOrNull(cursor, dateCol) ?: 0L
            val effectiveDate =
                if (date > 0L) date else (BackupPreEstimatorCursorSupport.longOrNull(cursor, dateSentCol) ?: 0L)
            if (chunkScope.matchesMessage(effectiveDate, rowThreadId)) {
                count++
            }
        }
        return count
    }

    suspend fun countMmsCursorChunk(
        contentResolver: ContentResolver,
        cursor: Cursor,
        chunkScope: BackupScopeFilter,
        suppressionFilter: TelephonySuppressionFilter,
    ): Int {
        val context = currentCoroutineContext()
        val candidateIds = if (suppressionFilter.hasVaultedAddresses) ArrayList<Long>() else null
        var directCount = 0
        cursor.use { c ->
            val idCol = c.getColumnIndex(Telephony.Mms._ID)
            val threadIdCol = c.getColumnIndex(Telephony.Mms.THREAD_ID)
            val dateCol = c.getColumnIndex(Telephony.Mms.DATE)
            while (c.moveToNext()) {
                context.ensureActive()
                val mmsId = BackupPreEstimatorCursorSupport.longOrNull(c, idCol)
                val rowThreadId = BackupPreEstimatorCursorSupport.longOrNull(c, threadIdCol)?.takeIf { it > 0L }
                if (suppressionFilter.isMmsHeaderSuppressed(mmsId, rowThreadId)) continue
                val timestampMs = EpochMillis.fromMmsProvider(BackupPreEstimatorCursorSupport.longOrNull(c, dateCol) ?: 0L).value
                if (!chunkScope.matchesMessage(timestampMs, rowThreadId)) continue
                if (candidateIds != null && mmsId != null && mmsId > 0L) {
                    candidateIds.add(mmsId)
                } else {
                    directCount++
                }
            }
        }
        if (candidateIds.isNullOrEmpty()) return directCount
        val vaultedIds = suppressionFilter.findVaultedMmsIdsByAddress(contentResolver, candidateIds)
        return directCount + candidateIds.count { it !in vaultedIds }
    }
}
