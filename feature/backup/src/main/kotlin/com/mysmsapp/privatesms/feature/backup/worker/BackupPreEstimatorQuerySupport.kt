package com.mysmsapp.privatesms.feature.backup.worker

import android.content.ContentResolver
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsBatchQueryHelper
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.getLongOrNull
import com.mysmsapp.privatesms.core.telephony.getStringOrNull
import com.mysmsapp.privatesms.feature.backup.CanonicalMessageIdCodec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class MutableEstimateAccumulator(
    var smsCount: Int = 0,
    var mmsCount: Int = 0,
    var mmsAttachmentCount: Int = 0,
    var attachmentBytes: Long = 0L,
)

internal fun mergeEstimateAccumulators(vararg accumulators: MutableEstimateAccumulator?): MutableEstimateAccumulator {
    val merged = MutableEstimateAccumulator()
    for (acc in accumulators) {
        if (acc == null) continue
        merged.smsCount += acc.smsCount
        merged.mmsCount += acc.mmsCount
        merged.mmsAttachmentCount += acc.mmsAttachmentCount
        merged.attachmentBytes += acc.attachmentBytes
    }
    return merged
}

internal data class MutableConversationSummary(
    val threadId: Long,
    var displayLabel: String,
    var address: String,
    var messageCount: Int = 0,
    var latestTimestampEpochMs: Long = 0L,
) {
    fun recordMessage(
        candidateLabel: String,
        candidateAddress: String,
        timestampEpochMs: Long,
    ) {
        messageCount++
        if (timestampEpochMs >= latestTimestampEpochMs) {
            latestTimestampEpochMs = timestampEpochMs
            if (candidateLabel.isNotBlank()) {
                displayLabel = candidateLabel
            }
            if (candidateAddress.isNotBlank()) {
                address = candidateAddress
            }
        } else {
            if (displayLabel.isBlank() && candidateLabel.isNotBlank()) {
                displayLabel = candidateLabel
            }
            if (address.isBlank() && candidateAddress.isNotBlank()) {
                address = candidateAddress
            }
        }
    }

    fun mergeFrom(other: MutableConversationSummary) {
        messageCount += other.messageCount
        if (other.latestTimestampEpochMs >= latestTimestampEpochMs) {
            latestTimestampEpochMs = other.latestTimestampEpochMs
            if (other.displayLabel.isNotBlank()) {
                displayLabel = other.displayLabel
            }
            if (other.address.isNotBlank()) {
                address = other.address
            }
        } else {
            if (displayLabel.isBlank() && other.displayLabel.isNotBlank()) {
                displayLabel = other.displayLabel
            }
            if (address.isBlank() && other.address.isNotBlank()) {
                address = other.address
            }
        }
    }

    fun toImmutable(): BackupConversationSummary =
        BackupConversationSummary(
            threadId = threadId,
            displayLabel = displayLabel.ifBlank { address.ifBlank { "Conversation #$threadId" } },
            address = address,
            messageCount = messageCount,
            latestTimestampEpochMs = latestTimestampEpochMs,
        )
}

internal fun mergeConversationMaps(vararg maps: Map<Long, MutableConversationSummary>?): LinkedHashMap<Long, MutableConversationSummary> {
    val merged = LinkedHashMap<Long, MutableConversationSummary>()
    for (source in maps) {
        if (source == null) continue
        for ((threadId, summary) in source) {
            val existing = merged[threadId]
            if (existing == null) {
                merged[threadId] = summary.copy()
            } else {
                existing.mergeFrom(summary)
            }
        }
    }
    return merged
}

private const val VAULT_ESTIMATE_PAGE_SIZE = 100

private val SMS_ESTIMATE_PROJECTION =
    arrayOf(
        Telephony.Sms._ID,
        Telephony.Sms.THREAD_ID,
        Telephony.Sms.ADDRESS,
        Telephony.Sms.DATE,
        Telephony.Sms.DATE_SENT,
    )

