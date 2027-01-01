package com.mysmsapp.privatesms.core.telephony

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.UserManager
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.core.content.contentValuesOf
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Delivery state for outbound SMS or MMS rows stored in Android Telephony.
 * Carrier delivery report confirmation is tracked separately via [SmsDeliveryReportStatus]
 * on [ThreadSmsRecord.deliveryReportStatus].
 */
enum class OutboundDeliveryState {
    SENDING,
    SENT,
    FAILED,
}

/**
 * Carrier SMS/MMS delivery report confirmation state mapped from `Telephony.Sms.STATUS`
 * or `Telephony.Mms.STATUS` + `Telephony.Mms.DELIVERY_REPORT`.
 */
enum class SmsDeliveryReportStatus {
    NONE,
    PENDING,
    DELIVERED,
    FAILED,
}

/**
 * Individual non-SMIL MMS attachment part from `content://mms/<id>/part`.
 */
data class ThreadMmsPart(
    val partId: Long,
    val partUri: Uri,
    val contentType: String,
    val filename: String? = null,
    val text: String? = null,
) {
    private val normalizedMime: String
        get() = contentType.lowercase(Locale.ROOT)

    val isImage: Boolean
        get() = normalizedMime.startsWith("image/")

    val isVideo: Boolean
        get() = normalizedMime.startsWith("video/")

    val isAudio: Boolean
        get() = normalizedMime.startsWith("audio/")

    val isVCard: Boolean
        get() = normalizedMime.contains("vcard")
}

/**
 * Metadata required to retry a pending or failed inbound MMS `Notification.ind` download.
 */
data class PendingMmsNotificationMeta(
    val mmsId: Long,
    val threadId: Long,
    val contentLocation: String,
    val transactionId: String,
    val subscriptionId: Int,
    val messageSizeBytes: Long = 0L,
)

/**
 * Chronological SMS or MMS row (inbound or outbound) belonging to a conversation thread.
 */
data class ThreadSmsRecord(
    val providerId: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val timestampEpochMs: Long,
    val smsType: Int,
    val subId: Int,
    val isRead: Boolean,
    val isMms: Boolean = false,
    val mmsParts: List<ThreadMmsPart> = emptyList(),
    val mmsDownloadState: MmsDownloadState = MmsDownloadState.NOT_APPLICABLE,
    val mmsContentLocation: String? = null,
    val mmsTransactionId: String? = null,
    val mmsMessageSizeBytes: Long = 0L,
    val mmsSubject: String? = null,
    val participantAddresses: List<String> = emptyList(),
    val smsStatus: Int = Telephony.Sms.STATUS_NONE,
    val mmsStatus: Int = 0,
    val mmsDeliveryReport: Int = 0,
) {
    val stableMessageId: String
        get() = if (isMms) "mms:$providerId" else "sms:$providerId"

    val providerUri: Uri
        get() =
            if (isMms) {
                ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, providerId)
            } else {
                ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId)
            }

    val isOutbound: Boolean
        get() =
            smsType == Telephony.Sms.MESSAGE_TYPE_SENT ||
                smsType == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
                smsType == Telephony.Sms.MESSAGE_TYPE_FAILED ||
                smsType == Telephony.Sms.MESSAGE_TYPE_QUEUED

    val outboundState: OutboundDeliveryState?
        get() =
            when (smsType) {
                Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                Telephony.Sms.MESSAGE_TYPE_QUEUED,
                -> OutboundDeliveryState.SENDING
                Telephony.Sms.MESSAGE_TYPE_SENT -> OutboundDeliveryState.SENT
                Telephony.Sms.MESSAGE_TYPE_FAILED -> OutboundDeliveryState.FAILED
                else -> null
            }

    val deliveryReportStatus: SmsDeliveryReportStatus
        get() {
            if (!isOutbound) return SmsDeliveryReportStatus.NONE
            if (isMms) return resolveMmsDeliveryReportStatus()
            return when (smsType) {
                Telephony.Sms.MESSAGE_TYPE_FAILED -> SmsDeliveryReportStatus.FAILED
                Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                Telephony.Sms.MESSAGE_TYPE_QUEUED,
                -> SmsDeliveryReportStatus.PENDING
                Telephony.Sms.MESSAGE_TYPE_SENT ->
                    when {
                        smsStatus == Telephony.Sms.STATUS_COMPLETE -> SmsDeliveryReportStatus.DELIVERED
                        smsStatus >= Telephony.Sms.STATUS_FAILED -> SmsDeliveryReportStatus.FAILED
                        smsStatus == Telephony.Sms.STATUS_PENDING -> SmsDeliveryReportStatus.PENDING
                        else -> SmsDeliveryReportStatus.NONE
                    }
                else -> SmsDeliveryReportStatus.NONE
            }
        }

    private fun resolveMmsDeliveryReportStatus(): SmsDeliveryReportStatus {
        if (smsType == Telephony.Sms.MESSAGE_TYPE_FAILED) {
            return SmsDeliveryReportStatus.FAILED
        }
        return when (mmsStatus) {
            MmsDeliveryStatus.RETRIEVED.wireOctet,
            MmsDeliveryStatus.FORWARDED.wireOctet,
            -> SmsDeliveryReportStatus.DELIVERED
            MmsDeliveryStatus.EXPIRED.wireOctet,
            MmsDeliveryStatus.REJECTED.wireOctet,
            MmsDeliveryStatus.UNRECOGNISED.wireOctet,
            MmsDeliveryStatus.UNREACHABLE.wireOctet,
            -> SmsDeliveryReportStatus.FAILED
            MmsDeliveryStatus.DEFERRED.wireOctet,
            MmsDeliveryStatus.INDETERMINATE.wireOctet,
            -> SmsDeliveryReportStatus.PENDING
            0 ->
                if (mmsDeliveryReport == Wap209Headers.BOOL_YES) {
                    SmsDeliveryReportStatus.PENDING
                } else {
                    SmsDeliveryReportStatus.NONE
                }
            else -> SmsDeliveryReportStatus.NONE
        }
    }

    fun toCursor(): ThreadMessageCursor =
        ThreadMessageCursor(
            timestampEpochMs = timestampEpochMs,
            providerId = providerId,
            isMms = isMms,
        )
}

/**
 * Composite keyset cursor matching chronological thread ordering `(timestampEpochMs, providerId, isMms)`.
 */
data class ThreadMessageCursor(
    val timestampEpochMs: Long,
    val providerId: Long,
    val isMms: Boolean,
) {
    fun isStrictlyAfter(
        timestampEpochMs: Long,
        providerId: Long,
        isMms: Boolean,
    ): Boolean {
        if (timestampEpochMs != this.timestampEpochMs) {
            return timestampEpochMs < this.timestampEpochMs
        }
        if (providerId != this.providerId) {
            return providerId < this.providerId
        }
        return !isMms && this.isMms
    }

    fun isStrictlyAfter(record: ThreadSmsRecord): Boolean =
        isStrictlyAfter(
            timestampEpochMs = record.timestampEpochMs,
            providerId = record.providerId,
            isMms = record.isMms,
        )
}

/**
 * A single chronological page of thread messages together with whether older history exists.
 */
data class ThreadMessagePage(
    val records: List<ThreadSmsRecord>,
    val hasMoreOlder: Boolean,
    val reachedRangeCap: Boolean = false,
)

/**
 * Lightweight match returned by filtered Telephony SMS/MMS text search without loading binary attachments.
 */
data class ThreadSearchMatchRecord(
    val stableMessageId: String,
    val timestampEpochMs: Long,
    val cursor: ThreadMessageCursor,
    val address: String = "",
    val body: String = "",
    val isOutbound: Boolean = false,
)

/**
 * A bounded page of filtered Telephony SMS/MMS text search matches for a single conversation thread.
 */
data class ThreadSearchMatchPage(
    val matches: List<ThreadSearchMatchRecord>,
    val hasMoreOlder: Boolean,
    val nextCursor: ThreadMessageCursor?,
)

/**
 * Lightweight descriptor for a failed outbound SMS (`MESSAGE_TYPE_FAILED`) or MMS
 * (`MESSAGE_BOX_FAILED`) row belonging to a conversation thread, queried independently of the
 * active message pagination window.
 */
data class FailedThreadMessageRef(
    val stableMessageId: String,
    val providerId: Long,
    val providerUriString: String,
    val timestampEpochMs: Long,
    val isMms: Boolean,
)

/**
 * Lightweight per-thread signature (counts, max IDs, and delivery/download status hashes)
 * used to suppress no-op observer reloads without hydrating MMS parts or running SQLCipher writes.
 */
data class ThreadChangeSignature(
    val smsCount: Int,
    val maxSmsId: Long,
    val mmsCount: Int,
    val maxMmsId: Long,
    val latestSmsStatusHash: Int,
    val latestMmsStatusHash: Int,
)

/**
 * Queries inbound + outbound SMS and MMS rows by `threadId`, marks unread inbound rows as read,
 * resolves pending MMS notification metadata for download retries, and observes
 * `Telephony.Sms.CONTENT_URI` + `Telephony.Mms.CONTENT_URI` updates for live conversation screens.
 */
@Suppress("TooManyFunctions")
interface TelephonyThreadRepository {
    suspend fun resolveThreadId(address: String): Long?

    /**
     * Read-only lookup for an existing SMS or MMS thread matching [address].
     * Implementations must return `null` when no thread exists and must never create a new thread
     * in `TelephonyProvider`.
     */
    suspend fun findExistingThreadId(address: String): Long? = resolveThreadId(address)

    suspend fun loadMessagesForThread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): List<ThreadSmsRecord>

    /**
     * Loads all failed outbound SMS (`MESSAGE_TYPE_FAILED`) and MMS (`MESSAGE_BOX_FAILED`) entries
     * across the entire thread, independent of the initial pagination window, ordered newest-first.
     */
    suspend fun loadFailedMessagesForThread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): List<FailedThreadMessageRef> =
        loadMessagesForThread(threadId = threadId, fallbackAddress = fallbackAddress)
            .asSequence()
            .filter { it.outboundState == OutboundDeliveryState.FAILED }
            .sortedWith(
                compareByDescending<ThreadSmsRecord> { it.timestampEpochMs }
                    .thenByDescending { it.providerId }
                    .thenByDescending { it.isMms },
            ).map { record ->
                FailedThreadMessageRef(
                    stableMessageId = record.stableMessageId,
                    providerId = record.providerId,
                    providerUriString = record.providerUri.toString(),
                    timestampEpochMs = record.timestampEpochMs,
                    isMms = record.isMms,
                )
            }.toList()

    suspend fun loadMessagesPageForThread(
        threadId: Long,
        fallbackAddress: String? = null,
        beforeTimestampEpochMs: Long? = null,
        pageSize: Int = DEFAULT_THREAD_PAGE_SIZE,
        beforeCursor: ThreadMessageCursor? = null,
    ): ThreadMessagePage {
        val effectivePageSize = pageSize.coerceAtLeast(1)
        val all = loadMessagesForThread(threadId = threadId, fallbackAddress = fallbackAddress)
        val filtered =
            when {
                beforeCursor != null -> all.filter { beforeCursor.isStrictlyAfter(it) }
                beforeTimestampEpochMs != null -> all.filter { it.timestampEpochMs < beforeTimestampEpochMs }
                else -> all
            }
        val hasMoreOlder = filtered.size > effectivePageSize
        val pageRecords =
            if (hasMoreOlder) {
                filtered.takeLast(effectivePageSize)
            } else {
                filtered
            }
        return ThreadMessagePage(records = pageRecords, hasMoreOlder = hasMoreOlder)
    }

    suspend fun loadMessagesRangeForThread(
        threadId: Long,
        fallbackAddress: String? = null,
        beforeCursor: ThreadMessageCursor? = null,
        minTimestampEpochMs: Long,
        maxRecords: Int,
    ): ThreadMessagePage {
        val effectiveMaxRecords = maxRecords.coerceAtLeast(1)
        val effectiveMinTimestampMs = floorToMmsSecondBoundary(minTimestampEpochMs)
        val all = loadMessagesForThread(threadId = threadId, fallbackAddress = fallbackAddress)
        val eligibleBeforeCursor =
            if (beforeCursor != null) {
                all.filter { beforeCursor.isStrictlyAfter(it) }
            } else {
                all
            }
        val inRange = eligibleBeforeCursor.filter { it.timestampEpochMs >= effectiveMinTimestampMs }
        val reachedCap = inRange.size > effectiveMaxRecords
        val pageRecords =
            if (reachedCap) {
                inRange.takeLast(effectiveMaxRecords)
            } else {
                inRange
            }
        val hasMoreOlder = reachedCap || eligibleBeforeCursor.size > pageRecords.size
        return ThreadMessagePage(
            records = pageRecords,
            hasMoreOlder = hasMoreOlder,
            reachedRangeCap = reachedCap,
        )
    }

    suspend fun searchSmsMatchesForThread(
        threadId: Long,
        fallbackAddress: String? = null,
        query: String,
        beforeCursor: ThreadMessageCursor? = null,
        limit: Int = DEFAULT_THREAD_PAGE_SIZE,
    ): ThreadSearchMatchPage {
        val trimmed = query.trim()
        val lowerQuery = trimmed.lowercase(Locale.ROOT)
        val page =
            loadMessagesPageForThread(
                threadId = threadId,
                fallbackAddress = fallbackAddress,
                beforeTimestampEpochMs = beforeCursor?.timestampEpochMs,
                pageSize = limit,
                beforeCursor = beforeCursor,
            )
        val matches =
            page.records
                .filter { record ->
                    lowerQuery.isEmpty() ||
                        record.body.lowercase(Locale.ROOT).contains(lowerQuery) ||
                        record.mmsSubject?.lowercase(Locale.ROOT)?.contains(lowerQuery) == true
                }.map { record ->
                    ThreadSearchMatchRecord(
                        stableMessageId = record.stableMessageId,
                        timestampEpochMs = record.timestampEpochMs,
                        cursor = record.toCursor(),
                        address = record.address,
                        body = record.body.ifBlank { record.mmsSubject.orEmpty() },
                        isOutbound = record.isOutbound,
                    )
                }
        val nextCursor =
            if (page.hasMoreOlder) {
                page.records
                    .firstOrNull()
                    ?.toCursor()
                    ?.takeIf { it != beforeCursor }
            } else {
                null
            }
        return ThreadSearchMatchPage(
            matches = matches,
            hasMoreOlder = nextCursor != null,
            nextCursor = nextCursor,
        )
    }

    suspend fun readThreadSignature(
        threadId: Long,
        fallbackAddress: String? = null,
    ): ThreadChangeSignature? = null

    suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String? = null,
    ): Int

    suspend fun markThreadsAsRead(targets: List<ThreadReadTarget>): Int {
        var total = 0
        for (target in targets) {
            total += markThreadAsRead(threadId = target.threadId, fallbackAddress = target.fallbackAddress)
        }
        return total
    }

    suspend fun markThreadAsUnread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): Int = 0

    suspend fun markThreadsAsUnread(targets: List<ThreadReadTarget>): Int {
        var total = 0
        for (target in targets) {
            total += markThreadAsUnread(threadId = target.threadId, fallbackAddress = target.fallbackAddress)
        }
        return total
    }

    suspend fun hasInboundMessagesForThread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): Boolean = true

    fun observeSmsChanges(): Flow<Unit> = emptyFlow()

    fun observeTelephonyChanges(): Flow<TelephonyChangeBatch> = observeSmsChanges().map { TelephonyChangeBatch.Coarse }

    suspend fun isChangeBatchRelevantToThread(
        batch: TelephonyChangeBatch,
        threadId: Long,
        loadedSmsIds: Set<Long> = emptySet(),
        loadedMmsIds: Set<Long> = emptySet(),
    ): Boolean = true

    suspend fun findPendingMmsNotificationForThread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): PendingMmsNotificationMeta? = null

    suspend fun loadDraftForThread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): String? = null

    suspend fun saveDraft(
        threadId: Long,
        address: String,
        body: String,
    ): Boolean = false

    suspend fun clearDraft(
        threadId: Long,
        fallbackAddress: String? = null,
    ): Int = 0

    suspend fun clearDrafts(targets: List<ThreadDraftTarget>): Int {
        var total = 0
        for (target in targets) {
            total += clearDraft(threadId = target.threadId, fallbackAddress = target.fallbackAddress)
        }
        return total
    }

    suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

    suspend fun loadThreadParticipantsBatch(threadIds: Collection<Long>): Map<Long, List<String>> {
        val positiveIds =
            threadIds
                .asSequence()
                .filter { it > 0L }
                .distinct()
                .toList()
        if (positiveIds.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Long, List<String>>(positiveIds.size)
        for (threadId in positiveIds) {
            result[threadId] = loadThreadParticipants(threadId)
        }
        return result
    }

    companion object {
        const val DEFAULT_THREAD_PAGE_SIZE = 50
    }
}

