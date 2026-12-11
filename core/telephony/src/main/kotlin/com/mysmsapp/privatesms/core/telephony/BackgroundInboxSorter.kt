package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Enforces decoupled Telephony custody vs historical read access:
 * 1. [canAcceptInboundCustody]: Requires ONLY `SmsRoleController.isSmsRoleHeld()`. Once Android
 *    grants `RoleManager.ROLE_SMS` (even during Step 4/5 of onboarding or on a cold broadcast
 *    wakeup while DataStore is still `Loading`), the OS disables platform provider writes, so
 *    inbound SMS/MMS receivers and `ACTION_RESPOND_VIA_MESSAGE` must persist payloads immediately.
 * 2. [canReadHistoricalTelephony]: Requires BOTH `OnboardingCompletionState.Completed` AND active
 *    `RoleManager.ROLE_SMS` before reading historical `TelephonyProvider` messages or threads for
 *    background sorting and inbox rendering (`docs/PERMISSIONS.md`).
 */
@Singleton
class TelephonyAccessGuard @Inject constructor(
    private val onboardingStateStore: OnboardingStateStore,
    private val smsRoleController: SmsRoleController,
) {
    fun canAcceptInboundCustody(): Boolean {
        return smsRoleController.isSmsRoleHeld()
    }

    fun canReadHistoricalTelephony(): Boolean {
        return onboardingStateStore.completionStateSync() == OnboardingCompletionState.Completed &&
            smsRoleController.isSmsRoleHeld()
    }

    fun canAccessTelephonyProvider(): Boolean = canReadHistoricalTelephony()
}

interface TelephonyInboxCounter {
    suspend fun countInboxMessagesReadOnly(): Int
}

@Singleton
class ContentResolverTelephonyInboxCounter(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TelephonyInboxCounter {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        accessGuard: TelephonyAccessGuard,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        ioDispatcher = Dispatchers.IO,
    )

    override suspend fun countInboxMessagesReadOnly(): Int = withContext(ioDispatcher) {
        if (!accessGuard.canReadHistoricalTelephony()) {
            throw IllegalStateException(
                "Blocked Telephony provider query while onboarding is incomplete or ROLE_SMS is not held",
            )
        }
        val smsCount = queryUriCountSafely(Telephony.Sms.CONTENT_URI)
        val mmsCount = queryUriCountSafely(Telephony.Mms.CONTENT_URI)
        smsCount + mmsCount
    }

    private fun queryUriCountSafely(uri: Uri): Int {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(BaseColumns._ID),
                null,
                null,
                null,
            )?.use { cursor -> cursor.count } ?: 0
        } catch (_: SecurityException) {
            0
        } catch (_: IllegalArgumentException) {
            0
        }
    }
}

/**
 * Public read-only snapshot of an Android Telephony SMS or MMS row produced by batched cursor
 * ingestion for on-device classification, OTP/reminder/Passbook extraction, and SQLCipher indexing.
 */
data class RawTelephonyMessage(
    val rowId: Long,
    val threadId: Long,
    val sender: String,
    val body: String,
    val timestampEpochMs: Long,
    val isRead: Boolean,
    val subId: Int,
    val isMms: Boolean,
    val mmsDownloadState: MmsDownloadState,
) {
    val stableMessageId: String
        get() = if (isMms) "mms:$rowId" else "sms:$rowId"

    val stableSmsId: String
        get() = stableMessageId

    val groupingKey: String
        get() = if (threadId > 0L) {
            "thread:$threadId"
        } else {
            "sender:${ContentResolverTelephonyInboxThreadLoader.normalizeSenderForGrouping(sender)}"
        }
}

/**
 * Optional on-device intelligence hook invoked by [DefaultBackgroundInboxSorter] during batched
 * Telephony ingestion so `:app` can run classification, OTP, reminder, scam, and Passbook engines
 * without introducing circular dependencies in `:core:telephony`.
 */
interface TelephonyMessageIngestionHook {
    suspend fun onBatchIngested(batch: List<RawTelephonyMessage>) {}

    suspend fun onIngestionCompleted(
        allMessages: List<RawTelephonyMessage>,
        baseThreads: List<InboxThreadSummary>,
    ): List<InboxThreadSummary> = baseThreads
}

object NoOpTelephonyMessageIngestionHook : TelephonyMessageIngestionHook

data class IngestedTelephonyMessage(
    val smsId: String,
    val threadId: Long,
    val senderAddress: String,
    val body: String,
    val timestampEpochMs: Long,
    val formattedTime: String,
    val simSlot: Int,
    val isMms: Boolean,
)

/**
 * Persists incremental keyset watermarks (`_id`) for `Telephony.Sms` and `Telephony.Mms`
 * so repeated inbox syncs only read newly arrived provider rows instead of reloading the full
 * history on every change.
 */
interface TelephonySyncWatermarkStore {
    fun getLastSmsId(): Long
    fun getLastMmsId(): Long
    fun setLastSmsId(id: Long)
    fun setLastMmsId(id: Long)
    fun reset()
}

class InMemoryTelephonySyncWatermarkStore(
    initialSmsId: Long = 0L,
    initialMmsId: Long = 0L,
) : TelephonySyncWatermarkStore {
    private val lastSmsId = AtomicLong(initialSmsId.coerceAtLeast(0L))
    private val lastMmsId = AtomicLong(initialMmsId.coerceAtLeast(0L))

    override fun getLastSmsId(): Long = lastSmsId.get()
    override fun getLastMmsId(): Long = lastMmsId.get()

    override fun setLastSmsId(id: Long) {
        if (id > lastSmsId.get()) {
            lastSmsId.set(id)
        }
    }

    override fun setLastMmsId(id: Long) {
        if (id > lastMmsId.get()) {
            lastMmsId.set(id)
        }
    }

    override fun reset() {
        lastSmsId.set(0L)
        lastMmsId.set(0L)
    }
}

@Singleton
class SharedPreferencesTelephonySyncWatermarkStore @Inject constructor(
    @ApplicationContext context: Context,
) : TelephonySyncWatermarkStore {

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun getLastSmsId(): Long = prefs.getLong(KEY_LAST_SMS_ID, 0L).coerceAtLeast(0L)

    override fun getLastMmsId(): Long = prefs.getLong(KEY_LAST_MMS_ID, 0L).coerceAtLeast(0L)

    override fun setLastSmsId(id: Long) {
        if (id > getLastSmsId()) {
            prefs.edit().putLong(KEY_LAST_SMS_ID, id).apply()
        }
    }

    override fun setLastMmsId(id: Long) {
        if (id > getLastMmsId()) {
            prefs.edit().putLong(KEY_LAST_MMS_ID, id).apply()
        }
    }

    override fun reset() {
        prefs.edit()
            .putLong(KEY_LAST_SMS_ID, 0L)
            .putLong(KEY_LAST_MMS_ID, 0L)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "mysms_telephony_sync_watermarks"
        private const val KEY_LAST_SMS_ID = "last_sms_id"
        private const val KEY_LAST_MMS_ID = "last_mms_id"
    }
}