private val SMS_CONVERSATION_PROJECTION =
    arrayOf(
        Telephony.Sms._ID,
        Telephony.Sms.THREAD_ID,
        Telephony.Sms.ADDRESS,
        Telephony.Sms.DATE,
        Telephony.Sms.DATE_SENT,
    )

private val MMS_ESTIMATE_PROJECTION =
    arrayOf(
        Telephony.Mms._ID,
        Telephony.Mms.THREAD_ID,
        Telephony.Mms.DATE,
        Telephony.Mms.MESSAGE_SIZE,
    )

private val MMS_PART_ESTIMATE_PROJECTION =
    arrayOf(
        Telephony.Mms.Part._ID,
        Telephony.Mms.Part.CONTENT_TYPE,
        Telephony.Mms.Part._DATA,
        Telephony.Mms.Part.TEXT,
    )

private val MMS_PART_BATCH_ESTIMATE_PROJECTION =
    arrayOf(
        Telephony.Mms.Part._ID,
        Telephony.Mms.Part.MSG_ID,
        Telephony.Mms.Part.CONTENT_TYPE,
        Telephony.Mms.Part._DATA,
        Telephony.Mms.Part.TEXT,
    )

internal suspend fun accumulateTelephonySmsEstimate(
    contentResolver: ContentResolver,
    scopeFilter: BackupScopeFilter,
    acc: MutableEstimateAccumulator,
    awaitSuppressionFilter: suspend () -> TelephonySuppressionFilter = { TelephonySuppressionFilter.EMPTY },
    awaitClassificationAuditDao: (suspend () -> ClassificationAuditDao?)? = null,
) {
    val context = currentCoroutineContext()
    var resolvedFilter: TelephonySuppressionFilter? = null
    var resolvedAuditDao: ClassificationAuditDao? = null
    var auditDaoLoaded = false
    for (chunkScope in BackupPreEstimatorSqlPredicates.chunkedScopes(scopeFilter)) {
        context.ensureActive()
        val predicate = BackupPreEstimatorSqlPredicates.buildSmsPredicate(chunkScope.withoutClutterExclusions())
        val cursor =
            querySafe(
                contentResolver = contentResolver,
                uri = Telephony.Sms.CONTENT_URI,
                projection = SMS_ESTIMATE_PROJECTION,
                selection = predicate.selection,
                selectionArgs = predicate.selectionArgs,
            ) ?: continue
        cursor.use { c ->
            val suppressionFilter = resolvedFilter ?: awaitSuppressionFilter().also { resolvedFilter = it }
            if (suppressionFilter.failClosed) return
            val useAuditFiltering = chunkScope.hasClutterExclusions && awaitClassificationAuditDao != null
            if (useAuditFiltering && !auditDaoLoaded) {
                resolvedAuditDao = awaitClassificationAuditDao()
                auditDaoLoaded = true
            }
            SmsClutterEstimateSupport.accumulateCursor(
                cursor = c,
                scopeFilter = chunkScope,
                acc = acc,
                suppressionFilter = suppressionFilter,
                auditDao = if (useAuditFiltering) resolvedAuditDao else null,
            )
        }
    }
}

private data class PendingSmsEstimateRow(
    val smsId: Long,
    val timestampEpochMs: Long,
    val threadId: Long?,
)

private data class SmsCursorColumnIndices(
    val idCol: Int,
    val threadIdCol: Int,
    val addressCol: Int,
    val dateCol: Int,
    val dateSentCol: Int,
)

private object SmsClutterEstimateSupport {
    private const val SMS_AUDIT_ESTIMATE_BATCH_SIZE = 200

    suspend fun accumulateCursor(
        cursor: Cursor,
        scopeFilter: BackupScopeFilter,
        acc: MutableEstimateAccumulator,
        suppressionFilter: TelephonySuppressionFilter,
        auditDao: ClassificationAuditDao?,
    ) {
        val context = currentCoroutineContext()
        if (!scopeFilter.hasClutterExclusions || auditDao == null) {
            BackupPreEstimatorCursorSupport.accumulateSmsCursor(
                cursor = cursor,
                scopeFilter = scopeFilter,
                acc = acc,
                ensureActive = { context.ensureActive() },
                suppressionFilter = suppressionFilter,
            )
            return
        }
        accumulateSmsCursorWithAudits(
            cursor = cursor,
            scopeFilter = scopeFilter,
            acc = acc,
            suppressionFilter = suppressionFilter,
            auditDao = auditDao,
        )
    }

