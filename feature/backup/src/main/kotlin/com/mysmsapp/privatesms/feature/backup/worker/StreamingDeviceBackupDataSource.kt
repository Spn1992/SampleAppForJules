@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.worker

import android.content.Context
import android.database.Cursor
import android.provider.Telephony
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.feature.backup.AndroidBackupSimMetadataProvider
import com.mysmsapp.privatesms.feature.backup.BackupDeviceDataReader
import com.mysmsapp.privatesms.feature.backup.BackupExternalPreferencesContributor
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.BackupSimMetadataProvider
import com.mysmsapp.privatesms.feature.backup.BlockRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.CanonicalMessageIdCodec
import com.mysmsapp.privatesms.feature.backup.ConversationNotificationPreferenceBackupRecord
import com.mysmsapp.privatesms.feature.backup.CustomFolderBackupRecord
import com.mysmsapp.privatesms.feature.backup.CustomSmsParserRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.KeywordSortingRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.MmsMessageBackupSource
import com.mysmsapp.privatesms.feature.backup.MmsPartBackupSource
import com.mysmsapp.privatesms.feature.backup.MmsThreadAddressBatchResolver
import com.mysmsapp.privatesms.feature.backup.PassbookAccountNicknameBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCategoryOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCategorySplitBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCsvImportBatchBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCsvImportedTransactionBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookDismissedDuplicatePairBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookHiddenAccountBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookIouEntryBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookIouSettlementLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualAccountBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualCashExpenseBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualRecurringOccurrenceBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualRecurringTemplateBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookMergedDuplicateLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookMonthlyBudgetBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookNetWorthSnapshotBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookReceiptAttachmentBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookRecurringCommitmentBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookRefundLinkBackupDataSource
import com.mysmsapp.privatesms.feature.backup.PassbookRefundLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSavingsGoalBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSavingsGoalContributionBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSavingsGoalLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSmartReminderBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionAnnotationBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledMmsAttachmentBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsPartBackupRecord
import com.mysmsapp.privatesms.feature.backup.PinnedMessageBackupRecord
import com.mysmsapp.privatesms.feature.backup.PlaintextExportQueryFilter
import com.mysmsapp.privatesms.feature.backup.ReminderLifecycleMetadata
import com.mysmsapp.privatesms.feature.backup.SavedOfferBookmarkBackupRecord
import com.mysmsapp.privatesms.feature.backup.ScopedSenderRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.SimSubscriptionBackupRecord
import com.mysmsapp.privatesms.feature.backup.SingleMessageOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.SmsRecordWithThread
import com.mysmsapp.privatesms.feature.backup.StarredMessageBackupRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.ThreadAutoDeleteTimerBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadCustomizationBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadTriageStateBackupRecord
import com.mysmsapp.privatesms.feature.backup.Trai1909ReportBackupRecord
import com.mysmsapp.privatesms.feature.backup.TrustedSenderBackupRecord
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsBackupSource
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsPartBackupSource
import com.mysmsapp.privatesms.feature.backup.canonicalMmsThreadAddressKey
import com.mysmsapp.privatesms.feature.backup.toFinanceTransactionRecord
import com.mysmsapp.privatesms.feature.backup.toKeywordSortingRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.toReminderRecord
import com.mysmsapp.privatesms.feature.backup.toScopedSenderRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.toSenderRuleRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

private const val MANUAL_RECURRING_PAGE_SIZE = 200

internal interface ScheduledMmsAttachmentStreamProvider {
    fun openScheduledMmsAttachmentStream(
        scheduleUuid: String,
        sortOrder: Int,
    ): (() -> InputStream)?
}