/**
 * Persists batched Telephony SMS/MMS snapshots into SQLCipher and scores them against
 * persisted user scoped rules.
 */
interface TelephonySmsBatchIngestor {
    suspend fun ingestBatch(
        messages: List<IngestedTelephonyMessage>,
    ): Map<String, ClassificationDecision>

    /**
     * Reconciles stored Telephony-backed IDs (`sms:*`, `mms:*`) in chunks against live provider
     * rows returned by [findPresentIds], pruning missing entries and derived rows.
     */
    suspend fun reconcileDeletedTelephonyIds(
        pageSize: Int,
        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
    ): Int = 0

    suspend fun finalizePassbookSnapshot() {}
}

object NoOpTelephonySmsBatchIngestor : TelephonySmsBatchIngestor {
    override suspend fun ingestBatch(
        messages: List<IngestedTelephonyMessage>,
    ): Map<String, ClassificationDecision> = emptyMap()
}

interface TelephonyInboxThreadLoader {
    suspend fun loadThreadsReadOnly(
        onBatchProgress: (processed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<InboxThreadSummary>

    suspend fun loadMessagesBatchedReadOnly(
        batchSize: Int = 250,
        onBatch: suspend (batch: List<RawTelephonyMessage>, processedSoFar: Int) -> Unit = { _, _ -> },
        onBatchProgress: (processed: Int, total: Int) -> Unit = { _, _ -> },
    ): Pair<List<RawTelephonyMessage>, List<InboxThreadSummary>> {
        return emptyList<RawTelephonyMessage>() to loadThreadsReadOnly(onBatchProgress)
    }

    suspend fun deleteSmsByIdIfAuthorized(rowId: Long): Boolean = false
}

object EmptyTelephonyInboxThreadLoader : TelephonyInboxThreadLoader {
    override suspend fun loadThreadsReadOnly(
        onBatchProgress: (processed: Int, total: Int) -> Unit,
    ): List<InboxThreadSummary> = emptyList()
}

@Singleton
class ContentResolverTelephonyInboxThreadLoader(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scorer: JointSmsScorer = JointSmsScorer(),
    private val batchIngestor: TelephonySmsBatchIngestor = NoOpTelephonySmsBatchIngestor,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val watermarkStore: TelephonySyncWatermarkStore = InMemoryTelephonySyncWatermarkStore(),
) : TelephonyInboxThreadLoader {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        accessGuard: TelephonyAccessGuard,
        batchIngestor: TelephonySmsBatchIngestor,
        watermarkStore: TelephonySyncWatermarkStore,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        ioDispatcher = Dispatchers.IO,
        scorer = JointSmsScorer(),
        batchIngestor = batchIngestor,
        batchSize = DEFAULT_BATCH_SIZE,
        watermarkStore = watermarkStore,
    )

    private val threadCacheLock = Any()
    private val threadAccumulators = LinkedHashMap<String, ThreadAccumulator>()
    private val rawMessagesById = LinkedHashMap<String, RawTelephonyMessage>()

    override suspend fun loadThreadsReadOnly(
        onBatchProgress: (processed: Int, total: Int) -> Unit,
    ): List<InboxThreadSummary> =
        loadMessagesBatchedInternal(
            effectiveBatchSize = batchSize.coerceAtLeast(1),
            onBatch = { _, _ -> },
            onBatchProgress = onBatchProgress,
        ).second

    override suspend fun loadMessagesBatchedReadOnly(
        batchSize: Int,
        onBatch: suspend (batch: List<RawTelephonyMessage>, processedSoFar: Int) -> Unit,
        onBatchProgress: (processed: Int, total: Int) -> Unit,
    ): Pair<List<RawTelephonyMessage>, List<InboxThreadSummary>> =
        loadMessagesBatchedInternal(
            effectiveBatchSize = batchSize.coerceAtLeast(1),
            onBatch = onBatch,
            onBatchProgress = onBatchProgress,
        )

    private suspend fun loadMessagesBatchedInternal(
        effectiveBatchSize: Int,
        onBatch: suspend (batch: List<RawTelephonyMessage>, processedSoFar: Int) -> Unit,
        onBatchProgress: (processed: Int, total: Int) -> Unit,
    ): Pair<List<RawTelephonyMessage>, List<InboxThreadSummary>> = withContext(ioDispatcher) {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return@withContext emptyList<RawTelephonyMessage>() to emptyList()
        }

        val nowMs = System.currentTimeMillis()
        val effectivePageSize = effectiveBatchSize.coerceAtLeast(1)
        var processed = 0
        var estimatedTotal = 0

        val smsCompleted = streamSmsPages(
            startAfterId = watermarkStore.getLastSmsId(),
            pageSize = effectivePageSize,
        ) { page, observedTotal ->
            if (observedTotal > estimatedTotal) {
                estimatedTotal = observedTotal
            }
            processPage(page = page, ingestIntoStore = true, nowMs = nowMs)
            val maxRowId = page.maxOfOrNull { it.rowId } ?: 0L
            if (maxRowId > 0L) {
                watermarkStore.setLastSmsId(maxRowId)
            }
            processed += page.size
            onBatch(page, processed)
            onBatchProgress(processed, maxOf(estimatedTotal, processed))
        }
        if (!smsCompleted || !accessGuard.canReadHistoricalTelephony()) {
            return@withContext emptyList<RawTelephonyMessage>() to emptyList()
        }

        val mmsCompleted = streamMmsPages(
            startAfterId = watermarkStore.getLastMmsId(),
            pageSize = effectivePageSize,
        ) { page, observedTotal ->
            if (observedTotal > estimatedTotal) {
                estimatedTotal = observedTotal
            }
            processPage(page = page, ingestIntoStore = true, nowMs = nowMs)
            val maxRowId = page.maxOfOrNull { it.rowId } ?: 0L
            if (maxRowId > 0L) {
                watermarkStore.setLastMmsId(maxRowId)
            }
            processed += page.size
            onBatch(page, processed)
            onBatchProgress(processed, maxOf(estimatedTotal, processed))
        }
        if (!mmsCompleted || !accessGuard.canReadHistoricalTelephony()) {
            return@withContext emptyList<RawTelephonyMessage>() to emptyList()
        }

        val prunedCount = batchIngestor.reconcileDeletedTelephonyIds(
            pageSize = effectivePageSize,
            findPresentIds = { chunk -> queryPresentTelephonyIds(chunk) },
        )
        if (!accessGuard.canReadHistoricalTelephony()) {
            return@withContext emptyList<RawTelephonyMessage>() to emptyList()
        }

        if (prunedCount > 0) {
            rebuildThreadAccumulatorsFromProvider(
                pageSize = effectivePageSize,
                nowMs = nowMs,
            )
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList<RawTelephonyMessage>() to emptyList()
            }
        }