    private suspend fun accumulateSmsCursorWithAudits(
        cursor: Cursor,
        scopeFilter: BackupScopeFilter,
        acc: MutableEstimateAccumulator,
        suppressionFilter: TelephonySuppressionFilter,
        auditDao: ClassificationAuditDao,
    ) {
        val context = currentCoroutineContext()
        val baseScope = scopeFilter.withoutClutterExclusions()
        val columns =
            SmsCursorColumnIndices(
                idCol = cursor.getColumnIndex(Telephony.Sms._ID),
                threadIdCol = cursor.getColumnIndex(Telephony.Sms.THREAD_ID),
                addressCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS),
                dateCol = cursor.getColumnIndex(Telephony.Sms.DATE),
                dateSentCol = cursor.getColumnIndex(Telephony.Sms.DATE_SENT),
            )
        val pendingBatch = ArrayList<PendingSmsEstimateRow>(SMS_AUDIT_ESTIMATE_BATCH_SIZE)
        while (cursor.moveToNext()) {
            context.ensureActive()
            val candidate = readMatchingCandidate(cursor, columns, baseScope, suppressionFilter) ?: continue
            if (candidate.smsId < 0L) {
                acc.smsCount++
                continue
            }
            pendingBatch.add(candidate)
            if (pendingBatch.size >= SMS_AUDIT_ESTIMATE_BATCH_SIZE) {
                flushBatch(pendingBatch, scopeFilter, auditDao, acc)
                pendingBatch.clear()
            }
        }
        if (pendingBatch.isNotEmpty()) {
            flushBatch(pendingBatch, scopeFilter, auditDao, acc)
        }
    }

    private fun readMatchingCandidate(
        cursor: Cursor,
        columns: SmsCursorColumnIndices,
        baseScope: BackupScopeFilter,
        suppressionFilter: TelephonySuppressionFilter,
    ): PendingSmsEstimateRow? {
        val smsId = BackupPreEstimatorCursorSupport.longOrNull(cursor, columns.idCol)
        val threadId = BackupPreEstimatorCursorSupport.longOrNull(cursor, columns.threadIdCol)?.takeIf { it > 0L }
        val address = BackupPreEstimatorCursorSupport.stringOrNull(cursor, columns.addressCol)?.trim()
        if (suppressionFilter.isSmsSuppressed(smsId, threadId, address)) return null
        val date = BackupPreEstimatorCursorSupport.longOrNull(cursor, columns.dateCol) ?: 0L
        val effectiveDate =
            if (date > 0L) {
                date
            } else {
                BackupPreEstimatorCursorSupport.longOrNull(cursor, columns.dateSentCol) ?: 0L
            }
        if (!baseScope.matchesMessage(effectiveDate, threadId)) return null
        return PendingSmsEstimateRow(
            smsId = smsId ?: -1L,
            timestampEpochMs = effectiveDate,
            threadId = threadId,
        )
    }

    private suspend fun flushBatch(
        batch: List<PendingSmsEstimateRow>,
        scopeFilter: BackupScopeFilter,
        auditDao: ClassificationAuditDao,
        acc: MutableEstimateAccumulator,
    ) {
        currentCoroutineContext().ensureActive()
        val lookupMessageIds =
            batch
                .map { it.smsId }
                .distinct()
                .flatMap { id -> listOf(CanonicalMessageIdCodec.smsMessageId(id), id.toString()) }
        val auditsByMessageId =
            auditDao
                .getByMessageIdsChunked(lookupMessageIds)
                .associateBy { it.messageId }
        for (row in batch) {
            val audit =
                auditsByMessageId[CanonicalMessageIdCodec.smsMessageId(row.smsId)]
                    ?: auditsByMessageId[row.smsId.toString()]
            if (audit == null) {
                acc.smsCount++
            } else {
                val parsedLabels =
                    audit.labelsCsv
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                if (
                    scopeFilter.matchesMessage(
                        timestampEpochMs = row.timestampEpochMs,
                        threadId = row.threadId,
                        category = audit.category,
                        labels = parsedLabels,
                    )
                ) {
                    acc.smsCount++
                }
            }
        }
    }
}