@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
internal class StreamingDeviceBackupDataSource(
    private val context: Context,
    private val database: PrivateSmsDatabase,
    private val providerGateway: TelephonyProviderGateway?,
    private val attachmentCrypto: TinkStreamingAttachmentCrypto?,
    override val createdAtEpochMs: Long,
    private val simMetadataProvider: BackupSimMetadataProvider = AndroidBackupSimMetadataProvider(context),
    private val externalPreferencesContributors: Set<BackupExternalPreferencesContributor> = emptySet(),
    private val receiptVaultCrypto: PassbookReceiptVaultCrypto = PassbookReceiptVaultCrypto(context),
) : StreamingBackupDataSource,
    ScheduledMmsAttachmentStreamProvider,
    PassbookRefundLinkBackupDataSource,
    PassbookReceiptMetadataWatermarkSource {
    private val openResources = ConcurrentLinkedQueue<AutoCloseable>()
    private var lightweightWatermarkMode: Boolean = false
    private val currentBatchSmsCustomFolders = HashMap<Long, String>()
    private val currentBatchSmsThreadIds = HashMap<Long, Long>()
    private val reminderSourceMessageIds = HashMap<String, Long>()
    private val reminderLifecycleMetadataById = HashMap<String, ReminderLifecycleMetadata>()
    private val scheduledMmsAttachmentOpeners = HashMap<Pair<String, Int>, () -> InputStream>()
    private val addressNormalizer = SenderAddressNormalizer()
    private var cachedHiddenMetasByProtocol: Pair<List<MessageMetaEntity>, List<MessageMetaEntity>>? = null
    private var cachedSettings: Map<String, String>? = null
    private var cachedSmsAddressByThreadId: Map<Long, String>? = null
    private var cachedMmsAddressByThreadId: Map<Long, String>? = null
    private var cachedNormalizedAddressByThreadId: Map<Long, String>? = null
    private var cachedVaultMembershipSnapshot: VaultMembershipSnapshot? = null
    internal var passbookPageSize: Int = PASSBOOK_BACKUP_PAGE_SIZE
    private var cachedVaultedThreads: List<VaultedThreadEntity>? = null
    private var cachedCaptureSuppressionFilter: CaptureVaultSuppressionFilter? = null
    private var cachedPlaintextSuppressionFilter: TelephonySuppressionFilter? = null
    private var capturedSmsWatermarkSummary: TelephonyWatermarkSummary? = null
    private var capturedMmsWatermarkSummary: TelephonyWatermarkSummary? = null

    private suspend fun getHiddenMetasByProtocol(): Pair<List<MessageMetaEntity>, List<MessageMetaEntity>> =
        cachedHiddenMetasByProtocol ?: loadHiddenMetasPartitioned(database, HIDDEN_PAGE_SIZE).also {
            cachedHiddenMetasByProtocol = it
        }

    private fun getOrLoadNormalizedAddressByThreadId(): Map<Long, String> {
        cachedNormalizedAddressByThreadId?.let { return it }
        val smsMap =
            cachedSmsAddressByThreadId ?: loadSourceSmsNormalizedAddressByThreadId(context, addressNormalizer).also {
                cachedSmsAddressByThreadId = it
            }
        val mmsMap =
            cachedMmsAddressByThreadId
                ?: loadSourceMmsNormalizedAddressByThreadId(context, providerGateway, addressNormalizer).also {
                    cachedMmsAddressByThreadId = it
                }
        val merged = HashMap<Long, String>(smsMap.size + mmsMap.size)
        merged.putAll(smsMap)
        for ((threadId, mmsKey) in mmsMap) {
            if (threadId !in merged || mmsKey.contains(',')) {
                merged[threadId] = mmsKey
            }
        }
        return merged.also { cachedNormalizedAddressByThreadId = it }
    }

    private fun createThreadKeyAddressLookup(threadKeys: Sequence<String>): (String) -> String? {
        if (lightweightWatermarkMode) return { null }
        val addressByThreadId =
            if (threadKeys.any { it.startsWith(THREAD_KEY_PREFIX) }) {
                getOrLoadNormalizedAddressByThreadId()
            } else {
                emptyMap()
            }
        return { threadKey ->
            if (threadKey.startsWith(THREAD_KEY_PREFIX)) {
                threadKey
                    .removePrefix(THREAD_KEY_PREFIX)
                    .toLongOrNull()
                    ?.let { addressByThreadId[it] }
            } else {
                null
            }
        }
    }

    override suspend fun loadSettings(): Map<String, String> {
        if (!lightweightWatermarkMode) {
            cachedSettings?.let { return it }
        }
        currentCoroutineContext().ensureActive()
        val dao = database.appMetadataDao()
        val collected = LinkedHashMap<String, String>()
        val byKey =
            dao
                .observeByKeys(BackupSettingsAllowlist.ALLOWED_KEYS.toList())
                .first()
                .associateBy { it.metadataKey }
        for (key in BackupSettingsAllowlist.ALLOWED_KEYS) {
            val value = byKey[key]?.metadataValue
            if (value != null) {
                collected[key] = value
            }
        }
        currentCoroutineContext().ensureActive()
        collectDynamicSimSignatureSettings(dao, collected)
        collectDynamicPromoOptOutSettings(dao, collected)
        collectExternalContributorSettings(externalPreferencesContributors, collected)
        return BackupSettingsAllowlist.filterAllowed(collected).also {
            if (!lightweightWatermarkMode) {
                cachedSettings = it
            }
        }
    }

    override suspend fun loadSimSubscriptions(): List<SimSubscriptionBackupRecord> {
        currentCoroutineContext().ensureActive()
        return runCatching { simMetadataProvider.loadActiveSimSubscriptions() }.getOrDefault(emptyList())
    }

    override fun close() {
        currentBatchSmsCustomFolders.clear()
        currentBatchSmsThreadIds.clear()
        reminderSourceMessageIds.clear()
        reminderLifecycleMetadataById.clear()
        scheduledMmsAttachmentOpeners.clear()
        cachedSmsAddressByThreadId = null
        cachedMmsAddressByThreadId = null
        cachedNormalizedAddressByThreadId = null
        cachedHiddenMetasByProtocol = null
        cachedSettings = null
        clearCachedSuppressionState()
        capturedSmsWatermarkSummary = null
        capturedMmsWatermarkSummary = null
        while (true) {
            val resource = openResources.poll() ?: break
            runCatching { resource.close() }
        }
    }

    private data class CaptureVaultSuppressionFilter(
        val vaultSnapshot: VaultMembershipSnapshot,
        val suppressedSmsProviderIds: Set<Long>,
        val suppressedMmsProviderIds: Set<Long>,
    ) {
        fun isSmsExcluded(
            providerMessageId: Long?,
            threadId: Long?,
            address: String,
        ): Boolean =
            (providerMessageId != null && providerMessageId > 0L && providerMessageId in suppressedSmsProviderIds) ||
                vaultSnapshot.isVaulted(threadId, address)

        fun isMmsExcluded(record: ProviderMmsRecord): Boolean {
            if (record.pdu.originalPduId > 0L && record.pdu.originalPduId in suppressedMmsProviderIds) {
                return true
            }
            val threadId = record.pdu.originalThreadId
            if (threadId > 0L && threadId in vaultSnapshot.vaultedThreadIds) {
                return true
            }
            return record.addresses.any { addr -> vaultSnapshot.isVaulted(null, addr.address) }
        }
    }

    private fun clearCachedSuppressionState() {
        cachedVaultMembershipSnapshot = null
        cachedVaultedThreads = null
        cachedCaptureSuppressionFilter = null
        cachedPlaintextSuppressionFilter = null
    }

    private suspend fun loadSessionVaultMembershipSnapshot(): VaultMembershipSnapshot {
        if (!lightweightWatermarkMode) {
            cachedVaultMembershipSnapshot?.let { return it }
        }
        val vaultTrashDao = database.vaultTrashDao()
        val existingThreads = if (!lightweightWatermarkMode) cachedVaultedThreads else null
        val snapshot =
            if (existingThreads != null) {
                val preRegistered = VaultPreRegisteredContactsStore(database.appMetadataDao()).getNormalizedAddressesStrict()
                VaultMembershipResolver.buildSnapshot(
                    vaultedThreads = existingThreads,
                    preRegisteredAddresses = preRegistered,
                )
            } else {
                VaultMembershipResolver(
                    vaultTrashDao = vaultTrashDao,
                    appMetadataDao = database.appMetadataDao(),
                ).loadSnapshot()
            }
        if (!lightweightWatermarkMode) {
            cachedVaultMembershipSnapshot = snapshot
            cachedVaultedThreads = snapshot.vaultedThreads
        }
        return snapshot
    }

    private suspend fun loadSessionVaultedThreads(): List<VaultedThreadEntity> {
        if (!lightweightWatermarkMode) {
            cachedVaultedThreads?.let { return it }
            cachedVaultMembershipSnapshot?.vaultedThreads?.let {
                cachedVaultedThreads = it
                return it
            }
        }
        val threads = database.vaultTrashDao().getAllVaultedThreads()
        if (!lightweightWatermarkMode) {
            cachedVaultedThreads = threads
        }
        return threads
    }

    private suspend fun loadSessionPlaintextSuppressionFilter(): TelephonySuppressionFilter {
        if (!lightweightWatermarkMode) {
            cachedPlaintextSuppressionFilter?.let { return it }
            cachedCaptureSuppressionFilter?.let { captureFilter ->
                val derived =
                    TelephonySuppressionFilter(
                        suppressedSmsProviderIds = captureFilter.suppressedSmsProviderIds,
                        suppressedMmsProviderIds = captureFilter.suppressedMmsProviderIds,
                        vaultedThreadIds = captureFilter.vaultSnapshot.vaultedThreadIds,
                        vaultedNormalizedAddresses = captureFilter.vaultSnapshot.vaultedNormalizedAddresses,
                        failClosed = false,
                    )
                cachedPlaintextSuppressionFilter = derived
                return derived
            }
        }
        val loaded = TelephonySuppressionFilter.loadFromDatabase(database)
        if (!lightweightWatermarkMode && !loaded.failClosed) {
            cachedPlaintextSuppressionFilter = loaded
        }
        return loaded
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loadCaptureVaultSuppressionFilter(): CaptureVaultSuppressionFilter {
        if (!lightweightWatermarkMode) {
            cachedCaptureSuppressionFilter?.let { return it }
        }
        return try {
            val vaultTrashDao = database.vaultTrashDao()
            val vaultSnapshot = loadSessionVaultMembershipSnapshot()
            val tombstones = vaultTrashDao.getSuppressionTombstoneProviderIds()
            val suppressedSmsIds = HashSet<Long>()
            val suppressedMmsIds = HashSet<Long>()
            for (tombstone in tombstones) {
                val providerId = tombstone.suppressedProviderId
                if (providerId <= 0L) continue
                when (tombstone.protocol) {
                    MessageProtocol.SMS -> suppressedSmsIds.add(providerId)
                    MessageProtocol.MMS -> suppressedMmsIds.add(providerId)
                }
            }
            CaptureVaultSuppressionFilter(
                vaultSnapshot = vaultSnapshot,
                suppressedSmsProviderIds = suppressedSmsIds,
                suppressedMmsProviderIds = suppressedMmsIds,
            ).also { filter ->
                if (!lightweightWatermarkMode) {
                    cachedCaptureSuppressionFilter = filter
                }
            }
        } catch (ce: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw IOException("Failed to load Vault suppression filter for backup", ce)
        } catch (e: Exception) {
            throw IOException("Failed to load Vault suppression filter for backup", e)
        }
    }

    override fun smsMessages(): Flow<SmsMessageRecord> =
        flow {
            val captureFilter = loadCaptureVaultSuppressionFilter()
            val stream =
                BackupDeviceDataReader.openTelephonySmsStreamWithThreadId(context.contentResolver).also {
                    openResources.add(it)
                }
            val capturedAddressesByThreadId = HashMap<Long, String>()
            val batch = ArrayList<SmsRecordWithThread>(SMS_AUDIT_BATCH_SIZE)
            var streamedCount = 0
            var streamedMaxId = 0L
            var streamedMaxDate = 0L
            for (item in stream.asSequence()) {
                currentCoroutineContext().ensureActive()
                streamedCount++
                streamedMaxId = maxOf(streamedMaxId, item.record.providerMessageId ?: 0L)
                streamedMaxDate = maxOf(streamedMaxDate, item.record.timestampEpochMs)
                val threadId = item.threadId
                if (threadId != null && threadId !in capturedAddressesByThreadId) {
                    val normalized = addressNormalizer.normalize(item.record.address)
                    if (normalized.isNotEmpty()) capturedAddressesByThreadId[threadId] = normalized
                }
                if (captureFilter.isSmsExcluded(item.record.providerMessageId, threadId, item.record.address)) {
                    continue
                }
                batch.add(item)
                if (batch.size >= SMS_AUDIT_BATCH_SIZE) {
                    for (enriched in enrichSmsBatchWithAudits(
                        database = database,
                        batch = batch,
                        currentBatchCustomFolders = currentBatchSmsCustomFolders,
                        currentBatchThreadIds = currentBatchSmsThreadIds,
                    )) {
                        currentCoroutineContext().ensureActive()
                        emit(enriched)
                    }
                    batch.clear()
                }
            }
            if (batch.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                for (enriched in enrichSmsBatchWithAudits(
                    database = database,
                    batch = batch,
                    currentBatchCustomFolders = currentBatchSmsCustomFolders,
                    currentBatchThreadIds = currentBatchSmsThreadIds,
                )) {
                    currentCoroutineContext().ensureActive()
                    emit(enriched)
                }
                batch.clear()
            }
            cachedSmsAddressByThreadId = capturedAddressesByThreadId
            cachedNormalizedAddressByThreadId = null
            capturedSmsWatermarkSummary = TelephonyWatermarkSummary(streamedCount, streamedMaxId, streamedMaxDate)
        }

    override fun smsCustomFolderName(providerMessageId: Long): String? = currentBatchSmsCustomFolders[providerMessageId]

    override fun smsThreadId(providerMessageId: Long): Long? = currentBatchSmsThreadIds[providerMessageId]

    override fun mmsMessages(): Flow<MmsMessageBackupSource> {
        val gateway = providerGateway ?: return emptyFlow()
        return flow {
            val captureFilter = loadCaptureVaultSuppressionFilter()
            val capturedMmsAddressesByThreadId = HashMap<Long, String>()
            val stream = gateway.openMmsRecordStream().also { openResources.add(it) }
            var streamedCount = 0
            var streamedMaxId = 0L
            var streamedMaxDate = 0L
            for (record in stream.asSequence()) {
                currentCoroutineContext().ensureActive()
                streamedCount++
                if (record.pdu.originalPduId > streamedMaxId) {
                    streamedMaxId = record.pdu.originalPduId
                }
                val mmsDateMs = EpochMillis.fromMmsProvider(record.pdu.dateSeconds).value
                if (mmsDateMs > streamedMaxDate) {
                    streamedMaxDate = mmsDateMs
                }
                val threadId = record.pdu.originalThreadId
                if (threadId > 0L) {
                    val key =
                        canonicalMmsThreadAddressKey(
                            rawAddresses = record.addresses.map { it.address },
                            normalizer = addressNormalizer,
                        )
                    if (key != null && (threadId !in capturedMmsAddressesByThreadId || key.contains(','))) {
                        capturedMmsAddressesByThreadId[threadId] = key
                    }
                }
                if (captureFilter.isMmsExcluded(record)) {
                    continue
                }
                emit(record.toBackupSource(gateway))
            }
            cachedMmsAddressByThreadId = capturedMmsAddressesByThreadId
            cachedNormalizedAddressByThreadId = null
            capturedMmsWatermarkSummary =
                TelephonyWatermarkSummary(
                    count = streamedCount,
                    maxId = streamedMaxId,
                    maxDate = streamedMaxDate,
                )
        }
    }

    override fun senderRules(): Flow<SenderRuleRecord> =
        flow {
            for (entity in database.scopedMoveRuleDao().getAllRules()) {
                currentCoroutineContext().ensureActive()
                emit(entity.toSenderRuleRecord())
            }
        }

    override fun scopedSenderRules(): Flow<ScopedSenderRuleBackupRecord> =
        flow {
            for (entity in database.scopedMoveRuleDao().getAllRules()) {
                currentCoroutineContext().ensureActive()
                emit(entity.toScopedSenderRuleBackupRecord())
            }
        }

    override fun blockRules(): Flow<BlockRuleBackupRecord> =
        flow {
            for (entity in database.blockRuleDao().getAllRules()) {
                currentCoroutineContext().ensureActive()
                emit(
                    BlockRuleBackupRecord(
                        ruleId = entity.ruleId,
                        ruleType = entity.ruleType,
                        pattern = entity.pattern,
                        normalizedPattern = entity.normalizedPattern,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        isEnabled = entity.isEnabled,
                    ),
                )
            }
        }

    override fun keywordSortingRules(): Flow<KeywordSortingRuleBackupRecord> =
        flow {
            for (entity in database.keywordSortingRuleDao().getAllSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(entity.toKeywordSortingRuleBackupRecord())
            }
        }

    override fun customFolders(): Flow<CustomFolderBackupRecord> =
        flow {
            for (entity in database.customFolderDao().getAllFolders()) {
                currentCoroutineContext().ensureActive()
                emit(
                    CustomFolderBackupRecord(
                        folderId = entity.folderId,
                        displayName = entity.displayName,
                        normalizedName = entity.normalizedName,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        iconKey = entity.iconKey,
                        accentColorKey = entity.accentColorKey,
                        sortOrder = entity.sortOrder,
                    ),
                )
            }
        }

    override fun starredMessages(): Flow<StarredMessageBackupRecord> =
        flow {
            for (messageId in database.starredMessageDao().getStarredMessageIds()) {
                currentCoroutineContext().ensureActive()
                emit(
                    StarredMessageBackupRecord(
                        messageId = messageId,
                        starredAtEpochMillis = createdAtEpochMs,
                    ),
                )
            }
        }

    @Suppress("TooGenericExceptionCaught")
    override fun pinnedMessages(): Flow<PinnedMessageBackupRecord> =
        flow {
            val entities =
                try {
                    database.pinnedMessageDao().getAllPinnedMessages()
                } catch (ce: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    throw IOException("Failed to load pinned messages for backup", ce)
                } catch (e: Exception) {
                    throw IOException("Failed to load pinned messages for backup", e)
                }
            if (entities.isEmpty()) return@flow
            val vaultTrashDao = database.vaultTrashDao()
            val vaultSnapshot =
                try {
                    loadSessionVaultMembershipSnapshot()
                } catch (ce: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    throw IOException("Failed to load Vault membership snapshot for pinned messages backup", ce)
                } catch (e: Exception) {
                    throw IOException("Failed to load Vault membership snapshot for pinned messages backup", e)
                }
            val nonVaultedEntities =
                if (vaultSnapshot.vaultedThreadIds.isEmpty()) {
                    entities
                } else {
                    entities.filterNot { it.threadId in vaultSnapshot.vaultedThreadIds }
                }
            if (nonVaultedEntities.isEmpty()) return@flow
            val candidates = nonVaultedEntities.mapNotNull(::parsePinnedBackupCandidate)
            if (candidates.isEmpty()) return@flow
            val excludedKeys = loadExcludedPinnedMessageKeys(vaultTrashDao, candidates, vaultSnapshot.vaultedNormalizedAddresses)
            val activeCandidates = candidates.filterNot { (it.protocol to it.providerId) in excludedKeys }
            if (activeCandidates.isEmpty()) return@flow
            val addressByThreadId = resolvePinnedAddressLookup(vaultSnapshot.vaultedNormalizedAddresses.isNotEmpty())
            for (candidate in activeCandidates) {
                currentCoroutineContext().ensureActive()
                val entity = candidate.entity
                val threadNormalizedAddress = addressByThreadId?.get(entity.threadId)
                if (vaultSnapshot.isVaulted(entity.threadId, threadNormalizedAddress)) {
                    continue
                }
                emit(
                    PinnedMessageBackupRecord(
                        threadId = entity.threadId,
                        messageId = entity.messageId,
                        previewText = entity.previewText,
                        messageTimestampEpochMillis = entity.messageTimestampEpochMillis,
                        pinnedAtEpochMillis = entity.pinnedAtEpochMillis,
                        normalizedAddressKey = threadNormalizedAddress,
                    ),
                )
            }
        }

    private fun resolvePinnedAddressLookup(hasVaultedNormalizedAddresses: Boolean): Map<Long, String>? {
        if (lightweightWatermarkMode) return null
        val hasCachedAddresses = cachedSmsAddressByThreadId != null && cachedMmsAddressByThreadId != null
        val needsLookup = hasVaultedNormalizedAddresses || hasCachedAddresses
        return if (needsLookup) getOrLoadNormalizedAddressByThreadId() else null
    }

    override fun resolveThreadNormalizedAddressKey(threadId: Long): String? = getOrLoadNormalizedAddressByThreadId()[threadId]

    private fun parsePinnedBackupCandidate(entity: PinnedMessageEntity): ParsedPinnedBackupCandidate? {
        val parsed = CanonicalMessageIdCodec.parse(entity.messageId) ?: return null
        val protocol =
            when (parsed.protocol) {
                CanonicalMessageIdCodec.PROTOCOL_SMS -> MessageProtocol.SMS
                CanonicalMessageIdCodec.PROTOCOL_MMS -> MessageProtocol.MMS
                else -> return null
            }
        return ParsedPinnedBackupCandidate(
            entity = entity,
            protocol = protocol,
            providerId = parsed.providerId,
        )
    }

    private suspend fun loadExcludedPinnedMessageKeys(
        vaultTrashDao: VaultTrashDao,
        candidates: List<ParsedPinnedBackupCandidate>,
        vaultedNormalizedAddresses: Set<String> = emptySet(),
    ): Set<Pair<MessageProtocol, Long>> {
        val providerIdsByProtocol =
            candidates
                .groupBy({ it.protocol }, { it.providerId })
                .mapValues { (_, ids) -> ids.distinct() }
        val excluded = HashSet<Pair<MessageProtocol, Long>>()
        for ((protocol, providerIds) in providerIdsByProtocol) {
            currentCoroutineContext().ensureActive()
            for (tombstone in vaultTrashDao.findTombstonesByProviderIds(protocol, providerIds)) {
                excluded.add(protocol to tombstone.suppressedProviderId)
            }
            for (meta in vaultTrashDao.findByProviderMessages(protocol, providerIds)) {
                val providerId = meta.providerMessageId ?: continue
                val metaNormalizedAddress =
                    meta.normalizedAddress.ifBlank { SenderAddressNormalizer.DEFAULT.normalize(meta.address) }
                if (meta.storageState != MessageStorageState.PROVIDER_BACKED ||
                    (metaNormalizedAddress.isNotEmpty() && metaNormalizedAddress in vaultedNormalizedAddresses)
                ) {
                    excluded.add(protocol to providerId)
                }
            }
        }
        return excluded
    }

    override fun singleMessageOverrides(): Flow<SingleMessageOverrideBackupRecord> =
        flow {
            for (entity in database.singleMessageOverrideDao().getAllOverrides()) {
                currentCoroutineContext().ensureActive()
                emit(
                    SingleMessageOverrideBackupRecord(
                        messageId = entity.messageId,
                        targetCategory = entity.targetCategory,
                        customFolderName = entity.customFolderName,
                        updatedAtEpochMs = entity.updatedAtEpochMs,
                    ),
                )
            }
        }

    override fun threadTriageStates(): Flow<ThreadTriageStateBackupRecord> =
        flow {
            val entities = database.threadTriageStateDao().getAll()
            val lookupNormalizedAddress = createThreadKeyAddressLookup(entities.asSequence().map { it.threadKey })
            for (entity in entities) {
                currentCoroutineContext().ensureActive()
                emit(
                    ThreadTriageStateBackupRecord(
                        threadKey = entity.threadKey,
                        isPinned = entity.isPinned,
                        pinnedAtMillis = entity.pinnedAtMillis,
                        isStarred = entity.isStarred,
                        isArchived = entity.isArchived,
                        isMuted = entity.isMuted,
                        updatedAtMillis = entity.updatedAtMillis,
                        normalizedAddressKey = lookupNormalizedAddress(entity.threadKey),
                    ),
                )
            }
        }

    override fun conversationNotificationPreferences(): Flow<ConversationNotificationPreferenceBackupRecord> =
        flow {
            val entities =
                database
                    .conversationNotificationPreferenceDao()
                    .observeAll(limit = Int.MAX_VALUE)
                    .first()
            val lookupNormalizedAddress = createThreadKeyAddressLookup(entities.asSequence().map { it.threadKey })
            for (entity in entities) {
                currentCoroutineContext().ensureActive()
                emit(
                    ConversationNotificationPreferenceBackupRecord(
                        threadKey = entity.threadKey,
                        alertLevel = entity.alertLevel,
                        isMuted = entity.isMuted,
                        soundUri = entity.soundUri,
                        vibrationEnabled = entity.vibrationEnabled,
                        bypassDnd = entity.bypassDnd,
                        customChannelId = entity.customChannelId,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        normalizedAddressKey = lookupNormalizedAddress(entity.threadKey),
                        mutedUntilEpochMillis = entity.mutedUntilEpochMillis,
                        vibrationPattern = entity.vibrationPattern,
                    ),
                )
            }
        }

    override fun threadAutoDeleteTimers(): Flow<ThreadAutoDeleteTimerBackupRecord> =
        flow {
            val entities =
                database
                    .threadAutoDeleteDao()
                    .getAll()
                    .filter { it.toWindow().isEnabled }
            if (entities.isEmpty()) return@flow
            val lookupNormalizedAddress = createThreadKeyAddressLookup(entities.asSequence().map { it.threadKey })
            for (entity in entities) {
                currentCoroutineContext().ensureActive()
                emit(
                    ThreadAutoDeleteTimerBackupRecord(
                        threadKey = entity.threadKey,
                        retentionDays = entity.retentionDays,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        normalizedAddressKey = lookupNormalizedAddress(entity.threadKey),
                    ),
                )
            }
        }

    override fun threadCustomizations(): Flow<ThreadCustomizationBackupRecord> =
        flow {
            val byThreadKey = loadThreadCustomizationsByKey(database.appMetadataDao())
            if (byThreadKey.isEmpty()) return@flow
            val lookupNormalizedAddress = createThreadKeyAddressLookup(byThreadKey.keys.asSequence())
            for ((threadKey, entry) in byThreadKey) {
                currentCoroutineContext().ensureActive()
                emit(
                    ThreadCustomizationBackupRecord(
                        threadKey = threadKey,
                        customGroupName = entry.customGroupName,
                        chatThemeColor = entry.chatThemeColor,
                        updatedAtEpochMillis = entry.updatedAtEpochMillis,
                        normalizedAddressKey = lookupNormalizedAddress(threadKey),
                        repeatUnreadIntervalMinutes = entry.repeatUnreadIntervalMinutes,
                        chatWallpaper = entry.chatWallpaper,
                        pinnedSubscriptionId = entry.pinnedSubscriptionId,
                        conversationSignatureOverride = entry.conversationSignatureOverride,
                    ),
                )
            }
        }

    override fun openScheduledMmsAttachmentStream(
        scheduleUuid: String,
        sortOrder: Int,
    ): (() -> InputStream)? = scheduledMmsAttachmentOpeners[scheduleUuid to sortOrder]

    override fun pendingScheduledSms(): Flow<PendingScheduledSmsBackupRecord> =
        flow {
            scheduledMmsAttachmentOpeners.clear()
            val scheduled =
                database
                    .scheduledMessageLedgerDao()
                    .observeWithPartsByStates(
                        listOf(
                            ScheduledMessageState.SCHEDULED.name,
                            ScheduledMessageState.AWAITING_CONFIRMATION.name,
                        ),
                    ).first()
            for (withParts in scheduled) {
                currentCoroutineContext().ensureActive()
                emit(toPendingScheduledSmsBackupRecord(withParts))
            }
        }

    private fun mapScheduledAttachments(
        scheduleUuid: String,
        attachments: List<ScheduledMessageAttachmentEntity>,
    ): List<PendingScheduledMmsAttachmentBackupRecord> =
        attachments.map { att ->
            if (!lightweightWatermarkMode && attachmentCrypto != null) {
                val metadata = att.toEncryptedAttachmentMetadata()
                scheduledMmsAttachmentOpeners[scheduleUuid to att.sortOrder] = {
                    attachmentCrypto.openDecryptingInputStream(metadata)
                }
            }
            PendingScheduledMmsAttachmentBackupRecord(
                sortOrder = att.sortOrder,
                contentType = att.contentType,
                displayName = att.displayName,
                blobSha256 =
                    att.plaintextSha256
                        .trim()
                        .lowercase()
                        .takeIf { it.isNotEmpty() },
                plaintextByteSize = att.plaintextByteSize,
            )
        }

    private fun toPendingScheduledSmsBackupRecord(withParts: ScheduledMessageWithParts): PendingScheduledSmsBackupRecord {
        val entity = withParts.message
        val groupRecipients = ScheduledMessageRecipientsCodec.decode(entity.groupRecipientsJson)
        val normalizedRecipient =
            if (groupRecipients.size > 1) {
                canonicalMmsThreadAddressKey(groupRecipients, addressNormalizer)
            } else {
                addressNormalizer.normalize(entity.recipientAddress).takeIf { it.isNotEmpty() }
            }
        val attachmentRecords = mapScheduledAttachments(entity.scheduleUuid, withParts.orderedAttachments)
        return PendingScheduledSmsBackupRecord(
            scheduleUuid = entity.scheduleUuid,
            conversationId = entity.conversationId,
            recipientAddress = entity.recipientAddress,
            recipientDisplayName = entity.recipientDisplayName,
            bodyText = entity.bodyText,
            subId = entity.subId,
            simLabel = entity.simLabel,
            scheduledForEpochMillis = entity.scheduledForEpochMillis,
            exactAlarmGranted = entity.exactAlarmGranted,
            state = entity.state,
            attemptCount = entity.attemptCount,
            createdAtEpochMillis = entity.createdAtEpochMillis,
            updatedAtEpochMillis = entity.updatedAtEpochMillis,
            normalizedRecipientAddress = normalizedRecipient,
            recurrenceRule = entity.recurrenceRule,
            recurrenceEndEpochMillis = entity.recurrenceEndEpochMillis,
            recurrenceMaxOccurrences = entity.recurrenceMaxOccurrences,
            recurrenceCompletedCount = entity.recurrenceCompletedCount,
            recurrenceBoundsRecorded = !entity.recurrenceRule.isNullOrBlank(),
            askBeforeSending = entity.askBeforeSending,
            isMms = entity.isMms,
            mmsSubject = entity.mmsSubject,
            groupRecipients = groupRecipients,
            attachmentCount = entity.attachmentCount,
            attachments = attachmentRecords,
            parts =
                withParts.orderedParts.map { part ->
                    PendingScheduledSmsPartBackupRecord(
                        partIndex = part.partIndex,
                        totalParts = part.totalParts,
                        charStartOffset = part.charStartOffset,
                        charEndOffset = part.charEndOffset,
                        state = part.state,
                        requestCode = part.requestCode,
                        attemptCount = part.attemptCount,
                        createdAtEpochMillis = part.createdAtEpochMillis,
                        updatedAtEpochMillis = part.updatedAtEpochMillis,
                    )
                },
        )
    }

    override fun reminders(): Flow<ReminderRecord> =
        flow {
            val bundles =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
            reminderSourceMessageIds.clear()
            reminderLifecycleMetadataById.clear()
            for (bundle in bundles) {
                val reminder = bundle.reminder
                val srcId = reminder.sourceMessageId
                if (srcId != null && srcId > 0L) {
                    reminderSourceMessageIds[reminder.reminderId] = srcId
                }
                reminderLifecycleMetadataById[reminder.reminderId] =
                    ReminderLifecycleMetadata(
                        userModifiedAtEpochMillis = reminder.userModifiedAtEpochMillis,
                        createdAtEpochMillis = reminder.createdAtEpochMillis,
                        updatedAtEpochMillis = reminder.updatedAtEpochMillis,
                    )
            }
            for (bundle in bundles) {
                currentCoroutineContext().ensureActive()
                emit(bundle.toReminderRecord())
            }
        }

    override fun reminderSourceMessageId(reminderId: String): Long? = reminderSourceMessageIds[reminderId]

    override fun reminderLifecycleMetadata(reminderId: String): ReminderLifecycleMetadata? = reminderLifecycleMetadataById[reminderId]

    override fun financeTransactions(): Flow<FinanceTransactionRecord> =
        flow {
            val pageSize = passbookPageSize.coerceAtLeast(1)
            val accountsById = database.passbookDao().getAccountsSnapshot().associateBy { it.accountId }
            val passbookDao = database.passbookDao()
            var lastOccurredAt: Long? = null
            var lastId: String? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                val page =
                    if (lastOccurredAt == null || lastId == null) {
                        passbookDao.getTransactionsFirstPage(pageSize)
                    } else {
                        passbookDao.getTransactionsPageAfter(
                            afterOccurredAtEpochMillis = lastOccurredAt,
                            afterId = lastId,
                            limit = pageSize,
                        )
                    }
                if (page.isEmpty()) break
                for (entity in page) {
                    currentCoroutineContext().ensureActive()
                    emit(entity.toFinanceTransactionRecord(accountsById[entity.accountId]))
                }
                val last = page.last()
                lastOccurredAt = last.occurredAtEpochMillis
                lastId = last.id
                if (page.size < pageSize) break
            }
        }

    override fun passbookTransactionOverrides(): Flow<PassbookTransactionOverrideBackupRecord> =
        flow {
            for (entity in database.passbookDao().getOverridesSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookTransactionOverrideBackupRecord(
                        transactionId = entity.transactionId,
                        overriddenState = entity.overriddenState?.name,
                        overriddenMerchantName = entity.overriddenMerchantName,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        overriddenAmountPaise = entity.overriddenAmountPaise,
                    ),
                )
            }
        }

    override fun passbookCategoryOverrides(): Flow<PassbookCategoryOverrideBackupRecord> =
        flow {
            for (entity in database.passbookCategoryOverrideDao().getAllSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookCategoryOverrideBackupRecord(
                        transactionId = entity.transactionId,
                        categoryName = entity.categoryName,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                    ),
                )
            }
        }

    override fun trustedSenders(): Flow<TrustedSenderBackupRecord> =
        flow {
            for (entity in database.trustedSenderDao().getAll()) {
                currentCoroutineContext().ensureActive()
                emit(
                    TrustedSenderBackupRecord(
                        trustedId = entity.trustedId,
                        displayAddress = entity.displayAddress,
                        normalizedAddress = entity.normalizedAddress,
                        note = entity.note,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                    ),
                )
            }
        }

    override fun trai1909Reports(): Flow<Trai1909ReportBackupRecord> =
        flow {
            for (entity in database.trai1909ReportDao().getAll()) {
                currentCoroutineContext().ensureActive()
                emit(
                    Trai1909ReportBackupRecord(
                        reportId = entity.reportId,
                        senderAddress = entity.senderAddress,
                        normalizedSender = entity.normalizedSender,
                        complaintExcerpt = entity.complaintExcerpt,
                        dispatchedPayload = entity.dispatchedPayload,
                        status = entity.status,
                        failureReason = entity.failureReason,
                        carrierReferenceId = entity.carrierReferenceId,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        acknowledgedAtEpochMillis = entity.acknowledgedAtEpochMillis,
                    ),
                )
            }
        }

    override fun passbookMonthlyBudgets(): Flow<PassbookMonthlyBudgetBackupRecord> =
        flow {
            for (entity in database.passbookMonthlyBudgetDao().getAllSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookMonthlyBudgetBackupRecord(
                        scopeKey = entity.scopeKey,
                        yearMonth = entity.yearMonth,
                        limitPaise = entity.limitPaise,
                        dismissedAlertLevel = entity.dismissedAlertLevel,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        dismissedYearMonth = entity.dismissedYearMonth,
                        rolloverPolicy = entity.rolloverPolicy,
                        rolloverStartYearMonth = entity.rolloverStartYearMonth,
                    ),
                )
            }
        }

    override fun passbookManualCashExpenses(): Flow<PassbookManualCashExpenseBackupRecord> =
        flow {
            val raw =
                database
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES)
                    ?.metadataValue
            for (wire in PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(raw)) {
                currentCoroutineContext().ensureActive()
                emit(StreamingBackupDataSource.manualCashExpenseToBackupRecord(wire))
            }
        }

    override fun passbookTransactionAnnotations(): Flow<PassbookTransactionAnnotationBackupRecord> =
        flow {
            val raw =
                database
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS)
                    ?.metadataValue
            for (wire in PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(raw)) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookTransactionAnnotationBackupRecord(
                        transactionId = wire.transactionId,
                        note = wire.note,
                        tags = wire.tags,
                        updatedAtEpochMillis = wire.updatedAtEpochMillis,
                        excludedFromSpend = wire.excludedFromSpend,
                        personalSharePaise = wire.personalSharePaise,
                        categorySplits =
                            wire.categorySplits.map { split ->
                                PassbookCategorySplitBackupRecord(
                                    categoryKey = split.categoryKey,
                                    amountPaise = split.amountPaise,
                                    note = split.note,
                                )
                            },
                        billedInrOverridePaise = wire.billedInrOverridePaise,
                        excludeFromSpendOverride = wire.excludeFromSpendOverride,
                        reconciliationStatus = wire.reconciliationStatus,
                        reconciledAtEpochMillis = wire.reconciledAtEpochMillis,
                    ),
                )
            }
        }

    override fun passbookRefundLinks(): Flow<PassbookRefundLinkBackupRecord> =
        flow {
            val raw =
                database
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS)
                    ?.metadataValue
            for (wire in PassbookLocalMetadataJsonCodec.decodeRefundLinks(raw)) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookRefundLinkBackupRecord(
                        refundTransactionId = wire.refundTransactionId,
                        debitTransactionId = wire.debitTransactionId,
                        appliedAmountPaise = wire.appliedAmountPaise,
                        updatedAtEpochMillis = wire.updatedAtEpochMillis,
                    ),
                )
            }
        }

    override fun passbookMergedDuplicateLinks(): Flow<PassbookMergedDuplicateLinkBackupRecord> =
        flow {
            val raw =
                database
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MERGED_DUPLICATE_LINKS)
                    ?.metadataValue
            for (wire in PassbookLocalMetadataJsonCodec.decodeMergedDuplicateLinks(raw)) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookMergedDuplicateLinkBackupRecord(
                        keptTransactionId = wire.keptTransactionId,
                        droppedTransactionId = wire.droppedTransactionId,
                        mergedAtEpochMillis = wire.mergedAtEpochMillis,
                    ),
                )
            }
        }

    override fun passbookDismissedDuplicatePairs(): Flow<PassbookDismissedDuplicatePairBackupRecord> =
        flow {
            val raw =
                database
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS)
                    ?.metadataValue
            for (pairKey in PassbookLocalMetadataJsonCodec.decodeDismissedDuplicatePairKeys(raw).sorted()) {
                currentCoroutineContext().ensureActive()
                val (firstId, secondId) = PassbookLocalMetadataJsonCodec.parseDuplicatePairKey(pairKey) ?: continue
                emit(
                    PassbookDismissedDuplicatePairBackupRecord(
                        firstTransactionId = firstId,
                        secondTransactionId = secondId,
                    ),
                )
            }
        }

    override fun passbookHiddenAccounts(): Flow<PassbookHiddenAccountBackupRecord> =
        flow {
            val raw =
                database
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS)
                    ?.metadataValue
            for (accountId in PassbookLocalMetadataJsonCodec.decodeHiddenAccountIds(raw).sorted()) {
                currentCoroutineContext().ensureActive()
                emit(PassbookHiddenAccountBackupRecord(accountId = accountId))
            }
        }

    override fun passbookAccountNicknames(): Flow<PassbookAccountNicknameBackupRecord> =
        flow {
            val raw =
                database
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_ACCOUNT_NICKNAMES)
                    ?.metadataValue
            val decoded = PassbookLocalMetadataJsonCodec.decodeAccountNicknames(raw)
            for (accountId in decoded.keys.sorted()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookAccountNicknameBackupRecord(
                        accountId = accountId,
                        nickname = decoded.getValue(accountId),
                    ),
                )
            }
        }

    override fun passbookRecurringCommitments(): Flow<PassbookRecurringCommitmentBackupRecord> =
        flow {
            for (entity in database.passbookRecurringCommitmentDao().getAllSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookRecurringCommitmentBackupRecord(
                        merchantKey = entity.merchantKey,
                        lifecycleState = entity.lifecycleState,
                        remainingInstallments = entity.remainingInstallments,
                        cadenceOverride = entity.cadenceOverride,
                        commitmentKindOverride = entity.commitmentKindOverride,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                    ),
                )
            }
        }

    override fun passbookManualRecurringTemplates(): Flow<PassbookManualRecurringTemplateBackupRecord> =
        flow {
            val dao = database.passbookManualRecurringTemplateDao()
            var afterId = ""
            while (true) {
                currentCoroutineContext().ensureActive()
                val page = dao.getTemplatesPageAfter(afterId = afterId, limit = MANUAL_RECURRING_PAGE_SIZE)
                if (page.isEmpty()) break
                for (entity in page) {
                    currentCoroutineContext().ensureActive()
                    emit(
                        PassbookManualRecurringTemplateBackupRecord(
                            id = entity.id,
                            direction = entity.direction,
                            merchantName = entity.merchantName,
                            amountPaise = entity.amountPaise,
                            categoryKey = entity.categoryKey,
                            cadence = entity.cadence,
                            startDateIso = entity.startDateIso,
                            endDateIso = entity.endDateIso,
                            remainingCount = entity.remainingCount,
                            postingMode = entity.postingMode,
                            lifecycleState = entity.lifecycleState,
                            note = entity.note,
                            tagsJson = entity.tagsJson,
                            lastProcessedDueDateIso = entity.lastProcessedDueDateIso,
                            createdAtEpochMillis = entity.createdAtEpochMillis,
                            updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        ),
                    )
                }
                if (page.size < MANUAL_RECURRING_PAGE_SIZE) break
                afterId = page.last().id
            }
        }

    override fun passbookManualRecurringOccurrences(): Flow<PassbookManualRecurringOccurrenceBackupRecord> =
        flow {
            val dao = database.passbookManualRecurringTemplateDao()
            var afterKey = ""
            while (true) {
                currentCoroutineContext().ensureActive()
                val page = dao.getOccurrencesPageAfter(afterKey = afterKey, limit = MANUAL_RECURRING_PAGE_SIZE)
                if (page.isEmpty()) break
                for (entity in page) {
                    currentCoroutineContext().ensureActive()
                    emit(
                        PassbookManualRecurringOccurrenceBackupRecord(
                            occurrenceKey = entity.occurrenceKey,
                            templateId = entity.templateId,
                            dueLocalDateIso = entity.dueLocalDateIso,
                            status = entity.status,
                            postedExpenseId = entity.postedExpenseId,
                            processedAtEpochMillis = entity.processedAtEpochMillis,
                        ),
                    )
                }
                if (page.size < MANUAL_RECURRING_PAGE_SIZE) break
                afterKey = page.last().occurrenceKey
            }
        }

    override fun passbookSavingsGoals(): Flow<PassbookSavingsGoalBackupRecord> =
        flow {
            val dao = database.passbookSavingsGoalDao()
            val linksByGoalId = dao.getAllLinksSnapshot().groupBy { it.goalId }
            for (entity in dao.getAllGoalsSnapshot()) {
                currentCoroutineContext().ensureActive()
                val linkRecords =
                    linksByGoalId[entity.goalId].orEmpty().map { link ->
                        PassbookSavingsGoalLinkBackupRecord(
                            linkId = link.linkId,
                            linkType = link.linkType,
                            targetId = link.targetId,
                            allocationCapPaise = link.allocationCapPaise,
                            allocationPercentBps = link.allocationPercentBps,
                            createdAtEpochMillis = link.createdAtEpochMillis,
                            updatedAtEpochMillis = link.updatedAtEpochMillis,
                        )
                    }
                emit(
                    PassbookSavingsGoalBackupRecord(
                        goalId = entity.goalId,
                        name = entity.name,
                        targetAmountPaise = entity.targetAmountPaise,
                        currencyCode = entity.currencyCode,
                        targetDateEpochMillis = entity.targetDateEpochMillis,
                        note = entity.note,
                        isArchived = entity.isArchived,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        links = linkRecords,
                    ),
                )
            }
        }

    override fun passbookSavingsGoalContributions(): Flow<PassbookSavingsGoalContributionBackupRecord> =
        flow {
            for (entity in database.passbookSavingsGoalDao().getAllContributionsSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookSavingsGoalContributionBackupRecord(
                        contributionId = entity.contributionId,
                        goalId = entity.goalId,
                        amountPaise = entity.amountPaise,
                        note = entity.note,
                        occurredAtEpochMillis = entity.occurredAtEpochMillis,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                    ),
                )
            }
        }

    override fun passbookIouEntries(): Flow<PassbookIouEntryBackupRecord> =
        flow {
            for (entity in database.passbookIouDao().getAllEntriesSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookIouEntryBackupRecord(
                        iouId = entity.iouId,
                        counterpartyName = entity.counterpartyName,
                        normalizedCounterpartyKey = entity.normalizedCounterpartyKey,
                        direction = entity.direction,
                        principalAmountPaise = entity.principalAmountPaise,
                        currencyCode = entity.currencyCode,
                        sourceTransactionId = entity.sourceTransactionId,
                        dueDateEpochMillis = entity.dueDateEpochMillis,
                        note = entity.note,
                        settlementStatus = entity.settlementStatus,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        splitGroupId = entity.splitGroupId,
                        splitMode = entity.splitMode,
                    ),
                )
            }
        }

    override fun passbookIouSettlementLinks(): Flow<PassbookIouSettlementLinkBackupRecord> =
        flow {
            for (entity in database.passbookIouDao().getAllSettlementLinksSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookIouSettlementLinkBackupRecord(
                        settlementId = entity.settlementId,
                        iouId = entity.iouId,
                        repaymentTransactionId = entity.repaymentTransactionId,
                        amountPaise = entity.amountPaise,
                        note = entity.note,
                        settledAtEpochMillis = entity.settledAtEpochMillis,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                    ),
                )
            }
        }

    override fun passbookManualAccounts(): Flow<PassbookManualAccountBackupRecord> =
        flow {
            for (entity in database.passbookNetWorthDao().getAllManualAccountsSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookManualAccountBackupRecord(
                        accountId = entity.accountId,
                        name = entity.name,
                        side = entity.side,
                        category = entity.category,
                        currentBalancePaise = entity.currentBalancePaise,
                        currencyCode = entity.currencyCode,
                        note = entity.note,
                        isHidden = entity.isHidden,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        aprBps = entity.aprBps,
                        minimumMonthlyPaymentPaise = entity.minimumMonthlyPaymentPaise,
                    ),
                )
            }
        }

    override fun passbookNetWorthSnapshots(): Flow<PassbookNetWorthSnapshotBackupRecord> =
        flow {
            for (entity in database.passbookNetWorthDao().getAllSnapshotsSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookNetWorthSnapshotBackupRecord(
                        snapshotId = entity.snapshotId,
                        monthKey = entity.monthKey,
                        liquidAssetsPaise = entity.liquidAssetsPaise,
                        manualAssetsPaise = entity.manualAssetsPaise,
                        cardDuesPaise = entity.cardDuesPaise,
                        manualLiabilitiesPaise = entity.manualLiabilitiesPaise,
                        netWorthPaise = entity.netWorthPaise,
                        capturedAtEpochMillis = entity.capturedAtEpochMillis,
                    ),
                )
            }
        }

    override fun customSmsParserRules(): Flow<CustomSmsParserRuleBackupRecord> =
        flow {
            for (entity in database.customSmsParserRuleDao().getAllSnapshot()) {
                currentCoroutineContext().ensureActive()
                val rule = entity.toDomain()
                emit(
                    CustomSmsParserRuleBackupRecord(
                        ruleId = rule.ruleId,
                        senderPattern = rule.senderPattern,
                        senderMatchMode = rule.senderMatchMode.name,
                        debitKeywords = rule.debitKeywords,
                        creditKeywords = rule.creditKeywords,
                        customCurrencyTokens = rule.customCurrencyTokens,
                        amountTokenIndex = rule.amountTokenIndex,
                        accountKind = rule.accountKind?.name,
                        enabled = rule.enabled,
                        createdAtEpochMillis = rule.createdAtEpochMillis,
                        updatedAtEpochMillis = rule.updatedAtEpochMillis,
                    ),
                )
            }
        }

    override fun passbookCsvImportBatches(): Flow<PassbookCsvImportBatchBackupRecord> =
        flow {
            val pageSize = passbookPageSize.coerceAtLeast(1)
            val csvDao = database.passbookCsvImportDao()
            var lastImportedAt: Long? = null
            var lastBatchId: String? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                val page =
                    if (lastImportedAt == null || lastBatchId == null) {
                        csvDao.getRecentBatchesSnapshot(pageSize)
                    } else {
                        csvDao.getBatchesPageAfter(
                            afterImportedAtEpochMillis = lastImportedAt,
                            afterBatchId = lastBatchId,
                            limit = pageSize,
                        )
                    }
                if (page.isEmpty()) break
                for (entity in page) {
                    currentCoroutineContext().ensureActive()
                    emit(
                        PassbookCsvImportBatchBackupRecord(
                            batchId = entity.batchId,
                            fileName = entity.fileName,
                            sourcePreset = entity.sourcePreset,
                            totalRows = entity.totalRows,
                            importedCount = entity.importedCount,
                            duplicateSkippedCount = entity.duplicateSkippedCount,
                            errorCount = entity.errorCount,
                            importedAtEpochMillis = entity.importedAtEpochMillis,
                        ),
                    )
                }
                val last = page.last()
                lastImportedAt = last.importedAtEpochMillis
                lastBatchId = last.batchId
                if (page.size < pageSize) break
            }
        }

    override fun passbookCsvImportedTransactions(): Flow<PassbookCsvImportedTransactionBackupRecord> =
        flow {
            val pageSize = passbookPageSize.coerceAtLeast(1)
            val csvDao = database.passbookCsvImportDao()
            var lastOccurredAt: Long? = null
            var lastId: String? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                val page =
                    if (lastOccurredAt == null || lastId == null) {
                        csvDao.getTransactionsFirstPage(pageSize)
                    } else {
                        csvDao.getTransactionsPageAfter(
                            afterOccurredAtEpochMillis = lastOccurredAt,
                            afterId = lastId,
                            limit = pageSize,
                        )
                    }
                if (page.isEmpty()) break
                for (entity in page) {
                    currentCoroutineContext().ensureActive()
                    emit(
                        PassbookCsvImportedTransactionBackupRecord(
                            id = entity.id,
                            batchId = entity.batchId,
                            rowNumber = entity.rowNumber,
                            accountId = entity.accountId,
                            institution = entity.institution,
                            accountKind = entity.accountKind.name,
                            last4 = entity.last4,
                            state = entity.state.name,
                            rrn = entity.rrn,
                            merchantRaw = entity.merchantRaw,
                            merchantNormalized = entity.merchantNormalized,
                            merchantDisplayName = entity.merchantDisplayName,
                            amountPaise = entity.amountPaise,
                            occurredAtEpochMillis = entity.occurredAtEpochMillis,
                            paymentRail = entity.paymentRail.name,
                            direction = entity.direction.name,
                            currencyCode = entity.currencyCode,
                            categoryName = entity.categoryName,
                            tagsSerialized = entity.tagsSerialized,
                            note = entity.note,
                            createdAtEpochMillis = entity.createdAtEpochMillis,
                            updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        ),
                    )
                }
                val last = page.last()
                lastOccurredAt = last.occurredAtEpochMillis
                lastId = last.id
                if (page.size < pageSize) break
            }
        }

    private fun eligiblePassbookReceiptAttachmentEntities(): Flow<PassbookReceiptAttachmentEntity> =
        flow {
            val pageSize = passbookPageSize.coerceAtLeast(1)
            val receiptDao = database.passbookReceiptAttachmentDao()
            var cachedManualExpenseIds: Set<String>? = null
            var lastCreatedAt: Long? = null
            var lastAttachmentId: String? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                val page =
                    fetchReceiptAttachmentPage(
                        receiptDao = receiptDao,
                        lastCreatedAt = lastCreatedAt,
                        lastAttachmentId = lastAttachmentId,
                        pageSize = pageSize,
                    )
                if (page.isEmpty()) break
                val candidateTransactionIds =
                    page
                        .asSequence()
                        .map { it.transactionId.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()
                        .toList()
                val activeTransactionIds =
                    loadActiveReceiptParentTransactionIds(
                        candidateTransactionIds = candidateTransactionIds,
                        loadManualExpenseIds = {
                            cachedManualExpenseIds ?: loadManualCashExpenseIds().also {
                                cachedManualExpenseIds = it
                            }
                        },
                    )
                for (entity in page) {
                    currentCoroutineContext().ensureActive()
                    if (isEligibleReceiptAttachment(entity, activeTransactionIds)) {
                        emit(entity)
                    }
                }
                val last = page.last()
                lastCreatedAt = last.createdAtEpochMillis
                lastAttachmentId = last.attachmentId
                if (page.size < pageSize) break
            }
        }

    private suspend fun fetchReceiptAttachmentPage(
        receiptDao: com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentDao,
        lastCreatedAt: Long?,
        lastAttachmentId: String?,
        pageSize: Int,
    ): List<PassbookReceiptAttachmentEntity> =
        if (lastCreatedAt == null || lastAttachmentId == null) {
            receiptDao.getFirstPage(pageSize)
        } else {
            receiptDao.getPageAfter(
                afterCreatedAtEpochMillis = lastCreatedAt,
                afterAttachmentId = lastAttachmentId,
                limit = pageSize,
            )
        }

    private fun isEligibleReceiptAttachment(
        entity: PassbookReceiptAttachmentEntity,
        activeTransactionIds: Set<String>,
    ): Boolean {
        if (entity.transactionId.trim() !in activeTransactionIds) return false
        val expectedSha256Hex = entity.sha256Hex
        return expectedSha256Hex.isNotBlank() && expectedSha256Hex.trim() == expectedSha256Hex
    }

    override fun passbookReceiptAttachmentMetadata(): Flow<PassbookReceiptAttachmentWatermarkMetadata> =
        flow {
            eligiblePassbookReceiptAttachmentEntities().collect { entity ->
                emit(
                    PassbookReceiptAttachmentWatermarkMetadata(
                        attachmentId = entity.attachmentId,
                        transactionId = entity.transactionId,
                        displayName = entity.displayName,
                        mimeType = entity.mimeType,
                        plaintextByteSize = entity.plaintextByteSize,
                        sha256Hex = entity.sha256Hex.lowercase(Locale.ROOT),
                        imageWidth = entity.imageWidth,
                        imageHeight = entity.imageHeight,
                        pageCount = entity.pageCount,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                    ),
                )
            }
        }

    override fun passbookReceiptAttachments(): Flow<PassbookReceiptAttachmentBackupRecord> =
        flow {
            eligiblePassbookReceiptAttachmentEntities().collect { entity ->
                val expectedSha256Hex = entity.sha256Hex
                val decryptedBytes =
                    runCatching {
                        receiptVaultCrypto.decryptReceipt(
                            relativeFilePath = entity.relativeFilePath,
                            attachmentId = entity.attachmentId,
                            mimeType = entity.mimeType,
                            expectedSha256Hex = expectedSha256Hex,
                        )
                    }.getOrNull() ?: return@collect
                if (decryptedBytes.isEmpty() ||
                    decryptedBytes.size > PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES
                ) {
                    return@collect
                }
                val payloadBase64 = Base64.getEncoder().encodeToString(decryptedBytes)
                emit(
                    PassbookReceiptAttachmentBackupRecord(
                        attachmentId = entity.attachmentId,
                        transactionId = entity.transactionId,
                        displayName = entity.displayName,
                        mimeType = entity.mimeType,
                        plaintextByteSize = decryptedBytes.size.toLong(),
                        sha256Hex = expectedSha256Hex.lowercase(Locale.ROOT),
                        imageWidth = entity.imageWidth,
                        imageHeight = entity.imageHeight,
                        pageCount = entity.pageCount,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        payloadBase64 = payloadBase64,
                    ),
                )
            }
        }

    private suspend fun loadActiveReceiptParentTransactionIds(
        candidateTransactionIds: List<String>,
        loadManualExpenseIds: suspend () -> Set<String>,
    ): Set<String> {
        if (candidateTransactionIds.isEmpty()) return emptySet()
        val activeIds = HashSet<String>(candidateTransactionIds.size)
        currentCoroutineContext().ensureActive()
        for (txnId in database.passbookDao().getExistingTransactionIds(candidateTransactionIds)) {
            activeIds.add(txnId.trim())
        }
        val remainingAfterSms = candidateTransactionIds.filterNot { it in activeIds }
        if (remainingAfterSms.isEmpty()) return activeIds

        currentCoroutineContext().ensureActive()
        for (csvTxnId in database.passbookCsvImportDao().getExistingTransactionIds(remainingAfterSms)) {
            activeIds.add(csvTxnId.trim())
        }
        val remainingAfterCsv = remainingAfterSms.filterNot { it in activeIds }
        if (remainingAfterCsv.isEmpty()) return activeIds

        currentCoroutineContext().ensureActive()
        activeIds.addAll(loadManualExpenseIds())
        return activeIds
    }

    private suspend fun loadManualCashExpenseIds(): Set<String> {
        val rawManualExpenses =
            database
                .appMetadataDao()
                .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES)
                ?.metadataValue
        return PassbookLocalMetadataJsonCodec
            .decodeManualCashExpenses(rawManualExpenses)
            .mapTo(HashSet()) { it.id.trim() }
    }

    override fun passbookSmartReminders(): Flow<PassbookSmartReminderBackupRecord> =
        flow {
            for (entity in database.passbookDao().getRemindersSnapshot()) {
                currentCoroutineContext().ensureActive()
                emit(
                    PassbookSmartReminderBackupRecord(
                        reminderId = entity.reminderId,
                        sourceSmsId = entity.sourceSmsId,
                        linkedTransactionId = entity.linkedTransactionId,
                        title = entity.title,
                        provider = entity.provider,
                        amountPaise = entity.amountPaise,
                        dueAtEpochMillis = entity.dueAtEpochMillis,
                        umnOrMandateRef = entity.umnOrMandateRef,
                        accountLast4 = entity.accountLast4,
                        state = entity.state.name,
                        createdAt = entity.createdAt,
                        updatedAt = entity.updatedAt,
                    ),
                )
            }
        }

    override fun savedOfferBookmarks(): Flow<SavedOfferBookmarkBackupRecord> =
        flow {
            val offers =
                database
                    .extractedOfferDao()
                    .getSavedOffersSnapshot()
            for (entity in offers) {
                currentCoroutineContext().ensureActive()
                emit(
                    SavedOfferBookmarkBackupRecord(
                        offerId = entity.offerId,
                        sourceSmsId = entity.sourceSmsId,
                        senderAddress = entity.senderAddress,
                        merchantNormalized = entity.merchantNormalized,
                        merchantDisplayName = entity.merchantDisplayName,
                        couponCode = entity.couponCode,
                        discountSummary = entity.discountSummary,
                        expiryEpochMillis = entity.expiryEpochMillis,
                        confidence = entity.confidence,
                        status = entity.status,
                        sourceBodyPreview = entity.sourceBodyPreview,
                        receivedAtEpochMillis = entity.receivedAtEpochMillis,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        category = entity.category,
                        isSaved = entity.isSaved,
                        savedAtEpochMillis = entity.savedAtEpochMillis,
                    ),
                )
            }
        }

    override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> =
        flow {
            val (smsMetas, _) = getHiddenMetasByProtocol()
            emitHiddenSmsMetas(database.vaultTrashDao(), smsMetas)
        }

    override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> =
        flow {
            val (_, mmsMetas) = getHiddenMetasByProtocol()
            emitHiddenMmsMetas(database.vaultTrashDao(), mmsMetas)
        }

    override val filtersSuppressedAndVaultedInPlaintextExport: Boolean = true

    override fun smsMessagesForPlaintextExport(filter: PlaintextExportQueryFilter): Flow<SmsMessageRecord> {
        val effectiveThreadIds =
            StreamingDeviceBackupPlaintextSupport.resolveEffectiveThreadIds(filter.threadId, filter.includedThreadIds)
        if (effectiveThreadIds != null && effectiveThreadIds.isEmpty()) {
            return emptyFlow()
        }
        return flow {
            val suppressionFilter = loadSessionPlaintextSuppressionFilter()
            if (suppressionFilter.failClosed) return@flow
            val scopeFilter =
                StreamingDeviceBackupPlaintextSupport.toScopeFilter(
                    dateRangeFilter = filter.dateRangeFilter,
                    effectiveThreadIds = effectiveThreadIds,
                )
            val batch = ArrayList<SmsRecordWithThread>(SMS_AUDIT_BATCH_SIZE)
            for (chunkScope in BackupPreEstimatorSqlPredicates.chunkedScopes(scopeFilter)) {
                currentCoroutineContext().ensureActive()
                val predicate = BackupPreEstimatorSqlPredicates.buildSmsPredicate(chunkScope)
                BackupDeviceDataReader
                    .openTelephonySmsStreamWithThreadId(
                        contentResolver = context.contentResolver,
                        selection = predicate.selection,
                        selectionArgs = predicate.selectionArgs,
                    ).use { stream ->
                        for (item in stream.asSequence()) {
                            currentCoroutineContext().ensureActive()
                            if (suppressionFilter.isSmsSuppressed(
                                    providerMessageId = item.record.providerMessageId,
                                    threadId = item.threadId,
                                    address = item.record.address,
                                )
                            ) {
                                continue
                            }
                            if (!chunkScope.matchesMessage(item.record.timestampEpochMs, item.threadId)) {
                                continue
                            }
                            batch.add(item)
                            if (batch.size >= SMS_AUDIT_BATCH_SIZE) {
                                emitEnrichedSmsBatch(batch)
                                batch.clear()
                            }
                        }
                    }
            }
            if (batch.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                emitEnrichedSmsBatch(batch)
                batch.clear()
            }
        }
    }

    override fun mmsMessagesForPlaintextExport(filter: PlaintextExportQueryFilter): Flow<MmsMessageBackupSource> {
        val gateway = providerGateway ?: return emptyFlow()
        val effectiveThreadIds =
            StreamingDeviceBackupPlaintextSupport.resolveEffectiveThreadIds(filter.threadId, filter.includedThreadIds)
        if (effectiveThreadIds != null && effectiveThreadIds.isEmpty()) {
            return emptyFlow()
        }
        return flow {
            val suppressionFilter = loadSessionPlaintextSuppressionFilter()
            if (suppressionFilter.failClosed) return@flow
            val scopeFilter =
                StreamingDeviceBackupPlaintextSupport.toScopeFilter(
                    dateRangeFilter = filter.dateRangeFilter,
                    effectiveThreadIds = effectiveThreadIds,
                )
            for (chunkScope in BackupPreEstimatorSqlPredicates.chunkedScopes(scopeFilter)) {
                currentCoroutineContext().ensureActive()
                val predicate = BackupPreEstimatorSqlPredicates.buildMmsPredicate(chunkScope)
                gateway
                    .openMmsRecordStream(
                        selection = predicate.selection,
                        selectionArgs = predicate.selectionArgs,
                    ).use { stream ->
                        for (record in stream.asSequence()) {
                            currentCoroutineContext().ensureActive()
                            val rowThreadId = record.pdu.originalThreadId.takeIf { it > 0L }
                            if (suppressionFilter.isMmsSuppressed(
                                    providerPduId = record.pdu.originalPduId,
                                    threadId = rowThreadId,
                                    addresses = record.addresses.map { it.address },
                                )
                            ) {
                                continue
                            }
                            val mmsDateMs = EpochMillis.fromMmsProvider(record.pdu.dateSeconds).value
                            if (!chunkScope.matchesMessage(mmsDateMs, rowThreadId)) {
                                continue
                            }
                            emit(record.toBackupSource(gateway))
                        }
                    }
            }
        }
    }

    override fun vaultTrashSmsMessagesForPlaintextExport(filter: PlaintextExportQueryFilter): Flow<VaultTrashSmsRecord> =
        flow {
            val smsMetas =
                StreamingDeviceBackupPlaintextSupport.loadFilteredHiddenSmsMetas(
                    database = database,
                    filter = filter,
                    pageSize = HIDDEN_PAGE_SIZE,
                )
            emitHiddenSmsMetas(database.vaultTrashDao(), smsMetas)
        }

    override fun vaultTrashMmsMessagesForPlaintextExport(filter: PlaintextExportQueryFilter): Flow<VaultTrashMmsBackupSource> =
        flow {
            val mmsMetas =
                StreamingDeviceBackupPlaintextSupport.loadFilteredHiddenMmsMetas(
                    database = database,
                    filter = filter,
                    pageSize = HIDDEN_PAGE_SIZE,
                )
            emitHiddenMmsMetas(database.vaultTrashDao(), mmsMetas)
        }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<SmsMessageRecord>.emitEnrichedSmsBatch(batch: List<SmsRecordWithThread>) {
        for (enriched in enrichSmsBatchWithAudits(
            database = database,
            batch = batch,
            currentBatchCustomFolders = currentBatchSmsCustomFolders,
            currentBatchThreadIds = currentBatchSmsThreadIds,
        )) {
            currentCoroutineContext().ensureActive()
            emit(enriched)
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<VaultTrashSmsRecord>.emitHiddenSmsMetas(
        dao: VaultTrashDao,
        smsMetas: List<MessageMetaEntity>,
    ) {
        for (chunk in smsMetas.chunked(HIDDEN_PAGE_SIZE)) {
            currentCoroutineContext().ensureActive()
            val ids = chunk.map { it.messageMetaId }
            val envelopesById =
                dao.getArchivedSmsByIds(ids).associateBy { it.messageMetaId }
            for (meta in chunk) {
                currentCoroutineContext().ensureActive()
                val envelope = envelopesById[meta.messageMetaId] ?: continue
                emit(meta.toVaultTrashSmsRecord(envelope))
            }
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<VaultTrashMmsBackupSource>.emitHiddenMmsMetas(
        dao: VaultTrashDao,
        mmsMetas: List<MessageMetaEntity>,
    ) {
        for (chunk in mmsMetas.chunked(HIDDEN_PAGE_SIZE)) {
            currentCoroutineContext().ensureActive()
            val ids = chunk.map { it.messageMetaId }
            val pdusById = dao.getArchivedMmsPdusByIds(ids).associateBy { it.messageMetaId }
            val addrsById = dao.getArchivedMmsAddrsByIds(ids).groupBy { it.messageMetaId }
            val partsById = dao.getArchivedMmsPartsByIds(ids).groupBy { it.messageMetaId }
            for (meta in chunk) {
                currentCoroutineContext().ensureActive()
                val pdu = pdusById[meta.messageMetaId] ?: continue
                val addrs = addrsById[meta.messageMetaId].orEmpty()
                val parts = partsById[meta.messageMetaId].orEmpty()
                emit(meta.toVaultTrashMmsBackupSource(pdu, addrs, parts, attachmentCrypto))
            }
        }
    }

    override fun vaultedThreads(): Flow<VaultedThreadRecord> =
        flow {
            for (entity in loadSessionVaultedThreads()) {
                currentCoroutineContext().ensureActive()
                emit(entity.toVaultedThreadRecord())
            }
        }

    override fun suppressionTombstones(): Flow<SuppressionTombstoneRecord> =
        flow {
            val dao = database.vaultTrashDao()
            var lastId = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val page =
                    dao.getSuppressionTombstonesPage(
                        afterTombstoneId = lastId,
                        limit = TOMBSTONE_PAGE_SIZE,
                    )
                if (page.isEmpty()) break
                for (entity in page) {
                    currentCoroutineContext().ensureActive()
                    emit(entity.toSuppressionTombstoneRecord())
                }
                lastId = page.last().tombstoneId
                if (page.size < TOMBSTONE_PAGE_SIZE) break
            }
        }

    override suspend fun countPlaintextExportMessages(
        includeMms: Boolean,
        includeVaultAndTrash: Boolean,
        dateRangeFilter: ExportDateRangeFilter?,
        isRealVaultExportAuthorized: () -> Boolean,
        threadId: Long?,
        includedThreadIds: Set<Long>,
    ): Int {
        currentCoroutineContext().ensureActive()
        val effectiveThreadIds = StreamingDeviceBackupPlaintextSupport.resolveEffectiveThreadIds(threadId, includedThreadIds)
        if (effectiveThreadIds != null && effectiveThreadIds.isEmpty()) {
            return 0
        }
        val suppressionFilter = loadSessionPlaintextSuppressionFilter()
        return StreamingDeviceBackupPlaintextSupport.countPlaintextExportMessages(
            contentResolver = context.contentResolver,
            database = database,
            hasMmsGateway = providerGateway != null,
            includeMms = includeMms,
            includeVaultAndTrash = includeVaultAndTrash,
            dateRangeFilter = dateRangeFilter,
            isRealVaultExportAuthorized = isRealVaultExportAuthorized,
            threadId = threadId,
            includedThreadIds = includedThreadIds,
            suppressionFilter = suppressionFilter,
        )
    }

    override suspend fun computeLightweightChangeWatermark(contentSelection: BackupContentSelection): String? {
        lightweightWatermarkMode = true
        cachedHiddenMetasByProtocol = null
        clearCachedSuppressionState()
        return try {
            StreamingDeviceBackupLightweightSupport.computeLightweightWatermark(
                contentResolver = context.contentResolver,
                dataSource = this,
                generationDao = database.backupWatermarkGenerationDao(),
                hasMmsGateway = providerGateway != null,
                contentSelection = contentSelection,
                capturedSmsSummary = capturedSmsWatermarkSummary,
                capturedMmsSummary = capturedMmsWatermarkSummary,
            )
        } finally {
            cachedHiddenMetasByProtocol = null
            clearCachedSuppressionState()
            lightweightWatermarkMode = false
        }
    }

    companion object {
        private const val HIDDEN_PAGE_SIZE = 100
        private const val SMS_AUDIT_BATCH_SIZE = 250
        private const val TOMBSTONE_PAGE_SIZE = 250
        internal const val PASSBOOK_BACKUP_PAGE_SIZE = 200
        private const val THREAD_KEY_PREFIX = "thread:"
    }
}

private fun loadSourceSmsNormalizedAddressByThreadId(
    context: Context,
    normalizer: SenderAddressNormalizer,
): Map<Long, String> {
    val result = HashMap<Long, String>()
    runCatching {
        context.contentResolver
            .query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS),
                null,
                null,
                null,
            )?.use { cursor ->
                val threadIdCol = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                val addressCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                if (threadIdCol < 0 || addressCol < 0) return@use
                while (cursor.moveToNext()) {
                    if (cursor.isNull(threadIdCol) || cursor.isNull(addressCol)) continue
                    val threadId = cursor.getLong(threadIdCol)
                    if (threadId <= 0L || threadId in result) continue
                    val normalized = normalizer.normalize(cursor.getString(addressCol).orEmpty())
                    if (normalized.isNotEmpty()) {
                        result[threadId] = normalized
                    }
                }
            }
    }
    return result
}

