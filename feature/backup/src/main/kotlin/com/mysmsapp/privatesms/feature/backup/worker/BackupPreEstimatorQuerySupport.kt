package com.mysmsapp.privatesms.feature.backup.worker

import android.content.ContentResolver
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsBatchQueryHelper
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.getLongOrNull
import com.mysmsapp.privatesms.core.telephony.getStringOrNull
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
        Telephony.Sms.THREAD_ID,
        Telephony.Sms.DATE,
        Telephony.Sms.DATE_SENT,
    )

private val SMS_CONVERSATION_PROJECTION =
    arrayOf(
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
) {
    val context = currentCoroutineContext()
    for (chunkScope in BackupPreEstimatorSqlPredicates.chunkedScopes(scopeFilter)) {
        context.ensureActive()
        val predicate = BackupPreEstimatorSqlPredicates.buildSmsPredicate(chunkScope)
        val cursor =
            querySafe(
                contentResolver = contentResolver,
                uri = Telephony.Sms.CONTENT_URI,
                projection = SMS_ESTIMATE_PROJECTION,
                selection = predicate.selection,
                selectionArgs = predicate.selectionArgs,
            ) ?: continue
        cursor.use { c ->
            BackupPreEstimatorCursorSupport.accumulateSmsCursor(
                cursor = c,
                scopeFilter = chunkScope,
                acc = acc,
                ensureActive = { context.ensureActive() },
            )
        }
    }
}

internal suspend fun accumulateTelephonyMmsEstimate(
    contentResolver: ContentResolver,
    scopeFilter: BackupScopeFilter,
    includeMmsAttachments: Boolean,
    acc: MutableEstimateAccumulator,
) {
    val context = currentCoroutineContext()
    val pendingChunk = LinkedHashMap<Long, Long>(MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE)
    var collectionPartQuerySupported = true
    for (chunkScope in BackupPreEstimatorSqlPredicates.chunkedScopes(scopeFilter)) {
        context.ensureActive()
        val predicate = BackupPreEstimatorSqlPredicates.buildMmsPredicate(chunkScope)
        val cursor =
            querySafe(
                contentResolver = contentResolver,
                uri = Telephony.Mms.CONTENT_URI,
                projection = MMS_ESTIMATE_PROJECTION,
                selection = predicate.selection,
                selectionArgs = predicate.selectionArgs,
            ) ?: continue
        cursor.use { c ->
            BackupPreEstimatorCursorSupport.accumulateMmsCursor(
                cursor = c,
                scopeFilter = chunkScope,
                includeMmsAttachments = includeMmsAttachments,
                acc = acc,
                onMatchingMms = { mmsId, pduMessageSize ->
                    pendingChunk[mmsId] = pduMessageSize
                    if (pendingChunk.size >= MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE) {
                        collectionPartQuerySupported =
                            accumulateMmsPartMetadataBatchChunk(
                                contentResolver = contentResolver,
                                pendingChunk = pendingChunk,
                                collectionPartQuerySupported = collectionPartQuerySupported,
                                acc = acc,
                            )
                        pendingChunk.clear()
                    }
                },
            )
        }
    }
    if (includeMmsAttachments && pendingChunk.isNotEmpty()) {
        accumulateMmsPartMetadataBatchChunk(
            contentResolver = contentResolver,
            pendingChunk = pendingChunk,
            collectionPartQuerySupported = collectionPartQuerySupported,
            acc = acc,
        )
        pendingChunk.clear()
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
) {
    val cursor = querySafe(contentResolver, Telephony.Sms.CONTENT_URI, SMS_CONVERSATION_PROJECTION) ?: return
    cursor.use { c ->
        val threadIdCol = c.getColumnIndex(Telephony.Sms.THREAD_ID)
        val addressCol = c.getColumnIndex(Telephony.Sms.ADDRESS)
        val dateCol = c.getColumnIndex(Telephony.Sms.DATE)
        val dateSentCol = c.getColumnIndex(Telephony.Sms.DATE_SENT)
        while (c.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val threadId = c.getLongOrNull(threadIdCol)?.takeIf { it > 0L } ?: continue
            val address = c.getStringOrNull(addressCol).orEmpty().trim()
            val date = c.getLongOrNull(dateCol) ?: 0L
            val effectiveDate = if (date > 0L) date else (c.getLongOrNull(dateSentCol) ?: 0L)
            byThread
                .getOrPut(threadId) { MutableConversationSummary(threadId, address, address) }
                .recordMessage(address, address, effectiveDate)
        }
    }
}

internal suspend fun collectTelephonyMmsConversations(
    contentResolver: ContentResolver,
    byThread: MutableMap<Long, MutableConversationSummary>,
) {
    val cursor = querySafe(contentResolver, Telephony.Mms.CONTENT_URI, MMS_ESTIMATE_PROJECTION) ?: return
    cursor.use { c ->
        val threadIdCol = c.getColumnIndex(Telephony.Mms.THREAD_ID)
        val dateCol = c.getColumnIndex(Telephony.Mms.DATE)
        while (c.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val threadId = c.getLongOrNull(threadIdCol)?.takeIf { it > 0L } ?: continue
            val timestampMs = EpochMillis.fromMmsProvider(c.getLongOrNull(dateCol) ?: 0L).value
            byThread
                .getOrPut(threadId) { MutableConversationSummary(threadId, "", "") }
                .recordMessage("", "", timestampMs)
        }
    }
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
