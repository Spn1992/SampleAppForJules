package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.custody.DirectBootGuard
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.KeywordRuleMatchSpec
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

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
class TelephonyAccessGuard
    @Inject
    constructor(
        private val onboardingStateStore: OnboardingStateStore,
        private val smsRoleController: SmsRoleController,
    ) {
        fun canAcceptInboundCustody(): Boolean = smsRoleController.isSmsRoleHeld()

        fun canReadHistoricalTelephony(): Boolean =
            onboardingStateStore.completionStateSync() == OnboardingCompletionState.Completed &&
                smsRoleController.isSmsRoleHeld()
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

    override suspend fun countInboxMessagesReadOnly(): Int =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                throw IllegalStateException(
                    "Blocked Telephony provider query while onboarding is incomplete or ROLE_SMS is not held",
                )
            }
            val smsCount = queryUriCountSafely(Telephony.Sms.CONTENT_URI)
            val mmsCount = queryUriCountSafely(Telephony.Mms.CONTENT_URI)
            smsCount + mmsCount
        }

    private fun queryUriCountSafely(uri: Uri): Int =
        try {
            context.contentResolver
                .query(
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

    fun hasCompletedBaselineHydration(): Boolean

    fun markBaselineHydrationCompleted()
}

class InMemoryTelephonySyncWatermarkStore(
    initialSmsId: Long = 0L,
    initialMmsId: Long = 0L,
    initialBaselineHydrationCompleted: Boolean = false,
) : TelephonySyncWatermarkStore {
    private val lastSmsId = AtomicLong(initialSmsId.coerceAtLeast(0L))
    private val lastMmsId = AtomicLong(initialMmsId.coerceAtLeast(0L))
    private val baselineHydrationCompleted = AtomicBoolean(initialBaselineHydrationCompleted)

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

    override fun hasCompletedBaselineHydration(): Boolean = baselineHydrationCompleted.get()

    override fun markBaselineHydrationCompleted() {
        baselineHydrationCompleted.set(true)
    }

    override fun reset() {
        lastSmsId.set(0L)
        lastMmsId.set(0L)
        baselineHydrationCompleted.set(false)
    }
}

@Singleton
class SharedPreferencesTelephonySyncWatermarkStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : TelephonySyncWatermarkStore {
        private val prefs by lazy {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        init {
            val weakSelf = java.lang.ref.WeakReference(this)
            com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier.registerListener {
                weakSelf.get()?.reset()
            }
        }

        override fun getLastSmsId(): Long = prefs.getLong(KEY_LAST_SMS_ID, 0L).coerceAtLeast(0L)

        override fun getLastMmsId(): Long = prefs.getLong(KEY_LAST_MMS_ID, 0L).coerceAtLeast(0L)

        override fun setLastSmsId(id: Long) {
            if (id > getLastSmsId()) {
                prefs.edit { putLong(KEY_LAST_SMS_ID, id) }
            }
        }

        override fun setLastMmsId(id: Long) {
            if (id > getLastMmsId()) {
                prefs.edit { putLong(KEY_LAST_MMS_ID, id) }
            }
        }

        override fun hasCompletedBaselineHydration(): Boolean = prefs.getBoolean(KEY_BASELINE_HYDRATION_COMPLETED, false)

        override fun markBaselineHydrationCompleted() {
            prefs.edit { putBoolean(KEY_BASELINE_HYDRATION_COMPLETED, true) }
        }

        override fun reset() {
            runCatching {
                prefs.edit(commit = true) { clear() }
            }
        }

        companion object {
            internal const val PREFS_NAME = "mysms_telephony_sync_watermarks"
            private const val KEY_LAST_SMS_ID = "last_sms_id"
            private const val KEY_LAST_MMS_ID = "last_mms_id"
            private const val KEY_BASELINE_HYDRATION_COMPLETED = "baseline_hydration_completed"
        }
    }

/**
 * Outcome of reconciling stored Telephony-backed IDs against live provider rows.
 */
data class DeletedTelephonyReconciliationResult(
    val prunedCount: Int = 0,
    val prunedIds: Set<String> = emptySet(),
)

/**
 * Persists batched Telephony SMS/MMS snapshots into SQLCipher and scores them against
 * persisted user scoped rules.
 */
interface TelephonySmsBatchIngestor {
    suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision>

    /**
     * Reconciles stored Telephony-backed IDs (`sms:*`, `mms:*`) in chunks against live provider
     * rows returned by [findPresentIds], pruning missing entries and derived rows.
     */
    suspend fun reconcileDeletedTelephonyIds(
        pageSize: Int,
        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
    ): Int = 0

    /**
     * Reconciles stored Telephony-backed IDs (`sms:*`, `mms:*`) and returns both the pruned count
     * and the specific pruned telephony IDs so callers can refresh only affected threads.
     */
    suspend fun reconcileDeletedTelephonyIdsDetailed(
        pageSize: Int,
        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
    ): DeletedTelephonyReconciliationResult =
        DeletedTelephonyReconciliationResult(
            prunedCount = reconcileDeletedTelephonyIds(pageSize, findPresentIds),
            prunedIds = emptySet(),
        )

    suspend fun finalizePassbookSnapshot() {}

    /**
     * Evaluates a batch of messages against persisted user Move rules (`ScopedMoveRule` and
     * `SingleMessageOverride`) without mutating Passbook/SMS ledger rows.
     */
    suspend fun evaluateBatchWithPersistedRules(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> = emptyMap()

    /**
     * Returns a lightweight revision token representing persisted Move rules and single-message
     * overrides so incremental syncs can detect rule changes without full provider rescans.
     */
    suspend fun getRulesRevisionToken(): String? = null
}

object NoOpTelephonySmsBatchIngestor : TelephonySmsBatchIngestor {
    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> = emptyMap()
}

/**
 * Snapshot of an unsent SMS draft (`Telephony.Sms.MESSAGE_TYPE_DRAFT`) associated with an inbox
 * thread key, surfaced without mutating `core/model/InboxThreadSummary`.
 */
data class ThreadDraftSummary(
    val threadKey: String,
    val threadId: Long?,
    val senderAddress: String,
    val draftBody: String,
    val timestampEpochMs: Long,
    val draftRowId: Long,
)

data class ThreadReadTarget(
    val threadId: Long,
    val fallbackAddress: String? = null,
)

interface TelephonyInboxThreadLoader {
    val draftsByThreadKey: StateFlow<Map<String, ThreadDraftSummary>>
        get() = MutableStateFlow(emptyMap())

    suspend fun loadThreadsReadOnly(onBatchProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }): List<InboxThreadSummary>

    fun invalidateCache() {}

    fun enqueueSmsRowRefresh(smsId: Long) {}

    fun currentTotalMessageCount(): Int? = null

    fun markThreadReadInPlace(
        threadId: Long,
        fallbackAddress: String? = null,
    ): List<InboxThreadSummary>? = null

    fun markThreadsReadInPlace(targets: List<ThreadReadTarget>): List<InboxThreadSummary>? {
        var latest: List<InboxThreadSummary>? = null
        for (target in targets) {
            markThreadReadInPlace(
                threadId = target.threadId,
                fallbackAddress = target.fallbackAddress,
            )?.let { latest = it }
        }
        return latest
    }

    suspend fun persistPendingUnreadUpdates() {}
}

object EmptyTelephonyInboxThreadLoader : TelephonyInboxThreadLoader {
    override suspend fun loadThreadsReadOnly(onBatchProgress: (processed: Int, total: Int) -> Unit): List<InboxThreadSummary> = emptyList()
}

@Singleton
@Suppress("LongParameterList")
class ContentResolverTelephonyInboxThreadLoader private constructor(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val ioDispatcher: CoroutineDispatcher,
    private val scorer: JointSmsScorer,
    private val batchIngestorLazy: Lazy<TelephonySmsBatchIngestor>,
    private val batchSize: Int,
    private val watermarkStore: TelephonySyncWatermarkStore,
    private val threadTriageStateDaoLazy: Lazy<ThreadTriageStateDao?>,
    private val contactsResolver: ContactsResolver,
    private val inboxThreadSummaryDaoLazy: Lazy<InboxThreadSummaryDao?>,
    private val activeSimProvider: ActiveSimProvider,
    private val preferenceReader: TelephonyMetadataPreferenceReader,
    private val singleMessageOverrideDaoLazy: Lazy<SingleMessageOverrideDao?>,
    private val trustedSenderDaoLazy: Lazy<TrustedSenderDao?>,
    private val keywordSortingRuleDaoLazy: Lazy<KeywordSortingRuleDao?>,
    private val unknownSenderQuarantineRemediatorLazy: Lazy<UnknownSenderQuarantineRemediator?> = Lazy { null },
    private val vaultTrashDaoLazy: Lazy<VaultTrashDao?> = Lazy { null },
    private val vaultMembershipResolverLazy: Lazy<VaultMembershipResolver?> = Lazy { null },
    private val conversationNotificationPreferenceDaoLazy: Lazy<ConversationNotificationPreferenceDao?> = Lazy { null },
) : TelephonyInboxThreadLoader {
    constructor(
        context: Context,
        accessGuard: TelephonyAccessGuard,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        scorer: JointSmsScorer = JointSmsScorer(),
        batchIngestor: TelephonySmsBatchIngestor = NoOpTelephonySmsBatchIngestor,
        batchSize: Int = DEFAULT_BATCH_SIZE,
        watermarkStore: TelephonySyncWatermarkStore = InMemoryTelephonySyncWatermarkStore(),
        threadTriageStateDao: ThreadTriageStateDao? = null,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
        activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
        preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
        singleMessageOverrideDao: SingleMessageOverrideDao? = null,
        trustedSenderDao: TrustedSenderDao? = null,
        keywordSortingRuleDao: KeywordSortingRuleDao? = null,
        unknownSenderQuarantineRemediator: UnknownSenderQuarantineRemediator? = null,
        vaultTrashDao: VaultTrashDao? = null,
        vaultMembershipResolver: VaultMembershipResolver? = null,
        conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao? = null,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        ioDispatcher = ioDispatcher,
        scorer = scorer,
        batchIngestorLazy = Lazy { batchIngestor },
        batchSize = batchSize,
        watermarkStore = watermarkStore,
        threadTriageStateDaoLazy = Lazy { threadTriageStateDao },
        contactsResolver = contactsResolver,
        inboxThreadSummaryDaoLazy = Lazy { inboxThreadSummaryDao },
        activeSimProvider = activeSimProvider,
        preferenceReader = preferenceReader,
        singleMessageOverrideDaoLazy = Lazy { singleMessageOverrideDao },
        trustedSenderDaoLazy = Lazy { trustedSenderDao },
        keywordSortingRuleDaoLazy = Lazy { keywordSortingRuleDao },
        unknownSenderQuarantineRemediatorLazy = Lazy { unknownSenderQuarantineRemediator },
        vaultTrashDaoLazy = Lazy { vaultTrashDao },
        vaultMembershipResolverLazy = Lazy { vaultMembershipResolver },
        conversationNotificationPreferenceDaoLazy = Lazy { conversationNotificationPreferenceDao },
    )

    constructor(
        context: Context,
        accessGuard: TelephonyAccessGuard,
        batchIngestor: Lazy<TelephonySmsBatchIngestor>,
        watermarkStore: TelephonySyncWatermarkStore,
        threadTriageStateDao: Lazy<ThreadTriageStateDao>,
        contactsResolver: ContactsResolver,
        inboxThreadSummaryDao: Lazy<InboxThreadSummaryDao>,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        ioDispatcher = Dispatchers.IO,
        scorer = JointSmsScorer(),
        batchIngestorLazy = batchIngestor,
        batchSize = DEFAULT_BATCH_SIZE,
        watermarkStore = watermarkStore,
        threadTriageStateDaoLazy = Lazy { threadTriageStateDao.get() },
        contactsResolver = contactsResolver,
        inboxThreadSummaryDaoLazy = Lazy { inboxThreadSummaryDao.get() },
        activeSimProvider = EmptyActiveSimProvider,
        preferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
        singleMessageOverrideDaoLazy = Lazy { null },
        trustedSenderDaoLazy = Lazy { null },
        keywordSortingRuleDaoLazy = Lazy { null },
    )

    @Inject
    constructor(
        @ApplicationContext context: Context,
        accessGuard: TelephonyAccessGuard,
        batchIngestor: Lazy<TelephonySmsBatchIngestor>,
        watermarkStore: TelephonySyncWatermarkStore,
        threadTriageStateDao: Lazy<ThreadTriageStateDao>,
        contactsResolver: ContactsResolver,
        inboxThreadSummaryDao: Lazy<InboxThreadSummaryDao>,
        activeSimProvider: ActiveSimProvider,
        preferenceReader: TelephonyMetadataPreferenceReader,
        singleMessageOverrideDao: Lazy<SingleMessageOverrideDao>,
        trustedSenderDao: Lazy<TrustedSenderDao>,
        keywordSortingRuleDao: Lazy<KeywordSortingRuleDao>,
        unknownSenderQuarantineRemediator: Lazy<UnknownSenderQuarantineRemediator>,
        vaultTrashDao: Lazy<VaultTrashDao>,
        vaultMembershipResolver: Lazy<VaultMembershipResolver>,
        conversationNotificationPreferenceDao: Lazy<ConversationNotificationPreferenceDao>,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        ioDispatcher = Dispatchers.IO,
        scorer = JointSmsScorer(),
        batchIngestorLazy = batchIngestor,
        batchSize = DEFAULT_BATCH_SIZE,
        watermarkStore = watermarkStore,
        threadTriageStateDaoLazy = Lazy { threadTriageStateDao.get() },
        contactsResolver = contactsResolver,
        inboxThreadSummaryDaoLazy = Lazy { inboxThreadSummaryDao.get() },
        activeSimProvider = activeSimProvider,
        preferenceReader = preferenceReader,
        singleMessageOverrideDaoLazy = Lazy { singleMessageOverrideDao.get() },
        trustedSenderDaoLazy = Lazy { trustedSenderDao.get() },
        keywordSortingRuleDaoLazy = Lazy { keywordSortingRuleDao.get() },
        unknownSenderQuarantineRemediatorLazy = Lazy { unknownSenderQuarantineRemediator.get() },
        vaultTrashDaoLazy = Lazy { vaultTrashDao.get() },
        vaultMembershipResolverLazy = Lazy { vaultMembershipResolver.get() },
        conversationNotificationPreferenceDaoLazy = Lazy { conversationNotificationPreferenceDao.get() },
    )

    private val threadCacheLock = Any()
    private val threadAccumulators = LinkedHashMap<String, ThreadAccumulator>()
    private val draftByThreadKey = HashMap<String, ThreadDraftSummary>()
    private val _draftsByThreadKey = MutableStateFlow<Map<String, ThreadDraftSummary>>(emptyMap())
    override val draftsByThreadKey: StateFlow<Map<String, ThreadDraftSummary>> = _draftsByThreadKey.asStateFlow()
    private val trackedMessageIds = HashSet<String>()
    private val messageThreadKeyById = HashMap<String, String>()
    private val pendingPersistThreadKeys = HashSet<String>()
    private val mmsSenderCache = HashMap<MessageCacheKey, String>()
    private val mmsPartsPreviewCache = HashMap<MessageCacheKey, MmsPartsPreview>()
    private val classificationCache = HashMap<MessageCacheKey, ClassificationDecision>()
    private val classificationCacheKeysByMessageId = HashMap<String, MutableSet<MessageCacheKey>>()
    private var hydratedFromStore = false
    private var cachedSortedSummaries: List<InboxThreadSummary>? = null
    private val cachedSummariesByThreadKey = HashMap<String, InboxThreadSummary>()
    private val cachedQuarantinedThreadKeys = HashSet<String>()
    private var cachedSnapshotMeta: SummarySnapshotMeta? = null
    private var lastVaultedMmsFilter: VaultedMmsFilter? = null

    @Volatile
    private var activePassVaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY
    private var accumulatorVersion: Long = 0L
    private val summaryBuildCounter = AtomicLong(0L)

    @VisibleForTesting
    internal var clockMillisProvider: () -> Long = System::currentTimeMillis

    @VisibleForTesting
    internal fun summaryBuildCountForTesting(): Long = summaryBuildCounter.get()

    @VisibleForTesting
    internal fun resetSummaryBuildCountForTesting() {
        summaryBuildCounter.set(0L)
    }

    @VisibleForTesting
    internal fun removeThreadFromCacheForTesting(threadKey: String) {
        synchronized(threadCacheLock) {
            threadAccumulators.remove(threadKey)
            draftByThreadKey.remove(threadKey)
            pendingPersistThreadKeys += threadKey
            accumulatorVersion += 1L
        }
    }

    @VisibleForTesting
    internal fun classificationCacheSizeForTesting(): Int =
        synchronized(threadCacheLock) {
            classificationCache.size
        }

    @VisibleForTesting
    internal fun classificationCacheIndexedMessageCountForTesting(): Int =
        synchronized(threadCacheLock) {
            classificationCacheKeysByMessageId.size
        }

    @VisibleForTesting
    internal fun classificationCacheEntryCountForTesting(stableSmsId: String): Int =
        synchronized(threadCacheLock) {
            classificationCache.keys.count { it.stableSmsId == stableSmsId }
        }

    @VisibleForTesting
    internal fun removeMessageThreadKeyMappingForTesting(stableSmsId: String) {
        synchronized(threadCacheLock) {
            messageThreadKeyById.remove(stableSmsId)
        }
    }

    @Volatile
    private var lastAppliedRulesToken: String? = null

    @Volatile
    private var cachedTriageByThreadKey: Map<String, ThreadTriageStateEntity> = emptyMap()

    @Volatile
    private var cachedNotificationPreferencesByThreadKey: Map<String, ConversationNotificationPreferenceEntity> = emptyMap()

    @Volatile
    private var cachedQuarantineUnknownSendersMode: UnknownSenderQuarantineMode = UnknownSenderQuarantineMode.OFF

    @Volatile
    private var cachedRestoredOverrideMessageIds: Set<String> = emptySet()

    @Volatile
    private var cachedTrustedSenders: Set<String> = emptySet()

    private val pendingSmsRefreshIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    override fun enqueueSmsRowRefresh(smsId: Long) {
        if (smsId > 0L) {
            pendingSmsRefreshIds += smsId
        }
    }

    override fun currentTotalMessageCount(): Int? =
        synchronized(threadCacheLock) {
            trackedMessageIds.size.takeIf { it > 0 }
        }

    override fun markThreadReadInPlace(
        threadId: Long,
        fallbackAddress: String?,
    ): List<InboxThreadSummary>? =
        markThreadsReadInPlace(
            listOf(
                ThreadReadTarget(
                    threadId = threadId,
                    fallbackAddress = fallbackAddress,
                ),
            ),
        )

    override fun markThreadsReadInPlace(targets: List<ThreadReadTarget>): List<InboxThreadSummary>? {
        if (targets.isEmpty()) return null
        val targetIndex = buildMarkReadTargetIndex(targets)
        if (targetIndex.isEmpty) return null
        val nowMs = clockMillisProvider()
        val hasContactsPermission = contactsResolver.hasReadContactsPermission()
        val matchedThreadKeys = HashSet<String>(targets.size)
        val patchedSummaries: List<InboxThreadSummary>? =
            synchronized(threadCacheLock) {
                for (acc in threadAccumulators.values) {
                    if (acc.matchesTargets(targetIndex)) {
                        acc.markReadInPlace()
                        pendingPersistThreadKeys += acc.threadKey
                        matchedThreadKeys += acc.threadKey
                    }
                    if (!hasContactsPermission) {
                        acc.cachedContact = null
                    }
                }
                if (matchedThreadKeys.isEmpty()) {
                    return null
                }
                accumulatorVersion += 1L
                patchCachedSummariesForMarkReadLocked(
                    matchedThreadKeys = matchedThreadKeys,
                    hasContactsPermission = hasContactsPermission,
                )
            }
        if (patchedSummaries != null) return patchedSummaries
        return snapshotSortedThreads(
            nowMs = nowMs,
            triageByThreadKey = cachedTriageByThreadKey,
            notificationPreferencesByThreadKey = cachedNotificationPreferencesByThreadKey,
            quarantineUnknownSendersMode = cachedQuarantineUnknownSendersMode,
            restoredOverrideMessageIds = cachedRestoredOverrideMessageIds,
            trustedSenders = cachedTrustedSenders,
        )
    }

    private fun buildMarkReadTargetIndex(targets: List<ThreadReadTarget>): MarkReadTargetIndex {
        val targetThreadKeys = HashSet<String>()
        val targetThreadIds = HashSet<Long>()
        val targetFallbackLower = HashSet<String>()
        val targetNormalizedFallbackKeys = HashSet<String>()
        for (target in targets) {
            val normalizedFallback = target.fallbackAddress?.trim().orEmpty()
            if (target.threadId <= 0L && normalizedFallback.isEmpty()) {
                continue
            }
            if (target.threadId > 0L) {
                targetThreadIds += target.threadId
                targetThreadKeys += "thread:${target.threadId}"
            }
            if (normalizedFallback.isNotEmpty()) {
                targetFallbackLower += normalizedFallback.lowercase(Locale.ROOT)
                val normalizedKey = SenderAddressNormalizer.normalizeForGrouping(normalizedFallback)
                if (normalizedKey.isNotEmpty()) {
                    targetNormalizedFallbackKeys += normalizedKey
                }
            }
        }
        return MarkReadTargetIndex(
            threadKeys = targetThreadKeys,
            threadIds = targetThreadIds,
            fallbackLower = targetFallbackLower,
            normalizedFallbackKeys = targetNormalizedFallbackKeys,
        )
    }

    private fun patchCachedSummariesForMarkReadLocked(
        matchedThreadKeys: Set<String>,
        hasContactsPermission: Boolean,
    ): List<InboxThreadSummary>? {
        val existingSummaries = cachedSortedSummaries ?: return null
        val coversAllThreads =
            (existingSummaries.size + cachedQuarantinedThreadKeys.size) == threadAccumulators.size
        val contactsSafe = hasContactsPermission || cachedQuarantinedThreadKeys.isEmpty()
        if (!coversAllThreads || !contactsSafe) {
            return null
        }
        val updated =
            existingSummaries.map { summary ->
                patchSummaryForMarkRead(
                    summary = summary,
                    isMatched = summary.threadKey in matchedThreadKeys,
                    hasContactsPermission = hasContactsPermission,
                )
            }
        cachedSortedSummaries = updated
        for (summary in updated) {
            cachedSummariesByThreadKey[summary.threadKey] = summary
        }
        if (!hasContactsPermission) {
            cachedSnapshotMeta = cachedSnapshotMeta?.copy(hasContactsPermission = false)
        }
        return updated
    }

    private fun patchSummaryForMarkRead(
        summary: InboxThreadSummary,
        isMatched: Boolean,
        hasContactsPermission: Boolean,
    ): InboxThreadSummary {
        var patched = summary
        if (isMatched && patched.unreadCount != 0) {
            patched = patched.copy(unreadCount = 0)
        }
        if (!hasContactsPermission && (patched.displayTitle != patched.senderAddress || patched.contactPhotoUri != null)) {
            patched =
                patched.copy(
                    displayTitle = patched.senderAddress,
                    avatarInitials = computeAvatarInitials(patched.senderAddress),
                    contactPhotoUri = null,
                )
        }
        return patched
    }

    override suspend fun persistPendingUnreadUpdates() {
        val nowMs = System.currentTimeMillis()
        val updates =
            synchronized(threadCacheLock) {
                if (pendingPersistThreadKeys.isEmpty()) {
                    emptyList()
                } else {
                    val keys = pendingPersistThreadKeys.toList()
                    pendingPersistThreadKeys.clear()
                    keys.mapNotNull { key ->
                        threadAccumulators[key]?.let { acc -> key to acc.currentUnreadCount() }
                    }
                }
            }
        if (updates.isEmpty()) return
        withContext(ioDispatcher) {
            val dao = inboxThreadSummaryDaoLazy.get() ?: return@withContext
            runCatching {
                dao.updateUnreadCounts(
                    updates = updates,
                    updatedAtEpochMs = nowMs,
                )
            }
        }
    }

    override fun invalidateCache() {
        synchronized(threadCacheLock) {
            threadAccumulators.clear()
            draftByThreadKey.clear()
            trackedMessageIds.clear()
            clearClassificationCacheLocked()
            pendingPersistThreadKeys.clear()
            hydratedFromStore = false
            cachedSortedSummaries = null
            cachedSummariesByThreadKey.clear()
            cachedQuarantinedThreadKeys.clear()
            cachedSnapshotMeta = null
            accumulatorVersion += 1L
        }
        _draftsByThreadKey.value = emptyMap()
        cachedTriageByThreadKey = emptyMap()
        lastAppliedRulesToken = null
        lastVaultedMmsFilter = null
        activePassVaultedMmsFilter = VaultedMmsFilter.EMPTY
        watermarkStore.reset()
    }

    override suspend fun loadThreadsReadOnly(onBatchProgress: (processed: Int, total: Int) -> Unit): List<InboxThreadSummary> =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }

            val nowMs = clockMillisProvider()
            val effectivePageSize = batchSize.coerceAtLeast(1)
            val passHiddenFilters = loadPassHiddenFilters()
            val vaultedMmsFilter = passHiddenFilters.vaultedMmsFilter
            val previousVaultedMmsFilter = lastVaultedMmsFilter
            val vaultedFilterChanged = previousVaultedMmsFilter != null && previousVaultedMmsFilter != vaultedMmsFilter
            lastVaultedMmsFilter = vaultedMmsFilter
            activePassVaultedMmsFilter = vaultedMmsFilter
            val hydrationState = hydratePersistedSummariesIfNeeded()
            val dirtyThreadKeys =
                synchronized(threadCacheLock) {
                    val drained = HashSet(pendingPersistThreadKeys)
                    pendingPersistThreadKeys.clear()
                    drained
                }
            var processed = 0
            var estimatedTotal = 0
            var ingestedOrModifiedCount = 0
            var passbookFinalizeRequired = false
            val passResolvedContacts = HashMap<String, ContactSummary?>()

            suspend fun handleReadOnlyPage(
                page: List<RawProviderMessage>,
                observedTotal: Int,
                updateWatermark: (Long) -> Unit,
            ) {
                if (observedTotal > estimatedTotal) {
                    estimatedTotal = observedTotal
                }
                val pageOutcome =
                    processPage(
                        page = page,
                        ingestIntoStore = true,
                        evaluateWithPersistedRules = false,
                        nowMs = nowMs,
                        dirtyThreadKeys = dirtyThreadKeys,
                        passResolvedContacts = passResolvedContacts,
                    )
                ingestedOrModifiedCount += pageOutcome.ingestedCount
                if (pageOutcome.passbookEligibleOrUnknown) {
                    passbookFinalizeRequired = true
                }
                val maxRowId = page.maxOfOrNull { it.rowId } ?: 0L
                if (maxRowId > 0L) {
                    updateWatermark(maxRowId)
                }
                processed += page.size
                onBatchProgress(processed, maxOf(estimatedTotal, processed))
            }

            val smsCompleted =
                streamCursorPages(
                    startAfterId = watermarkStore.getLastSmsId(),
                    pageSize = effectivePageSize,
                    queryPage = ::querySmsPageSafely,
                ) { page, observedTotal ->
                    handleReadOnlyPage(page, observedTotal, watermarkStore::setLastSmsId)
                }
            if (!smsCompleted || !accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }

            val mmsCompleted =
                streamCursorPages(
                    startAfterId = watermarkStore.getLastMmsId(),
                    pageSize = effectivePageSize,
                    queryPage = { lastSeenId, pageSize -> queryMmsPageSafely(lastSeenId, pageSize) },
                ) { page, observedTotal ->
                    handleReadOnlyPage(page, observedTotal, watermarkStore::setLastMmsId)
                }
            if (!mmsCompleted || !accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }
            watermarkStore.markBaselineHydrationCompleted()

            val mmsRefreshOutcome =
                refreshPendingMmsStatusTransitions(
                    nowMs = nowMs,
                    dirtyThreadKeys = dirtyThreadKeys,
                    passResolvedContacts = passResolvedContacts,
                    vaultedMmsFilter = vaultedMmsFilter,
                )
            ingestedOrModifiedCount += mmsRefreshOutcome.ingestedCount
            if (mmsRefreshOutcome.passbookEligibleOrUnknown) {
                passbookFinalizeRequired = true
            }
            val smsRefreshOutcome =
                refreshPendingEditedSmsRows(
                    nowMs = nowMs,
                    dirtyThreadKeys = dirtyThreadKeys,
                    passResolvedContacts = passResolvedContacts,
                )
            ingestedOrModifiedCount += smsRefreshOutcome.ingestedCount
            if (smsRefreshOutcome.passbookEligibleOrUnknown) {
                passbookFinalizeRequired = true
            }
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }

            val deletionResult =
                batchIngestorLazy.get().reconcileDeletedTelephonyIdsDetailed(
                    pageSize = effectivePageSize,
                    findPresentIds = { chunk -> queryPresentTelephonyIds(chunk) },
                )
            val prunedCount = deletionResult.prunedCount
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }

            var didFullRebuildForDeletion = false
            val removedThreadKeys = LinkedHashSet<String>()
            if (prunedCount > 0) {
                val targetedRefreshed =
                    refreshAffectedThreadsOnDeletion(
                        prunedCount = prunedCount,
                        prunedIds = deletionResult.prunedIds,
                        nowMs = nowMs,
                        dirtyThreadKeys = dirtyThreadKeys,
                        removedThreadKeys = removedThreadKeys,
                        passResolvedContacts = passResolvedContacts,
                        vaultedMmsFilter = vaultedMmsFilter,
                    )
                if (!targetedRefreshed) {
                    rebuildThreadAccumulatorsFromProvider(
                        pageSize = effectivePageSize,
                        nowMs = nowMs,
                        passResolvedContacts = passResolvedContacts,
                        vaultedMmsFilter = vaultedMmsFilter,
                    )
                    didFullRebuildForDeletion = true
                }
                if (!accessGuard.canReadHistoricalTelephony()) {
                    return@withContext emptyList()
                }
            }
            if (vaultedFilterChanged && previousVaultedMmsFilter != null && !didFullRebuildForDeletion) {
                val targetedRefreshed =
                    refreshAffectedThreadsOnVaultedFilterChange(
                        previousFilter = previousVaultedMmsFilter,
                        currentFilter = vaultedMmsFilter,
                        nowMs = nowMs,
                        dirtyThreadKeys = dirtyThreadKeys,
                        removedThreadKeys = removedThreadKeys,
                        passResolvedContacts = passResolvedContacts,
                    )
                if (!targetedRefreshed) {
                    rebuildThreadAccumulatorsFromProvider(
                        pageSize = effectivePageSize,
                        nowMs = nowMs,
                        passResolvedContacts = passResolvedContacts,
                        vaultedMmsFilter = vaultedMmsFilter,
                    )
                    didFullRebuildForDeletion = true
                }
                if (!accessGuard.canReadHistoricalTelephony()) {
                    return@withContext emptyList()
                }
            }

            val rulesReconciled =
                reconcileRulesOnThreadsIfNeeded(
                    wasFullScan = hydrationState.wasFullScan,
                    didFullRebuildForDeletion = didFullRebuildForDeletion,
                    hydratedFromDb = hydrationState.hydratedFromDb,
                    maxPersistedUpdatedAtMs = hydrationState.maxPersistedUpdatedAtMs,
                    pageSize = effectivePageSize,
                    nowMs = nowMs,
                    dirtyThreadKeys = dirtyThreadKeys,
                )

            val shouldFinalizePassbook =
                prunedCount > 0 ||
                    (hydrationState.wasFullScan && ingestedOrModifiedCount > 0) ||
                    (ingestedOrModifiedCount > 0 && passbookFinalizeRequired)
            if (shouldFinalizePassbook) {
                batchIngestorLazy.get().finalizePassbookSnapshot()
            }

            val unreadAndDraftResult =
                refreshUnreadAndDraftsFromProvider(
                    dirtyThreadKeys = dirtyThreadKeys,
                    hiddenDraftFilter = passHiddenFilters.hiddenDraftFilter,
                )
            _draftsByThreadKey.value = synchronized(threadCacheLock) { draftByThreadKey.toMap() }
            dirtyThreadKeys.addAll(unreadAndDraftResult.unreadChangedKeys)

            persistThreadSummaries(
                replaceAll = hydrationState.wasFullScan || didFullRebuildForDeletion || unreadAndDraftResult.removedDraftOnlyThreads,
                dirtyThreadKeys = dirtyThreadKeys,
                removedThreadKeys = removedThreadKeys,
                nowMs = nowMs,
            )

            runCatching {
                unknownSenderQuarantineRemediatorLazy.get()?.remediateIfNeeded(nowEpochMillis = nowMs)
            }

            val triageByThreadKey =
                runCatching {
                    threadTriageStateDaoLazy
                        .get()
                        ?.getAll()
                        ?.associateBy { it.threadKey }
                        .orEmpty()
                }.getOrDefault(emptyMap())
            cachedTriageByThreadKey = triageByThreadKey

            val notificationPreferencesByThreadKey =
                runCatching {
                    conversationNotificationPreferenceDaoLazy
                        .get()
                        ?.getAll()
                        ?.associateBy { it.threadKey }
                        .orEmpty()
                }.getOrDefault(emptyMap())
            cachedNotificationPreferencesByThreadKey = notificationPreferencesByThreadKey

            val quarantineUnknownSendersMode =
                runCatching { preferenceReader.getQuarantineUnknownSendersModeSuspend() }
                    .getOrDefault(UnknownSenderQuarantineMode.OFF)
            val quarantineEnabled = quarantineUnknownSendersMode.isEnabled
            val restoredOverrideMessageIds =
                if (quarantineEnabled) {
                    runCatching {
                        singleMessageOverrideDaoLazy
                            .get()
                            ?.getNonSpamMessageIds()
                            ?.toSet()
                            .orEmpty()
                    }.getOrDefault(emptySet())
                } else {
                    emptySet()
                }
            val trustedSenders =
                if (quarantineEnabled) {
                    runCatching {
                        trustedSenderDaoLazy
                            .get()
                            ?.getAll()
                            ?.mapNotNull { it.normalizedAddress.takeIf(String::isNotBlank) }
                            ?.toSet()
                            .orEmpty()
                    }.getOrDefault(emptySet())
                } else {
                    emptySet()
                }
            cachedQuarantineUnknownSendersMode = quarantineUnknownSendersMode
            cachedRestoredOverrideMessageIds = restoredOverrideMessageIds
            cachedTrustedSenders = trustedSenders

            snapshotSortedThreads(
                nowMs = nowMs,
                triageByThreadKey = triageByThreadKey,
                notificationPreferencesByThreadKey = notificationPreferencesByThreadKey,
                passResolvedContacts = passResolvedContacts,
                dirtyThreadKeys = dirtyThreadKeys,
                forceFullRebuild = hydrationState.wasFullScan || didFullRebuildForDeletion || rulesReconciled,
                quarantineUnknownSendersMode = quarantineUnknownSendersMode,
                restoredOverrideMessageIds = restoredOverrideMessageIds,
                trustedSenders = trustedSenders,
                vaultedMmsFilter = vaultedMmsFilter,
            )
        }

    private data class HydrationState(
        val wasFullScan: Boolean,
        val hydratedFromDb: Boolean,
        val maxPersistedUpdatedAtMs: Long,
    )

    private suspend fun hydratePersistedSummariesIfNeeded(): HydrationState {
        val dao = inboxThreadSummaryDaoLazy.get()
        val hasWatermark = watermarkStore.getLastSmsId() > 0L || watermarkStore.getLastMmsId() > 0L
        if (dao == null) {
            return HydrationState(wasFullScan = !hasWatermark, hydratedFromDb = false, maxPersistedUpdatedAtMs = 0L)
        }
        val alreadyHydrated = synchronized(threadCacheLock) { hydratedFromStore }
        if (alreadyHydrated) {
            return HydrationState(wasFullScan = !hasWatermark, hydratedFromDb = false, maxPersistedUpdatedAtMs = 0L)
        }
        if (!hasWatermark) {
            synchronized(threadCacheLock) { hydratedFromStore = true }
            return HydrationState(wasFullScan = true, hydratedFromDb = false, maxPersistedUpdatedAtMs = 0L)
        }
        val persisted =
            runCatching { dao.getAll() }.getOrNull()
                ?: return HydrationState(wasFullScan = false, hydratedFromDb = false, maxPersistedUpdatedAtMs = 0L)
        if (persisted.isEmpty()) {
            // Upgraded installation with non-zero watermarks and no persisted thread summaries yet:
            // reset watermarks once so bounded paginated backfill populates SQLCipher.
            watermarkStore.reset()
            synchronized(threadCacheLock) { hydratedFromStore = true }
            return HydrationState(wasFullScan = true, hydratedFromDb = false, maxPersistedUpdatedAtMs = 0L)
        }
        val maxUpdatedAt = persisted.maxOf { it.updatedAtEpochMs }
        synchronized(threadCacheLock) {
            for (entity in persisted) {
                val acc =
                    threadAccumulators.getOrPut(entity.threadKey) {
                        ThreadAccumulator(threadKey = entity.threadKey)
                    }
                acc.restoreFromEntity(entity)
                acc.latestMessageSnapshot()?.let { latest ->
                    if (latest.rowId > 0L) {
                        messageThreadKeyById[latest.stableSmsId] = entity.threadKey
                    }
                }
            }
            hydratedFromStore = true
            accumulatorVersion += 1L
        }
        return HydrationState(
            wasFullScan = false,
            hydratedFromDb = true,
            maxPersistedUpdatedAtMs = maxUpdatedAt,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun reconcileRulesOnThreadsIfNeeded(
        wasFullScan: Boolean,
        didFullRebuildForDeletion: Boolean,
        hydratedFromDb: Boolean,
        maxPersistedUpdatedAtMs: Long,
        pageSize: Int,
        nowMs: Long,
        dirtyThreadKeys: MutableSet<String>,
    ): Boolean {
        val currentToken = runCatching { batchIngestorLazy.get().getRulesRevisionToken() }.getOrNull()
        val previousToken = lastAppliedRulesToken
        val rulesChangedInProcess = previousToken != null && currentToken != previousToken
        val rulesNewerThanPersisted =
            hydratedFromDb && rulesTokenNewerThan(currentToken, maxPersistedUpdatedAtMs)
        val shouldReconcile = rulesChangedInProcess || rulesNewerThanPersisted
        var reconciled = false
        if (!wasFullScan && !didFullRebuildForDeletion && shouldReconcile) {
            reEvaluateThreadSnapshotsWithPersistedRules(pageSize, nowMs, dirtyThreadKeys)
            reconciled = true
        }
        if (currentToken != null) {
            lastAppliedRulesToken = currentToken
        }
        return reconciled
    }

    private suspend fun reEvaluateThreadSnapshotsWithPersistedRules(
        pageSize: Int,
        nowMs: Long,
        dirtyThreadKeys: MutableSet<String>,
    ) {
        val threadSnapshots =
            synchronized(threadCacheLock) {
                clearClassificationCacheLocked()
                threadAccumulators.entries.mapNotNull { (key, acc) ->
                    acc.latestMessageSnapshot()?.let { key to it }
                }
            }
        for (chunk in threadSnapshots.chunked(pageSize.coerceAtLeast(1))) {
            val ingestedChunk = chunk.map { (_, msg) -> toIngestedMessage(msg, nowMs) }
            val decisions = batchIngestorLazy.get().evaluateBatchWithPersistedRules(ingestedChunk)
            if (decisions.isEmpty()) continue
            applyReEvaluatedDecisions(chunk, decisions, dirtyThreadKeys)
        }
    }

    private fun applyReEvaluatedDecisions(
        chunk: List<Pair<String, RawProviderMessage>>,
        decisions: Map<String, ClassificationDecision>,
        dirtyThreadKeys: MutableSet<String>,
    ) {
        synchronized(threadCacheLock) {
            for ((threadKey, msg) in chunk) {
                val decision = decisions[msg.stableSmsId] ?: continue
                val acc = threadAccumulators[threadKey] ?: continue
                acc.updateLatestDecision(decision)
                putClassificationCacheEntryLocked(msg.cacheKey, decision)
                dirtyThreadKeys += threadKey
            }
            accumulatorVersion += 1L
        }
    }

    private suspend fun persistThreadSummaries(
        replaceAll: Boolean,
        dirtyThreadKeys: Set<String>,
        removedThreadKeys: Set<String> = emptySet(),
        nowMs: Long,
    ) {
        val dao = inboxThreadSummaryDaoLazy.get() ?: return
        if (replaceAll) {
            val allEntities =
                synchronized(threadCacheLock) {
                    threadAccumulators.values.mapNotNull { it.toEntity(nowMs) }
                }
            runCatching { dao.replaceAll(allEntities) }
            return
        }
        val (keysToDelete, dirtyEntities) =
            synchronized(threadCacheLock) {
                val deleteKeys =
                    removedThreadKeys.filter { key -> !threadAccumulators.containsKey(key) }
                val upsertEntities =
                    dirtyThreadKeys.mapNotNull { key -> threadAccumulators[key]?.toEntity(nowMs) }
                deleteKeys to upsertEntities
            }
        if (keysToDelete.isNotEmpty()) {
            runCatching { dao.deleteByThreadKeysInChunks(keysToDelete) }
        }
        if (dirtyEntities.isNotEmpty()) {
            runCatching { dao.upsertInChunks(dirtyEntities) }
        }
    }

    private data class PageProcessOutcome(
        val ingestedCount: Int = 0,
        val passbookEligibleOrUnknown: Boolean = false,
    )

    @Suppress("CyclomaticComplexMethod")
    private suspend fun processPage(
        page: List<RawProviderMessage>,
        ingestIntoStore: Boolean,
        evaluateWithPersistedRules: Boolean,
        nowMs: Long,
        dirtyThreadKeys: MutableSet<String>? = null,
        passResolvedContacts: MutableMap<String, ContactSummary?>? = null,
    ): PageProcessOutcome {
        if (page.isEmpty()) return PageProcessOutcome()
        val draftMessages = page.filter { it.isDraft }
        val regularMessages = if (draftMessages.isEmpty()) page else page.filterNot { it.isDraft }
        if (draftMessages.isNotEmpty()) {
            recordDraftMessages(draftMessages, dirtyThreadKeys)
        }
        if (regularMessages.isEmpty()) {
            return PageProcessOutcome()
        }

        val cachedDecisions = HashMap<String, ClassificationDecision>(regularMessages.size)
        val uncachedMessages = ArrayList<RawProviderMessage>()
        partitionCachedClassifications(regularMessages, cachedDecisions, uncachedMessages)

        val uncachedIngested = uncachedMessages.map { msg -> toIngestedMessage(msg, nowMs) }
        val persistedDecisions =
            when {
                ingestIntoStore && uncachedIngested.isNotEmpty() ->
                    batchIngestorLazy.get().ingestBatch(uncachedIngested)
                evaluateWithPersistedRules && uncachedIngested.isNotEmpty() ->
                    batchIngestorLazy.get().evaluateBatchWithPersistedRules(uncachedIngested)
                else -> emptyMap()
            }

        val pageDecisions = HashMap<String, ClassificationDecision>(regularMessages.size)
        pageDecisions.putAll(cachedDecisions)
        val newCacheEntries =
            resolveUncachedDecisions(
                uncachedMessages = uncachedMessages,
                uncachedIngested = uncachedIngested,
                persistedDecisions = persistedDecisions,
                pageDecisions = pageDecisions,
                passResolvedContacts = passResolvedContacts,
            )

        mergePageIntoAccumulators(regularMessages, pageDecisions, newCacheEntries)
        if (dirtyThreadKeys != null) {
            for (msg in regularMessages) {
                dirtyThreadKeys += msg.groupingKey
            }
        }
        val passbookEligibleOrUnknown =
            uncachedMessages.isNotEmpty() &&
                (
                    persistedDecisions.isEmpty() ||
                        persistedDecisions.values.any { decision ->
                            decision.passbookEligible || decision.category == SmsCategory.TRANSACTIONS
                        }
                )
        return PageProcessOutcome(
            ingestedCount = uncachedMessages.size,
            passbookEligibleOrUnknown = passbookEligibleOrUnknown,
        )
    }

    private fun recordDraftMessages(
        draftMessages: List<RawProviderMessage>,
        dirtyThreadKeys: MutableSet<String>?,
    ) {
        synchronized(threadCacheLock) {
            for (draft in draftMessages) {
                val threadKey = draft.groupingKey
                val existingDraft = draftByThreadKey[threadKey]
                if (existingDraft == null || draft.timestampEpochMs >= existingDraft.timestampEpochMs) {
                    draftByThreadKey[threadKey] =
                        ThreadDraftSummary(
                            threadKey = threadKey,
                            threadId = draft.threadId.takeIf { it > 0L },
                            senderAddress = draft.sender,
                            draftBody = draft.snippet,
                            timestampEpochMs = draft.timestampEpochMs,
                            draftRowId = draft.rowId,
                        )
                }
                if (!threadAccumulators.containsKey(threadKey)) {
                    val acc = ThreadAccumulator(threadKey = threadKey)
                    acc.merge(draft, decision = null)
                    threadAccumulators[threadKey] = acc
                    dirtyThreadKeys?.add(threadKey)
                }
            }
            accumulatorVersion += 1L
        }
    }

    private fun partitionCachedClassifications(
        page: List<RawProviderMessage>,
        cachedDecisions: MutableMap<String, ClassificationDecision>,
        uncachedMessages: MutableList<RawProviderMessage>,
    ) {
        synchronized(threadCacheLock) {
            for (msg in page) {
                trackedMessageIds += msg.stableSmsId
                val cached = classificationCache[msg.cacheKey]
                if (cached != null) {
                    cachedDecisions[msg.stableSmsId] = cached
                } else {
                    uncachedMessages += msg
                }
            }
        }
    }

    private fun toIngestedMessage(
        msg: RawProviderMessage,
        nowMs: Long,
    ): IngestedTelephonyMessage =
        IngestedTelephonyMessage(
            smsId = msg.stableSmsId,
            threadId = msg.threadId,
            senderAddress = msg.sender.ifBlank { "Unknown sender" },
            body = msg.snippet,
            timestampEpochMs = msg.timestampEpochMs,
            formattedTime = formatRelativeThreadTime(msg.timestampEpochMs, nowMs),
            simSlot = if (msg.subId >= 0) msg.subId else 0,
            isMms = msg.isMms,
        )

    private suspend fun resolveUncachedDecisions(
        uncachedMessages: List<RawProviderMessage>,
        uncachedIngested: List<IngestedTelephonyMessage>,
        persistedDecisions: Map<String, ClassificationDecision>,
        pageDecisions: MutableMap<String, ClassificationDecision>,
        passResolvedContacts: MutableMap<String, ContactSummary?>? = null,
    ): List<Pair<MessageCacheKey, ClassificationDecision>> {
        if (uncachedMessages.isEmpty()) return emptyList()
        val sendersToResolve =
            uncachedIngested
                .filter { item -> !persistedDecisions.containsKey(item.smsId) }
                .map { it.senderAddress }
                .distinct()
        val activeKeywordRules = loadActiveKeywordRules(sendersToResolve.isNotEmpty())
        val missingSenders =
            if (passResolvedContacts == null) {
                sendersToResolve
            } else {
                sendersToResolve.filterNot { passResolvedContacts.containsKey(it) }
            }
        val newlyResolvedContacts =
            if (missingSenders.isNotEmpty()) {
                runCatching { contactsResolver.lookupBatchByPhoneNumbers(missingSenders) }
                    .getOrDefault(emptyMap())
            } else {
                emptyMap()
            }
        if (passResolvedContacts != null && newlyResolvedContacts.isNotEmpty()) {
            passResolvedContacts.putAll(newlyResolvedContacts)
        }
        val fallbackInputs =
            buildFallbackSmsInputs(
                uncachedIngested = uncachedIngested,
                persistedDecisions = persistedDecisions,
                passResolvedContacts = passResolvedContacts,
                newlyResolvedContacts = newlyResolvedContacts,
            )
        val fallbackDecisions =
            if (fallbackInputs.isNotEmpty()) {
                scorer.classifyBatch(
                    messages = fallbackInputs,
                    includeTemplateHash = false,
                    keywordRules = activeKeywordRules,
                )
            } else {
                emptyList()
            }
        val newCacheEntries = ArrayList<Pair<MessageCacheKey, ClassificationDecision>>(uncachedMessages.size)
        var fallbackIndex = 0
        for (index in uncachedMessages.indices) {
            val msg = uncachedMessages[index]
            val item = uncachedIngested[index]
            val decision = persistedDecisions[item.smsId] ?: fallbackDecisions[fallbackIndex++]
            pageDecisions[item.smsId] = decision
            newCacheEntries += msg.cacheKey to decision
        }
        return newCacheEntries
    }

    private fun buildFallbackSmsInputs(
        uncachedIngested: List<IngestedTelephonyMessage>,
        persistedDecisions: Map<String, ClassificationDecision>,
        passResolvedContacts: Map<String, ContactSummary?>?,
        newlyResolvedContacts: Map<String, ContactSummary?>,
    ): List<IncomingSms> {
        val fallbackInputs = ArrayList<IncomingSms>()
        for (item in uncachedIngested) {
            if (persistedDecisions[item.smsId] != null) continue
            val resolvedContact =
                if (passResolvedContacts != null) {
                    passResolvedContacts[item.senderAddress]
                } else {
                    newlyResolvedContacts[item.senderAddress]
                }
            fallbackInputs +=
                IncomingSms(
                    messageId = item.smsId,
                    sender = item.senderAddress,
                    body = item.body,
                    timestampEpochMs = item.timestampEpochMs,
                    formattedTime = item.formattedTime,
                    isSavedContact = resolvedContact != null,
                )
        }
        return fallbackInputs
    }

    private suspend fun loadActiveKeywordRules(hasUnclassifiedSenders: Boolean): List<KeywordRuleMatchSpec> {
        if (!hasUnclassifiedSenders || !DirectBootGuard.isUserUnlocked(context)) {
            return emptyList()
        }
        return runCatching {
            keywordSortingRuleDaoLazy
                .get()
                ?.getEnabledSnapshot()
                ?.map { it.toMatchSpec() }
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun mergePageIntoAccumulators(
        page: List<RawProviderMessage>,
        pageDecisions: Map<String, ClassificationDecision>,
        newCacheEntries: List<Pair<MessageCacheKey, ClassificationDecision>>,
    ) {
        synchronized(threadCacheLock) {
            for ((key, decision) in newCacheEntries) {
                putClassificationCacheEntryLocked(key, decision)
            }
            for (msg in page) {
                trackedMessageIds += msg.stableSmsId
                messageThreadKeyById[msg.stableSmsId] = msg.groupingKey
                val decision = pageDecisions[msg.stableSmsId]
                val acc =
                    threadAccumulators.getOrPut(msg.groupingKey) {
                        ThreadAccumulator(threadKey = msg.groupingKey)
                    }
                acc.merge(msg, decision)
            }
            accumulatorVersion += 1L
        }
    }

    @Suppress("LongParameterList")
    private suspend fun refreshAffectedThreadsOnDeletion(
        prunedCount: Int,
        prunedIds: Set<String>,
        nowMs: Long,
        dirtyThreadKeys: MutableSet<String>,
        removedThreadKeys: MutableSet<String>,
        passResolvedContacts: MutableMap<String, ContactSummary?>,
        vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ): Boolean {
        if (prunedCount > BULK_DELETION_REBUILD_THRESHOLD || prunedIds.isEmpty()) {
            return false
        }
        val affectedThreads = resolveAffectedThreadsForDeletion(prunedIds) ?: return false
        val distinctThreadIds = affectedThreads.values.distinct()
        if (!accessGuard.canReadHistoricalTelephony()) {
            return false
        }
        val smsByThreadId = querySmsForThreadsSafely(distinctThreadIds) ?: return false
        if (!accessGuard.canReadHistoricalTelephony()) {
            return false
        }
        val mmsByThreadId = queryMmsForThreadsSafely(distinctThreadIds, vaultedMmsFilter) ?: return false
        val requeriedByThreadKey =
            affectedThreads.mapValuesTo(LinkedHashMap(affectedThreads.size)) { (_, threadId) ->
                smsByThreadId[threadId].orEmpty() + mmsByThreadId[threadId].orEmpty()
            }

        synchronized(threadCacheLock) {
            for (prunedId in prunedIds) {
                trackedMessageIds.remove(prunedId)
                messageThreadKeyById.remove(prunedId)
                removeClassificationCacheEntriesLocked(prunedId)
            }
            for (threadKey in affectedThreads.keys) {
                threadAccumulators.remove(threadKey)
                draftByThreadKey.remove(threadKey)
            }
            accumulatorVersion += 1L
        }

        for ((threadKey, messages) in requeriedByThreadKey) {
            val regularMessages = messages.filterNot { it.isDraft }
            if (regularMessages.isEmpty()) {
                val draftMessages = messages.filter { it.isDraft }
                if (draftMessages.isNotEmpty()) {
                    recordDraftMessages(draftMessages, dirtyThreadKeys)
                }
                removedThreadKeys += threadKey
                dirtyThreadKeys += threadKey
            } else {
                processPage(
                    page = messages,
                    ingestIntoStore = false,
                    evaluateWithPersistedRules = true,
                    nowMs = nowMs,
                    dirtyThreadKeys = dirtyThreadKeys,
                    passResolvedContacts = passResolvedContacts,
                )
                dirtyThreadKeys += threadKey
            }
        }
        return true
    }

    @Suppress("LongParameterList")
    private suspend fun refreshAffectedThreadsOnVaultedFilterChange(
        previousFilter: VaultedMmsFilter,
        currentFilter: VaultedMmsFilter,
        nowMs: Long,
        dirtyThreadKeys: MutableSet<String>,
        removedThreadKeys: MutableSet<String>,
        passResolvedContacts: MutableMap<String, ContactSummary?>,
    ): Boolean {
        val hasNewlyVaultedEntries =
            (currentFilter.vaultedThreadIds - previousFilter.vaultedThreadIds).isNotEmpty() ||
                (currentFilter.vaultedNormalizedAddresses - previousFilter.vaultedNormalizedAddresses).isNotEmpty()
        val removedThreadIds =
            (previousFilter.vaultedThreadIds - currentFilter.vaultedThreadIds)
                .filter { it > 0L }
        val removedNormalizedAddresses =
            previousFilter.vaultedNormalizedAddresses - currentFilter.vaultedNormalizedAddresses

        if (removedNormalizedAddresses.isNotEmpty() && removedThreadIds.isEmpty()) {
            return false
        }
        if (removedThreadIds.size > BULK_DELETION_REBUILD_THRESHOLD) {
            return false
        }

        val smsByThreadId: Map<Long, List<RawProviderMessage>>
        val mmsByThreadId: Map<Long, List<RawProviderMessage>>
        if (removedThreadIds.isNotEmpty()) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return false
            }
            smsByThreadId = querySmsForThreadsSafely(removedThreadIds) ?: return false
            if (!accessGuard.canReadHistoricalTelephony()) {
                return false
            }
            mmsByThreadId = queryMmsForThreadsSafely(removedThreadIds, currentFilter) ?: return false
        } else {
            smsByThreadId = emptyMap()
            mmsByThreadId = emptyMap()
        }

        evictVaultedAndStaleThreadsLocked(
            currentFilter = currentFilter,
            hasNewlyVaultedEntries = hasNewlyVaultedEntries,
            removedThreadIds = removedThreadIds,
            dirtyThreadKeys = dirtyThreadKeys,
            removedThreadKeys = removedThreadKeys,
        )

        if (removedThreadIds.isNotEmpty()) {
            reingestUnvaultedThreads(
                removedThreadIds = removedThreadIds,
                smsByThreadId = smsByThreadId,
                mmsByThreadId = mmsByThreadId,
                currentFilter = currentFilter,
                nowMs = nowMs,
                dirtyThreadKeys = dirtyThreadKeys,
                removedThreadKeys = removedThreadKeys,
                passResolvedContacts = passResolvedContacts,
            )
        }
        return true
    }

    @Suppress("LongParameterList")
    private suspend fun reingestUnvaultedThreads(
        removedThreadIds: List<Long>,
        smsByThreadId: Map<Long, List<RawProviderMessage>>,
        mmsByThreadId: Map<Long, List<RawProviderMessage>>,
        currentFilter: VaultedMmsFilter,
        nowMs: Long,
        dirtyThreadKeys: MutableSet<String>,
        removedThreadKeys: MutableSet<String>,
        passResolvedContacts: MutableMap<String, ContactSummary?>,
    ) {
        val unvaultedMessages = ArrayList<RawProviderMessage>()
        for (threadId in removedThreadIds) {
            val threadKey = "thread:$threadId"
            val threadMessages =
                filterVaultedMmsMessages(
                    messages = smsByThreadId[threadId].orEmpty() + mmsByThreadId[threadId].orEmpty(),
                    vaultedMmsFilter = currentFilter,
                )
            if (threadMessages.isEmpty()) {
                removedThreadKeys += threadKey
                dirtyThreadKeys += threadKey
            } else {
                unvaultedMessages += threadMessages
                dirtyThreadKeys += threadKey
            }
        }
        if (unvaultedMessages.isNotEmpty()) {
            processPage(
                page = unvaultedMessages,
                ingestIntoStore = false,
                evaluateWithPersistedRules = true,
                nowMs = nowMs,
                dirtyThreadKeys = dirtyThreadKeys,
                passResolvedContacts = passResolvedContacts,
            )
        }
    }

    private fun evictVaultedAndStaleThreadsLocked(
        currentFilter: VaultedMmsFilter,
        hasNewlyVaultedEntries: Boolean,
        removedThreadIds: List<Long>,
        dirtyThreadKeys: MutableSet<String>,
        removedThreadKeys: MutableSet<String>,
    ) {
        val evictedKeys = HashSet<String>()
        val newlyVaultedKeys = HashSet<String>()
        synchronized(threadCacheLock) {
            if (hasNewlyVaultedEntries && !currentFilter.isEmpty) {
                collectVaultedCacheKeysLocked(currentFilter, newlyVaultedKeys)
                evictedKeys.addAll(newlyVaultedKeys)
            }
            for (threadId in removedThreadIds) {
                val threadKey = "thread:$threadId"
                if (threadAccumulators.containsKey(threadKey) || draftByThreadKey.containsKey(threadKey)) {
                    evictedKeys += threadKey
                }
            }
            if (evictedKeys.isNotEmpty()) {
                for (threadKey in evictedKeys) {
                    val removedAcc = threadAccumulators.remove(threadKey)
                    removedAcc?.latestMessageSnapshot()?.stableSmsId?.let(trackedMessageIds::remove)
                    draftByThreadKey.remove(threadKey)
                }
                val messageIterator = messageThreadKeyById.entries.iterator()
                while (messageIterator.hasNext()) {
                    val entry = messageIterator.next()
                    if (entry.value in evictedKeys) {
                        trackedMessageIds.remove(entry.key)
                        messageIterator.remove()
                    }
                }
                accumulatorVersion += 1L
            }
        }
        if (newlyVaultedKeys.isNotEmpty()) {
            removedThreadKeys.addAll(newlyVaultedKeys)
            dirtyThreadKeys.addAll(newlyVaultedKeys)
        }
    }

    private fun collectVaultedCacheKeysLocked(
        currentFilter: VaultedMmsFilter,
        target: MutableSet<String>,
    ) {
        for ((threadKey, acc) in threadAccumulators) {
            val latest = acc.latestMessageSnapshot()
            val threadId = latest?.threadId ?: threadKey.removePrefix("thread:").toLongOrNull() ?: 0L
            val address =
                latest?.sender
                    ?: threadKey.removePrefix("sender:").takeIf { threadKey.startsWith("sender:") }.orEmpty()
            if (currentFilter.isVaulted(threadId = threadId, address = address)) {
                target += threadKey
            }
        }
        for ((threadKey, draft) in draftByThreadKey) {
            val threadId = draft.threadId ?: threadKey.removePrefix("thread:").toLongOrNull() ?: 0L
            if (currentFilter.isVaulted(threadId = threadId, address = draft.senderAddress)) {
                target += threadKey
            }
        }
    }

    private fun putClassificationCacheEntryLocked(
        key: MessageCacheKey,
        decision: ClassificationDecision,
    ) {
        classificationCache[key] = decision
        classificationCacheKeysByMessageId
            .getOrPut(key.stableSmsId) { HashSet(2) }
            .add(key)
    }

    private fun removeClassificationCacheEntriesLocked(stableSmsId: String) {
        val keys = classificationCacheKeysByMessageId.remove(stableSmsId) ?: return
        for (key in keys) {
            classificationCache.remove(key)
        }
    }

    private fun clearClassificationCacheLocked() {
        classificationCache.clear()
        classificationCacheKeysByMessageId.clear()
    }

    private fun resolveAffectedThreadsForDeletion(prunedIds: Set<String>): Map<String, Long>? =
        synchronized(threadCacheLock) {
            val resolvedKeyByPrunedId = HashMap<String, String>(prunedIds.size)
            var unresolvedIds: MutableSet<String>? = null
            for (prunedId in prunedIds) {
                val indexedKey = messageThreadKeyById[prunedId]
                if (indexedKey != null) {
                    resolvedKeyByPrunedId[prunedId] = indexedKey
                } else {
                    if (unresolvedIds == null) {
                        unresolvedIds = HashSet()
                    }
                    unresolvedIds.add(prunedId)
                }
            }
            if (unresolvedIds != null && !resolveMissingThreadKeysFromAccumulatorsLocked(unresolvedIds, resolvedKeyByPrunedId)) {
                return null
            }
            val affected = LinkedHashMap<String, Long>(prunedIds.size)
            for (prunedId in prunedIds) {
                val resolvedKey = resolvedKeyByPrunedId[prunedId] ?: return null
                val threadId = resolveThreadIdForDeletionLocked(resolvedKey)
                if (threadId <= 0L) {
                    return null
                }
                affected[resolvedKey] = threadId
            }
            affected
        }

    private fun resolveMissingThreadKeysFromAccumulatorsLocked(
        unresolvedIds: MutableSet<String>,
        resolvedKeyByPrunedId: MutableMap<String, String>,
    ): Boolean {
        for ((threadKey, acc) in threadAccumulators) {
            val latestId = acc.latestMessageSnapshot()?.stableSmsId ?: continue
            if (unresolvedIds.remove(latestId)) {
                resolvedKeyByPrunedId[latestId] = threadKey
                if (unresolvedIds.isEmpty()) {
                    return true
                }
            }
        }
        return unresolvedIds.isEmpty()
    }

    private fun resolveThreadIdForDeletionLocked(resolvedKey: String): Long =
        threadAccumulators[resolvedKey]?.latestMessageSnapshot()?.threadId
            ?: resolvedKey.removePrefix("thread:").toLongOrNull()
            ?: 0L

    private fun querySmsForThreadsSafely(threadIds: Collection<Long>): Map<Long, List<RawProviderMessage>>? {
        if (threadIds.isEmpty()) return emptyMap()
        val distinctThreadIds = threadIds.distinct()
        val messagesByThreadId = LinkedHashMap<Long, MutableList<RawProviderMessage>>(distinctThreadIds.size)
        return try {
            for (chunk in distinctThreadIds.chunked(MAX_IN_CLAUSE_CHUNK_SIZE)) {
                querySmsThreadChunkInto(chunk, messagesByThreadId)
            }
            messagesByThreadId
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun querySmsThreadChunkInto(
        chunk: List<Long>,
        target: MutableMap<Long, MutableList<RawProviderMessage>>,
    ) {
        val chunkSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()
        val cursor =
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_PROJECTION,
                "${Telephony.Sms.THREAD_ID} IN ($placeholders)",
                selectionArgs,
                "${Telephony.Sms._ID} ASC",
            ) ?: return
        cursor.use { c ->
            while (c.moveToNext()) {
                val msg = readThreadSmsRowOrNull(c, chunkSet) ?: continue
                target.getOrPut(msg.threadId) { ArrayList() } += msg
            }
        }
    }

    private fun readThreadSmsRowOrNull(
        cursor: Cursor,
        allowedThreadIds: Set<Long>,
    ): RawProviderMessage? {
        val rowThreadId = cursor.getLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
        if (rowThreadId !in allowedThreadIds) return null
        val rowId = cursor.getLongOrDefault(Telephony.Sms._ID, 0L)
        return parseSmsCursorRow(cursor = cursor, rowId = rowId, threadId = rowThreadId)
    }

    private fun queryMmsForThreadsSafely(
        threadIds: Collection<Long>,
        vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ): Map<Long, List<RawProviderMessage>>? {
        if (threadIds.isEmpty()) return emptyMap()
        val distinctThreadIds = threadIds.distinct().filterNot { vaultedMmsFilter.isVaultedThread(it) }
        if (distinctThreadIds.isEmpty()) return emptyMap()
        val messagesByThreadId = LinkedHashMap<Long, MutableList<RawProviderMessage>>(distinctThreadIds.size)
        return try {
            for (chunk in distinctThreadIds.chunked(MAX_IN_CLAUSE_CHUNK_SIZE)) {
                queryMmsThreadChunkInto(chunk, messagesByThreadId, vaultedMmsFilter)
            }
            messagesByThreadId
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun queryMmsThreadChunkInto(
        chunk: List<Long>,
        target: MutableMap<Long, MutableList<RawProviderMessage>>,
        vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ) {
        val chunkSet = chunk.filterNot { vaultedMmsFilter.isVaultedThread(it) }.toHashSet()
        if (chunkSet.isEmpty()) return
        val allowedChunk = chunk.filter { it in chunkSet }
        val placeholders = allowedChunk.joinToString(",") { "?" }
        val selectionArgs = allowedChunk.map { it.toString() }.toTypedArray()
        val cursor =
            context.contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                MMS_PROJECTION,
                "${Telephony.Mms.THREAD_ID} IN ($placeholders)",
                selectionArgs,
                "${BaseColumns._ID} ASC",
            ) ?: return
        val headers =
            cursor.use { c ->
                val list = ArrayList<RawMmsHeader>(c.count.coerceAtLeast(0))
                while (c.moveToNext()) {
                    val header = readThreadMmsHeaderOrNull(c, chunkSet, vaultedMmsFilter) ?: continue
                    list += header
                }
                list
            }
        if (headers.isEmpty()) return
        for (msg in filterVaultedMmsMessages(hydrateMmsHeadersBatch(headers), vaultedMmsFilter)) {
            target.getOrPut(msg.threadId) { ArrayList() } += msg
        }
    }

    private fun readThreadMmsHeaderOrNull(
        cursor: Cursor,
        allowedThreadIds: Set<Long>,
        vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ): RawMmsHeader? {
        val rowThreadId = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
        if (rowThreadId !in allowedThreadIds || vaultedMmsFilter.isVaultedThread(rowThreadId)) return null
        val mmsId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
        if (mmsId <= 0L) return null
        return parseMmsHeaderRow(cursor = cursor, mmsId = mmsId, threadId = rowThreadId)
    }

    private suspend fun rebuildThreadAccumulatorsFromProvider(
        pageSize: Int,
        nowMs: Long,
        passResolvedContacts: MutableMap<String, ContactSummary?>? = null,
        vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ) {
        activePassVaultedMmsFilter = vaultedMmsFilter
        synchronized(threadCacheLock) {
            threadAccumulators.clear()
            draftByThreadKey.clear()
            trackedMessageIds.clear()
            messageThreadKeyById.clear()
            clearClassificationCacheLocked()
            cachedSortedSummaries = null
            cachedSummariesByThreadKey.clear()
            cachedQuarantinedThreadKeys.clear()
            cachedSnapshotMeta = null
            accumulatorVersion += 1L
        }
        val ingestPage: suspend (List<RawProviderMessage>, Int) -> Unit = { page, _ ->
            processPage(
                page = page,
                ingestIntoStore = false,
                evaluateWithPersistedRules = true,
                nowMs = nowMs,
                passResolvedContacts = passResolvedContacts,
            )
        }
        val smsOk =
            streamCursorPages(
                startAfterId = 0L,
                pageSize = pageSize,
                queryPage = ::querySmsPageSafely,
                onPage = ingestPage,
            )
        if (!smsOk) return
        streamCursorPages(
            startAfterId = 0L,
            pageSize = pageSize,
            queryPage = { lastSeenId, pageLimit -> queryMmsPageSafely(lastSeenId, pageLimit) },
            onPage = ingestPage,
        )
    }

    @Suppress("ComplexCondition", "CyclomaticComplexMethod")
    private suspend fun refreshPendingMmsStatusTransitions(
        nowMs: Long,
        dirtyThreadKeys: MutableSet<String>,
        passResolvedContacts: MutableMap<String, ContactSummary?>,
        vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ): PageProcessOutcome {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return PageProcessOutcome()
        }
        val pendingByMmsId: Map<Long, RawProviderMessage> =
            synchronized(threadCacheLock) {
                val pending = LinkedHashMap<Long, RawProviderMessage>()
                for (acc in threadAccumulators.values) {
                    val latest = acc.latestMessageSnapshot() ?: continue
                    if (latest.isMms &&
                        latest.rowId > 0L &&
                        (
                            latest.mmsDownloadState == MmsDownloadState.DOWNLOADING ||
                                latest.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE
                        )
                    ) {
                        pending[latest.rowId] = latest
                    }
                }
                pending
            }
        if (pendingByMmsId.isEmpty()) {
            return PageProcessOutcome()
        }

        val refreshedMessages = queryMmsByIdsSafely(pendingByMmsId.keys.toList(), vaultedMmsFilter)
        if (refreshedMessages.isEmpty()) {
            return PageProcessOutcome()
        }

        val changedMessages =
            refreshedMessages.filter { refreshed ->
                val previous = pendingByMmsId[refreshed.rowId] ?: return@filter false
                refreshed.mmsDownloadState != previous.mmsDownloadState ||
                    refreshed.snippet != previous.snippet ||
                    refreshed.sender != previous.sender ||
                    refreshed.timestampEpochMs != previous.timestampEpochMs ||
                    refreshed.isRead != previous.isRead
            }
        if (changedMessages.isEmpty()) {
            return PageProcessOutcome()
        }

        return processPage(
            page = changedMessages,
            ingestIntoStore = true,
            evaluateWithPersistedRules = false,
            nowMs = nowMs,
            dirtyThreadKeys = dirtyThreadKeys,
            passResolvedContacts = passResolvedContacts,
        )
    }

    private suspend fun refreshPendingEditedSmsRows(
        nowMs: Long,
        dirtyThreadKeys: MutableSet<String>,
        passResolvedContacts: MutableMap<String, ContactSummary?>,
    ): PageProcessOutcome {
        if (!accessGuard.canReadHistoricalTelephony() || pendingSmsRefreshIds.isEmpty()) {
            return PageProcessOutcome()
        }
        val smsIds = ArrayList<Long>(pendingSmsRefreshIds.size)
        val iterator = pendingSmsRefreshIds.iterator()
        while (iterator.hasNext()) {
            val id = iterator.next()
            iterator.remove()
            if (id > 0L) {
                smsIds += id
            }
        }
        if (smsIds.isEmpty()) {
            return PageProcessOutcome()
        }
        val refreshedMessages = querySmsByIdsSafely(smsIds)
        if (refreshedMessages.isEmpty()) {
            return PageProcessOutcome()
        }
        synchronized(threadCacheLock) {
            for (msg in refreshedMessages) {
                removeClassificationCacheEntriesLocked(msg.stableSmsId)
            }
        }
        return processPage(
            page = refreshedMessages,
            ingestIntoStore = true,
            evaluateWithPersistedRules = false,
            nowMs = nowMs,
            dirtyThreadKeys = dirtyThreadKeys,
            passResolvedContacts = passResolvedContacts,
        )
    }

    @Suppress("NestedBlockDepth")
    private fun querySmsByIdsSafely(smsIds: List<Long>): List<RawProviderMessage> {
        if (smsIds.isEmpty()) return emptyList()
        val results = ArrayList<RawProviderMessage>(smsIds.size)
        for (chunk in smsIds.chunked(MAX_IN_CLAUSE_CHUNK_SIZE)) {
            val chunkSet = chunk.toHashSet()
            val placeholders = chunk.joinToString(",") { "?" }
            val selectionArgs = chunk.map { it.toString() }.toTypedArray()
            try {
                val cursor =
                    context.contentResolver.query(
                        Telephony.Sms.CONTENT_URI,
                        SMS_PROJECTION,
                        "${Telephony.Sms._ID} IN ($placeholders)",
                        selectionArgs,
                        "${Telephony.Sms._ID} ASC",
                    ) ?: continue
                cursor.use { c ->
                    while (c.moveToNext()) {
                        val rowId = c.getLongOrDefault(Telephony.Sms._ID, 0L)
                        if (rowId !in chunkSet) continue
                        val threadId = c.getLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
                        results += parseSmsCursorRow(cursor = c, rowId = rowId, threadId = threadId)
                    }
                }
            } catch (_: SecurityException) {
                // Role revoked concurrently.
            } catch (_: IllegalArgumentException) {
                // Provider column mismatch on custom test stub.
            }
        }
        return results
    }

    @Suppress("NestedBlockDepth")
    private fun queryMmsByIdsSafely(
        mmsIds: List<Long>,
        vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ): List<RawProviderMessage> {
        if (mmsIds.isEmpty()) return emptyList()
        val results = ArrayList<RawProviderMessage>(mmsIds.size)
        for (chunk in mmsIds.chunked(MMS_REFRESH_CHUNK_SIZE)) {
            val chunkSet = chunk.toHashSet()
            val placeholders = chunk.joinToString(",") { "?" }
            val selectionArgs = chunk.map { it.toString() }.toTypedArray()
            try {
                val cursor =
                    context.contentResolver.query(
                        Telephony.Mms.CONTENT_URI,
                        MMS_PROJECTION,
                        "${BaseColumns._ID} IN ($placeholders)",
                        selectionArgs,
                        "${BaseColumns._ID} ASC",
                    ) ?: continue
                cursor.use { c ->
                    val headers = ArrayList<RawMmsHeader>(chunk.size)
                    while (c.moveToNext()) {
                        readMmsByIdHeaderOrNull(c, chunkSet, vaultedMmsFilter)?.let { headers += it }
                    }
                    if (headers.isNotEmpty()) {
                        results += filterVaultedMmsMessages(hydrateMmsHeadersBatch(headers), vaultedMmsFilter)
                    }
                }
            } catch (_: SecurityException) {
                // Role revoked concurrently.
            } catch (_: IllegalArgumentException) {
                // Provider column mismatch on custom test stub.
            }
        }
        return results
    }

    private fun readMmsByIdHeaderOrNull(
        cursor: Cursor,
        chunkSet: Set<Long>,
        vaultedMmsFilter: VaultedMmsFilter,
    ): RawMmsHeader? {
        val mmsId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
        if (mmsId !in chunkSet) return null
        val threadId = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
        if (vaultedMmsFilter.isVaultedThread(threadId)) return null
        return parseMmsHeaderRow(cursor = cursor, mmsId = mmsId, threadId = threadId)
    }

    private data class UnreadAndDraftRefreshResult(
        val unreadChangedKeys: Set<String> = emptySet(),
        val removedDraftOnlyThreads: Boolean = false,
    )

    @Suppress("ComplexCondition", "CyclomaticComplexMethod", "LongMethod")
    private suspend fun refreshUnreadAndDraftsFromProvider(
        dirtyThreadKeys: MutableSet<String>,
        hiddenDraftFilter: HiddenDraftFilter? = null,
    ): UnreadAndDraftRefreshResult {
        val hasCachedThreads = synchronized(threadCacheLock) { threadAccumulators.isNotEmpty() }
        val hasSmsWatermark = watermarkStore.getLastSmsId() > 0L
        if ((!hasCachedThreads && !hasSmsWatermark) || !accessGuard.canReadHistoricalTelephony()) {
            return UnreadAndDraftRefreshResult()
        }
        val unreadByKey = HashMap<String, Int>()
        val failedByKey = HashMap<String, Int>()
        val latestDraftByKey = LinkedHashMap<String, RawProviderMessage>()
        val smsQueried = collectUnreadSmsAndDrafts(unreadByKey, failedByKey, latestDraftByKey, hiddenDraftFilter)
        val mmsQueried = if (hasCachedThreads) collectUnreadMmsCounts(unreadByKey, failedByKey) else false

        var removedDraftOnlyThreads = false
        val unreadChangedKeys = HashSet<String>()
        synchronized(threadCacheLock) {
            var modified = false
            if (smsQueried) {
                val previousDrafts = HashMap(draftByThreadKey)
                val nextDrafts = HashMap<String, ThreadDraftSummary>(latestDraftByKey.size)
                for ((threadKey, draft) in latestDraftByKey) {
                    nextDrafts[threadKey] =
                        ThreadDraftSummary(
                            threadKey = threadKey,
                            threadId = draft.threadId.takeIf { it > 0L },
                            senderAddress = draft.sender,
                            draftBody = draft.snippet,
                            timestampEpochMs = draft.timestampEpochMs,
                            draftRowId = draft.rowId,
                        )
                    val existingAcc = threadAccumulators[threadKey]
                    if (existingAcc == null) {
                        val acc = ThreadAccumulator(threadKey = threadKey)
                        acc.merge(draft, decision = null)
                        threadAccumulators[threadKey] = acc
                        dirtyThreadKeys += threadKey
                        modified = true
                    } else {
                        val latest = existingAcc.latestMessageSnapshot()
                        if (latest != null && (latest.isDraft || (!latest.isMms && latest.rowId == draft.rowId))) {
                            if (latest.snippet != draft.snippet ||
                                latest.timestampEpochMs != draft.timestampEpochMs ||
                                latest.rowId != draft.rowId
                            ) {
                                existingAcc.merge(draft, decision = null)
                                dirtyThreadKeys += threadKey
                                modified = true
                            }
                        }
                    }
                }
                for ((removedKey, removedSummary) in previousDrafts) {
                    if (removedKey in nextDrafts) continue
                    val existingAcc = threadAccumulators[removedKey]
                    val latest = existingAcc?.latestMessageSnapshot()
                    if (latest != null && (latest.isDraft || (!latest.isMms && latest.rowId == removedSummary.draftRowId))) {
                        threadAccumulators.remove(removedKey)
                        removedDraftOnlyThreads = true
                        modified = true
                    }
                }
                if (nextDrafts != previousDrafts) {
                    draftByThreadKey.clear()
                    draftByThreadKey.putAll(nextDrafts)
                    modified = true
                }
            }
            if (smsQueried || mmsQueried) {
                for ((key, acc) in threadAccumulators) {
                    if (acc.setUnreadAndFailedCounts(unreadByKey[key] ?: 0, failedByKey[key] ?: 0)) {
                        unreadChangedKeys += key
                        modified = true
                    }
                }
            }
            if (modified) {
                accumulatorVersion += 1L
            }
        }
        return UnreadAndDraftRefreshResult(
            unreadChangedKeys = unreadChangedKeys,
            removedDraftOnlyThreads = removedDraftOnlyThreads,
        )
    }

    private suspend fun collectUnreadSmsAndDrafts(
        unreadByKey: MutableMap<String, Int>,
        failedByKey: MutableMap<String, Int>,
        latestDraftByKey: MutableMap<String, RawProviderMessage>,
        hiddenDraftFilter: HiddenDraftFilter? = null,
    ): Boolean {
        var queried = false
        var hasDraftRows = false
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    UNREAD_SMS_PROJECTION,
                    "${Telephony.Sms.READ} = 0 OR ${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_DRAFT} " +
                        "OR ${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_FAILED}",
                    null,
                    null,
                )?.use { cursor ->
                    queried = true
                    while (cursor.moveToNext()) {
                        val smsType = cursor.getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                        if (smsType == Telephony.Sms.MESSAGE_TYPE_DRAFT) {
                            hasDraftRows = true
                            continue
                        }
                        recordSmsUnreadOrFailedRow(
                            cursor = cursor,
                            smsType = smsType,
                            unreadByKey = unreadByKey,
                            failedByKey = failedByKey,
                        )
                    }
                }
        }
        if (hasDraftRows) {
            val draftsQueried = collectDraftSmsMessages(latestDraftByKey, hiddenDraftFilter)
            return queried || draftsQueried
        }
        return queried
    }

    private fun recordSmsUnreadOrFailedRow(
        cursor: Cursor,
        smsType: Int,
        unreadByKey: MutableMap<String, Int>,
        failedByKey: MutableMap<String, Int>,
    ) {
        val isUnread = cursor.getIntOrDefault(Telephony.Sms.READ, 1) == 0
        val isFailed = smsType == Telephony.Sms.MESSAGE_TYPE_FAILED
        if (!isUnread && !isFailed) return
        val tid = cursor.getLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
        val addr = cursor.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
        val key =
            if (tid > 0L) {
                "thread:$tid"
            } else {
                "sender:${SenderAddressNormalizer.normalizeForGrouping(addr)}"
            }
        if (isUnread) {
            unreadByKey[key] = (unreadByKey[key] ?: 0) + 1
        }
        if (isFailed) {
            failedByKey[key] = (failedByKey[key] ?: 0) + 1
        }
    }

    internal data class HiddenDraftFilter(
        val hiddenThreadIds: Set<Long> = emptySet(),
        val hiddenNormalizedAddresses: Set<String> = emptySet(),
    ) {
        fun isHidden(
            threadId: Long,
            address: String,
        ): Boolean {
            if (threadId > 0L && threadId in hiddenThreadIds) return true
            if (hiddenNormalizedAddresses.isEmpty() || address.isBlank()) return false
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(address)
            if (normalized.isNotEmpty() && normalized in hiddenNormalizedAddresses) return true
            val groupingKey = SenderAddressNormalizer.normalizeForGrouping(address)
            return groupingKey.isNotEmpty() && groupingKey in hiddenNormalizedAddresses
        }

        companion object {
            val EMPTY = HiddenDraftFilter()
        }
    }

    private fun resolveVaultTrashDaoOrNull(): VaultTrashDao? =
        try {
            vaultTrashDaoLazy.get()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    private fun resolveVaultMembershipResolverOrNull(): VaultMembershipResolver? =
        try {
            vaultMembershipResolverLazy.get()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    private fun addNormalizedHiddenAddress(
        target: MutableSet<String>,
        raw: String,
    ) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        SenderAddressNormalizer.DEFAULT
            .normalize(trimmed)
            .takeIf { it.isNotEmpty() }
            ?.let(target::add)
        SenderAddressNormalizer.normalizeForGrouping(trimmed).takeIf { it.isNotEmpty() }?.let(target::add)
    }

    internal data class VaultedMmsFilter(
        val vaultedThreadIds: Set<Long> = emptySet(),
        val vaultedNormalizedAddresses: Set<String> = emptySet(),
    ) {
        val isEmpty: Boolean
            get() = vaultedThreadIds.isEmpty() && vaultedNormalizedAddresses.isEmpty()

        fun isVaultedThread(threadId: Long): Boolean = threadId > 0L && threadId in vaultedThreadIds

        fun isVaultedAddress(address: String): Boolean {
            if (vaultedNormalizedAddresses.isEmpty() || address.isBlank()) return false
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(address)
            if (normalized.isNotEmpty() && normalized in vaultedNormalizedAddresses) return true
            val groupingKey = SenderAddressNormalizer.normalizeForGrouping(address)
            return groupingKey.isNotEmpty() && groupingKey in vaultedNormalizedAddresses
        }

        fun isVaulted(
            threadId: Long,
            address: String,
        ): Boolean = isVaultedThread(threadId) || isVaultedAddress(address)

        companion object {
            val EMPTY = VaultedMmsFilter()
        }
    }

    internal data class PassHiddenFilters(
        val hiddenDraftFilter: HiddenDraftFilter = HiddenDraftFilter.EMPTY,
        val vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ) {
        companion object {
            val EMPTY = PassHiddenFilters()
        }
    }

    private fun filterVaultedMmsMessages(
        messages: List<RawProviderMessage>,
        vaultedMmsFilter: VaultedMmsFilter,
    ): List<RawProviderMessage> {
        if (vaultedMmsFilter.isEmpty || messages.isEmpty()) return messages
        return messages.filterNot { msg -> vaultedMmsFilter.isVaulted(msg.threadId, msg.sender) }
    }

    internal suspend fun loadPassHiddenFilters(): PassHiddenFilters {
        val dao = resolveVaultTrashDaoOrNull()
        val membershipResolver = resolveVaultMembershipResolverOrNull()
        if (dao == null && membershipResolver == null) return PassHiddenFilters.EMPTY
        return try {
            val vaultedThreadIds = HashSet<Long>()
            val vaultedAddresses = HashSet<String>()
            populateVaultedMembershipFilters(
                dao = dao,
                membershipResolver = membershipResolver,
                vaultedThreadIds = vaultedThreadIds,
                vaultedAddresses = vaultedAddresses,
            )
            val hiddenThreadIds = HashSet<Long>(vaultedThreadIds)
            val hiddenAddresses = HashSet<String>(vaultedAddresses)
            dao?.getDistinctTrashedThreadAddresses()?.forEach { trashed ->
                if (trashed.threadId > 0L) hiddenThreadIds.add(trashed.threadId)
                addNormalizedHiddenAddress(hiddenAddresses, trashed.address)
            }
            PassHiddenFilters(
                hiddenDraftFilter =
                    HiddenDraftFilter(
                        hiddenThreadIds = hiddenThreadIds,
                        hiddenNormalizedAddresses = hiddenAddresses,
                    ),
                vaultedMmsFilter =
                    VaultedMmsFilter(
                        vaultedThreadIds = vaultedThreadIds,
                        vaultedNormalizedAddresses = vaultedAddresses,
                    ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            PassHiddenFilters.EMPTY
        }
    }

    private suspend fun populateVaultedMembershipFilters(
        dao: VaultTrashDao?,
        membershipResolver: VaultMembershipResolver?,
        vaultedThreadIds: MutableSet<Long>,
        vaultedAddresses: MutableSet<String>,
    ) {
        if (dao != null) {
            dao.getDistinctVaultOwnedThreadIds().filterTo(vaultedThreadIds) { it > 0L }
            dao.getDistinctVaultedAddresses().forEach { addNormalizedHiddenAddress(vaultedAddresses, it) }
        }
        if (membershipResolver != null) {
            val snapshot = membershipResolver.loadSnapshot()
            vaultedThreadIds.addAll(snapshot.vaultedThreadIds)
            snapshot.vaultedNormalizedAddresses.forEach { addNormalizedHiddenAddress(vaultedAddresses, it) }
        } else if (dao != null) {
            dao.getAllVaultedThreads().forEach { rule ->
                if (rule.threadId > 0L) vaultedThreadIds.add(rule.threadId)
                addNormalizedHiddenAddress(vaultedAddresses, rule.normalizedAddressKey)
            }
        }
    }

    private suspend fun collectDraftSmsMessages(
        latestDraftByKey: MutableMap<String, RawProviderMessage>,
        preloadedHiddenFilter: HiddenDraftFilter? = null,
    ): Boolean {
        val hiddenFilter = preloadedHiddenFilter ?: loadPassHiddenFilters().hiddenDraftFilter
        var queried = false
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    SMS_PROJECTION,
                    "${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_DRAFT}",
                    null,
                    null,
                )?.use { cursor ->
                    queried = true
                    while (cursor.moveToNext()) {
                        val smsType = cursor.getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                        if (smsType != Telephony.Sms.MESSAGE_TYPE_DRAFT) continue
                        val rowId = cursor.getLongOrDefault(Telephony.Sms._ID, 0L)
                        val tid = cursor.getLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
                        val addr = cursor.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
                        if (hiddenFilter.isHidden(threadId = tid, address = addr)) continue
                        val body = cursor.getStringOrEmpty(Telephony.Sms.BODY)
                        val timestamps = cursor.readSmsTimestamps()
                        val effectiveDate =
                            if (timestamps.date.value > 0L) {
                                timestamps.date.value
                            } else {
                                timestamps.dateSent.value
                            }
                        val subId = cursor.getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1)
                        val draft =
                            RawProviderMessage(
                                rowId = rowId,
                                threadId = tid,
                                sender = addr,
                                snippet = body,
                                timestampEpochMs = effectiveDate,
                                isRead = true,
                                subId = subId,
                                isMms = false,
                                mmsDownloadState = MmsDownloadState.NOT_APPLICABLE,
                                isDraft = true,
                            )
                        val key = draft.groupingKey
                        if (isNewerDraft(candidate = draft, existing = latestDraftByKey[key])) {
                            latestDraftByKey[key] = draft
                        }
                    }
                }
        }
        return queried
    }

    private fun isNewerDraft(
        candidate: RawProviderMessage,
        existing: RawProviderMessage?,
    ): Boolean {
        if (existing == null) return true
        if (candidate.timestampEpochMs != existing.timestampEpochMs) {
            return candidate.timestampEpochMs > existing.timestampEpochMs
        }
        return candidate.rowId >= existing.rowId
    }

    private fun collectUnreadMmsCounts(
        unreadByKey: MutableMap<String, Int>,
        failedByKey: MutableMap<String, Int>,
    ): Boolean {
        var queried = false
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Mms.CONTENT_URI,
                    UNREAD_AND_FAILED_MMS_PROJECTION,
                    "${Telephony.Mms.READ} = 0 OR ${Telephony.Mms.MESSAGE_BOX} = ${Telephony.Mms.MESSAGE_BOX_FAILED}",
                    null,
                    null,
                )?.use { cursor ->
                    queried = true
                    while (cursor.moveToNext()) {
                        val isUnread = cursor.getIntOrDefault(Telephony.Mms.READ, 1) == 0
                        val msgBox = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                        val isFailed = msgBox == Telephony.Mms.MESSAGE_BOX_FAILED
                        if (!isUnread && !isFailed) continue
                        val tid = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                        val key =
                            if (tid > 0L) {
                                "thread:$tid"
                            } else {
                                val mmsId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
                                val sender = if (mmsId > 0L) queryMmsSenderAddress(mmsId, preferRecipient = isFailed) else ""
                                "sender:${SenderAddressNormalizer.normalizeForGrouping(sender)}"
                            }
                        if (isUnread) {
                            unreadByKey[key] = (unreadByKey[key] ?: 0) + 1
                        }
                        if (isFailed) {
                            failedByKey[key] = (failedByKey[key] ?: 0) + 1
                        }
                    }
                }
        }
        return queried
    }

    private data class TimeSnapshotBucket(
        val nowMs: Long,
        val localDate: LocalDate,
        val zoneId: ZoneId,
    ) {
        val epochMinute: Long
            get() = nowMs / 60_000L
    }

    private data class SummarySnapshotMeta(
        val timeBucket: TimeSnapshotBucket,
        val hasContactsPermission: Boolean,
        val contactCacheGeneration: Long?,
        val activeSims: List<ActiveSimSlot>,
        val triageByThreadKey: Map<String, ThreadTriageStateEntity>,
        val notificationPreferencesByThreadKey: Map<String, ConversationNotificationPreferenceEntity> = emptyMap(),
        val quarantineUnknownSendersMode: UnknownSenderQuarantineMode = UnknownSenderQuarantineMode.OFF,
        val restoredOverrideMessageIds: Set<String> = emptySet(),
        val trustedSenders: Set<String> = emptySet(),
        val vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    )

    private data class IncrementalSnapshotPlan(
        val snapshotVersion: Long,
        val previousSorted: List<InboxThreadSummary>,
        val dirtyInputs: List<ThreadSnapshotInput>,
        val replacedOrRemovedKeys: Set<String>,
        val removedKeys: Set<String>,
    )

    @Suppress("LongParameterList")
    private fun snapshotSortedThreads(
        nowMs: Long,
        triageByThreadKey: Map<String, ThreadTriageStateEntity> = emptyMap(),
        notificationPreferencesByThreadKey: Map<String, ConversationNotificationPreferenceEntity> = emptyMap(),
        passResolvedContacts: Map<String, ContactSummary?> = emptyMap(),
        dirtyThreadKeys: Set<String>? = null,
        forceFullRebuild: Boolean = true,
        quarantineUnknownSendersMode: UnknownSenderQuarantineMode = UnknownSenderQuarantineMode.OFF,
        restoredOverrideMessageIds: Set<String> = emptySet(),
        trustedSenders: Set<String> = emptySet(),
        vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ): List<InboxThreadSummary> {
        val currentMeta =
            buildCurrentSnapshotMeta(
                nowMs = nowMs,
                triageByThreadKey = triageByThreadKey,
                notificationPreferencesByThreadKey = notificationPreferencesByThreadKey,
                quarantineUnknownSendersMode = quarantineUnknownSendersMode,
                restoredOverrideMessageIds = restoredOverrideMessageIds,
                trustedSenders = trustedSenders,
                vaultedMmsFilter = vaultedMmsFilter,
            )
        if (!forceFullRebuild && dirtyThreadKeys != null) {
            val incrementalPlan = prepareIncrementalSnapshotPlan(dirtyThreadKeys, currentMeta)
            if (incrementalPlan != null) {
                return executeIncrementalSnapshot(incrementalPlan, currentMeta, passResolvedContacts)
            }
        }
        return executeFullSnapshot(currentMeta, passResolvedContacts)
    }

    @Suppress("LongParameterList")
    private fun buildCurrentSnapshotMeta(
        nowMs: Long,
        triageByThreadKey: Map<String, ThreadTriageStateEntity>,
        notificationPreferencesByThreadKey: Map<String, ConversationNotificationPreferenceEntity>,
        quarantineUnknownSendersMode: UnknownSenderQuarantineMode,
        restoredOverrideMessageIds: Set<String>,
        trustedSenders: Set<String>,
        vaultedMmsFilter: VaultedMmsFilter,
    ): SummarySnapshotMeta {
        val hasContactsPermission = contactsResolver.hasReadContactsPermission()
        val cacheGenerationBefore = (contactsResolver as? AndroidContactsResolver)?.cacheGeneration
        val activeSims =
            if (activeSimProvider.hasReadPhoneStatePermission()) {
                activeSimProvider.getActiveSims()
            } else {
                emptyList()
            }
        val zone = ZoneId.systemDefault()
        val localDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return SummarySnapshotMeta(
            timeBucket = TimeSnapshotBucket(nowMs = nowMs, localDate = localDate, zoneId = zone),
            hasContactsPermission = hasContactsPermission,
            contactCacheGeneration = cacheGenerationBefore,
            activeSims = activeSims,
            triageByThreadKey = triageByThreadKey,
            notificationPreferencesByThreadKey = notificationPreferencesByThreadKey,
            quarantineUnknownSendersMode = quarantineUnknownSendersMode,
            restoredOverrideMessageIds = restoredOverrideMessageIds,
            trustedSenders = trustedSenders,
            vaultedMmsFilter = vaultedMmsFilter,
        )
    }

    private fun executeFullSnapshot(
        currentMeta: SummarySnapshotMeta,
        passResolvedContacts: Map<String, ContactSummary?>,
    ): List<InboxThreadSummary> {
        val snapshotVersion: Long
        val snapshotInputs =
            synchronized(threadCacheLock) {
                snapshotVersion = accumulatorVersion
                threadAccumulators.values.mapNotNull { acc ->
                    acc.toSnapshotInput(
                        triage = currentMeta.triageByThreadKey[acc.threadKey],
                        contactsPermissionGranted = currentMeta.hasContactsPermission,
                        contactCacheGeneration = currentMeta.contactCacheGeneration,
                    )
                }
            }

        val resolvedBySender =
            resolveUncachedContacts(snapshotInputs, currentMeta.hasContactsPermission, passResolvedContacts)
        val (visibleInputs, quarantinedKeys) =
            partitionVisibleAndQuarantinedInputs(snapshotInputs, currentMeta, resolvedBySender)
        val sortedSummaries =
            visibleInputs
                .map { input ->
                    buildSummaryForInput(input, currentMeta, resolvedBySender)
                }.sortedWith(THREAD_SUMMARY_COMPARATOR)

        commitFullSnapshotCache(
            snapshotInputs = snapshotInputs,
            resolvedBySender = resolvedBySender,
            currentMeta = currentMeta,
            snapshotVersion = snapshotVersion,
            sortedSummaries = sortedSummaries,
            quarantinedKeys = quarantinedKeys,
        )
        return sortedSummaries
    }

    private fun partitionVisibleAndQuarantinedInputs(
        inputs: List<ThreadSnapshotInput>,
        currentMeta: SummarySnapshotMeta,
        resolvedBySender: Map<String, ContactSummary?>,
    ): Pair<List<ThreadSnapshotInput>, Set<String>> {
        val nonVaultedInputs =
            if (currentMeta.vaultedMmsFilter.isEmpty) {
                inputs
            } else {
                inputs.filterNot { input ->
                    currentMeta.vaultedMmsFilter.isVaulted(input.threadId, input.rawSender)
                }
            }
        if (!currentMeta.quarantineUnknownSendersMode.isEnabled || !currentMeta.hasContactsPermission) {
            return nonVaultedInputs to emptySet()
        }
        val visible = ArrayList<ThreadSnapshotInput>(nonVaultedInputs.size)
        val quarantined = HashSet<String>()
        for (input in nonVaultedInputs) {
            if (shouldQuarantineUnknownSenderInput(input, currentMeta, resolvedBySender)) {
                quarantined += input.threadKey
            } else {
                visible += input
            }
        }
        return visible to quarantined
    }

    private fun shouldQuarantineUnknownSenderInput(
        input: ThreadSnapshotInput,
        currentMeta: SummarySnapshotMeta,
        resolvedBySender: Map<String, ContactSummary?>,
    ): Boolean {
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(input.rawSender)
        val resolvedContact =
            if (input.hasValidCachedContact) {
                input.cachedContact
            } else {
                resolvedBySender[input.rawSender]
            }
        return UnknownSenderQuarantinePolicy.shouldQuarantine(
            UnknownSenderQuarantineInput(
                senderAddress = input.rawSender,
                quarantineMode = currentMeta.quarantineUnknownSendersMode,
                messageBody = input.snippet,
                hasReadContactsPermission = currentMeta.hasContactsPermission,
                hasOutboundParticipation = input.isLatestMessageOutbound == true || input.hasOutboundMessage == true,
                hasRestoredOverride = input.latestMessageId in currentMeta.restoredOverrideMessageIds,
                isVaultSuppressed = false,
                isTrustedSender = normalizedSender.isNotBlank() && normalizedSender in currentMeta.trustedSenders,
                isSavedContact = resolvedContact != null,
            ),
        )
    }

    private fun prepareIncrementalSnapshotPlan(
        dirtyThreadKeys: Set<String>,
        currentMeta: SummarySnapshotMeta,
    ): IncrementalSnapshotPlan? =
        synchronized(threadCacheLock) {
            val previousSorted = cachedSortedSummaries ?: return null
            val previousMeta = cachedSnapshotMeta ?: return null
            if (!isIncrementalMetaCompatible(previousMeta, currentMeta, previousSorted.size)) {
                return null
            }
            val effectiveDirtyKeys =
                collectEffectiveDirtyKeys(
                    dirtyThreadKeys = dirtyThreadKeys,
                    previousSorted = previousSorted,
                    previousMeta = previousMeta,
                    currentMeta = currentMeta,
                )
            val dirtyInputs = ArrayList<ThreadSnapshotInput>(effectiveDirtyKeys.size)
            val removedKeys = HashSet<String>()
            var addedCount = 0
            var removedFromCacheCount = 0
            for (key in effectiveDirtyKeys) {
                val input =
                    threadAccumulators[key]?.toSnapshotInput(
                        triage = currentMeta.triageByThreadKey[key],
                        contactsPermissionGranted = currentMeta.hasContactsPermission,
                        contactCacheGeneration = currentMeta.contactCacheGeneration,
                    )
                val wasTracked =
                    cachedSummariesByThreadKey.containsKey(key) ||
                        cachedQuarantinedThreadKeys.contains(key)
                if (input != null) {
                    dirtyInputs += input
                    if (!wasTracked) {
                        addedCount += 1
                    }
                } else {
                    removedKeys += key
                    if (wasTracked) {
                        removedFromCacheCount += 1
                    }
                }
            }
            val expectedSize =
                cachedSummariesByThreadKey.size +
                    cachedQuarantinedThreadKeys.size -
                    removedFromCacheCount +
                    addedCount
            if (expectedSize != threadAccumulators.size) {
                return null
            }
            if (dirtyInputs.isNotEmpty() && effectiveDirtyKeys.size * 2 >= threadAccumulators.size) {
                return null
            }
            IncrementalSnapshotPlan(
                snapshotVersion = accumulatorVersion,
                previousSorted = previousSorted,
                dirtyInputs = dirtyInputs,
                replacedOrRemovedKeys = effectiveDirtyKeys,
                removedKeys = removedKeys,
            )
        }

    private fun isIncrementalMetaCompatible(
        previousMeta: SummarySnapshotMeta,
        currentMeta: SummarySnapshotMeta,
        previousSortedSize: Int,
    ): Boolean {
        if (cachedSummariesByThreadKey.size != previousSortedSize) return false
        if (previousMeta.quarantineUnknownSendersMode != currentMeta.quarantineUnknownSendersMode) return false
        if (previousMeta.restoredOverrideMessageIds != currentMeta.restoredOverrideMessageIds) return false
        if (previousMeta.trustedSenders != currentMeta.trustedSenders) return false
        if (previousMeta.vaultedMmsFilter != currentMeta.vaultedMmsFilter) return false
        if (previousMeta.hasContactsPermission != currentMeta.hasContactsPermission) return false
        val contactsCompatible =
            !currentMeta.hasContactsPermission ||
                (
                    currentMeta.contactCacheGeneration != null &&
                        previousMeta.contactCacheGeneration == currentMeta.contactCacheGeneration
                )
        if (!contactsCompatible) return false
        if (previousMeta.activeSims != currentMeta.activeSims) return false
        val prevTime = previousMeta.timeBucket
        val currTime = currentMeta.timeBucket
        return prevTime.zoneId == currTime.zoneId &&
            prevTime.localDate == currTime.localDate &&
            currTime.nowMs >= prevTime.nowMs
    }

    private fun collectEffectiveDirtyKeys(
        dirtyThreadKeys: Set<String>,
        previousSorted: List<InboxThreadSummary>,
        previousMeta: SummarySnapshotMeta,
        currentMeta: SummarySnapshotMeta,
    ): HashSet<String> {
        val effective = HashSet<String>(dirtyThreadKeys)
        if (previousMeta.triageByThreadKey != currentMeta.triageByThreadKey) {
            addTriageDiffKeys(previousMeta.triageByThreadKey, currentMeta.triageByThreadKey, effective)
        }
        if (previousMeta.notificationPreferencesByThreadKey != currentMeta.notificationPreferencesByThreadKey) {
            addNotificationPreferenceDiffKeys(
                previousPrefs = previousMeta.notificationPreferencesByThreadKey,
                currentPrefs = currentMeta.notificationPreferencesByThreadKey,
                previousSorted = previousSorted,
                target = effective,
            )
        }
        addExpiredSnoozeDirtyKeys(
            previousSorted = previousSorted,
            currentNowMs = currentMeta.timeBucket.nowMs,
            target = effective,
        )
        if (previousMeta.timeBucket.epochMinute != currentMeta.timeBucket.epochMinute) {
            addMinuteRolloverDirtyKeys(previousSorted, previousMeta.timeBucket.nowMs, effective)
        }
        return effective
    }

    private fun addNotificationPreferenceDiffKeys(
        previousPrefs: Map<String, ConversationNotificationPreferenceEntity>,
        currentPrefs: Map<String, ConversationNotificationPreferenceEntity>,
        previousSorted: List<InboxThreadSummary>,
        target: MutableSet<String>,
    ) {
        val changedKeys = HashSet<String>()
        for ((key, prev) in previousPrefs) {
            if (currentPrefs[key] != prev) {
                changedKeys += key
            }
        }
        for ((key, curr) in currentPrefs) {
            if (previousPrefs[key] != curr) {
                changedKeys += key
            }
        }
        if (changedKeys.isEmpty()) return
        var hasNonDirectKey = false
        for (key in changedKeys) {
            target += key
            if (!key.startsWith("thread:")) {
                hasNonDirectKey = true
            }
        }
        if (hasNonDirectKey) {
            for (summary in previousSorted) {
                val candidates =
                    PerThreadNotificationChannelManager.candidateThreadKeys(
                        threadId = summary.threadId.takeIf { it > 0L },
                        sender = summary.senderAddress,
                    )
                if (candidates.any { it in changedKeys }) {
                    target += summary.threadKey
                }
            }
        }
    }

    private fun addExpiredSnoozeDirtyKeys(
        previousSorted: List<InboxThreadSummary>,
        currentNowMs: Long,
        target: MutableSet<String>,
    ) {
        for (summary in previousSorted) {
            val snoozedUntil = summary.snoozedUntilEpochMillis
            if (snoozedUntil != null && snoozedUntil <= currentNowMs) {
                target += summary.threadKey
            }
        }
    }

    private fun addTriageDiffKeys(
        previousTriage: Map<String, ThreadTriageStateEntity>,
        currentTriage: Map<String, ThreadTriageStateEntity>,
        target: MutableSet<String>,
    ) {
        for ((key, prev) in previousTriage) {
            if (currentTriage[key] != prev) {
                target += key
            }
        }
        for ((key, curr) in currentTriage) {
            if (previousTriage[key] != curr) {
                target += key
            }
        }
    }

    private fun addMinuteRolloverDirtyKeys(
        previousSorted: List<InboxThreadSummary>,
        previousNowMs: Long,
        target: MutableSet<String>,
    ) {
        for (summary in previousSorted) {
            val ageMs = previousNowMs - summary.timestampEpochMs
            if (ageMs < ONE_HOUR_MS) {
                target += summary.threadKey
            } else if (!summary.isPinned) {
                break
            }
        }
    }

    private fun executeIncrementalSnapshot(
        plan: IncrementalSnapshotPlan,
        currentMeta: SummarySnapshotMeta,
        passResolvedContacts: Map<String, ContactSummary?>,
    ): List<InboxThreadSummary> {
        if (plan.dirtyInputs.isEmpty() && plan.removedKeys.isEmpty()) {
            synchronized(threadCacheLock) {
                if (accumulatorVersion == plan.snapshotVersion) {
                    cachedSnapshotMeta = currentMeta
                }
            }
            return plan.previousSorted
        }
        val resolvedBySender =
            resolveUncachedContacts(plan.dirtyInputs, currentMeta.hasContactsPermission, passResolvedContacts)
        val (visibleDirtyInputs, rebuiltQuarantinedKeys) =
            partitionVisibleAndQuarantinedInputs(plan.dirtyInputs, currentMeta, resolvedBySender)
        val rebuiltSorted =
            visibleDirtyInputs
                .map { input ->
                    buildSummaryForInput(input, currentMeta, resolvedBySender)
                }.sortedWith(THREAD_SUMMARY_COMPARATOR)
        val merged =
            mergeSortedSummaries(
                previousSorted = plan.previousSorted,
                rebuiltSorted = rebuiltSorted,
                replacedOrRemovedKeys = plan.replacedOrRemovedKeys,
            )
        commitIncrementalSnapshotCache(
            plan = plan,
            resolvedBySender = resolvedBySender,
            currentMeta = currentMeta,
            rebuiltSorted = rebuiltSorted,
            rebuiltQuarantinedKeys = rebuiltQuarantinedKeys,
            mergedSummaries = merged,
        )
        return merged
    }

    private fun buildSummaryForInput(
        input: ThreadSnapshotInput,
        currentMeta: SummarySnapshotMeta,
        resolvedBySender: Map<String, ContactSummary?>,
    ): InboxThreadSummary {
        val resolvedContact =
            when {
                !currentMeta.hasContactsPermission -> null
                input.hasValidCachedContact -> input.cachedContact
                else -> resolvedBySender[input.rawSender]
            }
        val notificationPreference =
            resolveNotificationPreference(
                threadKey = input.threadKey,
                threadId = input.threadId,
                rawSender = input.rawSender,
                preferencesByThreadKey = currentMeta.notificationPreferencesByThreadKey,
            )
        return buildThreadSummary(
            input = input,
            nowMs = currentMeta.timeBucket.nowMs,
            resolvedContact = resolvedContact,
            activeSims = currentMeta.activeSims,
            notificationPreference = notificationPreference,
        )
    }

    private fun resolveNotificationPreference(
        threadKey: String,
        threadId: Long,
        rawSender: String,
        preferencesByThreadKey: Map<String, ConversationNotificationPreferenceEntity>,
    ): ConversationNotificationPreferenceEntity? {
        if (preferencesByThreadKey.isEmpty()) return null
        val candidates =
            PerThreadNotificationChannelManager.candidateThreadKeys(
                threadId = threadId.takeIf { it > 0L },
                sender = rawSender,
            )
        return candidates.firstNotNullOfOrNull { key -> preferencesByThreadKey[key] }
            ?: preferencesByThreadKey[threadKey]
    }

    private fun mergeSortedSummaries(
        previousSorted: List<InboxThreadSummary>,
        rebuiltSorted: List<InboxThreadSummary>,
        replacedOrRemovedKeys: Set<String>,
    ): List<InboxThreadSummary> {
        val merged = ArrayList<InboxThreadSummary>(previousSorted.size + rebuiltSorted.size)
        var prevIdx = 0
        var rebuiltIdx = 0
        while (prevIdx < previousSorted.size && rebuiltIdx < rebuiltSorted.size) {
            val prevItem = previousSorted[prevIdx]
            if (prevItem.threadKey in replacedOrRemovedKeys) {
                prevIdx += 1
                continue
            }
            val rebuiltItem = rebuiltSorted[rebuiltIdx]
            if (THREAD_SUMMARY_COMPARATOR.compare(prevItem, rebuiltItem) <= 0) {
                merged += prevItem
                prevIdx += 1
            } else {
                merged += rebuiltItem
                rebuiltIdx += 1
            }
        }
        while (prevIdx < previousSorted.size) {
            val prevItem = previousSorted[prevIdx]
            if (prevItem.threadKey !in replacedOrRemovedKeys) {
                merged += prevItem
            }
            prevIdx += 1
        }
        while (rebuiltIdx < rebuiltSorted.size) {
            merged += rebuiltSorted[rebuiltIdx]
            rebuiltIdx += 1
        }
        return merged
    }

    private fun resolveUncachedContacts(
        snapshotInputs: List<ThreadSnapshotInput>,
        hasContactsPermission: Boolean,
        passResolvedContacts: Map<String, ContactSummary?> = emptyMap(),
    ): Map<String, ContactSummary?> {
        if (!hasContactsPermission) {
            return emptyMap()
        }
        val resolvedBySender = HashMap<String, ContactSummary?>()
        val missingSenders = LinkedHashSet<String>()
        for (input in snapshotInputs) {
            if (!input.hasValidCachedContact && !resolvedBySender.containsKey(input.rawSender)) {
                if (passResolvedContacts.containsKey(input.rawSender)) {
                    resolvedBySender[input.rawSender] = passResolvedContacts[input.rawSender]
                } else {
                    missingSenders += input.rawSender
                }
            }
        }
        if (missingSenders.isNotEmpty()) {
            resolvedBySender.putAll(contactsResolver.lookupBatchByPhoneNumbers(missingSenders))
        }
        return resolvedBySender
    }

    @Suppress("LongParameterList")
    private fun commitFullSnapshotCache(
        snapshotInputs: List<ThreadSnapshotInput>,
        resolvedBySender: Map<String, ContactSummary?>,
        currentMeta: SummarySnapshotMeta,
        snapshotVersion: Long,
        sortedSummaries: List<InboxThreadSummary>,
        quarantinedKeys: Set<String>,
    ) {
        val cacheGenerationAfter = (contactsResolver as? AndroidContactsResolver)?.cacheGeneration
        val canStoreResolvedContacts =
            canStoreSnapshotContacts(currentMeta, cacheGenerationAfter, resolvedBySender)
        synchronized(threadCacheLock) {
            if (canStoreResolvedContacts) {
                storeResolvedContactsLocked(snapshotInputs, resolvedBySender, currentMeta.contactCacheGeneration!!)
            }
            if (accumulatorVersion == snapshotVersion) {
                cachedSortedSummaries = sortedSummaries
                cachedSummariesByThreadKey.clear()
                for (summary in sortedSummaries) {
                    cachedSummariesByThreadKey[summary.threadKey] = summary
                }
                cachedQuarantinedThreadKeys.clear()
                cachedQuarantinedThreadKeys.addAll(quarantinedKeys)
                cachedSnapshotMeta = currentMeta
            }
        }
    }

    @Suppress("LongParameterList")
    private fun commitIncrementalSnapshotCache(
        plan: IncrementalSnapshotPlan,
        resolvedBySender: Map<String, ContactSummary?>,
        currentMeta: SummarySnapshotMeta,
        rebuiltSorted: List<InboxThreadSummary>,
        rebuiltQuarantinedKeys: Set<String>,
        mergedSummaries: List<InboxThreadSummary>,
    ) {
        val cacheGenerationAfter = (contactsResolver as? AndroidContactsResolver)?.cacheGeneration
        val canStoreResolvedContacts =
            canStoreSnapshotContacts(currentMeta, cacheGenerationAfter, resolvedBySender)
        synchronized(threadCacheLock) {
            if (canStoreResolvedContacts) {
                storeResolvedContactsLocked(plan.dirtyInputs, resolvedBySender, currentMeta.contactCacheGeneration!!)
            }
            if (accumulatorVersion == plan.snapshotVersion) {
                cachedSortedSummaries = mergedSummaries
                for (key in plan.replacedOrRemovedKeys) {
                    cachedSummariesByThreadKey.remove(key)
                    cachedQuarantinedThreadKeys.remove(key)
                }
                for (summary in rebuiltSorted) {
                    cachedSummariesByThreadKey[summary.threadKey] = summary
                }
                cachedQuarantinedThreadKeys.addAll(rebuiltQuarantinedKeys)
                cachedSnapshotMeta = currentMeta
            }
        }
    }

    private fun canStoreSnapshotContacts(
        currentMeta: SummarySnapshotMeta,
        cacheGenerationAfter: Long?,
        resolvedBySender: Map<String, ContactSummary?>,
    ): Boolean {
        val generationBefore = currentMeta.contactCacheGeneration
        return currentMeta.hasContactsPermission &&
            generationBefore != null &&
            cacheGenerationAfter == generationBefore &&
            resolvedBySender.isNotEmpty()
    }

    private fun storeResolvedContactsLocked(
        snapshotInputs: List<ThreadSnapshotInput>,
        resolvedBySender: Map<String, ContactSummary?>,
        cacheGeneration: Long,
    ) {
        for (input in snapshotInputs) {
            if (!input.hasValidCachedContact) {
                val acc = threadAccumulators[input.threadKey] ?: continue
                val currentSender = acc.latestMessageSnapshot()?.sender?.ifBlank { "Unknown sender" }
                if (currentSender == input.rawSender) {
                    acc.cachedContact =
                        CachedThreadContact(
                            sender = input.rawSender,
                            generation = cacheGeneration,
                            summary = resolvedBySender[input.rawSender],
                        )
                }
            }
        }
    }

    private fun buildThreadSummary(
        input: ThreadSnapshotInput,
        nowMs: Long,
        resolvedContact: ContactSummary?,
        activeSims: List<ActiveSimSlot>,
        notificationPreference: ConversationNotificationPreferenceEntity? = null,
    ): InboxThreadSummary {
        summaryBuildCounter.incrementAndGet()
        val resolvedDisplayTitle =
            resolvedContact?.displayName?.takeIf { it.isNotBlank() } ?: input.rawSender
        val resolvedSimBadge =
            SubscriptionIdExtractor.resolveActiveSimBadgeLabel(input.subId, activeSims)
        val (resolvedIsMuted, resolvedSnoozedUntil) =
            resolveMuteAndSnoozeState(
                triage = input.triage,
                notificationPreference = notificationPreference,
                nowMs = nowMs,
            )
        return InboxThreadSummary(
            threadKey = input.threadKey,
            threadId = input.threadId,
            senderAddress = input.rawSender,
            displayTitle = resolvedDisplayTitle,
            avatarInitials = computeAvatarInitials(resolvedDisplayTitle),
            contactPhotoUri = resolvedContact?.photoThumbnailUri,
            snippet = input.snippet,
            isMms = input.isMms,
            mmsDownloadState = input.mmsDownloadState,
            timestampEpochMs = input.timestampEpochMs,
            formattedTimestamp = formatRelativeThreadTime(input.timestampEpochMs, nowMs),
            unreadCount = input.unreadCount,
            simBadgeLabel = resolvedSimBadge,
            isOtp = input.isOtp,
            category = input.resolvedCategory,
            isStarred = input.triage?.isStarred == true,
            hasAutoPayNotice = input.hasAutoPay,
            isPinned = input.triage?.isPinned == true,
            pinnedAtMillis = if (input.triage?.isPinned == true) input.triage.pinnedAtMillis else 0L,
            isArchived = input.triage?.isArchived == true,
            isMuted = resolvedIsMuted,
            snoozedUntilEpochMillis = resolvedSnoozedUntil,
            latestMessageId = input.latestMessageId.takeIf { it.isNotBlank() && !it.endsWith(":0") },
            isLatestMessageOutbound = input.isLatestMessageOutbound,
            failedMessageCount = input.failedMessageCount,
        )
    }

    private fun resolveMuteAndSnoozeState(
        triage: ThreadTriageStateEntity?,
        notificationPreference: ConversationNotificationPreferenceEntity?,
        nowMs: Long,
    ): Pair<Boolean, Long?> {
        if (notificationPreference != null) {
            if (notificationPreference.isTimedMuteExpired(nowMs)) {
                val expiredAt = notificationPreference.mutedUntilEpochMillis ?: 0L
                val reMutedAfterExpiry =
                    triage != null &&
                        triage.isMuted &&
                        triage.updatedAtMillis > notificationPreference.updatedAtEpochMillis &&
                        triage.updatedAtMillis >= expiredAt
                return reMutedAfterExpiry to null
            }
            val mutedUntil = notificationPreference.mutedUntilEpochMillis
            if (mutedUntil != null) {
                return true to mutedUntil
            }
            val isMuted = notificationPreference.isEffectivelyMutedAt(nowMs) || triage?.isMuted == true
            return isMuted to null
        }
        return (triage?.isMuted == true) to null
    }

    private suspend fun streamCursorPages(
        startAfterId: Long,
        pageSize: Int,
        queryPage: (lastSeenId: Long, pageSize: Int) -> CursorPageResult,
        onPage: suspend (page: List<RawProviderMessage>, observedTotal: Int) -> Unit,
    ): Boolean {
        var lastSeenId = startAfterId.coerceAtLeast(0L)
        while (true) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return false
            }
            val pageResult = queryPage(lastSeenId, pageSize)
            if (pageResult.failed) {
                return false
            }
            if (pageResult.chunks.isEmpty()) {
                if (pageResult.hasMorePages && pageResult.maxObservedRowId > lastSeenId) {
                    lastSeenId = pageResult.maxObservedRowId
                    continue
                }
                return true
            }
            for (chunk in pageResult.chunks) {
                if (!accessGuard.canReadHistoricalTelephony()) {
                    return false
                }
                if (chunk.isEmpty()) continue
                onPage(chunk, pageResult.observedTotal)
                lastSeenId = maxOf(lastSeenId, chunk.maxOf { it.rowId })
            }
            if (pageResult.maxObservedRowId > lastSeenId) {
                lastSeenId = pageResult.maxObservedRowId
            }
            if (!pageResult.hasMorePages) {
                return true
            }
        }
    }

    private data class CursorPageResult(
        val chunks: List<List<RawProviderMessage>>,
        val hasMorePages: Boolean,
        val observedTotal: Int,
        val failed: Boolean = false,
        val maxObservedRowId: Long = 0L,
    )

    private class CursorPageSpec<T>(
        val uri: Uri,
        val projection: Array<String>,
        val idColumn: String,
        val readRow: (cursor: Cursor, lastSeenId: Long) -> T?,
        val mapBatch: (List<T>) -> List<RawProviderMessage>,
    )

    private fun <T> queryCursorPageSafely(
        spec: CursorPageSpec<T>,
        lastSeenId: Long,
        pageSize: Int,
    ): CursorPageResult =
        try {
            val cursor =
                context.contentResolver.query(
                    spec.uri,
                    spec.projection,
                    "${spec.idColumn} > ?",
                    arrayOf(lastSeenId.toString()),
                    "${spec.idColumn} ASC LIMIT $pageSize",
                )
            if (cursor == null) {
                CursorPageResult(emptyList(), hasMorePages = false, observedTotal = 0)
            } else {
                cursor.use { c -> collectCursorPages(c, spec, lastSeenId, pageSize) }
            }
        } catch (_: SecurityException) {
            // Role revoked concurrently; return safe empty page.
            CursorPageResult(emptyList(), hasMorePages = false, observedTotal = 0, failed = true)
        } catch (_: IllegalArgumentException) {
            // Provider column mismatch on custom test stub; fall back safely.
            CursorPageResult(emptyList(), hasMorePages = false, observedTotal = 0, failed = true)
        }

    private fun <T> collectCursorPages(
        cursor: Cursor,
        spec: CursorPageSpec<T>,
        lastSeenId: Long,
        pageSize: Int,
    ): CursorPageResult {
        val cursorCount = cursor.count
        val providerIgnoredLimit = cursorCount > pageSize
        val chunks = ArrayList<List<RawProviderMessage>>()
        var currentBatch = ArrayList<T>(pageSize.coerceAtMost(cursorCount.coerceAtLeast(1)))
        var matchedRows = 0
        var scannedRows = 0
        var maxObservedRowId = lastSeenId

        while (cursor.moveToNext()) {
            val rawRowId = cursor.getLongOrDefault(spec.idColumn, 0L)
            if (rawRowId > maxObservedRowId) {
                maxObservedRowId = rawRowId
            }
            if (rawRowId > lastSeenId) {
                scannedRows += 1
            }
            val row = spec.readRow(cursor, lastSeenId) ?: continue
            currentBatch += row
            matchedRows += 1
            if (currentBatch.size >= pageSize) {
                val mapped = spec.mapBatch(currentBatch)
                if (mapped.isNotEmpty()) {
                    chunks += mapped
                }
                currentBatch = ArrayList(pageSize)
            }
        }
        if (currentBatch.isNotEmpty()) {
            val mapped = spec.mapBatch(currentBatch)
            if (mapped.isNotEmpty()) {
                chunks += mapped
            }
        }
        val hasMorePages = !providerIgnoredLimit && scannedRows >= pageSize
        return CursorPageResult(
            chunks = chunks,
            hasMorePages = hasMorePages,
            observedTotal = if (providerIgnoredLimit) matchedRows else 0,
            maxObservedRowId = maxObservedRowId,
        )
    }

    private fun querySmsPageSafely(
        lastSeenId: Long,
        pageSize: Int,
    ): CursorPageResult =
        queryCursorPageSafely(
            spec =
                CursorPageSpec(
                    uri = Telephony.Sms.CONTENT_URI,
                    projection = SMS_PROJECTION,
                    idColumn = Telephony.Sms._ID,
                    readRow = ::readSmsCursorRow,
                    mapBatch = { it },
                ),
            lastSeenId = lastSeenId,
            pageSize = pageSize,
        )

    private fun readSmsCursorRow(
        cursor: Cursor,
        lastSeenId: Long,
    ): RawProviderMessage? {
        val rowId = cursor.getLongOrDefault(Telephony.Sms._ID, 0L)
        if (rowId <= lastSeenId) return null
        val threadId = cursor.getLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
        return parseSmsCursorRow(cursor = cursor, rowId = rowId, threadId = threadId)
    }

    private fun parseSmsCursorRow(
        cursor: Cursor,
        rowId: Long,
        threadId: Long,
    ): RawProviderMessage {
        val address = cursor.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
        val body = cursor.getStringOrEmpty(Telephony.Sms.BODY)
        val timestamps = cursor.readSmsTimestamps()
        val effectiveDate =
            if (timestamps.date.value > 0L) {
                timestamps.date.value
            } else {
                timestamps.dateSent.value
            }
        val smsType = cursor.getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
        val isDraft = smsType == Telephony.Sms.MESSAGE_TYPE_DRAFT
        val isOutbound = isOutboundSmsType(smsType)
        val isFailed = smsType == Telephony.Sms.MESSAGE_TYPE_FAILED
        val readFlag = if (isDraft) true else cursor.getIntOrDefault(Telephony.Sms.READ, 1) != 0
        val subId = cursor.getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1)
        return RawProviderMessage(
            rowId = rowId,
            threadId = threadId,
            sender = address,
            snippet = body,
            timestampEpochMs = effectiveDate,
            isRead = readFlag,
            subId = subId,
            isMms = false,
            mmsDownloadState = MmsDownloadState.NOT_APPLICABLE,
            isDraft = isDraft,
            isOutbound = isOutbound,
            isFailed = isFailed,
        )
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
        val isOutbound: Boolean = false,
        val isFailed: Boolean = false,
    )

    private fun queryMmsPageSafely(
        lastSeenId: Long,
        pageSize: Int,
    ): CursorPageResult {
        val vaultedMmsFilter = activePassVaultedMmsFilter
        return queryCursorPageSafely(
            spec =
                CursorPageSpec(
                    uri = Telephony.Mms.CONTENT_URI,
                    projection = MMS_PROJECTION,
                    idColumn = BaseColumns._ID,
                    readRow = { cursor, seenId -> readMmsCursorRow(cursor, seenId, vaultedMmsFilter) },
                    mapBatch = { headers -> filterVaultedMmsMessages(hydrateMmsHeadersBatch(headers), vaultedMmsFilter) },
                ),
            lastSeenId = lastSeenId,
            pageSize = pageSize,
        )
    }

    private fun readMmsCursorRow(
        cursor: Cursor,
        lastSeenId: Long,
        vaultedMmsFilter: VaultedMmsFilter = VaultedMmsFilter.EMPTY,
    ): RawMmsHeader? {
        val mmsId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
        if (mmsId <= 0L || mmsId <= lastSeenId) return null
        val threadId = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
        if (vaultedMmsFilter.isVaultedThread(threadId)) return null
        return parseMmsHeaderRow(cursor = cursor, mmsId = mmsId, threadId = threadId)
    }

    private fun parseMmsHeaderRow(
        cursor: Cursor,
        mmsId: Long,
        threadId: Long,
    ): RawMmsHeader {
        val timestamps = cursor.readMmsTimestamps()
        val effectiveDate =
            if (timestamps.date.value > 0L) {
                timestamps.date.value
            } else {
                timestamps.dateSent.value
            }
        val readFlag = cursor.getIntOrDefault(Telephony.Mms.READ, 1) != 0
        val subId = cursor.getIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1)
        val subject = cursor.getStringOrEmpty(Telephony.Mms.SUBJECT).trim()
        val messageSize = cursor.getLongOrDefault(Telephony.Mms.MESSAGE_SIZE, 0L)
        val mmsType = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
        val status = cursor.getIntOrDefault(Telephony.Mms.STATUS, 0)
        val msgBox = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
        val isOutbound = isOutboundMmsBox(msgBox)
        val isFailed = msgBox == Telephony.Mms.MESSAGE_BOX_FAILED
        return RawMmsHeader(
            mmsId = mmsId,
            threadId = threadId,
            effectiveDate = effectiveDate,
            readFlag = readFlag,
            subId = subId,
            subject = subject,
            messageSize = messageSize,
            mmsType = mmsType,
            status = status,
            isOutbound = isOutbound,
            isFailed = isFailed,
        )
    }

    private data class CachedMmsLookup(
        val cachedSenders: Map<Long, String>,
        val cachedParts: Map<Long, MmsPartsPreview>,
        val uncachedSenderIds: List<Long>,
        val uncachedPartIds: List<Long>,
    )

    private fun hydrateMmsHeadersBatch(headers: List<RawMmsHeader>): List<RawProviderMessage> {
        if (headers.isEmpty()) return emptyList()

        val downloadStates = headers.map { MmsDownloadStateResolver.resolve(it.mmsType, it.status) }
        val cacheKeys =
            headers.mapIndexed { idx, hdr ->
                MessageCacheKey(
                    stableSmsId = "mms:${hdr.mmsId}",
                    timestampEpochMs = hdr.effectiveDate,
                    isRead = hdr.readFlag,
                    mmsDownloadState = downloadStates[idx],
                    isOutbound = hdr.isOutbound,
                    isFailed = hdr.isFailed,
                )
            }

        val lookup = lookupCachedMmsMetadata(headers, cacheKeys)
        val preferRecipientById = headers.associate { it.mmsId to it.isOutbound }
        val queriedSenders =
            if (lookup.uncachedSenderIds.isNotEmpty()) {
                queryMmsSendersBatch(
                    mmsIds = lookup.uncachedSenderIds,
                    preferRecipientById = preferRecipientById,
                )
            } else {
                emptyMap()
            }
        val queriedParts =
            if (lookup.uncachedPartIds.isNotEmpty()) {
                queryMmsPartsBatch(lookup.uncachedPartIds)
            } else {
                emptyMap()
            }
        storeQueriedMmsMetadata(headers, cacheKeys, queriedSenders, queriedParts)

        return headers.mapIndexed { idx, hdr ->
            val sender = lookup.cachedSenders[hdr.mmsId] ?: queriedSenders[hdr.mmsId].orEmpty()
            val partPreview = lookup.cachedParts[hdr.mmsId] ?: queriedParts[hdr.mmsId] ?: MmsPartsPreview()
            val downloadState = downloadStates[idx]
            val snippet =
                buildMmsSnippet(
                    subject = hdr.subject,
                    partPreview = partPreview,
                    messageSize = hdr.messageSize,
                    downloadState = downloadState,
                )
            RawProviderMessage(
                rowId = hdr.mmsId,
                threadId = hdr.threadId,
                sender = sender,
                snippet = snippet,
                timestampEpochMs = hdr.effectiveDate,
                isRead = hdr.readFlag,
                subId = hdr.subId,
                isMms = true,
                mmsDownloadState = downloadState,
                isOutbound = hdr.isOutbound,
                isFailed = hdr.isFailed,
            )
        }
    }

    @VisibleForTesting
    internal fun probeCachedMmsMetadataLookup(mmsIds: List<Long>): Int {
        val headers =
            mmsIds.map { id ->
                RawMmsHeader(
                    mmsId = id,
                    threadId = 0L,
                    effectiveDate = 0L,
                    readFlag = true,
                    subId = -1,
                    subject = "",
                    messageSize = 0L,
                    mmsType = 0,
                    status = 0,
                )
            }
        val keys =
            headers.map { hdr ->
                MessageCacheKey(
                    stableSmsId = "mms:${hdr.mmsId}",
                    timestampEpochMs = hdr.effectiveDate,
                    isRead = hdr.readFlag,
                    mmsDownloadState = MmsDownloadState.DOWNLOADED,
                    isOutbound = hdr.isOutbound,
                )
            }
        return lookupCachedMmsMetadata(headers, keys).cachedSenders.size
    }

    private fun lookupCachedMmsMetadata(
        headers: List<RawMmsHeader>,
        cacheKeys: List<MessageCacheKey>,
    ): CachedMmsLookup {
        val cachedSenders = HashMap<Long, String>(headers.size)
        val cachedParts = HashMap<Long, MmsPartsPreview>(headers.size)
        val uncachedSenderIds = ArrayList<Long>()
        val uncachedPartIds = ArrayList<Long>()
        synchronized(threadCacheLock) {
            for (idx in headers.indices) {
                val mmsId = headers[idx].mmsId
                val key = cacheKeys[idx]
                mmsSenderCache[key]?.let { cachedSenders[mmsId] = it } ?: run { uncachedSenderIds += mmsId }
                mmsPartsPreviewCache[key]?.let { cachedParts[mmsId] = it } ?: run { uncachedPartIds += mmsId }
            }
        }
        return CachedMmsLookup(cachedSenders, cachedParts, uncachedSenderIds, uncachedPartIds)
    }

    private fun storeQueriedMmsMetadata(
        headers: List<RawMmsHeader>,
        cacheKeys: List<MessageCacheKey>,
        queriedSenders: Map<Long, String>,
        queriedParts: Map<Long, MmsPartsPreview>,
    ) {
        if (queriedSenders.isEmpty() && queriedParts.isEmpty()) return
        synchronized(threadCacheLock) {
            for (idx in headers.indices) {
                val mmsId = headers[idx].mmsId
                val key = cacheKeys[idx]
                queriedSenders[mmsId]?.let { mmsSenderCache[key] = it }
                queriedParts[mmsId]?.let { mmsPartsPreviewCache[key] = it }
            }
        }
    }

    private fun queryMmsSendersBatch(
        mmsIds: List<Long>,
        preferRecipientById: Map<Long, Boolean>,
    ): Map<Long, String> =
        MmsBatchQueryHelper.queryChunkedWithFallback(
            mmsIds = mmsIds,
            tryQueryChunk = { chunk, resolved ->
                tryQueryMmsSendersBatchChunk(chunk, preferRecipientById, resolved)
            },
            fallbackSingle = { mmsId ->
                queryMmsSenderAddress(
                    mmsId = mmsId,
                    preferRecipient = preferRecipientById[mmsId] ?: false,
                )
            },
        )

    private fun tryQueryMmsSendersBatchChunk(
        chunk: List<Long>,
        preferRecipientById: Map<Long, Boolean>,
        resolved: MutableMap<Long, String>,
    ): Boolean =
        MmsBatchQueryHelper.tryQueryAddrBatchChunkMapped(
            contentResolver = context.contentResolver,
            chunk = chunk,
            resolved = resolved,
        ) { mmsId, parsed ->
            MmsBatchQueryHelper.selectPreferredMmsAddress(
                fromAddress = parsed.fromAddress,
                recipientAddress = parsed.recipientAddresses.firstOrNull(),
                fallbackAddress = parsed.fallbackAddress,
                preferRecipient = preferRecipientById[mmsId] ?: false,
            )
        }

    private fun queryMmsPartsBatch(mmsIds: List<Long>): Map<Long, MmsPartsPreview> =
        MmsBatchQueryHelper.queryChunkedWithFallback(
            mmsIds = mmsIds,
            tryQueryChunk = ::tryQueryMmsPartsBatchChunk,
            fallbackSingle = ::queryMmsPartsPreview,
        )

    private fun tryQueryMmsPartsBatchChunk(
        chunk: List<Long>,
        resolved: MutableMap<Long, MmsPartsPreview>,
    ): Boolean {
        val mediaById = HashMap<Long, String>(chunk.size)
        val captionById = HashMap<Long, String>(chunk.size)
        val chunkSucceeded =
            MmsBatchQueryHelper.queryPartBatchChunk(
                contentResolver = context.contentResolver,
                chunk = chunk,
                projection = MMS_BATCH_PART_PREVIEW_PROJECTION,
            ) { cursor, idSet ->
                while (cursor.moveToNext()) {
                    val mmsId = cursor.getLongOrDefault(Telephony.Mms.Part.MSG_ID, -1L)
                    if (mmsId !in idSet) continue
                    val contentType =
                        cursor
                            .getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE)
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
        if (!chunkSucceeded) return false
        for (mmsId in chunk) {
            resolved[mmsId] =
                MmsPartsPreview(
                    mediaLabel = mediaById[mmsId],
                    captionText = captionById[mmsId],
                )
        }
        return true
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
            val liveSms =
                queryPresentRowIdsForUri(
                    uri = Telephony.Sms.CONTENT_URI,
                    idColumn = Telephony.Sms._ID,
                    ids = smsIds,
                ) ?: return null
            for (id in liveSms) {
                present += "sms:$id"
            }
        }
        if (mmsIds.isNotEmpty()) {
            val liveMms =
                queryPresentRowIdsForUri(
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
            val cursor =
                context.contentResolver.query(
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

    private fun resolveMediaLabel(contentType: String): String? =
        when {
            contentType.startsWith("image/") -> "MMS photo"
            contentType.startsWith("video/") -> "MMS video"
            contentType.startsWith("audio/") -> "MMS audio"
            contentType.contains("vcard") -> "MMS contact card"
            contentType.isNotEmpty() -> "MMS attachment"
            else -> null
        }

    private data class ThreadSnapshotInput(
        val threadKey: String,
        val threadId: Long,
        val latestMessageId: String,
        val isLatestMessageOutbound: Boolean? = null,
        val hasOutboundMessage: Boolean? = null,
        val rawSender: String,
        val snippet: String,
        val isMms: Boolean,
        val mmsDownloadState: MmsDownloadState,
        val timestampEpochMs: Long,
        val unreadCount: Int,
        val failedMessageCount: Int = 0,
        val subId: Int,
        val isOtp: Boolean,
        val resolvedCategory: SmsCategory,
        val hasAutoPay: Boolean,
        val triage: ThreadTriageStateEntity?,
        val cachedContact: ContactSummary?,
        val hasValidCachedContact: Boolean,
    )

    private data class CachedThreadContact(
        val sender: String,
        val generation: Long,
        val summary: ContactSummary?,
    )

    private class MarkReadTargetIndex(
        val threadKeys: Set<String>,
        val threadIds: Set<Long>,
        val fallbackLower: Set<String>,
        val normalizedFallbackKeys: Set<String>,
    ) {
        val isEmpty: Boolean
            get() =
                threadKeys.isEmpty() &&
                    threadIds.isEmpty() &&
                    fallbackLower.isEmpty() &&
                    normalizedFallbackKeys.isEmpty()
    }

    private class ThreadAccumulator(
        val threadKey: String,
    ) {
        private var latestMessage: RawProviderMessage? = null
        private var latestDecision: ClassificationDecision? = null
        private var persistedCategory: SmsCategory? = null
        private var unreadCount: Int = 0
        private var failedMessageCount: Int = 0
        private var otpDetected: Boolean = false
        private var hasAutoPay: Boolean = false
        private var hasOutboundMessage: Boolean? = null
        private var cachedSenderLower: String? = null
        private var cachedNormalizedSenderKey: String? = null
        var cachedContact: CachedThreadContact? = null

        fun currentUnreadCount(): Int = unreadCount

        fun latestMessageSnapshot(): RawProviderMessage? = latestMessage

        fun setUnreadAndFailedCounts(
            nextUnreadCount: Int,
            nextFailedCount: Int,
        ): Boolean {
            val coercedUnread = nextUnreadCount.coerceAtLeast(0)
            val coercedFailed = nextFailedCount.coerceAtLeast(0)
            if (unreadCount == coercedUnread && failedMessageCount == coercedFailed) return false
            unreadCount = coercedUnread
            failedMessageCount = coercedFailed
            return true
        }

        fun restoreFromEntity(entity: InboxThreadSummaryEntity) {
            if (latestMessage != null) return
            latestMessage =
                RawProviderMessage(
                    rowId = entity.latestMessageRowId,
                    threadId = entity.threadId,
                    sender = entity.senderAddress,
                    snippet = entity.snippet,
                    timestampEpochMs = entity.timestampEpochMs,
                    isRead = entity.latestMessageIsRead,
                    subId = entity.subId,
                    isMms = entity.latestMessageIsMms,
                    mmsDownloadState = parseMmsDownloadState(entity.mmsDownloadState, entity.latestMessageIsMms),
                    isOutbound = entity.latestMessageIsOutbound,
                )
            cachedSenderLower = null
            cachedNormalizedSenderKey = null
            persistedCategory = parseSmsCategory(entity.category)
            unreadCount = entity.unreadCount.coerceAtLeast(0)
            failedMessageCount = entity.failedMessageCount.coerceAtLeast(0)
            otpDetected = entity.isOtp
            hasAutoPay = entity.hasAutoPayNotice
            hasOutboundMessage =
                if (entity.hasOutboundMessage == true || entity.latestMessageIsOutbound == true) {
                    true
                } else {
                    entity.hasOutboundMessage
                }
        }

        fun updateLatestDecision(decision: ClassificationDecision) {
            latestDecision = decision
            persistedCategory = decision.category
            if (decision.labels.contains(MessageLabel.OTP)) {
                otpDetected = true
            }
            if (decision.labels.contains(MessageLabel.MANDATE)) {
                hasAutoPay = true
            }
        }

        @Suppress("ComplexCondition", "CyclomaticComplexMethod")
        fun merge(
            msg: RawProviderMessage,
            decision: ClassificationDecision?,
        ) {
            val currentLatest = latestMessage
            val isSameMessageInPlace =
                currentLatest != null &&
                    currentLatest.isMms == msg.isMms &&
                    currentLatest.rowId == msg.rowId &&
                    msg.rowId > 0L
            if (!msg.isRead && !isSameMessageInPlace) {
                unreadCount += 1
            }
            if (msg.isFailed && !isSameMessageInPlace) {
                failedMessageCount += 1
            } else if (isSameMessageInPlace && currentLatest.isFailed != msg.isFailed) {
                failedMessageCount =
                    if (msg.isFailed) {
                        failedMessageCount + 1
                    } else {
                        (failedMessageCount - 1).coerceAtLeast(0)
                    }
            }
            if (!otpDetected &&
                (
                    decision?.labels?.contains(MessageLabel.OTP) == true ||
                        NotificationChannelRouter.isOtpMessage(msg.snippet)
                )
            ) {
                otpDetected = true
            }
            if (!hasAutoPay &&
                (
                    decision?.labels?.contains(MessageLabel.MANDATE) == true ||
                        AUTOPAY_PRE_DEBIT_REGEX.containsMatchIn(msg.snippet)
                )
            ) {
                hasAutoPay = true
            }
            if (!msg.isDraft) {
                if (msg.isOutbound == true) {
                    hasOutboundMessage = true
                } else if (hasOutboundMessage == null && msg.isOutbound == false) {
                    hasOutboundMessage = false
                }
            }
            if (currentLatest == null ||
                isSameMessageInPlace ||
                msg.timestampEpochMs > currentLatest.timestampEpochMs ||
                (msg.timestampEpochMs == currentLatest.timestampEpochMs && msg.rowId >= currentLatest.rowId)
            ) {
                val previousSender = currentLatest?.sender
                latestMessage = msg
                if (previousSender != msg.sender) {
                    cachedSenderLower = null
                    cachedNormalizedSenderKey = null
                }
                latestDecision = decision
                persistedCategory = decision?.category ?: persistedCategory
            }
        }

        fun toEntity(nowMs: Long): InboxThreadSummaryEntity? {
            val latest = latestMessage ?: return null
            val rawSender = latest.sender.ifBlank { "Unknown sender" }
            val resolvedCategory =
                latestDecision?.category
                    ?: persistedCategory
                    ?: inferLightweightCategory(rawSender, otpDetected)
            return InboxThreadSummaryEntity(
                threadKey = threadKey,
                threadId = latest.threadId,
                latestMessageRowId = latest.rowId,
                latestMessageIsMms = latest.isMms,
                senderAddress = rawSender,
                snippet = latest.snippet,
                timestampEpochMs = latest.timestampEpochMs,
                latestMessageIsRead = latest.isRead,
                subId = latest.subId,
                mmsDownloadState = latest.mmsDownloadState.name,
                unreadCount = unreadCount,
                isOtp = otpDetected,
                hasAutoPayNotice = hasAutoPay,
                category = resolvedCategory.name,
                updatedAtEpochMs = nowMs,
                latestMessageIsOutbound = latest.isOutbound,
                hasOutboundMessage = hasOutboundMessage,
                failedMessageCount = failedMessageCount,
            )
        }

        fun matchesTargets(targetIndex: MarkReadTargetIndex): Boolean {
            if (threadKey in targetIndex.threadKeys) {
                return true
            }
            val latest = latestMessage ?: return false
            if (latest.threadId in targetIndex.threadIds) {
                return true
            }
            if (targetIndex.fallbackLower.isNotEmpty()) {
                val senderLower =
                    cachedSenderLower ?: latest.sender.lowercase(Locale.ROOT).also { cachedSenderLower = it }
                if (senderLower in targetIndex.fallbackLower) {
                    return true
                }
            }
            if (targetIndex.normalizedFallbackKeys.isNotEmpty()) {
                val normalizedKey =
                    cachedNormalizedSenderKey
                        ?: SenderAddressNormalizer.normalizeForGrouping(latest.sender).also {
                            cachedNormalizedSenderKey = it
                        }
                if (normalizedKey in targetIndex.normalizedFallbackKeys) {
                    return true
                }
            }
            return false
        }

        fun markReadInPlace() {
            unreadCount = 0
            latestMessage = latestMessage?.copy(isRead = true)
        }

        fun toSnapshotInput(
            triage: ThreadTriageStateEntity?,
            contactsPermissionGranted: Boolean,
            contactCacheGeneration: Long?,
        ): ThreadSnapshotInput? {
            val latest = latestMessage ?: return null
            val rawSender = latest.sender.ifBlank { "Unknown sender" }
            if (!contactsPermissionGranted) {
                cachedContact = null
            }
            val currentCache = cachedContact
            val hasValidCache =
                contactsPermissionGranted &&
                    contactCacheGeneration != null &&
                    currentCache != null &&
                    currentCache.sender == rawSender &&
                    currentCache.generation == contactCacheGeneration
            val resolvedCategory =
                latestDecision?.category
                    ?: persistedCategory
                    ?: inferLightweightCategory(rawSender, otpDetected)
            return ThreadSnapshotInput(
                threadKey = threadKey,
                threadId = latest.threadId,
                latestMessageId = if (latest.isMms) "mms:${latest.rowId}" else "sms:${latest.rowId}",
                isLatestMessageOutbound = latest.isOutbound,
                hasOutboundMessage = hasOutboundMessage,
                rawSender = rawSender,
                snippet = latest.snippet,
                isMms = latest.isMms,
                mmsDownloadState = latest.mmsDownloadState,
                timestampEpochMs = latest.timestampEpochMs,
                unreadCount = unreadCount,
                failedMessageCount = failedMessageCount,
                subId = latest.subId,
                isOtp = otpDetected,
                resolvedCategory = resolvedCategory,
                hasAutoPay = hasAutoPay,
                triage = triage,
                cachedContact = if (hasValidCache) currentCache?.summary else null,
                hasValidCachedContact = hasValidCache,
            )
        }
    }

    private fun queryMmsSenderAddress(
        mmsId: Long,
        preferRecipient: Boolean = false,
    ): String {
        val parsed =
            MmsBatchQueryHelper.queryAddressesForMessage(
                contentResolver = context.contentResolver,
                mmsId = mmsId,
            )
        return MmsBatchQueryHelper.selectPreferredMmsAddress(
            fromAddress = parsed.fromAddress,
            recipientAddress = parsed.recipientAddresses.firstOrNull(),
            fallbackAddress = parsed.fallbackAddress,
            preferRecipient = preferRecipient,
        )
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
            context.contentResolver
                .query(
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
                        val contentType =
                            cursor
                                .getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE)
                                .lowercase(Locale.ROOT)
                        if (contentType == "application/smil") continue
                        if (contentType == "text/plain") {
                            val txt = cursor.getStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
                            if (txt.isNotEmpty() && captionText == null) {
                                captionText = txt
                            }
                        } else if (mediaLabel == null) {
                            mediaLabel = resolveMediaLabel(contentType)
                        }
                    }
                }
        } catch (_: Exception) {
            // Ignore missing child part provider support.
        }
        return MmsPartsPreview(mediaLabel = mediaLabel, captionText = captionText)
    }

    private fun buildMmsSnippet(
        subject: String,
        partPreview: MmsPartsPreview,
        messageSize: Long,
        downloadState: MmsDownloadState,
    ): String {
        val sizeSuffix =
            if (messageSize >= 1024L) {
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
        val detail =
            when {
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

    private data class MessageCacheKey(
        val stableSmsId: String,
        val timestampEpochMs: Long,
        val isRead: Boolean,
        val mmsDownloadState: MmsDownloadState,
        val isOutbound: Boolean? = null,
        val isFailed: Boolean = false,
    )

    private data class RawProviderMessage(
        val rowId: Long,
        val threadId: Long,
        val sender: String,
        val snippet: String,
        val timestampEpochMs: Long,
        val isRead: Boolean,
        val subId: Int,
        val isMms: Boolean,
        val mmsDownloadState: MmsDownloadState,
        val isDraft: Boolean = false,
        val isOutbound: Boolean? = null,
        val isFailed: Boolean = false,
    ) {
        val groupingKey: String
            get() =
                if (threadId > 0L) {
                    "thread:$threadId"
                } else {
                    "sender:${SenderAddressNormalizer.normalizeForGrouping(sender)}"
                }

        val stableSmsId: String
            get() = if (isMms) "mms:$rowId" else "sms:$rowId"

        val cacheKey: MessageCacheKey
            get() =
                MessageCacheKey(
                    stableSmsId = stableSmsId,
                    timestampEpochMs = timestampEpochMs,
                    isRead = isRead,
                    mmsDownloadState = mmsDownloadState,
                    isOutbound = isOutbound,
                    isFailed = isFailed,
                )
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 250
        const val MAX_IN_CLAUSE_CHUNK_SIZE = MMS_MAX_IN_CLAUSE_CHUNK_SIZE
        internal const val BULK_DELETION_REBUILD_THRESHOLD = 25
        private const val MMS_REFRESH_CHUNK_SIZE = 100
        private const val ONE_HOUR_MS = 60L * 60_000L
        private val THREAD_SUMMARY_COMPARATOR =
            compareByDescending<InboxThreadSummary> { it.isPinned }
                .thenByDescending { if (it.isPinned) it.pinnedAtMillis else 0L }
                .thenByDescending { it.timestampEpochMs }
        private val AUTOPAY_PRE_DEBIT_REGEX =
            Regex("""(?i)\b(will be debited|pre[- ]?debit|autopay|e[- ]?mandate)\b""")
        private val AVATAR_WORD_SPLIT_REGEX = Regex("[\\s\\-_]+")
        private val TIME_ONLY_FORMATTERS_BY_LOCALE = ConcurrentHashMap<Locale, DateTimeFormatter>()
        private val DAY_MONTH_FORMATTERS_BY_LOCALE = ConcurrentHashMap<Locale, DateTimeFormatter>()

        internal fun isOutboundSmsType(smsType: Int): Boolean =
            smsType == Telephony.Sms.MESSAGE_TYPE_SENT ||
                smsType == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
                smsType == Telephony.Sms.MESSAGE_TYPE_FAILED ||
                smsType == Telephony.Sms.MESSAGE_TYPE_QUEUED

        internal fun isOutboundMmsBox(messageBox: Int): Boolean =
            messageBox == Telephony.Mms.MESSAGE_BOX_SENT ||
                messageBox == Telephony.Mms.MESSAGE_BOX_OUTBOX ||
                messageBox == Telephony.Mms.MESSAGE_BOX_FAILED

        private val UNREAD_SMS_PROJECTION =
            arrayOf(
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.READ,
                Telephony.Sms.TYPE,
            )

        private val UNREAD_AND_FAILED_MMS_PROJECTION =
            arrayOf(
                BaseColumns._ID,
                Telephony.Mms.THREAD_ID,
                Telephony.Mms.READ,
                Telephony.Mms.MESSAGE_BOX,
            )

        private val SMS_PROJECTION =
            arrayOf(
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
            )

        private val MMS_BATCH_PART_PREVIEW_PROJECTION =
            arrayOf(
                BaseColumns._ID,
                Telephony.Mms.Part.MSG_ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
            )

        internal fun computeAvatarInitials(displayTitle: String): String {
            val cleaned = displayTitle.trim()
            if (cleaned.isEmpty()) return "SM"
            val words = cleaned.split(AVATAR_WORD_SPLIT_REGEX).filter { it.isNotEmpty() }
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

        internal fun formatRelativeThreadTime(
            timestampMs: Long,
            nowMs: Long,
        ): String {
            if (timestampMs <= 0L) return ""
            val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
            val diffMinutes = diffMs / 60_000L
            if (diffMinutes < 1L) return "Now"
            if (diffMinutes < 60L) return "${diffMinutes}m"

            val zone = ZoneId.systemDefault()
            val msgZoned = Instant.ofEpochMilli(timestampMs).atZone(zone)
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val msgDate: LocalDate = msgZoned.toLocalDate()

            val locale = Locale.getDefault()
            return when {
                msgDate == today -> msgZoned.format(timeOnlyFormatter(locale))
                msgDate == today.minusDays(1) -> "Yesterday"
                else -> msgZoned.format(dayMonthFormatter(locale))
            }
        }

        internal fun timeOnlyFormatter(locale: Locale): DateTimeFormatter =
            TIME_ONLY_FORMATTERS_BY_LOCALE.computeIfAbsent(locale) {
                DateTimeFormatter.ofPattern("h:mm a", it)
            }

        internal fun dayMonthFormatter(locale: Locale): DateTimeFormatter =
            DAY_MONTH_FORMATTERS_BY_LOCALE.computeIfAbsent(locale) {
                DateTimeFormatter.ofPattern("d MMM", it)
            }
    }
}

interface BackgroundInboxSorter {
    val sortingState: StateFlow<InboxSortingState>
    val threads: StateFlow<List<InboxThreadSummary>>
        get() = MutableStateFlow(emptyList())
    val draftsByThreadKey: StateFlow<Map<String, ThreadDraftSummary>>
        get() = MutableStateFlow(emptyMap())

    fun syncAuthorizationState()

    fun startInitialSortIfAuthorized()

    fun refreshInboxIfAuthorized() {}

    fun invalidateAndRefreshIfAuthorized() {
        refreshInboxIfAuthorized()
    }

    fun requestDebouncedRefreshIfAuthorized() {
        refreshInboxIfAuthorized()
    }

    fun refreshSmsRowInPlaceIfAuthorized(smsId: Long) {
        refreshInboxIfAuthorized()
    }

    fun markThreadReadInPlace(
        threadId: Long,
        fallbackAddress: String? = null,
    ) {
        refreshInboxIfAuthorized()
    }

    fun markThreadsReadInPlace(targets: List<ThreadReadTarget>) {
        if (targets.isEmpty()) return
        for (target in targets) {
            markThreadReadInPlace(
                threadId = target.threadId,
                fallbackAddress = target.fallbackAddress,
            )
        }
    }
}

@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
class DefaultBackgroundInboxSorter(
    private val onboardingStateStore: OnboardingStateStore,
    private val smsRoleController: SmsRoleController,
    private val accessGuard: TelephonyAccessGuard,
    private val inboxCounter: TelephonyInboxCounter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val threadLoader: TelephonyInboxThreadLoader = EmptyTelephonyInboxThreadLoader,
    private val refreshDebounceMs: Long = DEFAULT_REFRESH_DEBOUNCE_MS,
    private val appMetadataDaoLazy: Lazy<AppMetadataDao?> = Lazy { null },
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val vaultTrashDaoLazy: Lazy<VaultTrashDao?> = Lazy { null },
) : BackgroundInboxSorter {
    @Inject
    constructor(
        onboardingStateStore: OnboardingStateStore,
        smsRoleController: SmsRoleController,
        accessGuard: TelephonyAccessGuard,
        inboxCounter: TelephonyInboxCounter,
        threadLoader: TelephonyInboxThreadLoader,
        appMetadataDao: Lazy<AppMetadataDao>,
        contactsResolver: ContactsResolver,
        vaultTrashDao: Lazy<VaultTrashDao>,
    ) : this(
        onboardingStateStore = onboardingStateStore,
        smsRoleController = smsRoleController,
        accessGuard = accessGuard,
        inboxCounter = inboxCounter,
        ioDispatcher = Dispatchers.IO,
        threadLoader = threadLoader,
        refreshDebounceMs = DEFAULT_REFRESH_DEBOUNCE_MS,
        appMetadataDaoLazy = Lazy { appMetadataDao.get() },
        contactsResolver = contactsResolver,
        vaultTrashDaoLazy = Lazy { vaultTrashDao.get() },
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val refreshLock = Any()
    private val pendingRefresh = AtomicBoolean(false)
    private val dynamicObserversStarted = AtomicBoolean(false)
    private var activeSortJob: Job? = null
    private var debounceJob: Job? = null

    private val _sortingState =
        MutableStateFlow<InboxSortingState>(
            InboxSortingState.BlockedUntilOnboardingComplete,
        )
    override val sortingState: StateFlow<InboxSortingState> = _sortingState.asStateFlow()

    private val _threads = MutableStateFlow<List<InboxThreadSummary>>(emptyList())
    override val threads: StateFlow<List<InboxThreadSummary>> = _threads.asStateFlow()
    override val draftsByThreadKey: StateFlow<Map<String, ThreadDraftSummary>>
        get() = threadLoader.draftsByThreadKey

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
            startInitialSortAlreadyAuthorized()
        } else {
            refreshInboxAlreadyAuthorized()
        }
    }

    override fun startInitialSortIfAuthorized() {
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return
        }
        startInitialSortAlreadyAuthorized()
    }

    private fun startInitialSortAlreadyAuthorized() {
        launchSortOrRefreshAlreadyAuthorized(runInitialFirst = true)
    }

    private fun refreshInboxAlreadyAuthorized() {
        launchSortOrRefreshAlreadyAuthorized(runInitialFirst = false)
    }

    private fun launchSortOrRefreshAlreadyAuthorized(runInitialFirst: Boolean) {
        if (dynamicObserversStarted.compareAndSet(false, true)) {
            launchDynamicQuarantineAndContactsObservers(
                scope = scope,
                appMetadataDaoLazy = appMetadataDaoLazy,
                contactsResolver = contactsResolver,
                vaultTrashDaoLazy = vaultTrashDaoLazy,
                onQuarantinePreferenceChanged = ::refreshInboxIfAuthorized,
                onContactsChanged = ::requestDebouncedRefreshIfAuthorized,
                onVaultedThreadsChanged = ::refreshInboxIfAuthorized,
            )
        }
        synchronized(refreshLock) {
            debounceJob?.cancel()
            debounceJob = null
            if (activeSortJob?.isActive == true) {
                pendingRefresh.set(true)
                return
            }
            activeSortJob =
                scope.launch {
                    runSortLoopAndDrainPending(runInitialFirst = runInitialFirst)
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
            debounceJob =
                scope.launch {
                    if (refreshDebounceMs > 0L) {
                        delay(refreshDebounceMs)
                    }
                    refreshInboxIfAuthorized()
                }
        }
    }

    override fun invalidateAndRefreshIfAuthorized() {
        threadLoader.invalidateCache()
        refreshInboxIfAuthorized()
    }

    override fun markThreadReadInPlace(
        threadId: Long,
        fallbackAddress: String?,
    ) {
        markThreadsReadInPlace(
            listOf(
                ThreadReadTarget(
                    threadId = threadId,
                    fallbackAddress = fallbackAddress,
                ),
            ),
        )
    }

    override fun markThreadsReadInPlace(targets: List<ThreadReadTarget>) {
        if (!accessGuard.canReadHistoricalTelephony() || targets.isEmpty()) {
            return
        }
        val updatedFromLoader = threadLoader.markThreadsReadInPlace(targets)
        if (updatedFromLoader != null) {
            _threads.value = updatedFromLoader
            scope.launch {
                threadLoader.persistPendingUnreadUpdates()
            }
            return
        }
        applyFallbackMarkThreadsRead(targets)
    }

    private fun applyFallbackMarkThreadsRead(targets: List<ThreadReadTarget>) {
        val targetThreadIds = HashSet<Long>()
        val targetFallbackLower = HashSet<String>()
        for (target in targets) {
            if (target.threadId > 0L) {
                targetThreadIds += target.threadId
            }
            val normalizedFallback = target.fallbackAddress?.trim().orEmpty()
            if (normalizedFallback.isNotEmpty()) {
                targetFallbackLower += normalizedFallback.lowercase(Locale.ROOT)
            }
        }
        val currentThreads = _threads.value
        if (targetThreadIds.isEmpty() && targetFallbackLower.isEmpty()) {
            if (currentThreads.isEmpty()) {
                requestDebouncedRefreshIfAuthorized()
            }
            return
        }
        var changed = false
        val updated =
            currentThreads.map { thread ->
                if (thread.unreadCount > 0 &&
                    matchesFallbackReadTarget(thread, targetThreadIds, targetFallbackLower)
                ) {
                    changed = true
                    thread.copy(unreadCount = 0)
                } else {
                    thread
                }
            }
        if (changed) {
            _threads.value = updated
        } else if (currentThreads.isEmpty()) {
            requestDebouncedRefreshIfAuthorized()
        }
    }

    private fun matchesFallbackReadTarget(
        thread: InboxThreadSummary,
        targetThreadIds: Set<Long>,
        targetFallbackLower: Set<String>,
    ): Boolean =
        (targetThreadIds.isNotEmpty() && thread.threadId > 0L && thread.threadId in targetThreadIds) ||
            (targetFallbackLower.isNotEmpty() && thread.senderAddress.lowercase(Locale.ROOT) in targetFallbackLower)

    override fun refreshInboxIfAuthorized() {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return
        }
        refreshInboxAlreadyAuthorized()
    }

    override fun refreshSmsRowInPlaceIfAuthorized(smsId: Long) {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return
        }
        if (smsId > 0L) {
            threadLoader.enqueueSmsRowRefresh(smsId)
        }
        refreshInboxAlreadyAuthorized()
    }

    private suspend fun runSortLoopAndDrainPending(runInitialFirst: Boolean) {
        try {
            var isInitialPass = runInitialFirst
            var shouldContinue = true
            while (shouldContinue) {
                val passSucceeded =
                    if (isInitialPass) {
                        isInitialPass = false
                        executeInitialSortPass()
                    } else {
                        executeRefreshPass()
                    }
                if (!passSucceeded) return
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
        _sortingState.value =
            InboxSortingState.SortingInBackground(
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
        val loadedThreads =
            threadLoader.loadThreadsReadOnly { processed, batchTotal ->
                if (accessGuard.canReadHistoricalTelephony()) {
                    _sortingState.value =
                        InboxSortingState.SortingInBackground(
                            processedMessages = processed,
                            totalMessages = batchTotal.coerceAtLeast(total),
                        )
                }
            }
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return false
        }
        _threads.value = loadedThreads
        _sortingState.value =
            InboxSortingState.SortingInBackground(
                processedMessages = total,
                totalMessages = total,
            )
        _sortingState.value = InboxSortingState.UpToDate(categorizedMessages = total)
        return true
    }

    private suspend fun executeRefreshPass(): Boolean {
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return false
        }
        val loadedThreads = threadLoader.loadThreadsReadOnly()
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return false
        }
        val previousTotal = (_sortingState.value as? InboxSortingState.UpToDate)?.categorizedMessages ?: 0
        val derivedTotal =
            threadLoader.currentTotalMessageCount()
                ?: maxOf(previousTotal, loadedThreads.size)
        _threads.value = loadedThreads
        _sortingState.value = InboxSortingState.UpToDate(categorizedMessages = derivedTotal)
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
        const val DEFAULT_REFRESH_DEBOUNCE_MS = 250L
    }
}

@Suppress("LongParameterList")
private fun launchDynamicQuarantineAndContactsObservers(
    scope: CoroutineScope,
    appMetadataDaoLazy: Lazy<AppMetadataDao?>,
    contactsResolver: ContactsResolver,
    vaultTrashDaoLazy: Lazy<VaultTrashDao?>,
    onQuarantinePreferenceChanged: () -> Unit,
    onContactsChanged: () -> Unit,
    onVaultedThreadsChanged: () -> Unit,
) {
    scope.launch {
        runCatching {
            appMetadataDaoLazy
                .get()
                ?.observeByKey(TelephonyMetadataPreferenceReader.KEY_QUARANTINE_UNKNOWN_SENDERS)
                ?.map { it?.metadataValue }
                ?.distinctUntilChanged()
                ?.drop(1)
                ?.collect {
                    onQuarantinePreferenceChanged()
                }
        }
    }
    scope.launch {
        runCatching {
            contactsResolver.contactsChangeFlow
                .drop(1)
                .collect {
                    onContactsChanged()
                }
        }
    }
    scope.launch {
        runCatching {
            vaultTrashDaoLazy
                .get()
                ?.observeAllVaultedThreads()
                ?.distinctUntilChanged()
                ?.drop(1)
                ?.collect {
                    onVaultedThreadsChanged()
                }
        }
    }
}