        batchIngestor.finalizePassbookSnapshot()

        snapshotRawMessages() to snapshotSortedThreads(nowMs)
    }

    override suspend fun deleteSmsByIdIfAuthorized(rowId: Long): Boolean = withContext(ioDispatcher) {
        if (rowId <= 0L || !accessGuard.canReadHistoricalTelephony()) {
            return@withContext false
        }
        return@withContext try {
            val deleted = context.contentResolver.delete(
                Telephony.Sms.CONTENT_URI,
                "${Telephony.Sms._ID} = ?",
                arrayOf(rowId.toString()),
            )
            if (deleted > 0) {
                synchronized(threadCacheLock) {
                    rawMessagesById.remove("sms:$rowId")
                }
                true
            } else {
                false
            }
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private suspend fun processPage(
        page: List<RawTelephonyMessage>,
        ingestIntoStore: Boolean,
        nowMs: Long,
    ) {
        if (page.isEmpty()) return
        val ingestedBatch = page.map { msg ->
            val senderTitle = msg.sender.ifBlank { "Unknown sender" }
            IngestedTelephonyMessage(
                smsId = msg.stableSmsId,
                threadId = msg.threadId,
                senderAddress = senderTitle,
                body = msg.body,
                timestampEpochMs = msg.timestampEpochMs,
                formattedTime = formatRelativeThreadTime(msg.timestampEpochMs, nowMs),
                simSlot = if (msg.subId >= 0) msg.subId else 0,
                isMms = msg.isMms,
            )
        }
        val persistedDecisions = if (ingestIntoStore) {
            batchIngestor.ingestBatch(ingestedBatch)
        } else {
            emptyMap()
        }
        val pageDecisions = HashMap<String, ClassificationDecision>(ingestedBatch.size)
        for (item in ingestedBatch) {
            val decision = persistedDecisions[item.smsId] ?: scorer.classify(
                IncomingSms(
                    messageId = item.smsId,
                    sender = item.senderAddress,
                    body = item.body,
                    timestampEpochMs = item.timestampEpochMs,
                    formattedTime = item.formattedTime,
                ),
            )
            pageDecisions[item.smsId] = decision
        }
        synchronized(threadCacheLock) {
            for (msg in page) {
                rawMessagesById[msg.stableSmsId] = msg
                val decision = pageDecisions[msg.stableSmsId]
                val acc = threadAccumulators.getOrPut(msg.groupingKey) {
                    ThreadAccumulator(threadKey = msg.groupingKey)
                }
                acc.merge(msg, decision)
            }
        }
    }

    private suspend fun rebuildThreadAccumulatorsFromProvider(
        pageSize: Int,
        nowMs: Long,
    ) {
        synchronized(threadCacheLock) {
            threadAccumulators.clear()
            rawMessagesById.clear()
        }
        val smsOk = streamSmsPages(
            startAfterId = 0L,
            pageSize = pageSize,
        ) { page, _ ->
            processPage(page = page, ingestIntoStore = false, nowMs = nowMs)
        }
        if (!smsOk) return
        streamMmsPages(
            startAfterId = 0L,
            pageSize = pageSize,
        ) { page, _ ->
            processPage(page = page, ingestIntoStore = false, nowMs = nowMs)
        }
    }

    private fun snapshotRawMessages(): List<RawTelephonyMessage> {
        return synchronized(threadCacheLock) {
            rawMessagesById.values.toList()
        }
    }

    private fun snapshotSortedThreads(nowMs: Long): List<InboxThreadSummary> {
        val snapshot = synchronized(threadCacheLock) {
            threadAccumulators.values.mapNotNull { it.toSummary(nowMs) }
        }
        return snapshot.sortedByDescending { it.timestampEpochMs }
    }

    private suspend fun streamSmsPages(
        startAfterId: Long,
        pageSize: Int,
        onPage: suspend (page: List<RawTelephonyMessage>, observedTotal: Int) -> Unit,
    ): Boolean {
        var lastSeenId = startAfterId.coerceAtLeast(0L)
        while (true) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return false
            }
            val pageResult = querySmsPageSafely(lastSeenId = lastSeenId, pageSize = pageSize)
            if (pageResult.chunks.isEmpty()) {
                return true
            }
            for (chunk in pageResult.chunks) {
                if (!accessGuard.canReadHistoricalTelephony()) {
                    return false
                }
                if (chunk.isNotEmpty()) {
                    onPage(chunk, pageResult.observedTotal)
                    val maxId = chunk.maxOf { it.rowId }
                    if (maxId > lastSeenId) {
                        lastSeenId = maxId
                    }
                }
            }
            if (!pageResult.hasMorePages) {
                return true
            }
        }
    }

    private suspend fun streamMmsPages(
        startAfterId: Long,
        pageSize: Int,
        onPage: suspend (page: List<RawTelephonyMessage>, observedTotal: Int) -> Unit,
    ): Boolean {
        var lastSeenId = startAfterId.coerceAtLeast(0L)
        while (true) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return false
            }
            val pageResult = queryMmsPageSafely(lastSeenId = lastSeenId, pageSize = pageSize)
            if (pageResult.chunks.isEmpty()) {
                return true
            }
            for (chunk in pageResult.chunks) {
                if (!accessGuard.canReadHistoricalTelephony()) {
                    return false
                }
                if (chunk.isNotEmpty()) {
                    onPage(chunk, pageResult.observedTotal)
                    val maxId = chunk.maxOf { it.rowId }
                    if (maxId > lastSeenId) {
                        lastSeenId = maxId
                    }
                }
            }
            if (!pageResult.hasMorePages) {
                return true
            }
        }
    }

    private data class CursorPageResult(
        val chunks: List<List<RawTelephonyMessage>>,
        val hasMorePages: Boolean,
        val observedTotal: Int,
    )

    private fun querySmsPageSafely(
        lastSeenId: Long,
        pageSize: Int,
    ): CursorPageResult {
        try {
            val cursor = context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_PROJECTION,
                "${Telephony.Sms._ID} > ?",
                arrayOf(lastSeenId.toString()),
                "${Telephony.Sms._ID} ASC LIMIT $pageSize",
            ) ?: return CursorPageResult(emptyList(), hasMorePages = false, observedTotal = 0)

            cursor.use { c ->
                val cursorCount = c.count
                val providerIgnoredLimit = cursorCount > pageSize
                val chunks = ArrayList<List<RawTelephonyMessage>>()
                var currentBatch = ArrayList<RawTelephonyMessage>(pageSize.coerceAtMost(cursorCount.coerceAtLeast(1)))
                var matchedRows = 0

                while (c.moveToNext()) {
                    val rowId = c.getLongOrDefault(Telephony.Sms._ID, 0L)
                    if (rowId <= lastSeenId) continue
                    val threadId = c.getLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
                    val address = c.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
                    val body = c.getStringOrEmpty(Telephony.Sms.BODY)
                    val timestamps = c.readSmsTimestamps()
                    val effectiveDate = if (timestamps.date.value > 0L) {
                        timestamps.date.value
                    } else {
                        timestamps.dateSent.value
                    }
                    val readFlag = c.getIntOrDefault(Telephony.Sms.READ, 1) != 0
                    val subId = c.getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1)
                    currentBatch += RawTelephonyMessage(
                        rowId = rowId,
                        threadId = threadId,
                        sender = address,
                        body = body,
                        timestampEpochMs = effectiveDate,
                        isRead = readFlag,
                        subId = subId,
                        isMms = false,
                        mmsDownloadState = MmsDownloadState.NOT_APPLICABLE,
                    )
                    matchedRows += 1
                    if (currentBatch.size >= pageSize) {
                        chunks += currentBatch
                        currentBatch = ArrayList(pageSize)
                    }
                }
                if (currentBatch.isNotEmpty()) {
                    chunks += currentBatch
                }
                val hasMorePages = !providerIgnoredLimit && matchedRows >= pageSize
                return CursorPageResult(
                    chunks = chunks,
                    hasMorePages = hasMorePages,
                    observedTotal = if (providerIgnoredLimit) matchedRows else 0,
                )
            }
        } catch (_: SecurityException) {
            // Role revoked concurrently; return safe empty page.
        } catch (_: IllegalArgumentException) {
            // Provider column mismatch on custom test stub; fall back safely.
        }
        return CursorPageResult(emptyList(), hasMorePages = false, observedTotal = 0)
    }

    private data class RawMmsHeader(
        val mmsId: Long,
        val threadId: Long,
        val effectiveDate: Long,
        val readFlag: Boolean,
        val subId: Int,
        val subject: String,
        val messageSize: Long,
        val mmsType: Int,
        val status: Int,
    )

    private fun queryMmsPageSafely(
        lastSeenId: Long,
        pageSize: Int,
    ): CursorPageResult {
        try {
            val cursor = context.contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                MMS_PROJECTION,
                "${BaseColumns._ID} > ?",
                arrayOf(lastSeenId.toString()),
                "${BaseColumns._ID} ASC LIMIT $pageSize",
            ) ?: return CursorPageResult(emptyList(), hasMorePages = false, observedTotal = 0)

            cursor.use { c ->
                val cursorCount = c.count
                val providerIgnoredLimit = cursorCount > pageSize
                val chunks = ArrayList<List<RawTelephonyMessage>>()
                var currentHeaders = ArrayList<RawMmsHeader>(pageSize.coerceAtMost(cursorCount.coerceAtLeast(1)))
                var matchedRows = 0

                while (c.moveToNext()) {
                    val mmsId = c.getLongOrDefault(BaseColumns._ID, 0L)
                    if (mmsId <= 0L || mmsId <= lastSeenId) continue
                    val threadId = c.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                    val timestamps = c.readMmsTimestamps()
                    val effectiveDate = if (timestamps.date.value > 0L) {
                        timestamps.date.value
                    } else {
                        timestamps.dateSent.value
                    }
                    val readFlag = c.getIntOrDefault(Telephony.Mms.READ, 1) != 0
                    val subId = c.getIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1)
                    val subject = c.getStringOrEmpty(Telephony.Mms.SUBJECT).trim()
                    val messageSize = c.getLongOrDefault(Telephony.Mms.MESSAGE_SIZE, 0L)
                    val mmsType = c.getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
                    val status = c.getIntOrDefault(Telephony.Mms.STATUS, 0)

                    currentHeaders += RawMmsHeader(
                        mmsId = mmsId,
                        threadId = threadId,
                        effectiveDate = effectiveDate,
                        readFlag = readFlag,
                        subId = subId,
                        subject = subject,
                        messageSize = messageSize,
                        mmsType = mmsType,
                        status = status,
                    )
                    matchedRows += 1
                    if (currentHeaders.size >= pageSize) {
                        chunks += hydrateMmsHeadersBatch(currentHeaders)
                        currentHeaders = ArrayList(pageSize)
                    }
                }
                if (currentHeaders.isNotEmpty()) {
                    chunks += hydrateMmsHeadersBatch(currentHeaders)
                }
                val hasMorePages = !providerIgnoredLimit && matchedRows >= pageSize
                return CursorPageResult(
                    chunks = chunks,
                    hasMorePages = hasMorePages,
                    observedTotal = if (providerIgnoredLimit) matchedRows else 0,
                )
            }
        } catch (_: SecurityException) {
            // Role revoked concurrently.
        } catch (_: IllegalArgumentException) {
            // Provider column mismatch on custom test stub.
        }
        return CursorPageResult(emptyList(), hasMorePages = false, observedTotal = 0)
    }

    private fun hydrateMmsHeadersBatch(headers: List<RawMmsHeader>): List<RawTelephonyMessage> {
        if (headers.isEmpty()) return emptyList()
        val mmsIds = headers.map { it.mmsId }
        val sendersById = queryMmsSendersBatch(mmsIds)
        val partsById = queryMmsPartsBatch(mmsIds)

        return headers.map { hdr ->
            val sender = sendersById[hdr.mmsId].orEmpty()
            val partPreview = partsById[hdr.mmsId] ?: MmsPartsPreview()
            val downloadState = resolveMmsDownloadState(hdr.mmsType, hdr.status)
            val snippet = buildMmsSnippet(
                subject = hdr.subject,
                partPreview = partPreview,
                messageSize = hdr.messageSize,
                downloadState = downloadState,
            )
            RawTelephonyMessage(
                rowId = hdr.mmsId,
                threadId = hdr.threadId,
                sender = sender,
                body = snippet,
                timestampEpochMs = hdr.effectiveDate,
                isRead = hdr.readFlag,
                subId = hdr.subId,
                isMms = true,
                mmsDownloadState = downloadState,
            )
        }
    }

    private fun queryMmsSendersBatch(mmsIds: List<Long>): Map<Long, String> {
        if (mmsIds.isEmpty()) return emptyMap()
        val idSet = mmsIds.toHashSet()
        val placeholders = mmsIds.joinToString(",") { "?" }
        val selection = "${Telephony.Mms.Addr.MSG_ID} IN ($placeholders)"
        val selectionArgs = mmsIds.map { it.toString() }.toTypedArray()

        val fromById = HashMap<Long, String>(mmsIds.size)
        val fallbackById = HashMap<Long, String>(mmsIds.size)
        var batchReturnedRows = false

        try {
            context.contentResolver.query(
                MmsUris.allAddrUri(),
                arrayOf(
                    Telephony.Mms.Addr.MSG_ID,
                    Telephony.Mms.Addr.TYPE,
                    Telephony.Mms.Addr.ADDRESS,
                ),
                selection,
                selectionArgs,
                null,
            )?.use { cursor ->
                val hasMsgIdCol = cursor.getColumnIndex(Telephony.Mms.Addr.MSG_ID) >= 0
                if (hasMsgIdCol) {
                    while (cursor.moveToNext()) {
                        val mmsId = cursor.getLongOrDefault(Telephony.Mms.Addr.MSG_ID, -1L)
                        if (mmsId !in idSet) continue
                        batchReturnedRows = true
                        val addr = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
                        if (addr.isEmpty() || addr.equals("insert-address-token", ignoreCase = true)) {
                            continue
                        }
                        val type = cursor.getIntOrDefault(Telephony.Mms.Addr.TYPE, 0)
                        if (type == MMS_ADDR_TYPE_FROM) {
                            fromById.putIfAbsent(mmsId, addr)
                        } else {
                            fallbackById.putIfAbsent(mmsId, addr)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to per-message addr URI when provider does not expose content://mms/addr.
        }

        if (batchReturnedRows) {
            val resolved = HashMap<Long, String>(mmsIds.size)
            for (mmsId in mmsIds) {
                resolved[mmsId] = fromById[mmsId] ?: fallbackById[mmsId].orEmpty()
            }
            return resolved
        }

        val fallbackResolved = HashMap<Long, String>(mmsIds.size)
        for (mmsId in mmsIds) {
            fallbackResolved[mmsId] = queryMmsSenderAddress(mmsId)
        }
        return fallbackResolved
    }

    private fun queryMmsPartsBatch(mmsIds: List<Long>): Map<Long, MmsPartsPreview> {
        if (mmsIds.isEmpty()) return emptyMap()
        val idSet = mmsIds.toHashSet()
        val placeholders = mmsIds.joinToString(",") { "?" }
        val selection = "${Telephony.Mms.Part.MSG_ID} IN ($placeholders)"
        val selectionArgs = mmsIds.map { it.toString() }.toTypedArray()

        val mediaById = HashMap<Long, String>(mmsIds.size)
        val captionById = HashMap<Long, String>(mmsIds.size)
        var batchReturnedRows = false

        try {
            context.contentResolver.query(
                MmsUris.allPartUri(),
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.Part.MSG_ID,
                    Telephony.Mms.Part.SEQ,
                    Telephony.Mms.Part.CONTENT_TYPE,
                    Telephony.Mms.Part.TEXT,
                ),
                selection,
                selectionArgs,
                "${Telephony.Mms.Part.SEQ} ASC",
            )?.use { cursor ->
                val hasMsgIdCol = cursor.getColumnIndex(Telephony.Mms.Part.MSG_ID) >= 0
                if (hasMsgIdCol) {
                    while (cursor.moveToNext()) {
                        val mmsId = cursor.getLongOrDefault(Telephony.Mms.Part.MSG_ID, -1L)
                        if (mmsId !in idSet) continue
                        batchReturnedRows = true
                        val contentType = cursor.getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE)
                            .lowercase(Locale.ROOT)
                        if (contentType == "application/smil") continue
                        if (contentType == "text/plain") {
                            val txt = cursor.getStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
                            if (txt.isNotEmpty() && !captionById.containsKey(mmsId)) {
                                captionById[mmsId] = txt
                            }
                        } else if (!mediaById.containsKey(mmsId)) {
                            resolveMediaLabel(contentType)?.let { label ->
                                mediaById[mmsId] = label
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to per-message part URI if batch query fails on a custom provider.
        }

        if (batchReturnedRows) {
            val resolved = HashMap<Long, MmsPartsPreview>(mmsIds.size)
            for (mmsId in mmsIds) {
                resolved[mmsId] = MmsPartsPreview(
                    mediaLabel = mediaById[mmsId],
                    captionText = captionById[mmsId],
                )
            }
            return resolved
        }

        val fallbackResolved = HashMap<Long, MmsPartsPreview>(mmsIds.size)
        for (mmsId in mmsIds) {
            fallbackResolved[mmsId] = queryMmsPartsPreview(mmsId)
        }
        return fallbackResolved
    }

    private fun queryPresentTelephonyIds(chunk: List<String>): Set<String>? {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return null
        }
        val smsIds = ArrayList<Long>()
        val mmsIds = ArrayList<Long>()
        for (id in chunk) {
            when {
                id.startsWith("sms:") -> id.removePrefix("sms:").toLongOrNull()?.let { smsIds += it }
                id.startsWith("mms:") -> id.removePrefix("mms:").toLongOrNull()?.let { mmsIds += it }
            }
        }

        val present = HashSet<String>(chunk.size)
        if (smsIds.isNotEmpty()) {
            val liveSms = queryPresentRowIdsForUri(
                uri = Telephony.Sms.CONTENT_URI,
                idColumn = Telephony.Sms._ID,
                ids = smsIds,
            ) ?: return null
            for (id in liveSms) {
                present += "sms:$id"
            }
        }
        if (mmsIds.isNotEmpty()) {
            val liveMms = queryPresentRowIdsForUri(
                uri = Telephony.Mms.CONTENT_URI,
                idColumn = BaseColumns._ID,
                ids = mmsIds,
            ) ?: return null
            for (id in liveMms) {
                present += "mms:$id"
            }
        }
        return present
    }

    private fun queryPresentRowIdsForUri(
        uri: Uri,
        idColumn: String,
        ids: List<Long>,
    ): Set<Long>? {
        val targetSet = ids.toHashSet()
        val placeholders = ids.joinToString(",") { "?" }
        val selection = "$idColumn IN ($placeholders)"
        val selectionArgs = ids.map { it.toString() }.toTypedArray()
        return try {
            val cursor = context.contentResolver.query(
                uri,
                arrayOf(idColumn),
                selection,
                selectionArgs,
                null,
            ) ?: return null
            cursor.use { c ->
                val found = HashSet<Long>(ids.size)
                while (c.moveToNext()) {
                    val rowId = c.getLongOrDefault(idColumn, -1L)
                    if (rowId in targetSet) {
                        found += rowId
                    }
                }
                found
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun resolveMediaLabel(contentType: String): String? = when {
        contentType.startsWith("image/") -> "MMS photo"
        contentType.startsWith("video/") -> "MMS video"
        contentType.startsWith("audio/") -> "MMS audio"
        contentType.contains("vcard") -> "MMS contact card"
        contentType.isNotEmpty() -> "MMS attachment"
        else -> null
    }

    private class ThreadAccumulator(
        private val threadKey: String,
    ) {
        private var latestMessage: RawTelephonyMessage? = null
        private var latestDecision: ClassificationDecision? = null
        private var unreadCount: Int = 0
        private var otpDetected: Boolean = false
        private var hasAutoPay: Boolean = false

        fun merge(msg: RawTelephonyMessage, decision: ClassificationDecision?) {
            if (!msg.isRead) {
                unreadCount += 1
            }
            if (!otpDetected && (
                    decision?.labels?.contains(MessageLabel.OTP) == true ||
                        NotificationChannelRouter.isOtpMessage(msg.body)
                    )
            ) {
                otpDetected = true
            }
            if (!hasAutoPay && (
                    decision?.labels?.contains(MessageLabel.MANDATE) == true ||
                        AUTOPAY_PRE_DEBIT_REGEX.containsMatchIn(msg.body)
                    )
            ) {
                hasAutoPay = true
            }
            val currentLatest = latestMessage
            if (currentLatest == null ||
                msg.timestampEpochMs > currentLatest.timestampEpochMs ||
                (msg.timestampEpochMs == currentLatest.timestampEpochMs && msg.rowId >= currentLatest.rowId)
            ) {
                latestMessage = msg
                latestDecision = decision
            }
        }

        fun toSummary(nowMs: Long): InboxThreadSummary? {
            val latest = latestMessage ?: return null
            val senderTitle = latest.sender.ifBlank { "Unknown sender" }
            val resolvedCategory = latestDecision?.category
                ?: inferLightweightCategory(senderTitle, otpDetected)
            return InboxThreadSummary(
                threadKey = threadKey,
                threadId = latest.threadId,
                senderAddress = senderTitle,
                displayTitle = senderTitle,
                avatarInitials = computeAvatarInitials(senderTitle),
                snippet = latest.body,
                isMms = latest.isMms,
                mmsDownloadState = latest.mmsDownloadState,
                timestampEpochMs = latest.timestampEpochMs,
                formattedTimestamp = formatRelativeThreadTime(latest.timestampEpochMs, nowMs),
                unreadCount = unreadCount,
                simBadgeLabel = SubscriptionIdExtractor.formatSimBadgeLabel(latest.subId),
                isOtp = otpDetected,
                category = resolvedCategory,
                latestMessageId = latest.stableMessageId,
                hasAutoPayNotice = hasAutoPay,
            )
        }
    }

    private fun queryMmsSenderAddress(mmsId: Long): String {
        val addrUri = MmsUris.addrUriForMessage(mmsId)
        var fallbackAddress = ""
        try {
            context.contentResolver.query(
                addrUri,
                arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val addr = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
                    if (addr.isEmpty() || addr.equals("insert-address-token", ignoreCase = true)) {
                        continue
                    }
                    val type = cursor.getIntOrDefault(Telephony.Mms.Addr.TYPE, 0)
                    if (type == MMS_ADDR_TYPE_FROM) {
                        return addr
                    }
                    if (fallbackAddress.isEmpty()) {
                        fallbackAddress = addr
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore missing child addr provider support.
        }
        return fallbackAddress
    }

    private data class MmsPartsPreview(
        val mediaLabel: String? = null,
        val captionText: String? = null,
    )

    private fun queryMmsPartsPreview(mmsId: Long): MmsPartsPreview {
        val partUri = MmsUris.partUriForMessage(mmsId)
        var mediaLabel: String? = null
        var captionText: String? = null
        try {
            context.contentResolver.query(
                partUri,
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.Part.SEQ,
                    Telephony.Mms.Part.CONTENT_TYPE,
                    Telephony.Mms.Part.TEXT,
                ),
                null,
                null,
                "${Telephony.Mms.Part.SEQ} ASC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val contentType = cursor.getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE)
                        .lowercase(Locale.ROOT)
                    if (contentType == "application/smil") continue
                    if (contentType == "text/plain") {
                        val txt = cursor.getStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
                        if (txt.isNotEmpty() && captionText == null) {
                            captionText = txt
                        }
                    } else if (mediaLabel == null) {
                        mediaLabel = when {
                            contentType.startsWith("image/") -> "MMS photo"
                            contentType.startsWith("video/") -> "MMS video"
                            contentType.startsWith("audio/") -> "MMS audio"
                            contentType.contains("vcard") -> "MMS contact card"
                            contentType.isNotEmpty() -> "MMS attachment"
                            else -> null
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore missing child part provider support.
        }
        return MmsPartsPreview(mediaLabel = mediaLabel, captionText = captionText)
    }

    private fun resolveMmsDownloadState(messageType: Int, status: Int): MmsDownloadState {
        return when {
            status == MMS_STATUS_TRANSIENT_FAILURE || status == MMS_STATUS_PERMANENT_FAILURE ->
                MmsDownloadState.RETRYABLE_FAILURE
            messageType == MMS_MESSAGE_TYPE_NOTIFICATION_IND && status == MMS_STATUS_DOWNLOADING ->
                MmsDownloadState.DOWNLOADING
            messageType == MMS_MESSAGE_TYPE_NOTIFICATION_IND ->
                MmsDownloadState.DOWNLOADING
            else -> MmsDownloadState.DOWNLOADED
        }
    }

    private fun buildMmsSnippet(
        subject: String,
        partPreview: MmsPartsPreview,
        messageSize: Long,
        downloadState: MmsDownloadState,
    ): String {
        val sizeSuffix = if (messageSize >= 1024L) {
            " (${messageSize / 1024L} KB)"
        } else if (messageSize > 0L) {
            " ($messageSize B)"
        } else {
            ""
        }

        if (downloadState == MmsDownloadState.RETRYABLE_FAILURE) {
            val prefix = if (subject.isNotEmpty()) "MMS · $subject" else "MMS attachment"
            return "$prefix$sizeSuffix · Tap to retry when mobile data is on"
        }

        val label = partPreview.mediaLabel ?: "MMS message"
        val detail = when {
            !partPreview.captionText.isNullOrBlank() -> partPreview.captionText
            subject.isNotEmpty() -> subject
            downloadState == MmsDownloadState.DOWNLOADING -> "Downloading multimedia attachment"
            else -> null
        }

        return if (detail != null) {
            "$label · $detail$sizeSuffix"
        } else {
            "$label$sizeSuffix"
        }
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 250
        private val AUTOPAY_PRE_DEBIT_REGEX =
            Regex("""(?i)\b(will be debited|pre[- ]?debit|autopay|e[- ]?mandate)\b""")
        private const val MMS_ADDR_TYPE_FROM = 137 // PduHeaders.FROM (0x89)
        private const val MMS_MESSAGE_TYPE_NOTIFICATION_IND = 130 // 0x82
        private const val MMS_STATUS_DOWNLOADING = 129 // 0x81
        private const val MMS_STATUS_TRANSIENT_FAILURE = 130 // 0x82
        private const val MMS_STATUS_PERMANENT_FAILURE = 135 // 0x87

        private val SMS_PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.READ,
            Telephony.Sms.TYPE,
            Telephony.Sms.SUBSCRIPTION_ID,
        )

        private val MMS_PROJECTION = arrayOf(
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
        )

        internal fun normalizeSenderForGrouping(sender: String): String {
            val trimmed = sender.trim()
            if (trimmed.isEmpty()) return "unknown"
            val digitsOnly = trimmed.filter { it.isDigit() }
            return if (digitsOnly.length >= 10 && trimmed.none { it.isLetter() }) {
                digitsOnly.takeLast(10)
            } else {
                trimmed.uppercase(Locale.ROOT)
            }
        }

        internal fun computeAvatarInitials(displayTitle: String): String {
            val cleaned = displayTitle.trim()
            if (cleaned.isEmpty()) return "SM"
            val words = cleaned.split(Regex("[\\s\\-_]+")).filter { it.isNotEmpty() }
            val letters = cleaned.filter { it.isLetter() }
            return when {
                words.size >= 2 && words[0].first().isLetter() && words[1].first().isLetter() -> {
                    // For TRAI headers like AD-AIRTEL-S -> AD; for names like Aarav Sharma -> AS
                    if (words[0].length == 2 && cleaned.contains('-')) {
                        words[0].uppercase(Locale.ROOT)
                    } else {
                        "${words[0].first()}${words[1].first()}".uppercase(Locale.ROOT)
                    }
                }
                letters.length >= 2 -> letters.take(2).uppercase(Locale.ROOT)
                letters.length == 1 -> letters.uppercase(Locale.ROOT)
                else -> cleaned.filter { it.isDigit() }.takeLast(2).ifEmpty { "#" }
            }
        }

        internal fun inferLightweightCategory(
            sender: String,
            isOtp: Boolean,
        ): SmsCategory {
            if (isOtp) return SmsCategory.TRANSACTIONS
            val upper = sender.trim().uppercase(Locale.ROOT)
            return when {
                upper.endsWith("-P") || upper.startsWith("140") -> SmsCategory.PROMOTIONS
                upper.endsWith("-T") || upper.endsWith("-S") || upper.endsWith("-G") ->
                    SmsCategory.TRANSACTIONS
                else -> SmsCategory.PERSONAL
            }
        }

        internal fun formatRelativeThreadTime(timestampMs: Long, nowMs: Long): String {
            if (timestampMs <= 0L) return ""
            val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
            val diffMinutes = diffMs / 60_000L
            if (diffMinutes < 1L) return "Now"
            if (diffMinutes < 60L) return "${diffMinutes}m"

            val zone = ZoneId.systemDefault()
            val msgZoned = Instant.ofEpochMilli(timestampMs).atZone(zone)
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val msgDate: LocalDate = msgZoned.toLocalDate()

            return when {
                msgDate == today -> msgZoned.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
                msgDate == today.minusDays(1) -> "Yesterday"
                else -> msgZoned.format(DateTimeFormatter.ofPattern("d MMM", Locale.US))
            }
        }
    }
}

private fun Cursor.getStringOrEmpty(column: String): String {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getString(idx).orEmpty() else ""
}

private fun Cursor.getLongOrDefault(column: String, default: Long): Long {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getLong(idx) else default
}

private fun Cursor.getIntOrDefault(column: String, default: Int): Int {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getInt(idx) else default
}

interface BackgroundInboxSorter {
    val sortingState: StateFlow<InboxSortingState>
    val threads: StateFlow<List<InboxThreadSummary>>
        get() = MutableStateFlow(emptyList())
    fun setIngestionHook(hook: TelephonyMessageIngestionHook) {}
    fun syncAuthorizationState()
    fun startInitialSortIfAuthorized()
    fun refreshInboxIfAuthorized() {}
    fun requestDebouncedRefreshIfAuthorized() {
        refreshInboxIfAuthorized()
    }
}

@Singleton
class DefaultBackgroundInboxSorter(
    private val onboardingStateStore: OnboardingStateStore,
    private val smsRoleController: SmsRoleController,
    private val accessGuard: TelephonyAccessGuard,
    private val inboxCounter: TelephonyInboxCounter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val threadLoader: TelephonyInboxThreadLoader = EmptyTelephonyInboxThreadLoader,
    private val refreshDebounceMs: Long = DEFAULT_REFRESH_DEBOUNCE_MS,
) : BackgroundInboxSorter {

    @Inject
    constructor(
        onboardingStateStore: OnboardingStateStore,
        smsRoleController: SmsRoleController,
        accessGuard: TelephonyAccessGuard,
        inboxCounter: TelephonyInboxCounter,
        threadLoader: TelephonyInboxThreadLoader,
    ) : this(
        onboardingStateStore = onboardingStateStore,
        smsRoleController = smsRoleController,
        accessGuard = accessGuard,
        inboxCounter = inboxCounter,
        ioDispatcher = Dispatchers.IO,
        threadLoader = threadLoader,
        refreshDebounceMs = DEFAULT_REFRESH_DEBOUNCE_MS,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val refreshLock = Any()
    private val pendingRefresh = AtomicBoolean(false)
    private var activeSortJob: Job? = null
    private var debounceJob: Job? = null

    @Volatile
    private var ingestionHook: TelephonyMessageIngestionHook = NoOpTelephonyMessageIngestionHook

    private val _sortingState = MutableStateFlow<InboxSortingState>(
        InboxSortingState.BlockedUntilOnboardingComplete,
    )
    override val sortingState: StateFlow<InboxSortingState> = _sortingState.asStateFlow()

    private val _threads = MutableStateFlow<List<InboxThreadSummary>>(emptyList())
    override val threads: StateFlow<List<InboxThreadSummary>> = _threads.asStateFlow()

    override fun setIngestionHook(hook: TelephonyMessageIngestionHook) {
        ingestionHook = hook
    }

    override fun syncAuthorizationState() {
        if (!onboardingStateStore.isOnboardingCompletedSync()) {
            cancelAllSyncJobs()
            _threads.value = emptyList()
            _sortingState.value = InboxSortingState.BlockedUntilOnboardingComplete
            return
        }
        if (!smsRoleController.isSmsRoleHeld()) {
            cancelAllSyncJobs()
            _threads.value = emptyList()
            _sortingState.value = InboxSortingState.PausedDefaultSmsRoleLost
            return
        }
        if (_sortingState.value is InboxSortingState.BlockedUntilOnboardingComplete ||
            _sortingState.value is InboxSortingState.PausedDefaultSmsRoleLost
        ) {
            startInitialSortIfAuthorized()
        } else {
            refreshInboxIfAuthorized()
        }
    }

    override fun startInitialSortIfAuthorized() {
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return
        }
        synchronized(refreshLock) {
            debounceJob?.cancel()
            debounceJob = null
            if (activeSortJob?.isActive == true) {
                pendingRefresh.set(true)
                return
            }
            activeSortJob = scope.launch {
                runInitialSortAndDrainPending()
            }
        }
    }

    override fun requestDebouncedRefreshIfAuthorized() {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return
        }
        synchronized(refreshLock) {
            if (activeSortJob?.isActive == true) {
                pendingRefresh.set(true)
                return
            }
            debounceJob?.cancel()
            debounceJob = scope.launch {
                if (refreshDebounceMs > 0L) {
                    delay(refreshDebounceMs)
                }
                refreshInboxIfAuthorized()
            }
        }
    }

    override fun refreshInboxIfAuthorized() {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return
        }
        synchronized(refreshLock) {
            debounceJob?.cancel()
            debounceJob = null
            if (activeSortJob?.isActive == true) {
                pendingRefresh.set(true)
                return
            }
            activeSortJob = scope.launch {
                runRefreshAndDrainPending()
            }
        }
    }

    private suspend fun runInitialSortAndDrainPending() {
        try {
            var isInitialPass = true
            var shouldContinue = true
            while (shouldContinue) {
                if (isInitialPass) {
                    isInitialPass = false
                    if (!executeInitialSortPass()) return
                } else {
                    if (!executeRefreshPass()) return
                }
                synchronized(refreshLock) {
                    if (pendingRefresh.compareAndSet(true, false) && accessGuard.canReadHistoricalTelephony()) {
                        shouldContinue = true
                    } else {
                        shouldContinue = false
                        activeSortJob = null
                    }
                }
            }
        } finally {
            synchronized(refreshLock) {
                if (activeSortJob?.isActive != true) {
                    activeSortJob = null
                }
            }
        }
    }

    private suspend fun runRefreshAndDrainPending() {
        try {
            var shouldContinue = true
            while (shouldContinue) {
                if (!executeRefreshPass()) return
                synchronized(refreshLock) {
                    if (pendingRefresh.compareAndSet(true, false) && accessGuard.canReadHistoricalTelephony()) {
                        shouldContinue = true
                    } else {
                        shouldContinue = false
                        activeSortJob = null
                    }
                }
            }
        } finally {
            synchronized(refreshLock) {
                if (activeSortJob?.isActive != true) {
                    activeSortJob = null
                }
            }
        }
    }

    private suspend fun executeInitialSortPass(): Boolean {
        _sortingState.value = InboxSortingState.SortingInBackground(
            processedMessages = 0,
            totalMessages = 0,
        )
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return false
        }
        val total = inboxCounter.countInboxMessagesReadOnly()
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return false
        }
        val hook = ingestionHook
        val (rawMessages, baseThreads) = threadLoader.loadMessagesBatchedReadOnly(
            batchSize = DEFAULT_BATCH_SIZE,
            onBatch = { batch, _ ->
                hook.onBatchIngested(batch)
            },
            onBatchProgress = { processed, batchTotal ->
                if (accessGuard.canReadHistoricalTelephony()) {
                    _sortingState.value = InboxSortingState.SortingInBackground(
                        processedMessages = processed,
                        totalMessages = batchTotal.coerceAtLeast(total),
                    )
                }
            },
        )
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return false
        }
        val enrichedThreads = hook.onIngestionCompleted(rawMessages, baseThreads)
        _threads.value = enrichedThreads
        val effectiveTotal = maxOf(total, rawMessages.size)
        _sortingState.value = InboxSortingState.SortingInBackground(
            processedMessages = effectiveTotal,
            totalMessages = effectiveTotal,
        )
        _sortingState.value = InboxSortingState.UpToDate(categorizedMessages = effectiveTotal)
        return true
    }

    private suspend fun executeRefreshPass(): Boolean {
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return false
        }
        val total = inboxCounter.countInboxMessagesReadOnly()
        val hook = ingestionHook
        val (rawMessages, baseThreads) = threadLoader.loadMessagesBatchedReadOnly(
            batchSize = DEFAULT_BATCH_SIZE,
            onBatch = { batch, _ ->
                hook.onBatchIngested(batch)
            },
        )
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return false
        }
        val enrichedThreads = hook.onIngestionCompleted(rawMessages, baseThreads)
        _threads.value = enrichedThreads
        _sortingState.value = InboxSortingState.UpToDate(
            categorizedMessages = maxOf(total, rawMessages.size),
        )
        return true
    }

    private fun cancelAllSyncJobs() {
        synchronized(refreshLock) {
            pendingRefresh.set(false)
            debounceJob?.cancel()
            debounceJob = null
            activeSortJob?.cancel()
            activeSortJob = null
        }
    }

    companion object {
        const val DEFAULT_BATCH_SIZE: Int = 250
        const val DEFAULT_REFRESH_DEBOUNCE_MS = 250L
    }
}