internal suspend fun accumulateTelephonyMmsEstimate(
    contentResolver: ContentResolver,
    scopeFilter: BackupScopeFilter,
    includeMmsAttachments: Boolean,
    acc: MutableEstimateAccumulator,
    awaitSuppressionFilter: suspend () -> TelephonySuppressionFilter = { TelephonySuppressionFilter.EMPTY },
) {
    val context = currentCoroutineContext()
    val pendingChunk = LinkedHashMap<Long, Long>(MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE)
    var collectionPartQuerySupported = true
    var resolvedFilter: TelephonySuppressionFilter? = null
    for (chunkScope in BackupPreEstimatorSqlPredicates.chunkedScopes(scopeFilter)) {
        context.ensureActive()
        val predicate = BackupPreEstimatorSqlPredicates.buildMmsPredicate(chunkScope.withoutClutterExclusions())
        val cursor =
            querySafe(
                contentResolver = contentResolver,
                uri = Telephony.Mms.CONTENT_URI,
                projection = MMS_ESTIMATE_PROJECTION,
                selection = predicate.selection,
                selectionArgs = predicate.selectionArgs,
            ) ?: continue
        cursor.use { c ->
            val suppressionFilter = resolvedFilter ?: awaitSuppressionFilter().also { resolvedFilter = it }
            if (suppressionFilter.failClosed) return
            BackupPreEstimatorCursorSupport.accumulateMmsCursor(
                cursor = c,
                scopeFilter = chunkScope,
                includeMmsAttachments = includeMmsAttachments,
                acc = acc,
                suppressionFilter = suppressionFilter,
                onMatchingMms = { mmsId, pduMessageSize ->
                    pendingChunk[mmsId] = pduMessageSize
                    if (pendingChunk.size >= MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE) {
                        collectionPartQuerySupported =
                            MmsEstimateChunkFlusher.flush(
                                contentResolver = contentResolver,
                                pendingChunk = pendingChunk,
                                includeMmsAttachments = includeMmsAttachments,
                                collectionPartQuerySupported = collectionPartQuerySupported,
                                suppressionFilter = suppressionFilter,
                                acc = acc,
                            )
                        pendingChunk.clear()
                    }
                },
            )
        }
    }
    if (pendingChunk.isNotEmpty()) {
        val suppressionFilter = resolvedFilter ?: awaitSuppressionFilter()
        if (!suppressionFilter.failClosed) {
            MmsEstimateChunkFlusher.flush(
                contentResolver = contentResolver,
                pendingChunk = pendingChunk,
                includeMmsAttachments = includeMmsAttachments,
                collectionPartQuerySupported = collectionPartQuerySupported,
                suppressionFilter = suppressionFilter,
                acc = acc,
            )
        }
        pendingChunk.clear()
    }
}

private object MmsEstimateChunkFlusher {
    @Suppress("LongParameterList")
    suspend fun flush(
        contentResolver: ContentResolver,
        pendingChunk: Map<Long, Long>,
        includeMmsAttachments: Boolean,
        collectionPartQuerySupported: Boolean,
        suppressionFilter: TelephonySuppressionFilter,
        acc: MutableEstimateAccumulator,
    ): Boolean {
        val activeChunk =
            if (suppressionFilter.hasVaultedAddresses) {
                val vaultedIds = suppressionFilter.findVaultedMmsIdsByAddress(contentResolver, pendingChunk.keys)
                val filtered = pendingChunk.filterKeys { it !in vaultedIds }
                acc.mmsCount += filtered.size
                filtered
            } else {
                pendingChunk
            }
        if (!includeMmsAttachments || activeChunk.isEmpty()) {
            return collectionPartQuerySupported
        }
        return accumulateMmsPartMetadataBatchChunk(
            contentResolver = contentResolver,
            pendingChunk = activeChunk,
            collectionPartQuerySupported = collectionPartQuerySupported,
            acc = acc,
        )
    }
}