private fun loadSourceMmsNormalizedAddressByThreadId(
    context: Context,
    providerGateway: TelephonyProviderGateway?,
    normalizer: SenderAddressNormalizer,
): Map<Long, String> {
    val result = HashMap<Long, String>()
    var providerScanSucceeded = false
    if (providerGateway != null) {
        runCatching {
            providerGateway.openMmsRecordStream().use { stream ->
                for (record in stream.asSequence()) {
                    val threadId = record.pdu.originalThreadId
                    if (threadId <= 0L) continue
                    val key =
                        canonicalMmsThreadAddressKey(
                            rawAddresses = record.addresses.map { it.address },
                            normalizer = normalizer,
                        ) ?: continue
                    if (threadId !in result || key.contains(',')) {
                        result[threadId] = key
                    }
                }
            }
            providerScanSucceeded = true
        }
    }
    if (!providerScanSucceeded) {
        loadSourceMmsAddressesFromContentResolver(context, normalizer, result)
    }
    return result
}

private fun loadSourceMmsAddressesFromContentResolver(
    context: Context,
    normalizer: SenderAddressNormalizer,
    destination: MutableMap<Long, String>,
) {
    runCatching {
        val mmsCursor = queryMmsThreadCursor(context) ?: return@runCatching
        val mmsIdsByThreadId = collectCandidateMmsIdsByThread(mmsCursor, destination)
        if (mmsIdsByThreadId.isEmpty()) return@runCatching
        val addressesByMmsId =
            MmsThreadAddressBatchResolver.resolveMmsAddressesBatch(
                contentResolver = context.contentResolver,
                mmsIds = mmsIdsByThreadId.values.flatten(),
            )
        for ((threadId, mmsIds) in mmsIdsByThreadId) {
            applyBatchedMmsAddressesForThread(
                threadId = threadId,
                mmsIds = mmsIds,
                addressesByMmsId = addressesByMmsId,
                normalizer = normalizer,
                destination = destination,
            )
        }
    }
}