@Singleton
@Suppress("LargeClass", "LongParameterList")
class AndroidTelephonyThreadRepository(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val observerDebounceMs: Long = DEFAULT_OBSERVER_DEBOUNCE_MS,
    private val vaultTrashDaoProvider: (() -> VaultTrashDao?)? = null,
    private val isUserUnlocked: () -> Boolean = { isDeviceUserUnlocked(context) },
    private val sharedContentObserver: SharedTelephonyContentObserver = SharedTelephonyContentObserver(context),
) : TelephonyThreadRepository {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        accessGuard: TelephonyAccessGuard,
        backgroundInboxSorter: BackgroundInboxSorter,
        vaultTrashDao: Lazy<VaultTrashDao>,
        sharedContentObserver: SharedTelephonyContentObserver,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        backgroundInboxSorter = backgroundInboxSorter,
        ioDispatcher = Dispatchers.IO,
        observerDebounceMs = DEFAULT_OBSERVER_DEBOUNCE_MS,
        vaultTrashDaoProvider = { vaultTrashDao.get() },
        sharedContentObserver = sharedContentObserver,
    )

    internal var clockMs: () -> Long = System::currentTimeMillis
    internal var draftSuppressionWindowMs: Long = DEFAULT_DRAFT_SUPPRESSION_WINDOW_MS
    internal var readSuppressionWindowMs: Long = DEFAULT_READ_SUPPRESSION_WINDOW_MS

    private val draftMutationsInFlight = AtomicInteger(0)
    private val suppressSelfSmsUntilMs = AtomicLong(0L)
    private val readMutationsInFlight = AtomicInteger(0)
    private val suppressSelfReadUntilMs = AtomicLong(0L)

    private val mmsBatcher =
        TelephonyThreadMmsBatcher(
            context = context,
            normalizeAddress = ::normalizeAddressForMatch,
        )

    override suspend fun resolveThreadId(address: String): Long? =
        withContext(ioDispatcher) {
            val trimmed = address.trim()
            if (trimmed.isEmpty() || !accessGuard.canReadHistoricalTelephony()) {
                return@withContext null
            }
            val fromQuery =
                runCatching {
                    context.contentResolver
                        .query(
                            Telephony.Sms.CONTENT_URI,
                            arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS),
                            "${Telephony.Sms.ADDRESS} = ?",
                            arrayOf(trimmed),
                            "${Telephony.Sms.DATE} DESC",
                        )?.use { cursor ->
                            val threadIdx = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                            val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                            while (cursor.moveToNext()) {
                                val rowAddr = if (addrIdx >= 0 && !cursor.isNull(addrIdx)) cursor.getString(addrIdx).orEmpty() else ""
                                if (rowAddr.equals(trimmed, ignoreCase = true) || addrIdx < 0) {
                                    val tid = if (threadIdx >= 0 && !cursor.isNull(threadIdx)) cursor.getLong(threadIdx) else 0L
                                    if (tid > 0L) return@use tid
                                }
                            }
                            null
                        }
                }.getOrNull()

            if (fromQuery != null && fromQuery > 0L) {
                return@withContext fromQuery
            }

            val fromMms = mmsBatcher.resolveThreadIdFromMms(trimmed)
            if (fromMms != null && fromMms > 0L) {
                return@withContext fromMms
            }

            runCatching {
                Telephony.Threads.getOrCreateThreadId(context, trimmed)
            }.getOrNull()?.takeIf { it > 0L }
        }

    override suspend fun findExistingThreadId(address: String): Long? =
        withContext(ioDispatcher) {
            val trimmed = address.trim()
            if (trimmed.isEmpty() || !accessGuard.canReadHistoricalTelephony()) {
                return@withContext null
            }
            resolveThreadIdByExactQuery(trimmed)?.takeIf { it > 0L }
        }

    override suspend fun loadMessagesPageForThread(
        threadId: Long,
        fallbackAddress: String?,
        beforeTimestampEpochMs: Long?,
        pageSize: Int,
        beforeCursor: ThreadMessageCursor?,
    ): ThreadMessagePage =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext ThreadMessagePage(emptyList(), hasMoreOlder = false)
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            val effectivePageSize = pageSize.coerceAtLeast(1)
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext ThreadMessagePage(emptyList(), hasMoreOlder = false)
            }

            val queryLimit = effectivePageSize + 1
            val effectiveThreadId =
                if (threadId > 0L) threadId else resolveThreadIdByExactQuery(normalizedFallback) ?: -1L

            if (effectiveThreadId <= 0L) {
                return@withContext loadFallbackAddressPage(
                    normalizedFallback = normalizedFallback,
                    beforeTimestampEpochMs = beforeTimestampEpochMs,
                    beforeCursor = beforeCursor,
                    queryLimit = queryLimit,
                    effectivePageSize = effectivePageSize,
                )
            }

            loadResolvedThreadPage(
                effectiveThreadId = effectiveThreadId,
                normalizedFallback = normalizedFallback,
                beforeTimestampEpochMs = beforeTimestampEpochMs,
                beforeCursor = beforeCursor,
                queryLimit = queryLimit,
                effectivePageSize = effectivePageSize,
            )
        }

    override suspend fun loadMessagesRangeForThread(
        threadId: Long,
        fallbackAddress: String?,
        beforeCursor: ThreadMessageCursor?,
        minTimestampEpochMs: Long,
        maxRecords: Int,
    ): ThreadMessagePage =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext ThreadMessagePage(emptyList(), hasMoreOlder = false)
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            val effectiveMaxRecords = maxRecords.coerceAtLeast(1)
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext ThreadMessagePage(emptyList(), hasMoreOlder = false)
            }

            val queryLimit = effectiveMaxRecords + 1
            val effectiveMinTimestampMs = floorToMmsSecondBoundary(minTimestampEpochMs)
            val effectiveThreadId =
                if (threadId > 0L) threadId else resolveThreadIdByExactQuery(normalizedFallback) ?: -1L

            if (effectiveThreadId <= 0L) {
                return@withContext loadFallbackAddressPage(
                    normalizedFallback = normalizedFallback,
                    beforeTimestampEpochMs = null,
                    beforeCursor = beforeCursor,
                    minTimestampEpochMs = effectiveMinTimestampMs,
                    queryLimit = queryLimit,
                    effectivePageSize = effectiveMaxRecords,
                )
            }

            loadResolvedThreadPage(
                effectiveThreadId = effectiveThreadId,
                normalizedFallback = normalizedFallback,
                beforeTimestampEpochMs = null,
                beforeCursor = beforeCursor,
                minTimestampEpochMs = effectiveMinTimestampMs,
                queryLimit = queryLimit,
                effectivePageSize = effectiveMaxRecords,
            )
        }

    override suspend fun searchSmsMatchesForThread(
        threadId: Long,
        fallbackAddress: String?,
        query: String,
        beforeCursor: ThreadMessageCursor?,
        limit: Int,
    ): ThreadSearchMatchPage =
        withContext(ioDispatcher) {
            val trimmedQuery = query.trim()
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext ThreadSearchMatchPage(emptyList(), hasMoreOlder = false, nextCursor = null)
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext ThreadSearchMatchPage(emptyList(), hasMoreOlder = false, nextCursor = null)
            }
            val effectiveLimit = limit.coerceAtLeast(1)
            val queryLimit = effectiveLimit + 1
            val likePattern =
                trimmedQuery.takeIf { it.isNotEmpty() }?.let { "%${escapeSqlLikePattern(it)}%" }
            val effectiveThreadId =
                if (threadId > 0L) threadId else resolveThreadIdByExactQuery(normalizedFallback) ?: -1L

            val (smsCandidates, mmsScan) =
                queryConcurrently(
                    smsQuery = {
                        queryFilteredSmsMatches(
                            effectiveThreadId = effectiveThreadId,
                            normalizedFallback = normalizedFallback,
                            trimmedQuery = trimmedQuery,
                            likePattern = likePattern,
                            beforeCursor = beforeCursor,
                            queryLimit = queryLimit,
                        )
                    },
                    mmsQuery = {
                        queryFilteredMmsTextMatches(
                            effectiveThreadId = effectiveThreadId,
                            normalizedFallback = normalizedFallback,
                            trimmedQuery = trimmedQuery,
                            beforeCursor = beforeCursor,
                            effectiveLimit = effectiveLimit,
                        )
                    },
                )

            mergeSmsAndMmsSearchPage(
                smsMatches = smsCandidates,
                mmsScan = mmsScan,
                beforeCursor = beforeCursor,
                effectiveLimit = effectiveLimit,
            )
        }

    @Suppress("LongParameterList")
    private fun queryFilteredSmsMatches(
        effectiveThreadId: Long,
        normalizedFallback: String,
        trimmedQuery: String,
        likePattern: String?,
        beforeCursor: ThreadMessageCursor?,
        queryLimit: Int,
    ): List<ThreadSearchMatchRecord> =
        if (effectiveThreadId > 0L) {
            queryFilteredSmsMatchesForThreadId(
                threadId = effectiveThreadId,
                trimmedQuery = trimmedQuery,
                likePattern = likePattern,
                beforeCursor = beforeCursor,
                queryLimit = queryLimit,
            )
        } else {
            queryFilteredSmsMatchesForAddress(
                address = normalizedFallback,
                trimmedQuery = trimmedQuery,
                likePattern = likePattern,
                beforeCursor = beforeCursor,
                queryLimit = queryLimit,
            )
        }

    private data class MmsTextSearchScan(
        val matches: List<ThreadSearchMatchRecord>,
        val hasMoreHeaders: Boolean,
        val scanFloorCursor: ThreadMessageCursor?,
    )

    private fun queryFilteredMmsTextMatches(
        effectiveThreadId: Long,
        normalizedFallback: String,
        trimmedQuery: String,
        beforeCursor: ThreadMessageCursor?,
        effectiveLimit: Int,
    ): MmsTextSearchScan {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return EMPTY_MMS_SEARCH_SCAN
        }
        val rawHeaders =
            mmsBatcher
                .queryMmsHeaders(
                    threadId = effectiveThreadId,
                    beforeCursor = beforeCursor,
                    limit = effectiveLimit + 1,
                    descending = true,
                    excludeDrafts = true,
                ).sortedWith(MMS_HEADER_DESC_COMPARATOR)
        val hasMoreHeaders = rawHeaders.size > effectiveLimit
        val scannedHeaders = if (hasMoreHeaders) rawHeaders.take(effectiveLimit) else rawHeaders
        val scanFloorCursor = if (hasMoreHeaders) scannedHeaders.lastOrNull()?.toSearchCursor() else null
        val (scopedHeaders, preResolvedAddressesById) =
            resolveScopedMmsHeadersForSearch(
                effectiveThreadId = effectiveThreadId,
                normalizedFallback = normalizedFallback,
                scannedHeaders = scannedHeaders,
            )
        val matches =
            if (scopedHeaders.isEmpty()) {
                emptyList()
            } else {
                matchMmsHeadersBySubjectOrCaption(
                    scopedHeaders = scopedHeaders,
                    trimmedQuery = trimmedQuery,
                    preResolvedAddressesById = preResolvedAddressesById,
                )
            }
        return MmsTextSearchScan(
            matches = matches,
            hasMoreHeaders = scannedHeaders.isNotEmpty() && hasMoreHeaders,
            scanFloorCursor = if (scannedHeaders.isNotEmpty()) scanFloorCursor else null,
        )
    }

    private fun resolveScopedMmsHeadersForSearch(
        effectiveThreadId: Long,
        normalizedFallback: String,
        scannedHeaders: List<RawThreadMmsHeader>,
    ): Pair<List<RawThreadMmsHeader>, Map<Long, QueriedMmsAddresses>> {
        if (scannedHeaders.isEmpty() || effectiveThreadId > 0L) {
            return scannedHeaders to emptyMap()
        }
        if (!accessGuard.canReadHistoricalTelephony()) {
            return emptyList<RawThreadMmsHeader>() to emptyMap()
        }
        val preferRecipientById = scannedHeaders.associate { it.mmsId to it.isOutboundBox }
        val addressesById = mmsBatcher.queryMmsAddressesBatch(preferRecipientById)
        val filtered =
            filterMmsHeadersByFallbackAddress(
                headers = scannedHeaders,
                addressesById = addressesById.mapValues { it.value.primaryAddress },
                normalizedFallback = normalizedFallback,
                normalizeAddress = ::normalizeAddressForMatch,
            )
        return filtered to addressesById
    }

    private fun matchMmsHeadersBySubjectOrCaption(
        scopedHeaders: List<RawThreadMmsHeader>,
        trimmedQuery: String,
        preResolvedAddressesById: Map<Long, QueriedMmsAddresses> = emptyMap(),
    ): List<ThreadSearchMatchRecord> {
        val matchedTextById = resolveMatchedMmsTextById(scopedHeaders, trimmedQuery)
        if (matchedTextById.isEmpty()) return emptyList()
        val matchedHeaders = scopedHeaders.filter { it.mmsId in matchedTextById }
        val addressesById = resolveMatchedMmsAddresses(matchedHeaders, preResolvedAddressesById)
        return matchedHeaders.map { header ->
            ThreadSearchMatchRecord(
                stableMessageId = "mms:${header.mmsId}",
                timestampEpochMs = header.effectiveDate,
                cursor = header.toSearchCursor(),
                address = addressesById[header.mmsId]?.primaryAddress.orEmpty(),
                body = matchedTextById[header.mmsId].orEmpty(),
                isOutbound = header.isOutboundBox,
            )
        }
    }

    private fun resolveMatchedMmsTextById(
        scopedHeaders: List<RawThreadMmsHeader>,
        trimmedQuery: String,
    ): Map<Long, String> {
        val matchedTextById = HashMap<Long, String>(scopedHeaders.size)
        val headersNeedingPartCheck = ArrayList<RawThreadMmsHeader>(scopedHeaders.size)
        for (header in scopedHeaders) {
            val subject = header.subject
            if (trimmedQuery.isEmpty()) {
                if (!subject.isNullOrBlank()) {
                    matchedTextById[header.mmsId] = subject
                } else {
                    headersNeedingPartCheck += header
                }
            } else if (subject != null && subject.contains(trimmedQuery, ignoreCase = true)) {
                matchedTextById[header.mmsId] = subject
            } else {
                headersNeedingPartCheck += header
            }
        }
        if (headersNeedingPartCheck.isNotEmpty() && accessGuard.canReadHistoricalTelephony()) {
            val captionsById = mmsBatcher.queryMmsTextCaptionsBatch(headersNeedingPartCheck.map { it.mmsId })
            for (header in headersNeedingPartCheck) {
                val caption = captionsById[header.mmsId]
                if (trimmedQuery.isEmpty()) {
                    matchedTextById[header.mmsId] = caption.orEmpty()
                } else if (caption != null && caption.contains(trimmedQuery, ignoreCase = true)) {
                    matchedTextById[header.mmsId] = caption
                }
            }
        } else if (trimmedQuery.isEmpty()) {
            for (header in headersNeedingPartCheck) {
                matchedTextById[header.mmsId] = ""
            }
        }
        return matchedTextById
    }

    private fun resolveMatchedMmsAddresses(
        matchedHeaders: List<RawThreadMmsHeader>,
        preResolvedAddressesById: Map<Long, QueriedMmsAddresses>,
    ): Map<Long, QueriedMmsAddresses> {
        if (!accessGuard.canReadHistoricalTelephony()) return preResolvedAddressesById
        val missingHeaders = matchedHeaders.filter { it.mmsId !in preResolvedAddressesById }
        if (missingHeaders.isEmpty()) return preResolvedAddressesById
        val preferRecipientById = missingHeaders.associate { it.mmsId to it.isOutboundBox }
        val queried = mmsBatcher.queryMmsAddressesBatch(preferRecipientById)
        return if (preResolvedAddressesById.isEmpty()) queried else preResolvedAddressesById + queried
    }

    private fun mergeSmsAndMmsSearchPage(
        smsMatches: List<ThreadSearchMatchRecord>,
        mmsScan: MmsTextSearchScan,
        beforeCursor: ThreadMessageCursor?,
        effectiveLimit: Int,
    ): ThreadSearchMatchPage {
        val scanFloor = mmsScan.scanFloorCursor
        val eligibleSms =
            if (mmsScan.hasMoreHeaders && scanFloor != null) {
                smsMatches.filter { !scanFloor.isStrictlyAfter(it.cursor.timestampEpochMs, it.cursor.providerId, it.cursor.isMms) }
            } else {
                smsMatches
            }
        val combined =
            (eligibleSms + mmsScan.matches)
                .distinctBy { it.stableMessageId }
                .sortedWith(SEARCH_MATCH_DESC_COMPARATOR)

        if (combined.size > effectiveLimit) {
            val pageMatches = combined.take(effectiveLimit)
            val nextCursor =
                pageMatches
                    .lastOrNull()
                    ?.cursor
                    ?.takeIf { isCursorAdvancing(beforeCursor, it) }
            return ThreadSearchMatchPage(
                matches = pageMatches,
                hasMoreOlder = nextCursor != null,
                nextCursor = nextCursor,
            )
        }

        val nextCursor =
            if (mmsScan.hasMoreHeaders) {
                scanFloor?.takeIf { isCursorAdvancing(beforeCursor, it) }
            } else {
                null
            }
        return ThreadSearchMatchPage(
            matches = combined,
            hasMoreOlder = nextCursor != null,
            nextCursor = nextCursor,
        )
    }

    private fun isCursorAdvancing(
        beforeCursor: ThreadMessageCursor?,
        nextCursor: ThreadMessageCursor,
    ): Boolean =
        beforeCursor == null ||
            (
                nextCursor != beforeCursor &&
                    beforeCursor.isStrictlyAfter(
                        timestampEpochMs = nextCursor.timestampEpochMs,
                        providerId = nextCursor.providerId,
                        isMms = nextCursor.isMms,
                    )
            )

    private fun RawThreadMmsHeader.toSearchCursor(): ThreadMessageCursor =
        ThreadMessageCursor(
            timestampEpochMs = effectiveDate,
            providerId = mmsId,
            isMms = true,
        )

    private fun queryFilteredSmsMatchesForThreadId(
        threadId: Long,
        trimmedQuery: String,
        likePattern: String?,
        beforeCursor: ThreadMessageCursor?,
        queryLimit: Int,
    ): List<ThreadSearchMatchRecord> {
        val clauses = ArrayList<String>(4)
        val args = ArrayList<String>(6)
        clauses += "${Telephony.Sms.THREAD_ID} = ?"
        args += threadId.toString()
        clauses += "${Telephony.Sms.TYPE} != ?"
        args += Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()
        if (likePattern != null) {
            clauses += "${Telephony.Sms.BODY} LIKE ? ESCAPE '\\'"
            args += likePattern
        }
        appendSmsKeysetClause(clauses, args, beforeTimestampEpochMs = null, beforeCursor = beforeCursor)
        val projection = if (likePattern != null) SMS_SEARCH_MINIMAL_PROJECTION else SMS_SEARCH_FILTER_PROJECTION
        return executeFilteredSmsSearchQuery(
            projection = projection,
            selection = clauses.joinToString(" AND "),
            selectionArgs = args.toTypedArray(),
            trimmedQuery = trimmedQuery,
            beforeCursor = beforeCursor,
            normalizedAddressKeyFilter = null,
            queryLimit = queryLimit,
        )
    }

    private fun queryFilteredSmsMatchesForAddress(
        address: String,
        trimmedQuery: String,
        likePattern: String?,
        beforeCursor: ThreadMessageCursor?,
        queryLimit: Int,
    ): List<ThreadSearchMatchRecord> {
        val exactClauses = ArrayList<String>(4)
        val exactArgs = ArrayList<String>(6)
        exactClauses += "${Telephony.Sms.ADDRESS} = ?"
        exactArgs += address
        exactClauses += "${Telephony.Sms.TYPE} != ?"
        exactArgs += Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()
        if (likePattern != null) {
            exactClauses += "${Telephony.Sms.BODY} LIKE ? ESCAPE '\\'"
            exactArgs += likePattern
        }
        appendSmsKeysetClause(exactClauses, exactArgs, beforeTimestampEpochMs = null, beforeCursor = beforeCursor)
        val exactProjection = if (likePattern != null) SMS_SEARCH_MINIMAL_PROJECTION else SMS_SEARCH_FILTER_PROJECTION
        val exact =
            executeFilteredSmsSearchQuery(
                projection = exactProjection,
                selection = exactClauses.joinToString(" AND "),
                selectionArgs = exactArgs.toTypedArray(),
                trimmedQuery = trimmedQuery,
                beforeCursor = beforeCursor,
                normalizedAddressKeyFilter = null,
                queryLimit = queryLimit,
            )
        if (exact.isNotEmpty()) {
            return exact
        }
        val targetKey = normalizeAddressForMatch(address)
        if (targetKey.isEmpty()) return emptyList()
        val fallbackClauses = ArrayList<String>(3)
        val fallbackArgs = ArrayList<String>(5)
        fallbackClauses += "${Telephony.Sms.TYPE} != ?"
        fallbackArgs += Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()
        if (likePattern != null) {
            fallbackClauses += "${Telephony.Sms.BODY} LIKE ? ESCAPE '\\'"
            fallbackArgs += likePattern
        }
        appendSmsKeysetClause(fallbackClauses, fallbackArgs, beforeTimestampEpochMs = null, beforeCursor = beforeCursor)
        val fallbackProjection =
            if (likePattern != null) SMS_SEARCH_ADDRESS_FALLBACK_PROJECTION else SMS_SEARCH_FILTER_PROJECTION
        val fallback =
            executeFilteredSmsSearchQuery(
                projection = fallbackProjection,
                selection = fallbackClauses.joinToString(" AND "),
                selectionArgs = fallbackArgs.toTypedArray(),
                trimmedQuery = trimmedQuery,
                beforeCursor = beforeCursor,
                normalizedAddressKeyFilter = targetKey,
                queryLimit = null,
            )
        return if (fallback.size > queryLimit) fallback.take(queryLimit) else fallback
    }

    @Suppress("LongParameterList")
    private fun executeFilteredSmsSearchQuery(
        projection: Array<String>,
        selection: String,
        selectionArgs: Array<String>,
        trimmedQuery: String,
        beforeCursor: ThreadMessageCursor?,
        normalizedAddressKeyFilter: String?,
        queryLimit: Int?,
    ): List<ThreadSearchMatchRecord> {
        val baseSort = "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC"
        val sortOrder = if (queryLimit != null && queryLimit > 0) "$baseSort LIMIT $queryLimit" else baseSort
        val matches = ArrayList<ThreadSearchMatchRecord>()
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sortOrder,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        readFilteredSmsMatchOrNull(
                            cursor = cursor,
                            trimmedQuery = trimmedQuery,
                            beforeCursor = beforeCursor,
                            normalizedAddressKeyFilter = normalizedAddressKeyFilter,
                        )?.let { matches += it }
                    }
                }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
        return matches
    }

    private fun readFilteredSmsMatchOrNull(
        cursor: Cursor,
        trimmedQuery: String,
        beforeCursor: ThreadMessageCursor?,
        normalizedAddressKeyFilter: String?,
    ): ThreadSearchMatchRecord? {
        val providerId = cursor.getLongOrDefault(Telephony.Sms._ID, 0L)
        if (providerId <= 0L) return null
        val timestampMs = cursor.getLongOrDefault(Telephony.Sms.DATE, 0L)
        if (beforeCursor != null && !beforeCursor.isStrictlyAfter(timestampMs, providerId, isMms = false)) {
            return null
        }
        if (normalizedAddressKeyFilter != null) {
            val rowAddress = cursor.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
            if (normalizeAddressForMatch(rowAddress) != normalizedAddressKeyFilter) return null
        }
        val body = cursor.getStringOrEmpty(Telephony.Sms.BODY)
        if (trimmedQuery.isNotEmpty() && !body.contains(trimmedQuery, ignoreCase = true)) return null
        val address =
            if (cursor.getColumnIndex(Telephony.Sms.ADDRESS) >= 0) {
                cursor.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
            } else {
                ""
            }
        val isOutbound =
            if (cursor.getColumnIndex(Telephony.Sms.TYPE) >= 0) {
                cursor.getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX) !=
                    Telephony.Sms.MESSAGE_TYPE_INBOX
            } else {
                false
            }
        return ThreadSearchMatchRecord(
            stableMessageId = "sms:$providerId",
            timestampEpochMs = timestampMs,
            cursor =
                ThreadMessageCursor(
                    timestampEpochMs = timestampMs,
                    providerId = providerId,
                    isMms = false,
                ),
            address = address,
            body = body,
            isOutbound = isOutbound,
        )
    }

    private suspend fun <A, B> queryConcurrently(
        smsQuery: () -> A,
        mmsQuery: () -> B,
    ): Pair<A, B> =
        coroutineScope {
            val smsDeferred = async(ioDispatcher) { smsQuery() }
            val mmsDeferred = async(ioDispatcher) { mmsQuery() }
            smsDeferred.await() to mmsDeferred.await()
        }

    @Suppress("LongParameterList")
    private suspend fun loadFallbackAddressPage(
        normalizedFallback: String,
        beforeTimestampEpochMs: Long?,
        beforeCursor: ThreadMessageCursor?,
        minTimestampEpochMs: Long? = null,
        queryLimit: Int,
        effectivePageSize: Int,
    ): ThreadMessagePage {
        val (smsCandidates, hydratedMms) =
            queryConcurrently(
                smsQuery = {
                    querySmsRowsByAddressWithFallback(
                        address = normalizedFallback,
                        beforeTimestampEpochMs = beforeTimestampEpochMs,
                        beforeCursor = beforeCursor,
                        minTimestampEpochMs = minTimestampEpochMs,
                        limit = queryLimit,
                        descending = true,
                    )
                },
                mmsQuery = {
                    val mmsHeaderCandidates =
                        mmsBatcher.queryMmsHeaders(
                            threadId = -1L,
                            beforeTimestampEpochMs = beforeTimestampEpochMs,
                            beforeCursor = beforeCursor,
                            minTimestampEpochMs = minTimestampEpochMs,
                            limit = queryLimit,
                            descending = true,
                        )
                    mmsBatcher.hydrateHeaders(
                        headers = mmsHeaderCandidates,
                        normalizedFallback = normalizedFallback,
                        filterByFallbackAddress = true,
                    )
                },
            )
        val combinedDesc = (smsCandidates + hydratedMms).sortedWith(THREAD_DESC_COMPARATOR)
        val exceededLimit = combinedDesc.size > effectivePageSize
        val reachedRangeCap = minTimestampEpochMs != null && exceededLimit
        val hasMoreOlder =
            if (minTimestampEpochMs != null) {
                reachedRangeCap || minTimestampEpochMs > 0L
            } else {
                exceededLimit
            }
        val pageRecords = combinedDesc.take(effectivePageSize).sortedWith(THREAD_ASC_COMPARATOR)
        return ThreadMessagePage(
            records = pageRecords,
            hasMoreOlder = hasMoreOlder,
            reachedRangeCap = reachedRangeCap,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun loadResolvedThreadPage(
        effectiveThreadId: Long,
        normalizedFallback: String,
        beforeTimestampEpochMs: Long?,
        beforeCursor: ThreadMessageCursor?,
        minTimestampEpochMs: Long? = null,
        queryLimit: Int,
        effectivePageSize: Int,
    ): ThreadMessagePage {
        val (smsForThread, mmsForThread) =
            queryConcurrently(
                smsQuery = {
                    querySmsRowsForThread(
                        threadId = effectiveThreadId,
                        beforeTimestampEpochMs = beforeTimestampEpochMs,
                        beforeCursor = beforeCursor,
                        minTimestampEpochMs = minTimestampEpochMs,
                        limit = queryLimit,
                        descending = true,
                    )
                },
                mmsQuery = {
                    mmsBatcher.queryMmsHeaders(
                        threadId = effectiveThreadId,
                        beforeTimestampEpochMs = beforeTimestampEpochMs,
                        beforeCursor = beforeCursor,
                        minTimestampEpochMs = minTimestampEpochMs,
                        limit = queryLimit,
                        descending = true,
                    )
                },
            )
        val shouldTryAddressFallback =
            smsForThread.isEmpty() &&
                mmsForThread.isEmpty() &&
                normalizedFallback.isNotEmpty() &&
                (minTimestampEpochMs == null || beforeCursor == null)
        val smsCandidates =
            if (shouldTryAddressFallback) {
                querySmsRowsByAddressWithFallback(
                    address = normalizedFallback,
                    beforeTimestampEpochMs = beforeTimestampEpochMs,
                    beforeCursor = beforeCursor,
                    minTimestampEpochMs = minTimestampEpochMs,
                    limit = queryLimit,
                    descending = true,
                )
            } else {
                smsForThread
            }
        return mergeAndHydratePageCandidates(
            smsCandidates = smsCandidates,
            mmsHeaderCandidates = mmsForThread,
            normalizedFallback = normalizedFallback,
            effectivePageSize = effectivePageSize,
            minTimestampEpochMs = minTimestampEpochMs,
        )
    }

    private fun mergeAndHydratePageCandidates(
        smsCandidates: List<ThreadSmsRecord>,
        mmsHeaderCandidates: List<RawThreadMmsHeader>,
        normalizedFallback: String,
        effectivePageSize: Int,
        minTimestampEpochMs: Long? = null,
    ): ThreadMessagePage {
        val mergedCandidates =
            ArrayList<PageCandidate>(smsCandidates.size + mmsHeaderCandidates.size).apply {
                smsCandidates.forEach { add(PageCandidate.Sms(it)) }
                mmsHeaderCandidates.forEach { add(PageCandidate.MmsHeader(it)) }
            }
        mergedCandidates.sortWith(PAGE_CANDIDATE_DESC_COMPARATOR)
        val exceededLimit = mergedCandidates.size > effectivePageSize
        val reachedRangeCap = minTimestampEpochMs != null && exceededLimit
        val hasMoreOlder =
            if (minTimestampEpochMs != null) {
                reachedRangeCap || minTimestampEpochMs > 0L
            } else {
                exceededLimit
            }
        val selected = mergedCandidates.take(effectivePageSize)

        val selectedSms = ArrayList<ThreadSmsRecord>(selected.size)
        val selectedMmsHeaders = ArrayList<RawThreadMmsHeader>()
        for (candidate in selected) {
            when (candidate) {
                is PageCandidate.Sms -> selectedSms += candidate.record
                is PageCandidate.MmsHeader -> selectedMmsHeaders += candidate.header
            }
        }
        val hydratedMms =
            if (selectedMmsHeaders.isNotEmpty()) {
                mmsBatcher.hydrateHeaders(
                    headers = selectedMmsHeaders,
                    normalizedFallback = normalizedFallback,
                    filterByFallbackAddress = false,
                )
            } else {
                emptyList()
            }
        val chronological = (selectedSms + hydratedMms).sortedWith(THREAD_ASC_COMPARATOR)
        return ThreadMessagePage(
            records = chronological,
            hasMoreOlder = hasMoreOlder,
            reachedRangeCap = reachedRangeCap,
        )
    }

    override suspend fun readThreadSignature(
        threadId: Long,
        fallbackAddress: String?,
    ): ThreadChangeSignature? =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext null
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            val effectiveThreadId =
                when {
                    threadId > 0L -> threadId
                    normalizedFallback.isNotEmpty() -> resolveThreadIdByExactQuery(normalizedFallback) ?: -1L
                    else -> -1L
                }
            if (effectiveThreadId <= 0L) {
                return@withContext null
            }

            val (smsStats, mmsStats, threadMessageCount) =
                coroutineScope {
                    val smsDeferred = async(ioDispatcher) { readSmsSignatureStats(effectiveThreadId) }
                    val mmsDeferred = async(ioDispatcher) { readMmsSignatureStats(effectiveThreadId) }
                    val countDeferred = async(ioDispatcher) { readThreadMessageCount(effectiveThreadId) }
                    Triple(smsDeferred.await(), mmsDeferred.await(), countDeferred.await())
                }
            val effectiveSmsCount =
                if (threadMessageCount != null && threadMessageCount >= mmsStats.count) {
                    threadMessageCount - mmsStats.count
                } else {
                    smsStats.count
                }
            val effectiveSmsStatusHash =
                if (threadMessageCount != null) {
                    smsStats.statusHash + mixSignatureBits(THREAD_COUNT_HASH_SALT, threadMessageCount)
                } else {
                    smsStats.statusHash
                }
            ThreadChangeSignature(
                smsCount = effectiveSmsCount,
                maxSmsId = smsStats.maxId,
                mmsCount = mmsStats.count,
                maxMmsId = mmsStats.maxId,
                latestSmsStatusHash = effectiveSmsStatusHash,
                latestMmsStatusHash = mmsStats.statusHash,
            )
        }

    private fun readSmsSignatureStats(effectiveThreadId: Long): SignatureStats {
        var count = 0
        var maxId = 0L
        var minId = Long.MAX_VALUE
        var statusHash = 0
        val seenIds = HashSet<Long>(SIGNATURE_RECENT_WINDOW_LIMIT)
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    SMS_SIGNATURE_PROJECTION,
                    "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} != ?",
                    arrayOf(effectiveThreadId.toString(), Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()),
                    "${Telephony.Sms._ID} DESC LIMIT $SIGNATURE_RECENT_WINDOW_LIMIT",
                )?.use { cursor ->
                    while (cursor.moveToNext() && count < SIGNATURE_RECENT_WINDOW_LIMIT) {
                        val rowTid = cursor.getLongOrDefault(Telephony.Sms.THREAD_ID, -1L)
                        val type = cursor.getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                        if (rowTid != effectiveThreadId || type == Telephony.Sms.MESSAGE_TYPE_DRAFT) continue
                        val id = cursor.getLongOrDefault(Telephony.Sms._ID, 0L)
                        val status = cursor.getIntOrDefault(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE)
                        count += 1
                        if (id > maxId) maxId = id
                        if (id < minId) minId = id
                        seenIds += id
                        statusHash += mixSignatureBits(id, (type shl 8) xor (status and STATUS_HASH_BYTE_MASK))
                    }
                }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
        if (count >= SIGNATURE_RECENT_WINDOW_LIMIT && minId != Long.MAX_VALUE) {
            statusHash += readOlderInFlightSmsSignatureHash(effectiveThreadId, minId, seenIds)
        }
        return SignatureStats(count = count, maxId = maxId, statusHash = statusHash)
    }

    private fun readOlderInFlightSmsSignatureHash(
        effectiveThreadId: Long,
        minRecentId: Long,
        seenIds: Set<Long>,
    ): Int {
        var inFlightHash = 0
        var scanned = 0
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    SMS_SIGNATURE_PROJECTION,
                    SMS_IN_FLIGHT_SELECTION,
                    arrayOf(
                        effectiveThreadId.toString(),
                        minRecentId.toString(),
                        Telephony.Sms.MESSAGE_TYPE_OUTBOX.toString(),
                        Telephony.Sms.MESSAGE_TYPE_QUEUED.toString(),
                        Telephony.Sms.MESSAGE_TYPE_FAILED.toString(),
                        Telephony.Sms.STATUS_PENDING.toString(),
                    ),
                    "${Telephony.Sms._ID} DESC LIMIT $SIGNATURE_IN_FLIGHT_LIMIT",
                )?.use { cursor ->
                    while (cursor.moveToNext() && scanned < SIGNATURE_IN_FLIGHT_LIMIT) {
                        val rowTid = cursor.getLongOrDefault(Telephony.Sms.THREAD_ID, -1L)
                        val type = cursor.getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                        val status = cursor.getIntOrDefault(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE)
                        val id = cursor.getLongOrDefault(Telephony.Sms._ID, 0L)
                        if (rowTid != effectiveThreadId || id in seenIds || !isSmsInFlightForSignature(type, status)) {
                            continue
                        }
                        scanned += 1
                        inFlightHash += mixSignatureBits(id, (type shl 8) xor (status and STATUS_HASH_BYTE_MASK))
                    }
                }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
        return inFlightHash
    }

    private fun readMmsSignatureStats(effectiveThreadId: Long): SignatureStats {
        var count = 0
        var maxId = 0L
        var minId = Long.MAX_VALUE
        var statusHash = 0
        val seenIds = HashSet<Long>(SIGNATURE_RECENT_WINDOW_LIMIT)
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Mms.CONTENT_URI,
                    MMS_SIGNATURE_PROJECTION,
                    "${Telephony.Mms.THREAD_ID} = ?",
                    arrayOf(effectiveThreadId.toString()),
                    "${BaseColumns._ID} DESC LIMIT $SIGNATURE_RECENT_WINDOW_LIMIT",
                )?.use { cursor ->
                    while (cursor.moveToNext() && count < SIGNATURE_RECENT_WINDOW_LIMIT) {
                        val rowTid = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, -1L)
                        val id = cursor.getLongOrDefault(BaseColumns._ID, 0L)
                        if (rowTid != effectiveThreadId || id <= 0L) continue
                        val box = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                        val mType = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
                        val st = cursor.getIntOrDefault(Telephony.Mms.STATUS, 0)
                        count += 1
                        if (id > maxId) maxId = id
                        if (id < minId) minId = id
                        seenIds += id
                        statusHash += mixSignatureBits(id, (box shl 16) xor (mType shl 8) xor st)
                    }
                }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
        if (count >= SIGNATURE_RECENT_WINDOW_LIMIT && minId != Long.MAX_VALUE) {
            statusHash += readOlderInFlightMmsSignatureHash(effectiveThreadId, minId, seenIds)
        }
        return SignatureStats(count = count, maxId = maxId, statusHash = statusHash)
    }

    private fun readOlderInFlightMmsSignatureHash(
        effectiveThreadId: Long,
        minRecentId: Long,
        seenIds: Set<Long>,
    ): Int {
        var inFlightHash = 0
        var scanned = 0
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Mms.CONTENT_URI,
                    MMS_SIGNATURE_PROJECTION,
                    MMS_IN_FLIGHT_SELECTION,
                    arrayOf(
                        effectiveThreadId.toString(),
                        minRecentId.toString(),
                        Telephony.Mms.MESSAGE_BOX_OUTBOX.toString(),
                        Telephony.Mms.MESSAGE_BOX_FAILED.toString(),
                        TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND.toString(),
                        Wap209Headers.BOOL_YES.toString(),
                        MmsDeliveryStatus.DEFERRED.wireOctet.toString(),
                        MmsDeliveryStatus.INDETERMINATE.wireOctet.toString(),
                    ),
                    "${BaseColumns._ID} DESC LIMIT $SIGNATURE_IN_FLIGHT_LIMIT",
                )?.use { cursor ->
                    while (cursor.moveToNext() && scanned < SIGNATURE_IN_FLIGHT_LIMIT) {
                        val rowTid = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, -1L)
                        val id = cursor.getLongOrDefault(BaseColumns._ID, 0L)
                        if (rowTid != effectiveThreadId || id <= 0L || id in seenIds) continue
                        val box = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                        val mType = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
                        val st = cursor.getIntOrDefault(Telephony.Mms.STATUS, 0)
                        val dr = cursor.getIntOrDefault(Telephony.Mms.DELIVERY_REPORT, 0)
                        if (!isMmsInFlightForSignature(box, mType, st, dr)) continue
                        scanned += 1
                        inFlightHash += mixSignatureBits(id, (box shl 16) xor (mType shl 8) xor st)
                    }
                }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
        return inFlightHash
    }

    private fun readThreadMessageCount(effectiveThreadId: Long): Int? =
        runCatching {
            context.contentResolver
                .query(
                    MmsUris.simpleConversationsUri(),
                    arrayOf(BaseColumns._ID, Telephony.ThreadsColumns.MESSAGE_COUNT),
                    "${BaseColumns._ID} = ?",
                    arrayOf(effectiveThreadId.toString()),
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val rowTid = cursor.getLongOrDefault(BaseColumns._ID, -1L)
                        if (rowTid != effectiveThreadId) continue
                        val countIdx = cursor.getColumnIndex(Telephony.ThreadsColumns.MESSAGE_COUNT)
                        if (countIdx >= 0 && !cursor.isNull(countIdx)) {
                            val totalCount = cursor.getInt(countIdx)
                            if (totalCount >= 0) return@use totalCount
                        }
                    }
                    null
                }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrNull()

    private fun mixSignatureBits(
        id: Long,
        statusBits: Int,
    ): Int {
        var h = (id xor (id ushr 32)).toInt() * SIGNATURE_HASH_GOLDEN_RATIO
        h = (h xor statusBits) * SIGNATURE_HASH_MIX_A
        h = h xor (h ushr 13)
        h *= SIGNATURE_HASH_MIX_B
        return h xor (h ushr 16)
    }

    private data class SignatureStats(
        val count: Int,
        val maxId: Long,
        val statusHash: Int,
    )

    private fun resolveThreadIdByExactQuery(address: String): Long? {
        if (address.isEmpty()) return null
        val fromSms =
            runCatching {
                context.contentResolver
                    .query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS),
                        "${Telephony.Sms.ADDRESS} = ?",
                        arrayOf(address),
                        "${Telephony.Sms.DATE} DESC LIMIT 1",
                    )?.use { cursor ->
                        val threadIdx = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                        val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                        while (cursor.moveToNext()) {
                            val rowAddr =
                                if (addrIdx >= 0 && !cursor.isNull(addrIdx)) cursor.getString(addrIdx).orEmpty() else ""
                            if (rowAddr.equals(address, ignoreCase = true) || addrIdx < 0) {
                                val tid = if (threadIdx >= 0 && !cursor.isNull(threadIdx)) cursor.getLong(threadIdx) else 0L
                                if (tid > 0L) return@use tid
                            }
                        }
                        null
                    }
            }.getOrNull()
        if (fromSms != null && fromSms > 0L) return fromSms
        return mmsBatcher.resolveThreadIdFromMms(address)
    }

    override suspend fun loadMessagesForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): List<ThreadSmsRecord> =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext emptyList()
            }

            val rows = ArrayList<ThreadSmsRecord>()
            if (threadId > 0L) {
                rows +=
                    querySmsRowsForThread(
                        threadId = threadId,
                        beforeTimestampEpochMs = null,
                        limit = null,
                        descending = false,
                    )
                rows +=
                    queryMmsRowsForThread(
                        threadId = threadId,
                        normalizedFallback = normalizedFallback,
                    )
                if (rows.isEmpty() && normalizedFallback.isNotEmpty()) {
                    rows += querySmsRowsByAddressWithFallback(normalizedFallback)
                }
            } else {
                rows += querySmsRowsByAddressWithFallback(normalizedFallback)
                rows +=
                    queryMmsRowsForThread(
                        threadId = threadId,
                        normalizedFallback = normalizedFallback,
                    )
            }

            rows.sortedWith(THREAD_ASC_COMPARATOR)
        }

    override suspend fun loadFailedMessagesForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): List<FailedThreadMessageRef> =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext emptyList()
            }
            val effectiveThreadId =
                if (threadId > 0L) threadId else resolveThreadIdByExactQuery(normalizedFallback) ?: -1L
            val (failedSms, failedMms) =
                queryConcurrently(
                    smsQuery = {
                        queryFailedSmsRefs(
                            effectiveThreadId = effectiveThreadId,
                            normalizedFallback = normalizedFallback,
                        )
                    },
                    mmsQuery = {
                        queryFailedMmsRefs(
                            effectiveThreadId = effectiveThreadId,
                            normalizedFallback = normalizedFallback,
                        )
                    },
                )
            (failedSms + failedMms).sortedWith(FAILED_REF_DESC_COMPARATOR)
        }

    private fun queryFailedSmsRefs(
        effectiveThreadId: Long,
        normalizedFallback: String,
    ): List<FailedThreadMessageRef> {
        if (effectiveThreadId > 0L) {
            return queryFailedSmsRows(
                selection = "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ?",
                selectionArgs =
                    arrayOf(
                        effectiveThreadId.toString(),
                        Telephony.Sms.MESSAGE_TYPE_FAILED.toString(),
                    ),
                threadIdFilter = effectiveThreadId,
                normalizedAddressKeyFilter = null,
            )
        }
        val targetKey = normalizeAddressForMatch(normalizedFallback)
        if (targetKey.isEmpty()) return emptyList()
        return queryFailedSmsRows(
            selection = "${Telephony.Sms.TYPE} = ?",
            selectionArgs = arrayOf(Telephony.Sms.MESSAGE_TYPE_FAILED.toString()),
            threadIdFilter = -1L,
            normalizedAddressKeyFilter = targetKey,
        )
    }

    private fun queryFailedSmsRows(
        selection: String,
        selectionArgs: Array<String>,
        threadIdFilter: Long,
        normalizedAddressKeyFilter: String?,
    ): List<FailedThreadMessageRef> {
        val refs = ArrayList<FailedThreadMessageRef>()
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    FAILED_SMS_PROJECTION,
                    selection,
                    selectionArgs,
                    "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        readFailedSmsCursorRow(cursor, threadIdFilter, normalizedAddressKeyFilter)?.let { refs += it }
                    }
                }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
        return refs
    }

    private fun readFailedSmsCursorRow(
        cursor: Cursor,
        threadIdFilter: Long,
        normalizedAddressKeyFilter: String?,
    ): FailedThreadMessageRef? {
        if (cursor.getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX) != Telephony.Sms.MESSAGE_TYPE_FAILED) {
            return null
        }
        val providerId = cursor.getLongOrDefault(Telephony.Sms._ID, 0L)
        if (providerId <= 0L) return null
        if (threadIdFilter > 0L && cursor.getLongOrDefault(Telephony.Sms.THREAD_ID, 0L) != threadIdFilter) return null
        if (!normalizedAddressKeyFilter.isNullOrEmpty()) {
            val rowAddress = cursor.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
            if (normalizeAddressForMatch(rowAddress) != normalizedAddressKeyFilter) return null
        }
        val timestamps = cursor.readSmsTimestamps()
        val effectiveDate = if (timestamps.date.value > 0L) timestamps.date.value else timestamps.dateSent.value
        return FailedThreadMessageRef(
            stableMessageId = "sms:$providerId",
            providerId = providerId,
            providerUriString = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId).toString(),
            timestampEpochMs = effectiveDate,
            isMms = false,
        )
    }

    private fun queryFailedMmsRefs(
        effectiveThreadId: Long,
        normalizedFallback: String,
    ): List<FailedThreadMessageRef> {
        val headers =
            mmsBatcher.queryMmsHeaders(
                threadId = effectiveThreadId,
                descending = true,
                failedOnly = true,
            )
        if (headers.isEmpty()) return emptyList()
        val matchingHeaders =
            if (effectiveThreadId <= 0L && normalizedFallback.isNotEmpty()) {
                val preferRecipientById = headers.associate { it.mmsId to true }
                val addressesById = mmsBatcher.queryMmsAddressesBatch(preferRecipientById)
                filterMmsHeadersByFallbackAddress(
                    headers = headers,
                    addressesById = addressesById.mapValues { it.value.primaryAddress },
                    normalizedFallback = normalizedFallback,
                    normalizeAddress = ::normalizeAddressForMatch,
                )
            } else {
                headers
            }
        return matchingHeaders.map { header ->
            FailedThreadMessageRef(
                stableMessageId = "mms:${header.mmsId}",
                providerId = header.mmsId,
                providerUriString = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, header.mmsId).toString(),
                timestampEpochMs = header.effectiveDate,
                isMms = true,
            )
        }
    }

    override suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String?,
    ): Int =
        withContext(ioDispatcher) {
            if (!accessGuard.canAcceptInboundCustody()) {
                return@withContext 0
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext 0
            }

            val (smsSelection, smsSelectionArgs) =
                if (threadId > 0L) {
                    "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0" to
                        arrayOf(
                            threadId.toString(),
                            Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                        )
                } else {
                    "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0" to
                        arrayOf(
                            normalizedFallback,
                            Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                        )
                }

            val smsValues =
                contentValuesOf(
                    Telephony.Sms.READ to 1,
                    Telephony.Sms.SEEN to 1,
                )

            val totalUpdated =
                withReadWriteSuppression {
                    val updatedSms =
                        runCatching {
                            context.contentResolver.update(
                                Telephony.Sms.CONTENT_URI,
                                smsValues,
                                smsSelection,
                                smsSelectionArgs,
                            )
                        }.getOrDefault(0)
                    val updatedMms = markMmsThreadAsRead(threadId, normalizedFallback)
                    updatedSms + updatedMms
                }

            if (totalUpdated > 0) {
                syncThreadsMarkedReadInMessageMeta(
                    threadIds = if (threadId > 0L) listOf(threadId) else emptyList(),
                    fallbackAddresses =
                        if (threadId <= 0L && normalizedFallback.isNotEmpty()) {
                            listOf(normalizedFallback)
                        } else {
                            emptyList()
                        },
                )
                backgroundInboxSorter.markThreadReadInPlace(
                    threadId = threadId,
                    fallbackAddress = normalizedFallback.ifEmpty { null },
                )
            }
            totalUpdated
        }

    override suspend fun markThreadsAsRead(targets: List<ThreadReadTarget>): Int =
        withContext(ioDispatcher) {
            if (!accessGuard.canAcceptInboundCustody() || targets.isEmpty()) {
                return@withContext 0
            }
            val partitioned = partitionReadTargets(targets)
            if (partitioned.validTargets.isEmpty()) return@withContext 0

            val smsValues =
                contentValuesOf(
                    Telephony.Sms.READ to 1,
                    Telephony.Sms.SEEN to 1,
                )
            val mmsValues =
                contentValuesOf(
                    Telephony.Mms.READ to 1,
                    Telephony.Mms.SEEN to 1,
                )

            val totalUpdated =
                withReadWriteSuppression {
                    var updated = 0
                    for (chunk in partitioned.positiveThreadIds.chunked(BULK_PROVIDER_IN_CHUNK_SIZE)) {
                        updated += updateSmsReadForThreadChunk(chunk, smsValues)
                        updated += updateMmsReadForThreadChunk(chunk, mmsValues)
                    }
                    for (chunk in partitioned.fallbackAddresses.chunked(BULK_PROVIDER_IN_CHUNK_SIZE)) {
                        updated += updateSmsReadForAddressChunk(chunk, smsValues)
                    }
                    for (address in partitioned.fallbackAddresses) {
                        updated += markMmsThreadAsRead(threadId = -1L, normalizedFallback = address)
                    }
                    updated
                }

            if (totalUpdated > 0) {
                syncThreadsMarkedReadInMessageMeta(
                    threadIds = partitioned.positiveThreadIds,
                    fallbackAddresses = partitioned.fallbackAddresses,
                )
                backgroundInboxSorter.markThreadsReadInPlace(partitioned.validTargets)
            }
            totalUpdated
        }

    private data class PartitionedReadTargets(
        val positiveThreadIds: List<Long>,
        val fallbackAddresses: List<String>,
        val validTargets: List<ThreadReadTarget>,
    )

    private fun partitionReadTargets(targets: List<ThreadReadTarget>): PartitionedReadTargets {
        val positiveThreadIds = LinkedHashSet<Long>()
        val fallbackAddresses = LinkedHashSet<String>()
        val validTargets = ArrayList<ThreadReadTarget>(targets.size)
        for (target in targets) {
            val normalizedFallback = target.fallbackAddress?.trim().orEmpty()
            if (target.threadId > 0L) {
                positiveThreadIds += target.threadId
                validTargets += ThreadReadTarget(target.threadId, normalizedFallback.ifEmpty { null })
            } else if (normalizedFallback.isNotEmpty()) {
                fallbackAddresses += normalizedFallback
                validTargets += ThreadReadTarget(-1L, normalizedFallback)
            }
        }
        return PartitionedReadTargets(
            positiveThreadIds = positiveThreadIds.toList(),
            fallbackAddresses = fallbackAddresses.toList(),
            validTargets = validTargets,
        )
    }

    override suspend fun markThreadAsUnread(
        threadId: Long,
        fallbackAddress: String?,
    ): Int =
        withContext(ioDispatcher) {
            if (!accessGuard.canAcceptInboundCustody()) {
                return@withContext 0
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext 0
            }

            val updateResult = markSingleTargetAsUnreadWithoutRefresh(threadId, normalizedFallback)
            if (updateResult.updatedCount > 0) {
                syncMessagesMarkedUnreadInMessageMeta(
                    smsIds = updateResult.smsIds,
                    mmsIds = updateResult.mmsIds,
                )
                backgroundInboxSorter.refreshInboxIfAuthorized()
            }
            updateResult.updatedCount
        }

    override suspend fun markThreadsAsUnread(targets: List<ThreadReadTarget>): Int =
        withContext(ioDispatcher) {
            if (!accessGuard.canAcceptInboundCustody() || targets.isEmpty()) {
                return@withContext 0
            }
            val partitioned = partitionReadTargets(targets)
            if (partitioned.validTargets.isEmpty()) {
                return@withContext 0
            }

            val updatedSmsIds = ArrayList<Long>()
            val updatedMmsIds = ArrayList<Long>()
            val threadResult = markThreadIdsAsUnread(partitioned.positiveThreadIds)
            var totalUpdated = threadResult.updatedCount
            updatedSmsIds += threadResult.smsIds
            updatedMmsIds += threadResult.mmsIds
            for (address in partitioned.fallbackAddresses) {
                val fallbackResult =
                    markSingleTargetAsUnreadWithoutRefresh(
                        threadId = -1L,
                        normalizedFallback = address,
                    )
                totalUpdated += fallbackResult.updatedCount
                updatedSmsIds += fallbackResult.smsIds
                updatedMmsIds += fallbackResult.mmsIds
            }

            if (totalUpdated > 0) {
                syncMessagesMarkedUnreadInMessageMeta(
                    smsIds = updatedSmsIds,
                    mmsIds = updatedMmsIds,
                )
                backgroundInboxSorter.refreshInboxIfAuthorized()
            }
            totalUpdated
        }

    override suspend fun hasInboundMessagesForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): Boolean =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext false
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext false
            }
            queryLatestInboundSmsId(threadId, normalizedFallback) != null ||
                queryLatestInboundMmsId(threadId, normalizedFallback) != null
        }

    private data class UnreadProviderUpdateResult(
        val updatedCount: Int,
        val smsIds: List<Long> = emptyList(),
        val mmsIds: List<Long> = emptyList(),
    )

    private suspend fun syncThreadsMarkedReadInMessageMeta(
        threadIds: List<Long>,
        fallbackAddresses: List<String>,
    ) {
        if ((threadIds.isEmpty() && fallbackAddresses.isEmpty()) || !isUserUnlocked()) return
        val dao = resolveUnlockedVaultTrashDao() ?: return
        val now = clockMs()
        runCatching {
            if (threadIds.isNotEmpty()) {
                dao.markProviderBackedThreadsAsRead(threadIds, now)
            }
            if (fallbackAddresses.isNotEmpty()) {
                dao.markProviderBackedAddressesAsRead(fallbackAddresses, now)
            }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
    }

    private suspend fun syncMessagesMarkedUnreadInMessageMeta(
        smsIds: List<Long>,
        mmsIds: List<Long>,
    ) {
        if ((smsIds.isEmpty() && mmsIds.isEmpty()) || !isUserUnlocked()) return
        val dao = resolveUnlockedVaultTrashDao() ?: return
        val now = clockMs()
        runCatching {
            if (smsIds.isNotEmpty()) {
                dao.updateProviderBackedReadStateByProviderIds(
                    protocol = MessageProtocol.SMS,
                    providerMessageIds = smsIds,
                    isRead = false,
                    updatedAtMillis = now,
                )
            }
            if (mmsIds.isNotEmpty()) {
                dao.updateProviderBackedReadStateByProviderIds(
                    protocol = MessageProtocol.MMS,
                    providerMessageIds = mmsIds,
                    isRead = false,
                    updatedAtMillis = now,
                )
            }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
    }

    private fun resolveUnlockedVaultTrashDao(): VaultTrashDao? =
        runCatching { vaultTrashDaoProvider?.invoke() }
            .onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrNull()

    private fun markThreadIdsAsUnread(positiveThreadIds: List<Long>): UnreadProviderUpdateResult {
        if (positiveThreadIds.isEmpty()) return UnreadProviderUpdateResult(updatedCount = 0)
        val smsValues = contentValuesOf(Telephony.Sms.READ to 0)
        val mmsValues = contentValuesOf(Telephony.Mms.READ to 0)
        var totalUpdated = 0
        val updatedSmsIds = ArrayList<Long>()
        val updatedMmsIds = ArrayList<Long>()
        val updatedViaSmsThreads = HashSet<Long>()
        for (chunk in positiveThreadIds.chunked(BULK_PROVIDER_IN_CHUNK_SIZE)) {
            val latestSmsByThread = queryLatestInboundSmsIdsForThreads(chunk)
            val (smsUpdated, chunkSmsIds) = updateSmsIdsUnreadChunk(latestSmsByThread.values.toList(), smsValues)
            if (smsUpdated > 0) {
                totalUpdated += smsUpdated
                updatedSmsIds += chunkSmsIds
                val updatedSmsIdSet = chunkSmsIds.toHashSet()
                updatedViaSmsThreads += latestSmsByThread.filterValues { it in updatedSmsIdSet }.keys
            }
        }
        val remainingForMms = positiveThreadIds.filter { it !in updatedViaSmsThreads }
        for (chunk in remainingForMms.chunked(BULK_PROVIDER_IN_CHUNK_SIZE)) {
            val latestMmsByThread = queryLatestInboundMmsIdsForThreads(chunk)
            val (mmsUpdated, chunkMmsIds) = updateMmsIdsUnreadChunk(latestMmsByThread.values.toList(), mmsValues)
            if (mmsUpdated > 0) {
                totalUpdated += mmsUpdated
                updatedMmsIds += chunkMmsIds
            }
        }
        return UnreadProviderUpdateResult(
            updatedCount = totalUpdated,
            smsIds = updatedSmsIds,
            mmsIds = updatedMmsIds,
        )
    }

    private fun markSingleTargetAsUnreadWithoutRefresh(
        threadId: Long,
        normalizedFallback: String,
    ): UnreadProviderUpdateResult {
        val latestInboundSmsId = queryLatestInboundSmsId(threadId, normalizedFallback)
        var updated = 0
        if (latestInboundSmsId != null) {
            val smsValues = contentValuesOf(Telephony.Sms.READ to 0)
            updated =
                runCatching {
                    context.contentResolver.update(
                        ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, latestInboundSmsId),
                        smsValues,
                        null,
                        null,
                    )
                }.getOrDefault(0)
            if (updated > 0) {
                return UnreadProviderUpdateResult(
                    updatedCount = updated,
                    smsIds = listOf(latestInboundSmsId),
                )
            }
        }
        val latestInboundMmsId = queryLatestInboundMmsId(threadId, normalizedFallback)
        if (latestInboundMmsId != null) {
            val mmsValues = contentValuesOf(Telephony.Mms.READ to 0)
            updated =
                runCatching {
                    context.contentResolver.update(
                        ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, latestInboundMmsId),
                        mmsValues,
                        null,
                        null,
                    )
                }.getOrDefault(0)
            if (updated > 0) {
                return UnreadProviderUpdateResult(
                    updatedCount = updated,
                    mmsIds = listOf(latestInboundMmsId),
                )
            }
        }
        return UnreadProviderUpdateResult(updatedCount = 0)
    }

    private fun updateSmsReadForThreadChunk(
        threadIds: List<Long>,
        smsValues: ContentValues,
    ): Int {
        val placeholders = List(threadIds.size) { "?" }.joinToString(",")
        val selection = "${Telephony.Sms.THREAD_ID} IN ($placeholders) AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0"
        val args =
            Array(threadIds.size + 1) { idx ->
                if (idx < threadIds.size) {
                    threadIds[idx].toString()
                } else {
                    Telephony.Sms.MESSAGE_TYPE_INBOX.toString()
                }
            }
        return try {
            context.contentResolver.update(Telephony.Sms.CONTENT_URI, smsValues, selection, args)
        } catch (_: IllegalArgumentException) {
            updateSmsReadPerThreadFallback(threadIds, smsValues)
        } catch (_: SQLiteException) {
            updateSmsReadPerThreadFallback(threadIds, smsValues)
        } catch (_: Throwable) {
            0
        }
    }

    private fun updateSmsReadPerThreadFallback(
        threadIds: List<Long>,
        smsValues: ContentValues,
    ): Int {
        val singleSelection = "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0"
        var total = 0
        for (threadId in threadIds) {
            total +=
                runCatching {
                    context.contentResolver.update(
                        Telephony.Sms.CONTENT_URI,
                        smsValues,
                        singleSelection,
                        arrayOf(threadId.toString(), Telephony.Sms.MESSAGE_TYPE_INBOX.toString()),
                    )
                }.getOrDefault(0)
        }
        return total
    }

    private fun updateMmsReadForThreadChunk(
        threadIds: List<Long>,
        mmsValues: ContentValues,
    ): Int {
        val placeholders = List(threadIds.size) { "?" }.joinToString(",")
        val selection = "${Telephony.Mms.THREAD_ID} IN ($placeholders) AND ${Telephony.Mms.MESSAGE_BOX} = ? AND ${Telephony.Mms.READ} = 0"
        val args =
            Array(threadIds.size + 1) { idx ->
                if (idx < threadIds.size) {
                    threadIds[idx].toString()
                } else {
                    Telephony.Mms.MESSAGE_BOX_INBOX.toString()
                }
            }
        return try {
            context.contentResolver.update(Telephony.Mms.CONTENT_URI, mmsValues, selection, args)
        } catch (_: IllegalArgumentException) {
            updateMmsReadPerThreadFallback(threadIds, mmsValues)
        } catch (_: SQLiteException) {
            updateMmsReadPerThreadFallback(threadIds, mmsValues)
        } catch (_: Throwable) {
            0
        }
    }

    private fun updateMmsReadPerThreadFallback(
        threadIds: List<Long>,
        mmsValues: ContentValues,
    ): Int {
        val singleSelection = "${Telephony.Mms.THREAD_ID} = ? AND ${Telephony.Mms.MESSAGE_BOX} = ? AND ${Telephony.Mms.READ} = 0"
        var total = 0
        for (threadId in threadIds) {
            total +=
                runCatching {
                    context.contentResolver.update(
                        Telephony.Mms.CONTENT_URI,
                        mmsValues,
                        singleSelection,
                        arrayOf(threadId.toString(), Telephony.Mms.MESSAGE_BOX_INBOX.toString()),
                    )
                }.getOrDefault(0)
        }
        return total
    }

    private fun updateSmsReadForAddressChunk(
        addresses: List<String>,
        smsValues: ContentValues,
    ): Int {
        val placeholders = List(addresses.size) { "?" }.joinToString(",")
        val selection = "${Telephony.Sms.ADDRESS} IN ($placeholders) AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0"
        val args =
            Array(addresses.size + 1) { idx ->
                if (idx < addresses.size) {
                    addresses[idx]
                } else {
                    Telephony.Sms.MESSAGE_TYPE_INBOX.toString()
                }
            }
        return try {
            context.contentResolver.update(Telephony.Sms.CONTENT_URI, smsValues, selection, args)
        } catch (_: IllegalArgumentException) {
            updateSmsReadPerAddressFallback(addresses, smsValues)
        } catch (_: SQLiteException) {
            updateSmsReadPerAddressFallback(addresses, smsValues)
        } catch (_: Throwable) {
            0
        }
    }

    private fun updateSmsReadPerAddressFallback(
        addresses: List<String>,
        smsValues: ContentValues,
    ): Int {
        val singleSelection = "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0"
        var total = 0
        for (address in addresses) {
            total +=
                runCatching {
                    context.contentResolver.update(
                        Telephony.Sms.CONTENT_URI,
                        smsValues,
                        singleSelection,
                        arrayOf(address, Telephony.Sms.MESSAGE_TYPE_INBOX.toString()),
                    )
                }.getOrDefault(0)
        }
        return total
    }

    private fun queryLatestInboundSmsIdsForThreads(threadIds: List<Long>): Map<Long, Long> {
        val placeholders = List(threadIds.size) { "?" }.joinToString(",")
        val selection = "${Telephony.Sms.THREAD_ID} IN ($placeholders) AND ${Telephony.Sms.TYPE} = ?"
        val args =
            Array(threadIds.size + 1) { idx ->
                if (idx < threadIds.size) {
                    threadIds[idx].toString()
                } else {
                    Telephony.Sms.MESSAGE_TYPE_INBOX.toString()
                }
            }
        return try {
            val result = LinkedHashMap<Long, Long>(threadIds.size)
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID),
                    selection,
                    args,
                    "${Telephony.Sms.DATE} DESC",
                )?.use { cursor ->
                    collectFirstMessageIdPerThread(cursor, Telephony.Sms.THREAD_ID, Telephony.Sms._ID, result)
                }
            result
        } catch (_: IllegalArgumentException) {
            queryLatestInboundSmsIdsPerThreadFallback(threadIds)
        } catch (_: SQLiteException) {
            queryLatestInboundSmsIdsPerThreadFallback(threadIds)
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun queryLatestInboundSmsIdsPerThreadFallback(threadIds: List<Long>): Map<Long, Long> {
        val result = LinkedHashMap<Long, Long>(threadIds.size)
        for (threadId in threadIds) {
            queryLatestInboundSmsId(threadId, "")?.let { result[threadId] = it }
        }
        return result
    }

    private fun updateSmsIdsUnreadChunk(
        smsIds: List<Long>,
        smsValues: ContentValues,
    ): Pair<Int, List<Long>> {
        if (smsIds.isEmpty()) return 0 to emptyList()
        val placeholders = List(smsIds.size) { "?" }.joinToString(",")
        val selection = "${Telephony.Sms._ID} IN ($placeholders)"
        val args = Array(smsIds.size) { idx -> smsIds[idx].toString() }
        return try {
            val updated = context.contentResolver.update(Telephony.Sms.CONTENT_URI, smsValues, selection, args)
            if (updated > 0) updated to smsIds else 0 to emptyList()
        } catch (_: IllegalArgumentException) {
            updateSmsIdsUnreadPerRowFallback(smsIds, smsValues)
        } catch (_: SQLiteException) {
            updateSmsIdsUnreadPerRowFallback(smsIds, smsValues)
        } catch (_: Throwable) {
            0 to emptyList()
        }
    }

    private fun updateSmsIdsUnreadPerRowFallback(
        smsIds: List<Long>,
        smsValues: ContentValues,
    ): Pair<Int, List<Long>> {
        var total = 0
        val updatedIds = ArrayList<Long>(smsIds.size)
        for (smsId in smsIds) {
            val rows =
                runCatching {
                    context.contentResolver.update(
                        ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, smsId),
                        smsValues,
                        null,
                        null,
                    )
                }.getOrDefault(0)
            if (rows > 0) {
                total += rows
                updatedIds += smsId
            }
        }
        return total to updatedIds
    }

    private fun queryLatestInboundMmsIdsForThreads(threadIds: List<Long>): Map<Long, Long> {
        val placeholders = List(threadIds.size) { "?" }.joinToString(",")
        val selection = "${Telephony.Mms.THREAD_ID} IN ($placeholders) AND ${Telephony.Mms.MESSAGE_BOX} = ?"
        val args =
            Array(threadIds.size + 1) { idx ->
                if (idx < threadIds.size) {
                    threadIds[idx].toString()
                } else {
                    Telephony.Mms.MESSAGE_BOX_INBOX.toString()
                }
            }
        return try {
            val result = LinkedHashMap<Long, Long>(threadIds.size)
            context.contentResolver
                .query(
                    Telephony.Mms.CONTENT_URI,
                    arrayOf(BaseColumns._ID, Telephony.Mms.THREAD_ID),
                    selection,
                    args,
                    "${Telephony.Mms.DATE} DESC",
                )?.use { cursor ->
                    collectFirstMessageIdPerThread(cursor, Telephony.Mms.THREAD_ID, BaseColumns._ID, result)
                }
            result
        } catch (_: IllegalArgumentException) {
            queryLatestInboundMmsIdsPerThreadFallback(threadIds)
        } catch (_: SQLiteException) {
            queryLatestInboundMmsIdsPerThreadFallback(threadIds)
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun collectFirstMessageIdPerThread(
        cursor: Cursor,
        threadIdColumn: String,
        messageIdColumn: String,
        destination: MutableMap<Long, Long>,
    ) {
        while (cursor.moveToNext()) {
            val tid = cursor.getLongOrDefault(threadIdColumn, -1L)
            val msgId = cursor.getLongOrDefault(messageIdColumn, -1L)
            if (tid > 0L && msgId > 0L && !destination.containsKey(tid)) {
                destination[tid] = msgId
            }
        }
    }

    private fun queryLatestInboundMmsIdsPerThreadFallback(threadIds: List<Long>): Map<Long, Long> {
        val result = LinkedHashMap<Long, Long>(threadIds.size)
        for (threadId in threadIds) {
            queryLatestInboundMmsId(threadId, "")?.let { result[threadId] = it }
        }
        return result
    }

    private fun updateMmsIdsUnreadChunk(
        mmsIds: List<Long>,
        mmsValues: ContentValues,
    ): Pair<Int, List<Long>> {
        if (mmsIds.isEmpty()) return 0 to emptyList()
        val placeholders = List(mmsIds.size) { "?" }.joinToString(",")
        val selection = "${BaseColumns._ID} IN ($placeholders)"
        val args = Array(mmsIds.size) { idx -> mmsIds[idx].toString() }
        return try {
            val updated = context.contentResolver.update(Telephony.Mms.CONTENT_URI, mmsValues, selection, args)
            if (updated > 0) updated to mmsIds else 0 to emptyList()
        } catch (_: IllegalArgumentException) {
            updateMmsIdsUnreadPerRowFallback(mmsIds, mmsValues)
        } catch (_: SQLiteException) {
            updateMmsIdsUnreadPerRowFallback(mmsIds, mmsValues)
        } catch (_: Throwable) {
            0 to emptyList()
        }
    }

    private fun updateMmsIdsUnreadPerRowFallback(
        mmsIds: List<Long>,
        mmsValues: ContentValues,
    ): Pair<Int, List<Long>> {
        var total = 0
        val updatedIds = ArrayList<Long>(mmsIds.size)
        for (mmsId in mmsIds) {
            val rows =
                runCatching {
                    context.contentResolver.update(
                        ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId),
                        mmsValues,
                        null,
                        null,
                    )
                }.getOrDefault(0)
            if (rows > 0) {
                total += rows
                updatedIds += mmsId
            }
        }
        return total to updatedIds
    }

    private fun queryLatestInboundSmsId(
        threadId: Long,
        normalizedFallback: String,
    ): Long? {
        val (selection, selectionArgs) =
            if (threadId > 0L) {
                "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ?" to
                    arrayOf(
                        threadId.toString(),
                        Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                    )
            } else {
                "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.TYPE} = ?" to
                    arrayOf(
                        normalizedFallback,
                        Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                    )
            }
        return runCatching {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms._ID),
                    selection,
                    selectionArgs,
                    "${Telephony.Sms.DATE} DESC",
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getLongOrDefault(Telephony.Sms._ID, -1L).takeIf { it > 0L }
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    private fun queryLatestInboundMmsId(
        threadId: Long,
        normalizedFallback: String,
    ): Long? {
        if (threadId > 0L) {
            val selection = "${Telephony.Mms.THREAD_ID} = ? AND ${Telephony.Mms.MESSAGE_BOX} = ?"
            val selectionArgs =
                arrayOf(
                    threadId.toString(),
                    Telephony.Mms.MESSAGE_BOX_INBOX.toString(),
                )
            return runCatching {
                context.contentResolver
                    .query(
                        Telephony.Mms.CONTENT_URI,
                        arrayOf(BaseColumns._ID),
                        selection,
                        selectionArgs,
                        "${Telephony.Mms.DATE} DESC",
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getLongOrDefault(BaseColumns._ID, -1L).takeIf { it > 0L }
                        } else {
                            null
                        }
                    }
            }.getOrNull()
        }
        return queryMmsRowsForThread(threadId = -1L, normalizedFallback = normalizedFallback)
            .filter { !it.isOutbound }
            .maxByOrNull { it.timestampEpochMs }
            ?.providerId
    }

    override fun observeSmsChanges(): Flow<Unit> = observeTelephonyChanges().map { Unit }

    @OptIn(FlowPreview::class)
    override fun observeTelephonyChanges(): Flow<TelephonyChangeBatch> {
        if (observerDebounceMs <= 0L) {
            return callbackFlow {
                if (!accessGuard.canReadHistoricalTelephony()) {
                    close()
                    return@callbackFlow
                }
                val handle =
                    sharedContentObserver.registerListener { uri ->
                        if (shouldIgnoreObserverChange(uri)) {
                            return@registerListener
                        }
                        val batch =
                            when (val parsed = parseTelephonyChangeUri(uri?.toString())) {
                                ParsedTelephonyChangeUri.Coarse -> TelephonyChangeBatch.Coarse
                                is ParsedTelephonyChangeUri.SingleMessage ->
                                    TelephonyChangeBatch.Targeted(listOf(parsed.rawUri))
                                is ParsedTelephonyChangeUri.ThreadScoped ->
                                    TelephonyChangeBatch.Targeted(listOf(parsed.rawUri))
                            }
                        trySend(batch)
                    }
                awaitClose { handle.close() }
            }
        }
        return flow {
            val batcher = TelephonyChangeUriBatcher()
            val rawSignals =
                callbackFlow {
                    if (!accessGuard.canReadHistoricalTelephony()) {
                        close()
                        return@callbackFlow
                    }
                    val handle =
                        sharedContentObserver.registerListener { uri ->
                            if (shouldIgnoreObserverChange(uri)) {
                                return@registerListener
                            }
                            batcher.recordUri(uri?.toString())
                            trySend(Unit)
                        }
                    awaitClose {
                        handle.close()
                        batcher.clear()
                    }
                }.conflate()
            emitAll(rawSignals.debounce(observerDebounceMs).mapNotNull { batcher.drain() })
        }
    }

    override suspend fun isChangeBatchRelevantToThread(
        batch: TelephonyChangeBatch,
        threadId: Long,
        loadedSmsIds: Set<Long>,
        loadedMmsIds: Set<Long>,
    ): Boolean {
        if (batch !is TelephonyChangeBatch.Targeted) return true
        if (batch.uris.isEmpty()) return false
        if (threadId <= 0L) return true

        val classification = classifyTargetedChangeBatch(batch.uris, threadId, loadedSmsIds, loadedMmsIds)
        if (classification.immediatelyRelevant) return true
        if (classification.smsIdsToQuery.isEmpty() && classification.mmsIdsToQuery.isEmpty()) {
            return false
        }
        return withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext false
            }
            val smsRelevant =
                classification.smsIdsToQuery.isNotEmpty() &&
                    hasRelevantOrUnresolvedRow(
                        contentUri = Telephony.Sms.CONTENT_URI,
                        threadIdColumn = Telephony.Sms.THREAD_ID,
                        rowIds = classification.smsIdsToQuery,
                        targetThreadId = threadId,
                    )
            val mmsRelevant =
                !smsRelevant &&
                    classification.mmsIdsToQuery.isNotEmpty() &&
                    hasRelevantOrUnresolvedRow(
                        contentUri = Telephony.Mms.CONTENT_URI,
                        threadIdColumn = Telephony.Mms.THREAD_ID,
                        rowIds = classification.mmsIdsToQuery,
                        targetThreadId = threadId,
                    )
            smsRelevant || mmsRelevant
        }
    }

    private data class TargetedBatchClassification(
        val immediatelyRelevant: Boolean,
        val smsIdsToQuery: List<Long> = emptyList(),
        val mmsIdsToQuery: List<Long> = emptyList(),
    )

    private fun classifyTargetedChangeBatch(
        uris: List<String>,
        threadId: Long,
        loadedSmsIds: Set<Long>,
        loadedMmsIds: Set<Long>,
    ): TargetedBatchClassification {
        val smsIdsToQuery = ArrayList<Long>()
        val mmsIdsToQuery = ArrayList<Long>()
        for (rawUri in uris) {
            when (val parsed = parseTelephonyChangeUri(rawUri)) {
                ParsedTelephonyChangeUri.Coarse -> return TargetedBatchClassification(immediatelyRelevant = true)
                is ParsedTelephonyChangeUri.ThreadScoped -> {
                    if (parsed.threadId == threadId) {
                        return TargetedBatchClassification(immediatelyRelevant = true)
                    }
                }
                is ParsedTelephonyChangeUri.SingleMessage -> {
                    val isAlreadyLoaded =
                        when (parsed.protocol) {
                            TelephonyUriProtocol.SMS -> parsed.providerId in loadedSmsIds
                            TelephonyUriProtocol.MMS -> parsed.providerId in loadedMmsIds
                        }
                    if (isAlreadyLoaded) {
                        return TargetedBatchClassification(immediatelyRelevant = true)
                    }
                    when (parsed.protocol) {
                        TelephonyUriProtocol.SMS -> smsIdsToQuery += parsed.providerId
                        TelephonyUriProtocol.MMS -> mmsIdsToQuery += parsed.providerId
                    }
                }
            }
        }
        return TargetedBatchClassification(
            immediatelyRelevant = false,
            smsIdsToQuery = smsIdsToQuery,
            mmsIdsToQuery = mmsIdsToQuery,
        )
    }

    private fun hasRelevantOrUnresolvedRow(
        contentUri: Uri,
        threadIdColumn: String,
        rowIds: List<Long>,
        targetThreadId: Long,
    ): Boolean {
        val distinctIds = rowIds.distinct()
        val selection =
            if (distinctIds.size == 1) {
                "${BaseColumns._ID} = ?"
            } else {
                val placeholders = List(distinctIds.size) { "?" }.joinToString(",")
                "${BaseColumns._ID} IN ($placeholders)"
            }
        val selectionArgs = Array(distinctIds.size) { idx -> distinctIds[idx].toString() }
        val resolvedById = HashMap<Long, Long>(distinctIds.size)
        val querySucceeded =
            runCatching {
                val cursor =
                    context.contentResolver.query(
                        contentUri,
                        arrayOf(BaseColumns._ID, threadIdColumn),
                        selection,
                        selectionArgs,
                        null,
                    ) ?: return@runCatching false
                cursor.use {
                    while (it.moveToNext()) {
                        val id = it.getLongOrDefault(BaseColumns._ID, -1L)
                        val rowTid = it.getLongOrDefault(threadIdColumn, -1L)
                        if (id > 0L) {
                            resolvedById[id] = rowTid
                        }
                    }
                }
                true
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(false)
        if (!querySucceeded) return true
        return distinctIds.any { id ->
            val resolvedThreadId = resolvedById[id]
            resolvedThreadId == null || resolvedThreadId <= 0L || resolvedThreadId == targetThreadId
        }
    }

    override suspend fun findPendingMmsNotificationForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): PendingMmsNotificationMeta? =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext null
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext null
            }

            val pendingHeaders =
                mmsBatcher.queryMmsHeaders(
                    threadId = threadId,
                    descending = true,
                    pendingOnly = true,
                )
            if (pendingHeaders.isEmpty()) {
                return@withContext null
            }

            val matchingHeaders =
                if (threadId > 0L) {
                    pendingHeaders
                } else {
                    val preferRecipient = pendingHeaders.associate { it.mmsId to it.isOutboundBox }
                    val addrMap = mmsBatcher.queryMmsAddressesBatch(preferRecipient)
                    val targetKey = normalizeAddressForMatch(normalizedFallback)
                    pendingHeaders.filter { hdr ->
                        val addr = addrMap[hdr.mmsId]?.primaryAddress.orEmpty()
                        addr.equals(normalizedFallback, ignoreCase = true) ||
                            (addr.isNotEmpty() && targetKey.isNotEmpty() && normalizeAddressForMatch(addr) == targetKey)
                    }
                }

            val pending = matchingHeaders.maxByOrNull { it.effectiveDate } ?: return@withContext null
            PendingMmsNotificationMeta(
                mmsId = pending.mmsId,
                threadId = pending.threadId,
                contentLocation = pending.contentLocation.orEmpty(),
                transactionId = pending.transactionId.orEmpty(),
                subscriptionId = pending.subId,
                messageSizeBytes = pending.messageSize,
            )
        }

    private val draftStore =
        TelephonyDraftStore(
            context = context,
            accessGuard = accessGuard,
            ioDispatcher = ioDispatcher,
            normalizeAddress = ::normalizeAddressForMatch,
        )

    override suspend fun loadDraftForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): String? = draftStore.loadDraftForThread(threadId, fallbackAddress)

    override suspend fun saveDraft(
        threadId: Long,
        address: String,
        body: String,
    ): Boolean =
        withDraftWriteSuppression {
            draftStore.saveDraft(threadId, address, body)
        }

    override suspend fun clearDraft(
        threadId: Long,
        fallbackAddress: String?,
    ): Int =
        withDraftWriteSuppression {
            draftStore.clearDraft(threadId, fallbackAddress)
        }

    override suspend fun clearDrafts(targets: List<ThreadDraftTarget>): Int {
        if (targets.isEmpty()) return 0
        return withDraftWriteSuppression {
            draftStore.clearDrafts(targets)
        }
    }

    private suspend inline fun <T> withDraftWriteSuppression(crossinline block: suspend () -> T): T {
        draftMutationsInFlight.incrementAndGet()
        return try {
            block()
        } finally {
            val windowEnd = clockMs() + draftSuppressionWindowMs.coerceAtLeast(0L)
            suppressSelfSmsUntilMs.updateAndGet { prev -> maxOf(prev, windowEnd) }
            draftMutationsInFlight.decrementAndGet()
        }
    }

    private inline fun withReadWriteSuppression(block: () -> Int): Int {
        readMutationsInFlight.incrementAndGet()
        var updated = 0
        return try {
            updated = block()
            updated
        } finally {
            if (updated > 0) {
                val windowEnd = clockMs() + readSuppressionWindowMs.coerceAtLeast(0L)
                suppressSelfReadUntilMs.updateAndGet { prev -> maxOf(prev, windowEnd) }
            }
            readMutationsInFlight.decrementAndGet()
        }
    }

    private fun shouldIgnoreObserverChange(uri: Uri?): Boolean {
        if (uri != null && isDraftContentUri(uri)) {
            return true
        }
        val nowMs = clockMs()
        val isWithinSelfDraftSuppression =
            draftMutationsInFlight.get() > 0 || nowMs < suppressSelfSmsUntilMs.get()
        if (isWithinSelfDraftSuppression && (uri == null || isSmsContentUri(uri))) {
            return true
        }
        val isWithinSelfReadSuppression =
            readMutationsInFlight.get() > 0 || nowMs < suppressSelfReadUntilMs.get()
        return isWithinSelfReadSuppression && (uri == null || isSmsContentUri(uri) || isMmsContentUri(uri))
    }

    override suspend fun loadThreadParticipants(threadId: Long): List<String> =
        withContext(ioDispatcher) {
            if (threadId <= 0L || !accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }
            val canonical = queryCanonicalParticipantsForThread(threadId)
            if (canonical.isNotEmpty()) {
                return@withContext canonical
            }
            queryMmsFallbackParticipantsForThread(threadId)
        }

    override suspend fun loadThreadParticipantsBatch(threadIds: Collection<Long>): Map<Long, List<String>> =
        withContext(ioDispatcher) {
            val positiveIds =
                threadIds
                    .asSequence()
                    .filter { it > 0L }
                    .distinct()
                    .toList()
            if (positiveIds.isEmpty() || !accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyMap()
            }
            val batchRecipientIds = queryRecipientIdsBatchForThreads(positiveIds)
            val allRecipientIds =
                batchRecipientIds.recipientIdsByThread.values
                    .asSequence()
                    .flatten()
                    .distinct()
                    .toList()
            val batchAddresses = queryCanonicalAddressesBatch(allRecipientIds)
            val result = LinkedHashMap<Long, List<String>>(positiveIds.size)
            for (threadId in positiveIds) {
                result[threadId] =
                    resolveBatchThreadParticipants(
                        threadId = threadId,
                        batchRecipientIds = batchRecipientIds,
                        batchAddresses = batchAddresses,
                    )
            }
            result
        }

    private data class BatchRecipientIdsResult(
        val recipientIdsByThread: Map<Long, List<Long>>,
        val failedThreadIds: Set<Long>,
    )

    private data class BatchCanonicalAddressesResult(
        val addressesById: Map<Long, String>,
        val failedRecipientIds: Set<Long>,
    )

    private fun resolveBatchThreadParticipants(
        threadId: Long,
        batchRecipientIds: BatchRecipientIdsResult,
        batchAddresses: BatchCanonicalAddressesResult,
    ): List<String> {
        if (threadId in batchRecipientIds.failedThreadIds) {
            return queryCanonicalParticipantsForThread(threadId).ifEmpty {
                queryMmsFallbackParticipantsForThread(threadId)
            }
        }
        val recipientIds = batchRecipientIds.recipientIdsByThread[threadId].orEmpty()
        if (recipientIds.any { it in batchAddresses.failedRecipientIds }) {
            return queryCanonicalParticipantsForThread(threadId).ifEmpty {
                queryMmsFallbackParticipantsForThread(threadId)
            }
        }
        val ordered = recipientIds.mapNotNull { batchAddresses.addressesById[it] }
        val deduped = deduplicateAddresses(ordered, ::normalizeAddressForMatch)
        return deduped.ifEmpty { queryMmsFallbackParticipantsForThread(threadId) }
    }

    private fun queryRecipientIdsBatchForThreads(threadIds: List<Long>): BatchRecipientIdsResult {
        val recipientIdsByThread = HashMap<Long, List<Long>>(threadIds.size)
        val failedThreadIds = LinkedHashSet<Long>()
        for (chunk in threadIds.chunked(MMS_MAX_IN_CLAUSE_CHUNK_SIZE)) {
            val succeeded = queryRecipientIdsChunk(chunk, recipientIdsByThread)
            if (!succeeded) {
                failedThreadIds.addAll(chunk)
            }
        }
        return BatchRecipientIdsResult(
            recipientIdsByThread = recipientIdsByThread,
            failedThreadIds = failedThreadIds,
        )
    }

    private fun queryRecipientIdsChunk(
        chunk: List<Long>,
        recipientIdsByThread: MutableMap<Long, List<Long>>,
    ): Boolean {
        val idSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "${BaseColumns._ID} IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()
        return runCatching {
            context.contentResolver
                .query(
                    MmsUris.simpleConversationsUri(),
                    arrayOf(BaseColumns._ID, Telephony.ThreadsColumns.RECIPIENT_IDS),
                    selection,
                    selectionArgs,
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val rowTid = cursor.getLongOrDefault(BaseColumns._ID, -1L)
                        if (rowTid !in idSet) continue
                        val rawIds = cursor.getStringOrEmpty(Telephony.ThreadsColumns.RECIPIENT_IDS).trim()
                        if (rawIds.isNotEmpty()) {
                            recipientIdsByThread[rowTid] =
                                rawIds
                                    .split(WHITESPACE_SPLIT_REGEX)
                                    .mapNotNull { it.toLongOrNull()?.takeIf { id -> id > 0L } }
                                    .distinct()
                        }
                    }
                    true
                } ?: false
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(false)
    }

    private fun queryCanonicalAddressesBatch(recipientIds: List<Long>): BatchCanonicalAddressesResult {
        if (recipientIds.isEmpty()) {
            return BatchCanonicalAddressesResult(emptyMap(), emptySet())
        }
        val addressesById = HashMap<Long, String>(recipientIds.size)
        val failedRecipientIds = LinkedHashSet<Long>()
        for (chunk in recipientIds.chunked(MMS_MAX_IN_CLAUSE_CHUNK_SIZE)) {
            val succeeded = queryCanonicalAddressesChunk(chunk, addressesById)
            if (!succeeded) {
                failedRecipientIds.addAll(chunk)
            }
        }
        return BatchCanonicalAddressesResult(
            addressesById = addressesById,
            failedRecipientIds = failedRecipientIds,
        )
    }

    private fun queryCanonicalAddressesChunk(
        chunk: List<Long>,
        addressesById: MutableMap<Long, String>,
    ): Boolean {
        val idSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "${BaseColumns._ID} IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()
        return runCatching {
            context.contentResolver
                .query(
                    MmsUris.canonicalAddressesUri(),
                    arrayOf(BaseColumns._ID, Telephony.CanonicalAddressesColumns.ADDRESS),
                    selection,
                    selectionArgs,
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLongOrDefault(BaseColumns._ID, -1L)
                        if (id !in idSet) continue
                        val addr =
                            cursor
                                .getStringOrEmpty(Telephony.CanonicalAddressesColumns.ADDRESS)
                                .trim()
                        if (addr.isNotEmpty()) {
                            addressesById[id] = addr
                        }
                    }
                    true
                } ?: false
        }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(false)
    }

    private fun queryCanonicalParticipantsForThread(threadId: Long): List<String> {
        val recipientIds = queryRecipientIdsForThread(threadId)
        if (recipientIds.isEmpty()) return emptyList()
        val addressesById = HashMap<Long, String>(recipientIds.size)
        for (chunk in recipientIds.chunked(MMS_MAX_IN_CLAUSE_CHUNK_SIZE)) {
            if (!queryCanonicalAddressesChunk(chunk, addressesById)) return emptyList()
        }
        val ordered = recipientIds.mapNotNull { addressesById[it] }
        return deduplicateAddresses(ordered, ::normalizeAddressForMatch)
    }

    private fun queryRecipientIdsForThread(threadId: Long): List<Long> =
        runCatching {
            context.contentResolver
                .query(
                    MmsUris.simpleConversationsUri(),
                    arrayOf(BaseColumns._ID, Telephony.ThreadsColumns.RECIPIENT_IDS),
                    "${BaseColumns._ID} = ?",
                    arrayOf(threadId.toString()),
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val rowTid = cursor.getLongOrDefault(BaseColumns._ID, -1L)
                        if (rowTid != threadId) continue
                        val rawIds = cursor.getStringOrEmpty(Telephony.ThreadsColumns.RECIPIENT_IDS).trim()
                        if (rawIds.isNotEmpty()) {
                            return@use rawIds
                                .split(WHITESPACE_SPLIT_REGEX)
                                .mapNotNull { it.toLongOrNull()?.takeIf { id -> id > 0L } }
                                .distinct()
                        }
                    }
                    emptyList()
                }.orEmpty()
        }.getOrDefault(emptyList())

    private fun queryMmsFallbackParticipantsForThread(threadId: Long): List<String> {
        val headers = mmsBatcher.queryMmsHeaders(threadId = threadId)
        if (headers.isEmpty()) return emptyList()
        val preferRecipientById = headers.associate { it.mmsId to it.isOutboundBox }
        val addressesById = mmsBatcher.queryMmsAddressesBatch(preferRecipientById)
        val combined = ArrayList<String>()
        for (header in headers) {
            addressesById[header.mmsId]?.participantAddresses?.let { combined += it }
        }
        return deduplicateAddresses(combined, ::normalizeAddressForMatch)
    }

    @Suppress("LongParameterList")
    private fun querySmsRowsForThread(
        threadId: Long,
        beforeTimestampEpochMs: Long? = null,
        beforeCursor: ThreadMessageCursor? = null,
        minTimestampEpochMs: Long? = null,
        limit: Int? = null,
        descending: Boolean = false,
    ): List<ThreadSmsRecord> {
        val clauses = ArrayList<String>(4)
        val args = ArrayList<String>(6)
        clauses += "${Telephony.Sms.THREAD_ID} = ?"
        args += threadId.toString()
        clauses += "${Telephony.Sms.TYPE} != ?"
        args += Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()
        appendSmsKeysetClause(clauses, args, beforeTimestampEpochMs, beforeCursor, minTimestampEpochMs)
        return querySmsRows(
            selection = clauses.joinToString(" AND "),
            selectionArgs = args.toTypedArray(),
            threadIdFilter = threadId,
            addressFilter = null,
            beforeTimestampEpochMs = beforeTimestampEpochMs,
            beforeCursor = beforeCursor,
            minTimestampEpochMs = minTimestampEpochMs,
            limit = limit,
            descending = descending,
        )
    }

    @Suppress("LongParameterList")
    private fun querySmsRowsByAddressWithFallback(
        address: String,
        beforeTimestampEpochMs: Long? = null,
        beforeCursor: ThreadMessageCursor? = null,
        minTimestampEpochMs: Long? = null,
        limit: Int? = null,
        descending: Boolean = false,
    ): List<ThreadSmsRecord> {
        val exactClauses = ArrayList<String>(4)
        val exactArgs = ArrayList<String>(6)
        exactClauses += "${Telephony.Sms.ADDRESS} = ?"
        exactArgs += address
        exactClauses += "${Telephony.Sms.TYPE} != ?"
        exactArgs += Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()
        appendSmsKeysetClause(exactClauses, exactArgs, beforeTimestampEpochMs, beforeCursor, minTimestampEpochMs)
        val exact =
            querySmsRows(
                selection = exactClauses.joinToString(" AND "),
                selectionArgs = exactArgs.toTypedArray(),
                threadIdFilter = -1L,
                addressFilter = address,
                beforeTimestampEpochMs = beforeTimestampEpochMs,
                beforeCursor = beforeCursor,
                minTimestampEpochMs = minTimestampEpochMs,
                limit = limit,
                descending = descending,
            )
        if (exact.isNotEmpty()) {
            return exact
        }
        val targetKey = normalizeAddressForMatch(address)
        if (targetKey.isEmpty()) return emptyList()
        val fallbackClauses = ArrayList<String>(3)
        val fallbackArgs = ArrayList<String>(5)
        fallbackClauses += "${Telephony.Sms.TYPE} != ?"
        fallbackArgs += Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()
        appendSmsKeysetClause(fallbackClauses, fallbackArgs, beforeTimestampEpochMs, beforeCursor, minTimestampEpochMs)
        val fallbackRows =
            querySmsRows(
                selection = fallbackClauses.joinToString(" AND "),
                selectionArgs = fallbackArgs.toTypedArray(),
                threadIdFilter = -1L,
                addressFilter = null,
                normalizedAddressKeyFilter = targetKey,
                beforeTimestampEpochMs = beforeTimestampEpochMs,
                beforeCursor = beforeCursor,
                minTimestampEpochMs = minTimestampEpochMs,
                limit = null,
                descending = descending,
            )
        return if (limit != null && fallbackRows.size > limit) {
            fallbackRows.take(limit)
        } else {
            fallbackRows
        }
    }

    private fun appendSmsKeysetClause(
        clauses: MutableList<String>,
        args: MutableList<String>,
        beforeTimestampEpochMs: Long?,
        beforeCursor: ThreadMessageCursor?,
        minTimestampEpochMs: Long? = null,
    ) {
        if (minTimestampEpochMs != null) {
            clauses += "${Telephony.Sms.DATE} >= ?"
            args += minTimestampEpochMs.toString()
        }
        if (beforeCursor != null) {
            val idOp = if (beforeCursor.isMms) "<=" else "<"
            clauses += "(${Telephony.Sms.DATE} < ? OR (${Telephony.Sms.DATE} = ? AND ${Telephony.Sms._ID} $idOp ?))"
            val tsArg = beforeCursor.timestampEpochMs.toString()
            args += tsArg
            args += tsArg
            args += beforeCursor.providerId.toString()
            return
        }
        if (beforeTimestampEpochMs != null) {
            clauses += "${Telephony.Sms.DATE} < ?"
            args += beforeTimestampEpochMs.toString()
        }
    }

    @Suppress("LongParameterList")
    private fun querySmsRows(
        selection: String?,
        selectionArgs: Array<String>?,
        threadIdFilter: Long,
        addressFilter: String?,
        normalizedAddressKeyFilter: String? = null,
        beforeTimestampEpochMs: Long? = null,
        beforeCursor: ThreadMessageCursor? = null,
        minTimestampEpochMs: Long? = null,
        limit: Int? = null,
        descending: Boolean = false,
    ): List<ThreadSmsRecord> {
        val baseSort =
            if (descending) {
                "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC"
            } else {
                "${Telephony.Sms.DATE} ASC, ${Telephony.Sms._ID} ASC"
            }
        val sortOrder = if (limit != null && limit > 0) "$baseSort LIMIT $limit" else baseSort
        val rows = ArrayList<ThreadSmsRecord>()
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    SMS_PROJECTION,
                    selection,
                    selectionArgs,
                    sortOrder,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val record =
                            readSmsRowIfMatching(
                                cursor = cursor,
                                threadIdFilter = threadIdFilter,
                                addressFilter = addressFilter,
                                normalizedAddressKeyFilter = normalizedAddressKeyFilter,
                                beforeTimestampEpochMs = beforeTimestampEpochMs,
                                beforeCursor = beforeCursor,
                                minTimestampEpochMs = minTimestampEpochMs,
                            ) ?: continue
                        rows += record
                    }
                }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
        return rows
    }

    @Suppress("LongParameterList")
    private fun readSmsRowIfMatching(
        cursor: Cursor,
        threadIdFilter: Long,
        addressFilter: String?,
        normalizedAddressKeyFilter: String?,
        beforeTimestampEpochMs: Long?,
        beforeCursor: ThreadMessageCursor?,
        minTimestampEpochMs: Long? = null,
    ): ThreadSmsRecord? {
        val providerId = cursor.getLongOrDefault(Telephony.Sms._ID, 0L)
        val timestamps = cursor.readSmsTimestamps()
        val effectiveDate = if (timestamps.date.value > 0L) timestamps.date.value else timestamps.dateSent.value
        if (minTimestampEpochMs != null && effectiveDate < minTimestampEpochMs) return null
        val outsideKeyset =
            when {
                beforeCursor != null -> !beforeCursor.isStrictlyAfter(effectiveDate, providerId, isMms = false)
                beforeTimestampEpochMs != null -> effectiveDate >= beforeTimestampEpochMs
                else -> false
            }
        if (outsideKeyset) return null

        val rowType = cursor.getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
        if (rowType == Telephony.Sms.MESSAGE_TYPE_DRAFT) return null

        val rowThreadId = cursor.getLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
        val rowAddress = cursor.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
        val matchesThread =
            when {
                threadIdFilter > 0L -> rowThreadId == threadIdFilter
                !addressFilter.isNullOrEmpty() -> rowAddress.equals(addressFilter, ignoreCase = true)
                !normalizedAddressKeyFilter.isNullOrEmpty() ->
                    normalizeAddressForMatch(rowAddress) == normalizedAddressKeyFilter
                else -> true
            }
        if (!matchesThread) return null

        return ThreadSmsRecord(
            providerId = providerId,
            threadId = rowThreadId,
            address = rowAddress,
            body = cursor.getStringOrEmpty(Telephony.Sms.BODY),
            timestampEpochMs = effectiveDate,
            smsType = rowType,
            subId = cursor.getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1),
            isRead = cursor.getIntOrDefault(Telephony.Sms.READ, 1) != 0,
            isMms = false,
            smsStatus = cursor.getIntOrDefault(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE),
        )
    }

    private fun queryMmsRowsForThread(
        threadId: Long,
        normalizedFallback: String,
    ): List<ThreadSmsRecord> {
        val headers = mmsBatcher.queryMmsHeaders(threadId = threadId)
        return mmsBatcher.hydrateHeaders(
            headers = headers,
            normalizedFallback = normalizedFallback,
            filterByFallbackAddress = threadId <= 0L,
        )
    }

    private fun markMmsThreadAsRead(
        threadId: Long,
        normalizedFallback: String,
    ): Int {
        val mmsValues =
            contentValuesOf(
                Telephony.Mms.READ to 1,
                Telephony.Mms.SEEN to 1,
            )
        if (threadId > 0L) {
            val selection = "${Telephony.Mms.THREAD_ID} = ? AND ${Telephony.Mms.MESSAGE_BOX} = ? AND ${Telephony.Mms.READ} = 0"
            val selectionArgs =
                arrayOf(
                    threadId.toString(),
                    Telephony.Mms.MESSAGE_BOX_INBOX.toString(),
                )
            return runCatching {
                context.contentResolver.update(
                    Telephony.Mms.CONTENT_URI,
                    mmsValues,
                    selection,
                    selectionArgs,
                )
            }.getOrDefault(0)
        }

        val matchingUnreadIds =
            queryMmsRowsForThread(threadId = -1L, normalizedFallback = normalizedFallback)
                .filter { !it.isOutbound && !it.isRead }
                .map { it.providerId }
        var updated = 0
        for (mmsId in matchingUnreadIds) {
            updated +=
                runCatching {
                    context.contentResolver.update(
                        ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId),
                        mmsValues,
                        null,
                        null,
                    )
                }.getOrDefault(0)
        }
        return updated
    }

    private sealed class PageCandidate {
        abstract val timestampEpochMs: Long
        abstract val providerId: Long
        abstract val isMms: Boolean

        data class Sms(
            val record: ThreadSmsRecord,
        ) : PageCandidate() {
            override val timestampEpochMs: Long get() = record.timestampEpochMs
            override val providerId: Long get() = record.providerId
            override val isMms: Boolean get() = false
        }

        data class MmsHeader(
            val header: RawThreadMmsHeader,
        ) : PageCandidate() {
            override val timestampEpochMs: Long get() = header.effectiveDate
            override val providerId: Long get() = header.mmsId
            override val isMms: Boolean get() = true
        }
    }

    companion object {
        const val DEFAULT_OBSERVER_DEBOUNCE_MS = 250L
        const val DEFAULT_DRAFT_SUPPRESSION_WINDOW_MS = 250L
        private val DRAFT_URI_PREFIX: String =
            Telephony.Sms.Draft.CONTENT_URI
                .toString()
        private val SMS_URI_PREFIX: String = Telephony.Sms.CONTENT_URI.toString()

        internal fun isDraftContentUri(uri: Uri): Boolean {
            val value = uri.toString()
            return value == DRAFT_URI_PREFIX || value.startsWith("$DRAFT_URI_PREFIX/")
        }

        internal fun isSmsContentUri(uri: Uri): Boolean {
            val value = uri.toString()
            return value == SMS_URI_PREFIX || value.startsWith("$SMS_URI_PREFIX/")
        }

        internal fun isMmsContentUri(uri: Uri): Boolean {
            val value = uri.toString()
            return value == MMS_URI_PREFIX || value.startsWith("$MMS_URI_PREFIX/")
        }

        private fun isDeviceUserUnlocked(context: Context): Boolean {
            val userManager = context.getSystemService(UserManager::class.java)
            return userManager?.isUserUnlocked != false
        }

        const val DEFAULT_READ_SUPPRESSION_WINDOW_MS = DEFAULT_DRAFT_SUPPRESSION_WINDOW_MS
        internal const val SIGNATURE_RECENT_WINDOW_LIMIT = 64
        internal const val SIGNATURE_IN_FLIGHT_LIMIT = 64
        private val MMS_URI_PREFIX: String = Telephony.Mms.CONTENT_URI.toString()
        private const val THREAD_COUNT_HASH_SALT = -1L
        private const val SIGNATURE_HASH_GOLDEN_RATIO = -0x61c88647 // 0x9E3779B9
        private const val SIGNATURE_HASH_MIX_A = -0x7a143595 // 0x85EBCA6B
        private const val SIGNATURE_HASH_MIX_B = -0x3d4d51cb // 0xC2B2AE35
        private const val STATUS_HASH_BYTE_MASK = 0xFF

        private val SMS_SIGNATURE_PROJECTION =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.TYPE,
                Telephony.Sms.STATUS,
            )

        private val MMS_SIGNATURE_PROJECTION =
            arrayOf(
                BaseColumns._ID,
                Telephony.Mms.THREAD_ID,
                Telephony.Mms.MESSAGE_BOX,
                Telephony.Mms.MESSAGE_TYPE,
                Telephony.Mms.STATUS,
                Telephony.Mms.DELIVERY_REPORT,
            )

        private val SMS_IN_FLIGHT_SELECTION =
            "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms._ID} < ? AND (" +
                "${Telephony.Sms.TYPE} IN (?, ?, ?) OR ${Telephony.Sms.STATUS} = ?)"

        private val MMS_IN_FLIGHT_SELECTION =
            "${Telephony.Mms.THREAD_ID} = ? AND ${BaseColumns._ID} < ? AND (" +
                "${Telephony.Mms.MESSAGE_BOX} IN (?, ?) OR " +
                "${Telephony.Mms.MESSAGE_TYPE} = ? OR " +
                "(${Telephony.Mms.DELIVERY_REPORT} = ? AND (${Telephony.Mms.STATUS} IS NULL OR ${Telephony.Mms.STATUS} = 0)) OR " +
                "${Telephony.Mms.STATUS} IN (?, ?))"

        private val THREAD_ASC_COMPARATOR =
            compareBy<ThreadSmsRecord> { it.timestampEpochMs }
                .thenBy { it.providerId }
                .thenBy { if (it.isMms) 1 else 0 }

        private val THREAD_DESC_COMPARATOR =
            compareByDescending<ThreadSmsRecord> { it.timestampEpochMs }
                .thenByDescending { it.providerId }
                .thenByDescending { if (it.isMms) 1 else 0 }

        private val PAGE_CANDIDATE_DESC_COMPARATOR =
            compareByDescending<PageCandidate> { it.timestampEpochMs }
                .thenByDescending { it.providerId }
                .thenByDescending { if (it.isMms) 1 else 0 }

        private val MMS_HEADER_DESC_COMPARATOR =
            compareByDescending<RawThreadMmsHeader> { it.effectiveDate }
                .thenByDescending { it.mmsId }

        private val SEARCH_MATCH_DESC_COMPARATOR =
            compareByDescending<ThreadSearchMatchRecord> { it.cursor.timestampEpochMs }
                .thenByDescending { it.cursor.providerId }
                .thenByDescending { if (it.cursor.isMms) 1 else 0 }

        private val EMPTY_MMS_SEARCH_SCAN =
            MmsTextSearchScan(
                matches = emptyList(),
                hasMoreHeaders = false,
                scanFloorCursor = null,
            )

        private val FAILED_SMS_PROJECTION =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
            )

        private val FAILED_REF_DESC_COMPARATOR =
            compareByDescending<FailedThreadMessageRef> { it.timestampEpochMs }
                .thenByDescending { it.providerId }
                .thenByDescending { it.isMms }

        private val SMS_PROJECTION =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.SUBSCRIPTION_ID,
                Telephony.Sms.READ,
                Telephony.Sms.STATUS,
            )

        internal val SMS_SEARCH_MINIMAL_PROJECTION =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.DATE,
                Telephony.Sms.BODY,
            )

        private val SMS_SEARCH_ADDRESS_FALLBACK_PROJECTION =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.DATE,
                Telephony.Sms.BODY,
                Telephony.Sms.ADDRESS,
            )

        private val SMS_SEARCH_FILTER_PROJECTION =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.DATE,
                Telephony.Sms.BODY,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.TYPE,
            )

        internal fun escapeSqlLikePattern(rawQuery: String): String {
            val sb = StringBuilder(rawQuery.length + 8)
            for (ch in rawQuery) {
                when (ch) {
                    '\\', '%', '_' -> {
                        sb.append('\\')
                        sb.append(ch)
                    }
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        internal fun normalizeAddressForMatch(address: String): String =
            SenderAddressNormalizer.normalizeForGrouping(address, blankFallback = "")

        internal const val BULK_PROVIDER_IN_CHUNK_SIZE = 500
        private val WHITESPACE_SPLIT_REGEX = Regex("\\s+")
    }
}

data class ThreadDraftTarget(
    val threadId: Long,
    val fallbackAddress: String? = null,
)

private fun isSmsInFlightForSignature(
    type: Int,
    status: Int,
): Boolean =
    type == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
        type == Telephony.Sms.MESSAGE_TYPE_QUEUED ||
        type == Telephony.Sms.MESSAGE_TYPE_FAILED ||
        (type != Telephony.Sms.MESSAGE_TYPE_DRAFT && status == Telephony.Sms.STATUS_PENDING)

private fun isMmsInFlightForSignature(
    box: Int,
    messageType: Int,
    status: Int,
    deliveryReport: Int,
): Boolean =
    box == Telephony.Mms.MESSAGE_BOX_OUTBOX ||
        box == Telephony.Mms.MESSAGE_BOX_FAILED ||
        messageType == TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND ||
        (deliveryReport == Wap209Headers.BOOL_YES && status == 0) ||
        status == MmsDeliveryStatus.DEFERRED.wireOctet ||
        status == MmsDeliveryStatus.INDETERMINATE.wireOctet