private suspend fun accumulateMmsPartMetadataBatchChunk(
    contentResolver: ContentResolver,
    pendingChunk: Map<Long, Long>,
    collectionPartQuerySupported: Boolean,
    acc: MutableEstimateAccumulator,
): Boolean {
    val context = currentCoroutineContext()
    context.ensureActive()
    if (collectionPartQuerySupported) {
        val partStatsByMmsId = HashMap<Long, MutableMmsPartStats>(pendingChunk.size)
        val batchSucceeded =
            MmsBatchQueryHelper.queryPartBatchChunk(
                contentResolver = contentResolver,
                chunk = pendingChunk.keys.toList(),
                projection = MMS_PART_BATCH_ESTIMATE_PROJECTION,
            ) { partCursor, idSet ->
                BackupPreEstimatorSqlPredicates.accumulateBatchPartCursor(
                    cursor = partCursor,
                    idSet = idSet,
                    partStatsByMmsId = partStatsByMmsId,
                    ensureActive = { context.ensureActive() },
                )
            }
        if (batchSucceeded) {
            for ((mmsId, pduMessageSize) in pendingChunk) {
                val stats = partStatsByMmsId[mmsId] ?: continue
                acc.mmsAttachmentCount += stats.binaryPartCount
                acc.attachmentBytes +=
                    BackupPreEstimatorSqlPredicates.resolveMmsAttachmentBytes(
                        measuredBytes = stats.measuredBytes,
                        binaryPartCount = stats.binaryPartCount,
                        pduMessageSize = pduMessageSize,
                    )
            }
            return true
        }
    }
    for ((mmsId, pduMessageSize) in pendingChunk) {
        context.ensureActive()
        val partUri = MmsUris.partUriForMessage(mmsId)
        val partCursor = querySafe(contentResolver, partUri, MMS_PART_ESTIMATE_PROJECTION) ?: continue
        partCursor.use { c ->
            BackupPreEstimatorSqlPredicates.accumulateSinglePartCursor(
                cursor = c,
                pduMessageSize = pduMessageSize,
                acc = acc,
                ensureActive = { context.ensureActive() },
            )
        }
    }
    return false
}

internal suspend fun accumulateVaultTrashEstimate(
    database: PrivateSmsDatabase,
    scopeFilter: BackupScopeFilter,
    includeMmsAttachments: Boolean,
    includeVaultMetadata: Boolean,
    acc: MutableEstimateAccumulator,
) {
    val dao = database.vaultTrashDao()
    var lastId = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val page =
            if (includeVaultMetadata) {
                dao.getHiddenMessageMetasPage(lastId, VAULT_ESTIMATE_PAGE_SIZE)
            } else {
                dao.getNonVaultTrashedMessageMetasPage(lastId, VAULT_ESTIMATE_PAGE_SIZE)
            }
        if (page.isEmpty()) break
        lastId = page.last().messageMetaId
        val matched = page.filter { scopeFilter.matchesMessage(it.timestampMillis, it.threadId) }
        acc.smsCount += matched.count { it.protocol == MessageProtocol.SMS }
        val matchedMmsIds = matched.filter { it.protocol == MessageProtocol.MMS }.map { it.messageMetaId }
        acc.mmsCount += matchedMmsIds.size
        if (includeMmsAttachments && matchedMmsIds.isNotEmpty()) {
            val encryptedParts = dao.getArchivedMmsPartsByIds(matchedMmsIds).mapNotNull { it.toDomainPart().encryptedAttachment }
            acc.mmsAttachmentCount += encryptedParts.size
            acc.attachmentBytes += encryptedParts.sumOf { it.plaintextByteSize.coerceAtLeast(0L) }
        }
        if (page.size < VAULT_ESTIMATE_PAGE_SIZE) break
    }
}