private fun applyBatchedMmsAddressesForThread(
    threadId: Long,
    mmsIds: List<Long>,
    addressesByMmsId: Map<Long, List<String>>,
    normalizer: SenderAddressNormalizer,
    destination: MutableMap<Long, String>,
) {
    for (mmsId in mmsIds) {
        val existing = destination[threadId]
        if (existing != null && existing.contains(',')) return
        val rawAddresses = addressesByMmsId[mmsId].orEmpty()
        val key = canonicalMmsThreadAddressKey(rawAddresses, normalizer) ?: continue
        if (existing == null || key.contains(',')) {
            destination[threadId] = key
        }
    }
}

private fun collectCandidateMmsIdsByThread(
    mmsCursor: Cursor,
    existingDestination: Map<Long, String>,
): LinkedHashMap<Long, MutableList<Long>> {
    val mmsIdsByThreadId = LinkedHashMap<Long, MutableList<Long>>()
    mmsCursor.use { cursor ->
        val idCol = cursor.getColumnIndex(Telephony.Mms._ID)
        val threadIdCol = cursor.getColumnIndex(Telephony.Mms.THREAD_ID)
        if (idCol < 0 || threadIdCol < 0) return mmsIdsByThreadId
        while (cursor.moveToNext()) {
            val (mmsId, threadId) = readValidMmsThreadRow(cursor, idCol, threadIdCol) ?: continue
            val existing = existingDestination[threadId]
            if (existing != null && existing.contains(',')) continue
            mmsIdsByThreadId.getOrPut(threadId) { ArrayList() }.add(mmsId)
        }
    }
    return mmsIdsByThreadId
}

private fun queryMmsThreadCursor(context: Context): Cursor? =
    try {
        context.contentResolver.query(
            Telephony.Mms.CONTENT_URI,
            arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID),
            null,
            null,
            null,
        )
    } catch (_: IllegalArgumentException) {
        context.contentResolver.query(Telephony.Mms.CONTENT_URI, null, null, null, null)
    }

private fun readValidMmsThreadRow(
    cursor: Cursor,
    idCol: Int,
    threadIdCol: Int,
): Pair<Long, Long>? {
    if (cursor.isNull(idCol) || cursor.isNull(threadIdCol)) return null
    val mmsId = cursor.getLong(idCol)
    val threadId = cursor.getLong(threadIdCol)
    return if (mmsId > 0L && threadId > 0L) mmsId to threadId else null
}

private data class MutableThreadCustomization(
    var customGroupName: String? = null,
    var chatThemeColor: String? = null,
    var chatWallpaper: String? = null,
    var repeatUnreadIntervalMinutes: Int? = null,
    var pinnedSubscriptionId: Int? = null,
    var conversationSignatureOverride: String? = null,
    var updatedAtEpochMillis: Long = 0L,
)

private suspend fun loadThreadCustomizationsByKey(dao: AppMetadataDao): Map<String, MutableThreadCustomization> {
    val byThreadKey = LinkedHashMap<String, MutableThreadCustomization>()
    collectPrefixedThreadCustomization(
        dao = dao,
        prefix = BackupSettingsAllowlist.GROUP_CUSTOM_NAME_KEY_PREFIX,
        byThreadKey = byThreadKey,
    ) { entry, value ->
        entry.customGroupName = value
        true
    }
    collectPrefixedThreadCustomization(
        dao = dao,
        prefix = BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX,
        byThreadKey = byThreadKey,
    ) { entry, value ->
        entry.chatThemeColor = value
        true
    }
    collectPrefixedThreadCustomization(
        dao = dao,
        prefix = BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX,
        byThreadKey = byThreadKey,
    ) { entry, value ->
        val normalized = BackupSettingsAllowlist.normalizeBackupWallpaperValue(value)
        if (normalized != null) {
            entry.chatWallpaper = normalized
            true
        } else {
            false
        }
    }
    collectExtendedThreadCustomizations(dao = dao, byThreadKey = byThreadKey)
    return byThreadKey
}