internal suspend fun collectTelephonySmsConversations(
    contentResolver: ContentResolver,
    byThread: MutableMap<Long, MutableConversationSummary>,
    awaitSuppressionFilter: suspend () -> TelephonySuppressionFilter = { TelephonySuppressionFilter.EMPTY },
) {
    val cursor = querySafe(contentResolver, Telephony.Sms.CONTENT_URI, SMS_CONVERSATION_PROJECTION) ?: return
    cursor.use { c ->
        val suppressionFilter = awaitSuppressionFilter()
        if (suppressionFilter.failClosed) return
        val idCol = c.getColumnIndex(Telephony.Sms._ID)
        val threadIdCol = c.getColumnIndex(Telephony.Sms.THREAD_ID)
        val addressCol = c.getColumnIndex(Telephony.Sms.ADDRESS)
        val dateCol = c.getColumnIndex(Telephony.Sms.DATE)
        val dateSentCol = c.getColumnIndex(Telephony.Sms.DATE_SENT)
        while (c.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val smsId = c.getLongOrNull(idCol)
            val threadId = c.getLongOrNull(threadIdCol)?.takeIf { it > 0L } ?: continue
            val address = c.getStringOrNull(addressCol).orEmpty().trim()
            if (suppressionFilter.isSmsSuppressed(smsId, threadId, address)) continue
            val date = c.getLongOrNull(dateCol) ?: 0L
            val effectiveDate = if (date > 0L) date else (c.getLongOrNull(dateSentCol) ?: 0L)
            byThread
                .getOrPut(threadId) { MutableConversationSummary(threadId, address, address) }
                .recordMessage(address, address, effectiveDate)
        }
    }
}

private data class PendingMmsConversationRow(
    val mmsId: Long,
    val threadId: Long,
    val timestampMs: Long,
)

private object MmsConversationCollector {
    suspend fun collect(
        contentResolver: ContentResolver,
        byThread: MutableMap<Long, MutableConversationSummary>,
        awaitSuppressionFilter: suspend () -> TelephonySuppressionFilter,
    ) {
        val cursor = querySafe(contentResolver, Telephony.Mms.CONTENT_URI, MMS_ESTIMATE_PROJECTION) ?: return
        var suppressionFilter: TelephonySuppressionFilter? = null
        var pendingRows: ArrayList<PendingMmsConversationRow>? = null
        cursor.use { c ->
            val resolvedFilter = awaitSuppressionFilter().also { suppressionFilter = it }
            if (resolvedFilter.failClosed) return
            pendingRows =
                if (resolvedFilter.hasVaultedAddresses) {
                    ArrayList(MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE)
                } else {
                    null
                }
            drainCursor(contentResolver, c, resolvedFilter, pendingRows, byThread)
        }
        val remaining = pendingRows
        val resolvedFilter = suppressionFilter
        if (!remaining.isNullOrEmpty() && resolvedFilter != null) {
            flushPending(contentResolver, remaining, resolvedFilter, byThread)
            remaining.clear()
        }
    }

    private suspend fun drainCursor(
        contentResolver: ContentResolver,
        cursor: Cursor,
        suppressionFilter: TelephonySuppressionFilter,
        pendingRows: ArrayList<PendingMmsConversationRow>?,
        byThread: MutableMap<Long, MutableConversationSummary>,
    ) {
        val idCol = cursor.getColumnIndex(Telephony.Mms._ID)
        val threadIdCol = cursor.getColumnIndex(Telephony.Mms.THREAD_ID)
        val dateCol = cursor.getColumnIndex(Telephony.Mms.DATE)
        while (cursor.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val mmsId = cursor.getLongOrNull(idCol)
            val threadId = cursor.getLongOrNull(threadIdCol)?.takeIf { it > 0L } ?: continue
            if (suppressionFilter.isMmsHeaderSuppressed(mmsId, threadId)) continue
            val timestampMs = EpochMillis.fromMmsProvider(cursor.getLongOrNull(dateCol) ?: 0L).value
            recordOrEnqueue(contentResolver, mmsId, threadId, timestampMs, suppressionFilter, pendingRows, byThread)
        }
    }