private suspend fun collectExtendedThreadCustomizations(
    dao: AppMetadataDao,
    byThreadKey: MutableMap<String, MutableThreadCustomization>,
) {
    collectPrefixedThreadCustomization(
        dao = dao,
        prefix = BackupSettingsAllowlist.CHAT_REPEAT_INTERVAL_KEY_PREFIX,
        byThreadKey = byThreadKey,
    ) { entry, value ->
        val intervalMinutes = value.toIntOrNull()
        if (intervalMinutes != null && intervalMinutes in BackupSettingsAllowlist.REPEAT_UNREAD_INTERVAL_MINUTES_RANGE) {
            entry.repeatUnreadIntervalMinutes = intervalMinutes
            true
        } else {
            false
        }
    }
    collectPrefixedThreadCustomization(
        dao = dao,
        prefix = BackupSettingsAllowlist.THREAD_SIM_KEY_PREFIX,
        byThreadKey = byThreadKey,
    ) { entry, value ->
        val subId = value.toIntOrNull()?.takeIf { it >= 0 }
        if (subId != null) {
            entry.pinnedSubscriptionId = subId
            true
        } else {
            false
        }
    }
    collectPrefixedThreadCustomization(
        dao = dao,
        prefix = BackupSettingsAllowlist.THREAD_SIGNATURE_KEY_PREFIX,
        byThreadKey = byThreadKey,
    ) { entry, value ->
        val normalized = BackupSettingsAllowlist.normalizeConversationSignatureOverrideValue(value)
        if (normalized != null) {
            entry.conversationSignatureOverride = normalized
            true
        } else {
            false
        }
    }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun collectPrefixedThreadCustomization(
    dao: AppMetadataDao,
    prefix: String,
    byThreadKey: MutableMap<String, MutableThreadCustomization>,
    assign: (MutableThreadCustomization, String) -> Boolean,
) {
    try {
        for (entity in dao.getByKeyPrefix(prefix)) {
            val threadKey = entity.metadataKey.removePrefix(prefix).trim()
            val value = entity.metadataValue.trim()
            if (threadKey.isEmpty() || value.isEmpty()) continue
            val existing = byThreadKey[threadKey]
            val candidate = existing ?: MutableThreadCustomization()
            if (!assign(candidate, value)) continue
            if (existing == null) {
                byThreadKey[threadKey] = candidate
            }
            candidate.updatedAtEpochMillis = maxOf(candidate.updatedAtEpochMillis, entity.updatedAtEpochMillis)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Best-effort collection of per-thread customizations.
    }
}

private suspend fun collectExternalContributorSettings(
    contributors: Set<BackupExternalPreferencesContributor>,
    destination: MutableMap<String, String>,
) {
    for (contributor in contributors) {
        currentCoroutineContext().ensureActive()
        exportSingleExternalContributor(contributor, destination)
    }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun exportSingleExternalContributor(
    contributor: BackupExternalPreferencesContributor,
    destination: MutableMap<String, String>,
) {
    val exported =
        try {
            contributor.exportPreferences()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
    for ((key, value) in exported) {
        if (key in contributor.managedKeys && BackupSettingsAllowlist.isAllowedKey(key)) {
            destination[key] = value
        }
    }
}

private suspend fun collectDynamicSimSignatureSettings(
    dao: AppMetadataDao,
    destination: MutableMap<String, String>,
) {
    try {
        for (entity in dao.getByKeyPrefix(BackupSettingsAllowlist.SIM_SIGNATURE_KEY_PREFIX)) {
            if (BackupSettingsAllowlist.isAllowedKey(entity.metadataKey)) {
                destination[entity.metadataKey] = entity.metadataValue
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Best-effort collection of dynamic per-SIM signature settings.
    }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun collectDynamicPromoOptOutSettings(
    dao: AppMetadataDao,
    destination: MutableMap<String, String>,
) {
    try {
        for (entity in dao.getByKeyPrefix(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX)) {
            if (BackupSettingsAllowlist.isAllowedKey(entity.metadataKey)) {
                destination[entity.metadataKey] = entity.metadataValue
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Best-effort collection of dynamic promotional opt-out settings.
    }
}

private suspend fun loadHiddenMetasPartitioned(
    database: PrivateSmsDatabase,
    pageSize: Int,
): Pair<List<MessageMetaEntity>, List<MessageMetaEntity>> {
    val dao = database.vaultTrashDao()
    val smsMetas = ArrayList<MessageMetaEntity>()
    val mmsMetas = ArrayList<MessageMetaEntity>()
    var lastId = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val page = dao.getHiddenMessageMetasPage(lastId, pageSize)
        if (page.isEmpty()) break
        for (meta in page) {
            lastId = meta.messageMetaId
            when (meta.protocol) {
                MessageProtocol.SMS -> smsMetas.add(meta)
                MessageProtocol.MMS -> mmsMetas.add(meta)
            }
        }
        if (page.size < pageSize) break
    }
    return smsMetas to mmsMetas
}

private suspend fun enrichSmsBatchWithAudits(
    database: PrivateSmsDatabase,
    batch: List<SmsRecordWithThread>,
    currentBatchCustomFolders: MutableMap<Long, String>,
    currentBatchThreadIds: MutableMap<Long, Long>,
): List<SmsMessageRecord> {
    currentCoroutineContext().ensureActive()
    currentBatchCustomFolders.clear()
    currentBatchThreadIds.clear()
    for (item in batch) {
        val providerId = item.record.providerMessageId
        val threadId = item.threadId
        if (providerId != null && threadId != null) {
            currentBatchThreadIds[providerId] = threadId
        }
    }
    val lookupMessageIds =
        batch
            .mapNotNull { it.record.providerMessageId }
            .distinct()
            .flatMap { id -> listOf(CanonicalMessageIdCodec.smsMessageId(id), id.toString()) }
    val auditsByMessageId =
        if (lookupMessageIds.isEmpty()) {
            emptyMap()
        } else {
            database
                .classificationAuditDao()
                .getByMessageIds(lookupMessageIds)
                .associateBy { it.messageId }
        }
    return batch.map { item ->
        val record = item.record
        val providerId = record.providerMessageId
        val audit =
            providerId?.let { id ->
                auditsByMessageId[CanonicalMessageIdCodec.smsMessageId(id)]
                    ?: auditsByMessageId[id.toString()]
            }
        if (audit != null) {
            val customFolder = audit.customFolderName?.trim()?.takeIf { it.isNotEmpty() }
            if (customFolder != null) {
                currentBatchCustomFolders[providerId] = customFolder
            }
            val parsedLabels =
                audit.labelsCsv
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            record.copy(category = audit.category, labels = parsedLabels)
        } else {
            record
        }
    }
}

private fun ProviderMmsRecord.toBackupSource(gateway: TelephonyProviderGateway): MmsMessageBackupSource =
    MmsMessageBackupSource(
        timestampEpochMs = EpochMillis.fromMmsProvider(pdu.dateSeconds).value,
        messageBox = pdu.msgBox,
        messageId = pdu.messageIdHeader,
        subject = pdu.subject,
        addresses = addresses.map { MmsAddressRecord(type = it.addrType, address = it.address) },
        parts =
            parts.map { part ->
                val resolvedFileName = part.fileName ?: part.name ?: part.contentLocation ?: ""
                MmsPartBackupSource(
                    seq = part.seq,
                    contentType = part.contentType,
                    fileName = resolvedFileName,
                    inlineText = if (!part.hasBinaryDataStream) part.textContent else null,
                    openBinaryStream =
                        if (part.hasBinaryDataStream) {
                            { gateway.openMmsPartInputStream(part.partId) }
                        } else {
                            null
                        },
                )
            },
        simSlot = if (pdu.subId >= 0) pdu.subId else 1,
        isStarred = pdu.locked,
        providerMessageId = pdu.originalPduId,
        threadId = pdu.originalThreadId.takeIf { it > 0L },
    )

private fun MessageMetaEntity.toVaultTrashSmsRecord(envelope: ArchivedSmsEnvelopeEntity): VaultTrashSmsRecord =
    VaultTrashSmsRecord(
        originalMessageMetaId = messageMetaId,
        threadId = threadId,
        address = address,
        storageState = storageState.name,
        originBeforeTrash = originBeforeTrash?.name,
        timestampMillis = timestampMillis,
        isRead = isRead,
        displayTitle = displayTitle,
        previewSummary = previewSummary,
        trashedAtMillis = trashedAtMillis,
        purgeEligibleAtMillis = purgeEligibleAtMillis,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        subscriptionId = subscriptionId,
        simSlot = simSlot,
        originalProviderId = envelope.originalProviderId,
        originalThreadId = envelope.originalThreadId,
        body = envelope.body,
        dateMillis = envelope.dateMillis,
        dateSentMillis = envelope.dateSentMillis,
        smsType = envelope.smsType,
        seen = envelope.seen,
        status = envelope.status,
        subject = envelope.subject,
        serviceCenter = envelope.serviceCenter,
        protocolId = envelope.protocolId,
        replyPathPresent = envelope.replyPathPresent,
        locked = envelope.locked,
        subId = envelope.subId,
        errorCode = envelope.errorCode,
        creator = envelope.creator,
        person = envelope.person,
    )

private fun MessageMetaEntity.toVaultTrashMmsBackupSource(
    pdu: ArchivedMmsPduEntity,
    addrs: List<ArchivedMmsAddrEntity>,
    parts: List<ArchivedMmsPartEntity>,
    attachmentCrypto: TinkStreamingAttachmentCrypto?,
): VaultTrashMmsBackupSource =
    VaultTrashMmsBackupSource(
        originalMessageMetaId = messageMetaId,
        threadId = threadId,
        address = address,
        storageState = storageState.name,
        originBeforeTrash = originBeforeTrash?.name,
        timestampMillis = timestampMillis,
        isRead = isRead,
        displayTitle = displayTitle,
        previewSummary = previewSummary,
        attachmentCount = attachmentCount,
        mmsPhotoCount = mmsPhotoCount,
        trashedAtMillis = trashedAtMillis,
        purgeEligibleAtMillis = purgeEligibleAtMillis,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        subscriptionId = subscriptionId,
        simSlot = simSlot,
        pdu = pdu.toArchivedMmsPduRecord(),
        addresses =
            addrs.map { addr ->
                ArchivedMmsAddrRecord(
                    seqOrder = addr.seqOrder,
                    address = addr.address,
                    addrType = addr.addrType,
                    charset = addr.charset,
                )
            },
        parts = parts.map { part -> part.toBackupSource(attachmentCrypto) },
    )

private fun ArchivedMmsPartEntity.toBackupSource(attachmentCrypto: TinkStreamingAttachmentCrypto?): VaultTrashMmsPartBackupSource {
    val encryptedMetadata = toDomainPart().encryptedAttachment
    val streamOpener =
        if (encryptedMetadata != null && attachmentCrypto != null) {
            { attachmentCrypto.openDecryptingInputStream(encryptedMetadata) }
        } else {
            null
        }
    return VaultTrashMmsPartBackupSource(
        seqOrder = seqOrder,
        seq = seq,
        contentType = contentType,
        name = name,
        charset = charset,
        contentDisposition = contentDisposition,
        fileName = fileName,
        contentId = contentId,
        contentLocation = contentLocation,
        contentTransferEncoding = contentTransferEncoding,
        textContent = textContent,
        originalPartId = originalPartId,
        expectedPlaintextSha256 = encryptedMetadata?.plaintextSha256,
        expectedPlaintextByteSize = encryptedMetadata?.plaintextByteSize,
        associatedData = encryptedMetadata?.associatedData,
        openBinaryStream = streamOpener,
    )
}

private fun ArchivedMmsPduEntity.toArchivedMmsPduRecord(): ArchivedMmsPduRecord =
    ArchivedMmsPduRecord(
        originalPduId = originalPduId,
        originalThreadId = originalThreadId,
        msgBox = msgBox,
        dateSeconds = dateSeconds,
        dateSentSeconds = dateSentSeconds,
        read = read,
        seen = seen,
        messageIdHeader = messageIdHeader,
        subject = subject,
        subjectCharset = subjectCharset,
        contentType = contentType,
        contentLocation = contentLocation,
        expiry = expiry,
        messageClass = messageClass,
        pduMessageType = pduMessageType,
        mmsVersion = mmsVersion,
        messageSize = messageSize,
        priority = priority,
        readReport = readReport,
        reportAllowed = reportAllowed,
        responseStatus = responseStatus,
        status = status,
        transactionId = transactionId,
        retrieveStatus = retrieveStatus,
        retrieveText = retrieveText,
        retrieveTextCharset = retrieveTextCharset,
        readStatus = readStatus,
        contentClass = contentClass,
        responseText = responseText,
        deliveryTime = deliveryTime,
        deliveryReport = deliveryReport,
        locked = locked,
        subId = subId,
        textOnly = textOnly,
        creator = creator,
    )

private fun VaultedThreadEntity.toVaultedThreadRecord(): VaultedThreadRecord =
    VaultedThreadRecord(
        threadId = threadId,
        normalizedAddressKey = normalizedAddressKey,
        lockedAtMillis = lockedAtMillis,
    )

private fun ScheduledMessageAttachmentEntity.toEncryptedAttachmentMetadata(): EncryptedAttachmentMetadata =
    EncryptedAttachmentMetadata(
        relativeFilePath = relativeFilePath,
        plaintextSha256 = plaintextSha256,
        ciphertextSha256 = ciphertextSha256,
        plaintextByteSize = plaintextByteSize,
        associatedData = associatedData,
    )

private fun SuppressionTombstoneEntity.toSuppressionTombstoneRecord(): SuppressionTombstoneRecord =
    SuppressionTombstoneRecord(
        originalMessageMetaId = messageMetaId,
        protocol = protocol.name,
        suppressedProviderId = suppressedProviderId,
        suppressedProviderUri = suppressedProviderUri,
        envelopeFingerprint = envelopeFingerprint,
        ownershipState = ownershipState.name,
        createdAtMillis = createdAtMillis,
    )

private data class ParsedPinnedBackupCandidate(
    val entity: PinnedMessageEntity,
    val protocol: MessageProtocol,
    val providerId: Long,
)