    @Suppress("LongParameterList")
    private fun recordOrEnqueue(
        contentResolver: ContentResolver,
        mmsId: Long?,
        threadId: Long,
        timestampMs: Long,
        suppressionFilter: TelephonySuppressionFilter,
        pendingRows: ArrayList<PendingMmsConversationRow>?,
        byThread: MutableMap<Long, MutableConversationSummary>,
    ) {
        if (pendingRows != null && mmsId != null && mmsId > 0L) {
            pendingRows.add(PendingMmsConversationRow(mmsId, threadId, timestampMs))
            if (pendingRows.size >= MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE) {
                flushPending(contentResolver, pendingRows, suppressionFilter, byThread)
                pendingRows.clear()
            }
        } else {
            byThread
                .getOrPut(threadId) { MutableConversationSummary(threadId, "", "") }
                .recordMessage("", "", timestampMs)
        }
    }

    private fun flushPending(
        contentResolver: ContentResolver,
        rows: List<PendingMmsConversationRow>,
        suppressionFilter: TelephonySuppressionFilter,
        byThread: MutableMap<Long, MutableConversationSummary>,
    ) {
        val vaultedIds = suppressionFilter.findVaultedMmsIdsByAddress(contentResolver, rows.map { it.mmsId })
        for (row in rows) {
            if (row.mmsId in vaultedIds) continue
            byThread
                .getOrPut(row.threadId) { MutableConversationSummary(row.threadId, "", "") }
                .recordMessage("", "", row.timestampMs)
        }
    }
}

internal suspend fun collectTelephonyMmsConversations(
    contentResolver: ContentResolver,
    byThread: MutableMap<Long, MutableConversationSummary>,
    awaitSuppressionFilter: suspend () -> TelephonySuppressionFilter = { TelephonySuppressionFilter.EMPTY },
) {
    MmsConversationCollector.collect(contentResolver, byThread, awaitSuppressionFilter)
}

internal suspend fun collectVaultTrashConversations(
    database: PrivateSmsDatabase,
    includeVaultMetadata: Boolean,
    byThread: MutableMap<Long, MutableConversationSummary>,
) {
    val dao = database.vaultTrashDao()
    var lastId = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val page: List<MessageMetaEntity> =
            if (includeVaultMetadata) {
                dao.getHiddenMessageMetasPage(lastId, VAULT_ESTIMATE_PAGE_SIZE)
            } else {
                dao.getNonVaultTrashedMessageMetasPage(lastId, VAULT_ESTIMATE_PAGE_SIZE)
            }
        if (page.isEmpty()) break
        for (meta in page) {
            lastId = meta.messageMetaId
            if (meta.threadId <= 0L) continue
            val label = meta.displayTitle.ifBlank { meta.address }
            byThread
                .getOrPut(meta.threadId) { MutableConversationSummary(meta.threadId, label, meta.address) }
                .recordMessage(label, meta.address, meta.timestampMillis)
        }
        if (page.size < VAULT_ESTIMATE_PAGE_SIZE) break
    }
}

private fun querySafe(
    contentResolver: ContentResolver,
    uri: android.net.Uri,
    projection: Array<String>,
    selection: String? = null,
    selectionArgs: Array<String>? = null,
): Cursor? =
    try {
        try {
            contentResolver.query(uri, projection, selection, selectionArgs, null)
        } catch (_: IllegalArgumentException) {
            BackupPreEstimatorSqlPredicates.queryFallback(
                contentResolver = contentResolver,
                uri = uri,
                projection = projection,
                hadSelection = selection != null,
            )
        } catch (_: SQLiteException) {
            BackupPreEstimatorSqlPredicates.queryFallback(
                contentResolver = contentResolver,
                uri = uri,
                projection = projection,
                hadSelection = selection != null,
            )
        }
    } catch (_: SecurityException) {
        null
    }
