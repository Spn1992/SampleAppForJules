package com.mysmsapp.privatesms.feature.blocking

import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.BlockedDerivedArtifactPurger
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportDao
import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.asVaultedAddressPredicate
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SavedContactMembershipChecker
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistMirrorOutcome
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistReadResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.UnavailableSystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.UnknownSenderQuarantineInput
import com.mysmsapp.privatesms.core.telephony.UnknownSenderQuarantinePolicy
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class BlockRuleItem(
    val ruleId: String,
    val type: BlockRuleType,
    val pattern: String,
    val createdAtEpochMillis: Long,
    val kind: BlockingRuleKind = BlockingRuleKind.fromBlockRuleType(type),
    val isEnabled: Boolean = true,
)

class DuplicateBlockRuleException(
    message: String = "A block rule with this type and pattern already exists.",
) : IllegalArgumentException(message)

sealed interface QuarantineReason {
    data object Spam : QuarantineReason

    data object UnknownSender : QuarantineReason

    data class BlockedRule(
        val ruleId: String,
        val ruleType: BlockRuleType,
        val pattern: String,
        val ruleKind: BlockingRuleKind = BlockingRuleKind.fromBlockRuleType(ruleType),
    ) : QuarantineReason
}

data class QuarantinedMessageItem(
    val smsId: String,
    val senderAddress: String,
    val body: String,
    val timestampEpochMillis: Long,
    val reason: QuarantineReason,
    val simSlot: Int = 0,
)

enum class QuarantineBatchDeleteMode {
    MOVE_TO_RECYCLE_BIN,
    DELETE_PERMANENTLY,
}

data class BatchRestoreResult(
    val restoredCount: Int,
    val preservedBroadRuleKinds: Set<BlockingRuleKind>,
)

data class BatchDeleteResult(
    val affectedCount: Int,
    val movedToRecycleBinCount: Int,
    val orphanedCount: Int = 0,
)

data class BatchBlockSendersResult(
    val blockedCount: Int,
    val reEnabledCount: Int,
    val alreadyBlockedCount: Int,
    val skippedInvalidCount: Int,
    val createdRuleIds: List<String> = emptyList(),
    val reEnabledRuleIds: List<String> = emptyList(),
    val removedTrustedSenders: List<String> = emptyList(),
) {
    val newlyActiveCount: Int
        get() = blockedCount + reEnabledCount

    val removedTrustedCount: Int
        get() = removedTrustedSenders.size

    val canUndo: Boolean
        get() =
            createdRuleIds.isNotEmpty() ||
                reEnabledRuleIds.isNotEmpty() ||
                removedTrustedSenders.isNotEmpty()
}

data class RollbackBlockedSendersResult(
    val deletedRuleCount: Int,
    val disabledRuleCount: Int,
    val restoredTrustedSenderCount: Int = 0,
) {
    val revertedCount: Int
        get() = deletedRuleCount + disabledRuleCount

    val hasAnyReverted: Boolean
        get() = revertedCount > 0 || restoredTrustedSenderCount > 0
}

data class BatchToggleRulesResult(
    val updatedCount: Int,
)

data class BatchDeleteRulesResult(
    val deletedRules: List<BlockRuleEntity>,
) {
    val deletedCount: Int
        get() = deletedRules.size
}

data class RestoreDeletedRulesResult(
    val restoredCount: Int,
)

sealed interface Report1909DispatchResult {
    data object Queued : Report1909DispatchResult

    data class Failed(
        val reason: String,
    ) : Report1909DispatchResult
}

fun interface Report1909Dispatcher {
    suspend fun queueReportSms(
        payload: String,
        subId: Int,
    ): Report1909DispatchResult

    suspend fun queueReportSms(payload: String): Report1909DispatchResult =
        queueReportSms(
            payload = payload,
            subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        )
}

@Singleton
class TelephonyReport1909Dispatcher
    @Inject
    constructor(
        private val outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
    ) : Report1909Dispatcher {
        override suspend fun queueReportSms(
            payload: String,
            subId: Int,
        ): Report1909DispatchResult =
            when (
                val result =
                    outboundSmsCustodyHandler.sendAndPersistSmsSuspend(
                        recipients = listOf(TRAI_DND_SHORT_CODE),
                        body = payload,
                        subId = subId,
                    )
            ) {
                is OutboundSmsResult.Sent -> Report1909DispatchResult.Queued
                is OutboundSmsResult.Failed -> Report1909DispatchResult.Failed(result.reason)
            }

        companion object {
            const val TRAI_DND_SHORT_CODE = "1909"
        }
    }

@Singleton
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class BlockingRepository internal constructor(
    private val blockRuleDao: BlockRuleDao,
    private val passbookDao: PassbookDao?,
    private val singleMessageOverrideDao: SingleMessageOverrideDao?,
    private val blockRuleMatcher: BlockRuleMatcher,
    private val appMetadataDao: AppMetadataDao? = null,
    private val vaultTrashDao: VaultTrashDao? = null,
    private val vaultTrashStateMachine: VaultTrashStateMachine? = null,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val scanConfig: QuarantinedScanConfig = QuarantinedScanConfig(),
    private val trustedSenderDao: TrustedSenderDao? = null,
    private val reconcileProviderUri: (suspend (String) -> Unit)? = null,
    private val database: PrivateSmsDatabase? = null,
    private val classificationAuditDao: ClassificationAuditDao? = null,
    private val inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
    private val trai1909ReportDao: Trai1909ReportDao? = null,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val systemBlockedNumbersProvider: SystemBlockedNumbersProvider = UnavailableSystemBlockedNumbersProvider,
    private val systemBlocklistSyncCoordinator: SystemBlocklistSyncCoordinator =
        SystemBlocklistSyncCoordinator(
            systemBlockedNumbersProvider = systemBlockedNumbersProvider,
            appMetadataDao = appMetadataDao,
            blockRuleDao = blockRuleDao,
        ),
    private val extractedOfferDao: ExtractedOfferDao? = null,
    private val reminderScheduleDao: ReminderScheduleDao? = null,
    private val purgeRemindersForSourceMessageIds: (suspend (Collection<Long>, Long) -> Int)? = null,
    private val purgeRemindersForNormalizedSenderKeys: (suspend (Collection<String>, Long) -> Int)? = null,
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
    private val vaultMembershipResolver: VaultMembershipResolver? = null,
) {
    private val resolvedClassificationAuditDao: ClassificationAuditDao?
        get() = classificationAuditDao ?: database?.classificationAuditDao()
    private val resolvedInboxThreadSummaryDao: InboxThreadSummaryDao?
        get() = inboxThreadSummaryDao ?: database?.inboxThreadSummaryDao()
    private val resolvedTrai1909ReportDao: Trai1909ReportDao?
        get() = trai1909ReportDao ?: database?.trai1909ReportDao()
    private val resolvedExtractedOfferDao: ExtractedOfferDao?
        get() = extractedOfferDao ?: database?.extractedOfferDao()
    private val resolvedReminderScheduleDao: ReminderScheduleDao?
        get() = reminderScheduleDao ?: database?.reminderScheduleDao()
    private val fallbackUnknownSenderQuarantineMode = MutableStateFlow(UnknownSenderQuarantineMode.OFF)
    private val fallbackSyncSystemBlocklistEnabled = MutableStateFlow(false)
    private val systemSyncIssueVersion = AtomicLong(0L)
    private val lastSystemSyncIssue = MutableStateFlow<SystemSyncIssueEvent?>(null)
    private val fallbackReport1909History = MutableStateFlow<List<Trai1909ReportItem>>(emptyList())
    private val senderAddressNormalizer = SenderAddressNormalizer()
    private val restoredOverrideVersion = MutableStateFlow(0L)

    @Volatile
    private var latestPreviewSnapshot: DraftRulePreviewSnapshot? = null
    private val trustedSenderStore =
        when {
            appMetadataDao != null && trustedSenderDao != null ->
                TrustedSenderAllowlistStore(appMetadataDao = appMetadataDao, trustedSenderDao = trustedSenderDao)

            appMetadataDao != null -> TrustedSenderAllowlistStore(appMetadataDao)
            else -> TrustedSenderAllowlistStore()
        }

    @Inject
    constructor(
        blockRuleDao: BlockRuleDao,
        passbookDao: PassbookDao,
        singleMessageOverrideDao: SingleMessageOverrideDao,
        blockRuleMatcher: BlockRuleMatcher,
        appMetadataDao: AppMetadataDao,
        vaultTrashDao: VaultTrashDao,
        vaultTrashStateMachine: VaultTrashStateMachine,
        contactsResolver: ContactsResolver,
        trustedSenderDao: TrustedSenderDao,
        telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
        database: PrivateSmsDatabase,
        activeSimProvider: ActiveSimProvider,
        systemBlockedNumbersProvider: SystemBlockedNumbersProvider,
        systemBlocklistSyncCoordinator: SystemBlocklistSyncCoordinator,
        scheduleCoordinator: Lazy<DirectBootScheduleCoordinator>,
        vaultAuthSessionManager: VaultAuthSessionManager,
        vaultMembershipResolver: VaultMembershipResolver,
    ) : this(
        blockRuleDao = blockRuleDao,
        passbookDao = passbookDao,
        singleMessageOverrideDao = singleMessageOverrideDao,
        blockRuleMatcher = blockRuleMatcher,
        appMetadataDao = appMetadataDao,
        vaultTrashDao = vaultTrashDao,
        vaultTrashStateMachine = vaultTrashStateMachine,
        contactsResolver = contactsResolver,
        scanConfig = QuarantinedScanConfig(),
        trustedSenderDao = trustedSenderDao,
        reconcileProviderUri = { uri ->
            telephonySyncReconciler.get().reconcileWithProvider(
                triggeredUri = uri,
                includeHiddenCounts = false,
            )
        },
        database = database,
        activeSimProvider = activeSimProvider,
        systemBlockedNumbersProvider = systemBlockedNumbersProvider,
        systemBlocklistSyncCoordinator = systemBlocklistSyncCoordinator,
        extractedOfferDao = database.extractedOfferDao(),
        reminderScheduleDao = database.reminderScheduleDao(),
        purgeRemindersForSourceMessageIds = { sourceMessageIds, nowEpochMillis ->
            scheduleCoordinator.get().purgeRemindersForSourceMessageIds(
                sourceMessageIds = sourceMessageIds,
                nowEpochMillis = nowEpochMillis,
            )
        },
        purgeRemindersForNormalizedSenderKeys = { normalizedSenderKeys, nowEpochMillis ->
            scheduleCoordinator.get().purgeRemindersForNormalizedSenderKeys(
                normalizedSenderKeys = normalizedSenderKeys,
                nowEpochMillis = nowEpochMillis,
            )
        },
        vaultAuthSessionManager = vaultAuthSessionManager,
        vaultMembershipResolver = vaultMembershipResolver,
    )

    constructor(
        blockRuleDao: BlockRuleDao,
        passbookDao: PassbookDao,
        singleMessageOverrideDao: SingleMessageOverrideDao,
        blockRuleMatcher: BlockRuleMatcher,
        appMetadataDao: AppMetadataDao,
        vaultTrashDao: VaultTrashDao,
        vaultTrashStateMachine: VaultTrashStateMachine,
        contactsResolver: ContactsResolver,
        trustedSenderDao: TrustedSenderDao,
        telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
        database: PrivateSmsDatabase,
        activeSimProvider: ActiveSimProvider,
        systemBlockedNumbersProvider: SystemBlockedNumbersProvider,
        systemBlocklistSyncCoordinator: SystemBlocklistSyncCoordinator,
    ) : this(
        blockRuleDao = blockRuleDao,
        passbookDao = passbookDao,
        singleMessageOverrideDao = singleMessageOverrideDao,
        blockRuleMatcher = blockRuleMatcher,
        appMetadataDao = appMetadataDao,
        vaultTrashDao = vaultTrashDao,
        vaultTrashStateMachine = vaultTrashStateMachine,
        contactsResolver = contactsResolver,
        scanConfig = QuarantinedScanConfig(),
        trustedSenderDao = trustedSenderDao,
        reconcileProviderUri = { uri ->
            telephonySyncReconciler.get().reconcileWithProvider(
                triggeredUri = uri,
                includeHiddenCounts = false,
            )
        },
        database = database,
        activeSimProvider = activeSimProvider,
        systemBlockedNumbersProvider = systemBlockedNumbersProvider,
        systemBlocklistSyncCoordinator = systemBlocklistSyncCoordinator,
        extractedOfferDao = database.extractedOfferDao(),
        reminderScheduleDao = database.reminderScheduleDao(),
    )

    fun resolveSubscriptionIdForSimSlot(simSlot: Int): Int {
        if (simSlot <= 0) return SubscriptionManager.INVALID_SUBSCRIPTION_ID
        if (!activeSimProvider.hasReadPhoneStatePermission()) {
            return SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
        val matched =
            activeSimProvider
                .getActiveSims()
                .firstOrNull { it.slotNumber == simSlot }
                ?.subscriptionId
        return if (matched != null && matched >= 0) {
            matched
        } else {
            SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
    }

    constructor(
        blockRuleDao: BlockRuleDao,
        passbookDao: PassbookDao,
        singleMessageOverrideDao: SingleMessageOverrideDao,
        blockRuleMatcher: BlockRuleMatcher,
        appMetadataDao: AppMetadataDao,
    ) : this(
        blockRuleDao = blockRuleDao,
        passbookDao = passbookDao,
        singleMessageOverrideDao = singleMessageOverrideDao,
        blockRuleMatcher = blockRuleMatcher,
        appMetadataDao = appMetadataDao,
        vaultTrashDao = null,
        vaultTrashStateMachine = null,
        contactsResolver = EmptyContactsResolver,
        scanConfig = QuarantinedScanConfig(),
    )

    constructor(
        blockRuleDao: BlockRuleDao,
        passbookDao: PassbookDao,
        singleMessageOverrideDao: SingleMessageOverrideDao,
        blockRuleMatcher: BlockRuleMatcher,
    ) : this(
        blockRuleDao = blockRuleDao,
        passbookDao = passbookDao,
        singleMessageOverrideDao = singleMessageOverrideDao,
        blockRuleMatcher = blockRuleMatcher,
        appMetadataDao = null,
        vaultTrashDao = null,
        vaultTrashStateMachine = null,
        contactsResolver = EmptyContactsResolver,
        scanConfig = QuarantinedScanConfig(),
    )

    constructor(
        blockRuleDao: BlockRuleDao,
    ) : this(
        blockRuleDao = blockRuleDao,
        passbookDao = null,
        singleMessageOverrideDao = null,
        blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
        appMetadataDao = null,
        vaultTrashDao = null,
        vaultTrashStateMachine = null,
        contactsResolver = EmptyContactsResolver,
        scanConfig = QuarantinedScanConfig(),
    )

    fun hasContactsPermission(): Boolean = contactsResolver.hasReadContactsPermission()

    fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = contactsResolver.resolveContactFromPickedUri(contactUri)

    fun notifyContactsPermissionChanged() {
        restoredOverrideVersion.value = restoredOverrideVersion.value + 1L
    }

    private val isVaultIsolationConfigured: Boolean
        get() = vaultAuthSessionManager != null || vaultMembershipResolver != null

    @Suppress("TooGenericExceptionCaught")
    private suspend fun resolveVaultVisibility(): BlockingVaultVisibility {
        if (!isVaultIsolationConfigured) return BlockingVaultVisibility.Unrestricted
        if (vaultAuthSessionManager?.isUnlocked?.value == true) {
            return BlockingVaultVisibility.Unrestricted
        }
        val resolver = vaultMembershipResolver ?: return BlockingVaultVisibility.FailClosed
        return try {
            BlockingVaultVisibility.Filtered(resolver.loadSnapshot())
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            BlockingVaultVisibility.FailClosed
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeVaultVisibility(): Flow<BlockingVaultVisibility> {
        if (!isVaultIsolationConfigured) {
            return flowOf(BlockingVaultVisibility.Unrestricted)
        }
        val unlockedFlow = vaultAuthSessionManager?.isUnlocked ?: flowOf(false)
        return unlockedFlow
            .distinctUntilChanged()
            .flatMapLatest { unlocked ->
                if (unlocked) {
                    flowOf(BlockingVaultVisibility.Unrestricted)
                } else {
                    val resolver = vaultMembershipResolver
                    if (resolver == null) {
                        flowOf(BlockingVaultVisibility.FailClosed)
                    } else {
                        flow {
                            emitAll(
                                resolver
                                    .observeSnapshot()
                                    .map<VaultMembershipSnapshot, BlockingVaultVisibility> { snapshot ->
                                        BlockingVaultVisibility.Filtered(snapshot)
                                    },
                            )
                        }.catch { error ->
                            if (error is CancellationException) throw error
                            emit(BlockingVaultVisibility.FailClosed)
                        }
                    }
                }
            }.distinctUntilChanged()
    }

    fun observeTrustedSenders(): Flow<List<String>> {
        val rawSenders = trustedSenderStore.observeTrustedSenders()
        if (!isVaultIsolationConfigured) return rawSenders
        return combine(
            rawSenders,
            observeVaultVisibility(),
        ) { senders, visibility ->
            BlockingVaultPolicy.filterVisibleTrustedSenders(senders, visibility)
        }.distinctUntilChanged()
    }

    fun observeReport1909History(): Flow<List<Trai1909ReportItem>> {
        val rawHistory =
            resolvedTrai1909ReportDao
                ?.observeAll()
                ?.map { entities -> entities.map(Trai1909ReportEntity::toDomain) }
                ?: fallbackReport1909History.asStateFlow()
        if (!isVaultIsolationConfigured) return rawHistory
        return combine(
            rawHistory,
            observeVaultVisibility(),
        ) { items, visibility ->
            items.filter { item ->
                BlockingVaultPolicy.isTrai1909ReportVisible(item, visibility)
            }
        }.distinctUntilChanged()
    }

    suspend fun recordReport1909Attempt(
        senderAddress: String,
        complaintExcerpt: String,
        dispatchedPayload: String,
        result: Report1909DispatchResult,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Trai1909ReportItem {
        val cleanSender = senderAddress.trim()
        val normalizedSender = senderAddressNormalizer.normalize(cleanSender)
        val visibility = resolveVaultVisibility()
        if (!BlockingVaultPolicy.isTrai1909ReportVisible(cleanSender, normalizedSender, visibility)) {
            throw IllegalStateException("Cannot record 1909 report while Private Vault is locked.")
        }
        val cleanExcerpt = complaintExcerpt.trim()
        val status =
            when (result) {
                Report1909DispatchResult.Queued -> Trai1909ReportStatus.QUEUED
                is Report1909DispatchResult.Failed -> Trai1909ReportStatus.FAILED
            }
        val failureReason = (result as? Report1909DispatchResult.Failed)?.reason?.trim()?.ifEmpty { null }
        val entity =
            Trai1909ReportEntity(
                reportId = UUID.randomUUID().toString(),
                senderAddress = cleanSender,
                normalizedSender = normalizedSender,
                complaintExcerpt = cleanExcerpt,
                dispatchedPayload = dispatchedPayload,
                status = status.name,
                failureReason = failureReason,
                carrierReferenceId = null,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
                acknowledgedAtEpochMillis = null,
            )
        val dao = resolvedTrai1909ReportDao
        val item = entity.toDomain()
        if (dao != null) {
            dao.upsert(entity)
        } else {
            fallbackReport1909History.value =
                (listOf(item) + fallbackReport1909History.value)
                    .sortedWith(compareByDescending<Trai1909ReportItem> { it.createdAtEpochMillis }.thenByDescending { it.reportId })
        }
        return item
    }

    /**
     * Removes only the local `trai_1909_reports` ledger row. Never touches provider-backed SMS rows.
     */
    suspend fun deleteReport1909Entry(reportId: String): Boolean {
        val visibility = resolveVaultVisibility()
        if (visibility == BlockingVaultVisibility.FailClosed) return false
        val dao = resolvedTrai1909ReportDao
        return if (dao != null) {
            if (visibility != BlockingVaultVisibility.Unrestricted) {
                val target = dao.getById(reportId) ?: return false
                if (!BlockingVaultPolicy.isTrai1909ReportVisible(target, visibility)) {
                    return false
                }
            }
            dao.deleteById(reportId) > 0
        } else {
            val previous = fallbackReport1909History.value
            val target = previous.firstOrNull { it.reportId == reportId } ?: return false
            if (!BlockingVaultPolicy.isTrai1909ReportVisible(target, visibility)) {
                return false
            }
            val updated = previous.filterNot { it.reportId == reportId }
            fallbackReport1909History.value = updated
            updated.size < previous.size
        }
    }

    suspend fun getTrustedSenders(): List<String> {
        val visibility = resolveVaultVisibility()
        if (visibility == BlockingVaultVisibility.FailClosed) return emptyList()
        return BlockingVaultPolicy.filterVisibleTrustedSenders(
            senders = trustedSenderStore.getTrustedSenders(),
            visibility = visibility,
        )
    }

    suspend fun addTrustedSender(
        rawSender: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): TrustedSenderMutationResult {
        val normalizedDisplay = TrustedSenderMatcher.normalizeForStorage(rawSender)
        if (normalizedDisplay.isEmpty()) {
            return TrustedSenderMutationResult.Invalid
        }
        val visibility = resolveVaultVisibility()
        if (!BlockingVaultPolicy.isTrustedSenderDisplayVisible(normalizedDisplay, visibility)) {
            return TrustedSenderMutationResult.StorageError()
        }
        return trustedSenderStore.addTrustedSender(rawSender, nowEpochMillis).also { result ->
            if (result is TrustedSenderMutationResult.Success) {
                latestPreviewSnapshot = null
            }
        }
    }

    suspend fun removeTrustedSender(
        rawSender: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): TrustedSenderMutationResult {
        val visibility = resolveVaultVisibility()
        if (!BlockingVaultPolicy.isTrustedSenderDisplayVisible(rawSender, visibility)) {
            return TrustedSenderMutationResult.NotFound
        }
        return trustedSenderStore.removeTrustedSender(rawSender, nowEpochMillis).also { result ->
            if (result is TrustedSenderMutationResult.Success) {
                latestPreviewSnapshot = null
                purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis)
            }
        }
    }

    fun observeUnknownSenderQuarantineMode(): Flow<UnknownSenderQuarantineMode> =
        appMetadataDao
            ?.observeByKey(KEY_QUARANTINE_UNKNOWN_SENDERS)
            ?.map { entity -> UnknownSenderQuarantineMode.fromMetadataValue(entity?.metadataValue) }
            ?.distinctUntilChanged()
            ?: fallbackUnknownSenderQuarantineMode.asStateFlow()

    suspend fun setUnknownSenderQuarantineMode(
        mode: UnknownSenderQuarantineMode,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val dao = appMetadataDao
        if (dao != null) {
            dao.upsertValue(
                key = KEY_QUARANTINE_UNKNOWN_SENDERS,
                value = mode.toMetadataValue(),
                nowMillis = nowEpochMillis,
            )
        }
        fallbackUnknownSenderQuarantineMode.value = mode
    }

    fun observeSystemBlocklistSyncEnabled(): Flow<Boolean> =
        systemBlocklistSyncCoordinator.observeSyncEnabled(
            fallback = fallbackSyncSystemBlocklistEnabled.asStateFlow(),
        )

    suspend fun isSystemBlocklistSyncEnabled(): Boolean =
        systemBlocklistSyncCoordinator.isSyncEnabled(
            fallbackValue = fallbackSyncSystemBlocklistEnabled.value,
        )

    suspend fun setSystemBlocklistSyncEnabled(
        enabled: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        systemBlocklistSyncCoordinator.setSyncEnabled(
            enabled = enabled,
            nowEpochMillis = nowEpochMillis,
        )
        fallbackSyncSystemBlocklistEnabled.value = enabled
        if (!enabled) {
            lastSystemSyncIssue.value = null
        }
    }

    fun isSystemBlocklistAvailable(): Boolean = systemBlocklistSyncCoordinator.isAvailable()

    fun systemBlocklistUnavailableReason(): SystemBlocklistUnavailableReason? = systemBlocklistSyncCoordinator.unavailableReason()

    fun observeLastSystemSyncIssue(): StateFlow<SystemSyncIssueEvent?> = lastSystemSyncIssue.asStateFlow()

    private fun recordSystemSyncIssue(reason: SystemBlocklistUnavailableReason) {
        lastSystemSyncIssue.value =
            SystemSyncIssueEvent(
                version = systemSyncIssueVersion.incrementAndGet(),
                reason = reason,
            )
    }

    suspend fun querySystemBlockedNumbers(): SystemBlocklistReadResult =
        systemBlocklistSyncCoordinator.queryBlockedNumbers().also { result ->
            if (result is SystemBlocklistReadResult.Unavailable) {
                recordSystemSyncIssue(result.reason)
            } else {
                lastSystemSyncIssue.value = null
            }
        }

    suspend fun countImportableSystemBlockedNumbers(): Pair<Boolean, Int> {
        val readResult = systemBlocklistSyncCoordinator.queryBlockedNumbers()
        if (readResult !is SystemBlocklistReadResult.Success) {
            return false to 0
        }
        val visibility = resolveVaultVisibility()
        if (visibility == BlockingVaultVisibility.FailClosed) {
            return true to 0
        }
        val visibleEntries =
            readResult.entries.filter { entry ->
                BlockingVaultPolicy.isSystemBlockedNumberEntryVisible(entry, visibility)
            }
        val trustedSenders =
            BlockingVaultPolicy.filterVisibleTrustedSenders(
                senders = trustedSenderStore.getTrustedSenders(),
                visibility = visibility,
            )
        val compiledTrustedSenders = TrustedSenderMatcher.compile(trustedSenders)
        val trustedDedupKeys = buildTrustedSenderDedupKeys(trustedSenders)
        val nonTrustedEntries =
            visibleEntries.filterNot { entry ->
                isSystemEntryTrusted(entry, compiledTrustedSenders, trustedDedupKeys)
            }
        val existingDedupKeys = loadExistingSenderDedupKeys(visibility)
        val (newCandidates, _, _) =
            SystemBlocklistSyncHelper.filterNewImportCandidates(
                entries = nonTrustedEntries,
                existingSenderDedupKeys = existingDedupKeys,
            )
        return true to newCandidates.size
    }

    suspend fun reconcileSystemBlockedNumbers(nowEpochMillis: Long = System.currentTimeMillis()): SystemBlocklistReconcileResult {
        val readResult = systemBlocklistSyncCoordinator.queryBlockedNumbers()
        if (readResult is SystemBlocklistReadResult.Unavailable) {
            return SystemBlocklistReconcileResult.Unavailable(readResult.reason)
        }
        val visibility = resolveVaultVisibility()
        if (visibility == BlockingVaultVisibility.FailClosed) {
            return SystemBlocklistReconcileResult.Success(
                importedCount = 0,
                duplicateCount = 0,
                skippedInvalidCount = 0,
            )
        }
        val visibleEntries =
            (readResult as SystemBlocklistReadResult.Success).entries.filter { entry ->
                BlockingVaultPolicy.isSystemBlockedNumberEntryVisible(entry, visibility)
            }
        return reconcileVisibleSystemBlockedNumbers(
            visibleEntries = visibleEntries,
            visibility = visibility,
            nowEpochMillis = nowEpochMillis,
        )
    }

    private suspend fun reconcileVisibleSystemBlockedNumbers(
        visibleEntries: List<SystemBlockedNumberEntry>,
        visibility: BlockingVaultVisibility,
        nowEpochMillis: Long,
    ): SystemBlocklistReconcileResult.Success {
        val trustedSenders =
            BlockingVaultPolicy.filterVisibleTrustedSenders(
                senders = trustedSenderStore.getTrustedSenders(),
                visibility = visibility,
            )
        val compiledTrustedSenders = TrustedSenderMatcher.compile(trustedSenders)
        val trustedDedupKeys = buildTrustedSenderDedupKeys(trustedSenders)
        val (trustedEntries, nonTrustedEntries) =
            visibleEntries.partition { entry ->
                isSystemEntryTrusted(entry, compiledTrustedSenders, trustedDedupKeys)
            }
        val existingSenders = loadVisibleSenderRules(visibility)
        val (newCandidates, duplicateCount, skippedInvalidCount) =
            SystemBlocklistSyncHelper.filterNewImportCandidates(
                entries = nonTrustedEntries,
                existingSenderDedupKeys = buildSenderDedupKeys(existingSenders),
            )
        if (newCandidates.isNotEmpty()) {
            persistPulledSystemBlockRules(newCandidates, nowEpochMillis)
            latestPreviewSnapshot = null
        }
        val trustedUnblockOutcome = unblockLingeringTrustedSystemEntries(trustedEntries)
        val localEnabledNumericPatterns =
            existingSenders
                .filter { rule ->
                    rule.isEnabled &&
                        rule.isNumericSenderRule() &&
                        !isRuleTrusted(rule, compiledTrustedSenders, trustedDedupKeys)
                }.map { it.pattern }
        val numbersToPush =
            SystemBlocklistSyncCoordinator.filterMissingLocalNumbersToPush(
                enabledLocalNumericPatterns = localEnabledNumericPatterns,
                systemEntries = nonTrustedEntries,
            )
        val (pushedCount, pushFailedCount, pushFailureReason) =
            pushMissingLocalNumericRules(numbersToPush, nonTrustedEntries)
        if (pushFailedCount == 0) {
            val trustedFailure = trustedUnblockOutcome.firstFailureReason
            if (trustedFailure != null) {
                recordSystemSyncIssue(trustedFailure)
            } else {
                lastSystemSyncIssue.value = null
            }
        }
        return SystemBlocklistReconcileResult.Success(
            importedCount = newCandidates.size,
            duplicateCount = duplicateCount,
            skippedInvalidCount = skippedInvalidCount,
            pushedCount = pushedCount,
            pushFailedCount = pushFailedCount,
            pushFailureReason = pushFailureReason,
        )
    }

    private suspend fun pushMissingLocalNumericRules(
        numbersToPush: List<String>,
        existingSnapshot: List<SystemBlockedNumberEntry>,
    ): Triple<Int, Int, SystemBlocklistUnavailableReason?> {
        if (numbersToPush.isEmpty()) {
            return Triple(0, 0, null)
        }
        val batchResult =
            systemBlocklistSyncCoordinator.blockNumbersDirect(
                numbers = numbersToPush,
                existingSnapshot = existingSnapshot,
            )
        return Triple(
            batchResult.appliedCount,
            batchResult.failedCount,
            batchResult.firstFailureReason,
        )
    }

    private suspend fun unblockLingeringTrustedSystemEntries(
        trustedEntries: List<SystemBlockedNumberEntry>,
    ): SystemBlocklistMirrorOutcome =
        if (trustedEntries.isEmpty()) {
            SystemBlocklistMirrorOutcome(
                attemptedAnyWrite = false,
                firstFailureReason = null,
            )
        } else {
            val numbersToUnblock =
                trustedEntries.mapNotNull { SystemBlocklistSyncCoordinator.selectPreferredNumericNumber(it) }
            systemBlocklistSyncCoordinator.mirrorChangesIfEnabled(
                numbersToUnblock = numbersToUnblock,
                syncEnabledOverride = true,
            )
        }

    private suspend fun persistPulledSystemBlockRules(
        newCandidates: List<ImportedBlockRuleCandidate>,
        nowEpochMillis: Long,
    ) {
        val entities =
            newCandidates.map { candidate ->
                BlockRuleEntity(
                    ruleId = UUID.randomUUID().toString(),
                    ruleType = BlockingRuleKind.SENDER.storageType,
                    pattern = candidate.displayPattern,
                    normalizedPattern = candidate.normalizedPattern,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                    isEnabled = true,
                )
            }
        val db = database
        if (db != null) {
            db.withTransaction { blockRuleDao.upsertRules(entities) }
        } else {
            blockRuleDao.upsertRules(entities)
        }
        if (entities.isNotEmpty()) {
            purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis)
        }
    }

    fun observeRules(): Flow<List<BlockRuleItem>> {
        val rawRules = blockRuleDao.observeAllRules()
        if (!isVaultIsolationConfigured) {
            return rawRules
                .map { entities -> entities.mapNotNull { entity -> entity.toDomainOrNull() } }
                .flowOn(scanConfig.computeDispatcher)
        }
        return combine(
            rawRules,
            observeVaultVisibility(),
        ) { entities, visibility ->
            entities
                .filter { entity -> BlockingVaultPolicy.isBlockRuleEntityVisible(entity, visibility) }
                .mapNotNull { entity -> entity.toDomainOrNull() }
        }.flowOn(scanConfig.computeDispatcher)
    }

    fun observeQuarantinedMessages(): Flow<List<QuarantinedMessageItem>> {
        val messageDao = passbookDao ?: return flowOf(emptyList())
        return flow {
            val matchCache =
                QuarantinedRuleMatchCache(
                    maxMessagesToScan = scanConfig.maxMessagesToScan,
                    maxQuarantinedResults = scanConfig.maxQuarantinedResults,
                )
            var cachedTrustedSendersSource: List<String>? = null
            var compiledTrustedSenders = CompiledTrustedSenders.EMPTY
            try {
                emitAll(
                    combine(
                        messageDao
                            .observeRecentQuarantineCandidates(scanConfig.maxMessagesToScan)
                            .conflate()
                            .distinctUntilChanged(),
                        blockRuleDao.observeAllRules().conflate().distinctUntilChanged(),
                        observeUnknownSenderContext(),
                        observeTrustedSenders().conflate().distinctUntilChanged(),
                        restoredOverrideVersion,
                    ) { messages, rules, unknownSenderContext, trustedSenders, _ ->
                        if (trustedSenders != cachedTrustedSendersSource) {
                            cachedTrustedSendersSource = trustedSenders.toList()
                            compiledTrustedSenders = TrustedSenderMatcher.compile(trustedSenders)
                        }
                        evaluateQuarantineEmission(
                            matchCache = matchCache,
                            messages = messages,
                            rules = rules,
                            unknownSenderContext = unknownSenderContext,
                            compiledTrustedSenders = compiledTrustedSenders,
                        )
                    }.distinctUntilChanged(),
                )
            } finally {
                latestPreviewSnapshot = null
            }
        }.flowOn(scanConfig.computeDispatcher)
    }

    private suspend fun evaluateQuarantineEmission(
        matchCache: QuarantinedRuleMatchCache,
        messages: List<QuarantineCandidateMessageProjection>,
        rules: List<BlockRuleEntity>,
        unknownSenderContext: Pair<UnknownSenderQuarantineMode, Set<String>>,
        compiledTrustedSenders: CompiledTrustedSenders,
    ): List<QuarantinedMessageItem> {
        val (quarantineMode, normalizedOutboundSenders) = unknownSenderContext
        val hasBodyRules = hasEnabledBodyRules(rules)
        val resolvedBodyContactStatus =
            if (hasBodyRules) {
                resolveSavedContactStatusForCandidatesOrNull(messages)
            } else {
                null
            }
        latestPreviewSnapshot =
            DraftRulePreviewSnapshot(
                candidates = messages,
                compiledTrustedSenders = compiledTrustedSenders,
                savedContactStatusBySender = resolvedBodyContactStatus,
            )
        val isUnknownSenderMessage =
            buildUnknownSenderPredicate(
                quarantineMode = quarantineMode,
                messages = messages,
                normalizedOutboundSenders = normalizedOutboundSenders,
                preResolvedSavedContactStatus =
                    if (hasBodyRules) {
                        PreResolvedContactStatus.Resolved(resolvedBodyContactStatus)
                    } else {
                        PreResolvedContactStatus.NotAttempted
                    },
            )
        val matched =
            matchCache.evaluateCandidates(
                messages = messages,
                rules = rules,
                matcher = blockRuleMatcher,
                isUnknownSenderMessage = isUnknownSenderMessage,
                savedContactStatusBySender = resolvedBodyContactStatus.orEmpty(),
            )
        scanConfig.onCandidatesEvaluated()
        if (matched.isEmpty()) return emptyList()
        val restoredIds = loadRestoredOverrideMessageIds(matched.map { it.smsId })
        return matched.filterNot { item ->
            item.smsId in restoredIds ||
                compiledTrustedSenders.isTrusted(item.senderAddress)
        }
    }

    private sealed interface PreResolvedContactStatus {
        data object NotAttempted : PreResolvedContactStatus

        data class Resolved(
            val statusBySender: Map<String, Boolean>?,
        ) : PreResolvedContactStatus
    }

    private fun hasEnabledBodyRules(rules: List<BlockRuleEntity>): Boolean =
        rules.any { rule ->
            rule.isEnabled &&
                (
                    rule.ruleType == BlockRuleType.KEYWORD.name ||
                        rule.ruleType == BlockingRuleKind.REGEX.storageType
                )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeUnknownSenderContext(): Flow<Pair<UnknownSenderQuarantineMode, Set<String>>> =
        observeUnknownSenderQuarantineMode()
            .distinctUntilChanged()
            .flatMapLatest { mode ->
                if (!mode.isEnabled) {
                    flowOf(mode to emptySet())
                } else {
                    observeOutboundParticipatedSenders()
                        .conflate()
                        .map { outboundSenders ->
                            outboundSenders
                                .asSequence()
                                .map { SenderAddressNormalizer.DEFAULT.normalize(it) }
                                .filter { it.isNotBlank() }
                                .toSet()
                        }.distinctUntilChanged()
                        .map { normalizedSenders -> mode to normalizedSenders }
                }
            }

    private fun observeOutboundParticipatedSenders(): Flow<List<String>> =
        resolvedInboxThreadSummaryDao
            ?.observeOutboundParticipatedSenderAddresses()
            ?: flowOf(emptyList())

    private fun buildUnknownSenderPredicate(
        quarantineMode: UnknownSenderQuarantineMode,
        messages: List<QuarantineCandidateMessageProjection>,
        normalizedOutboundSenders: Set<String> = emptySet(),
        preResolvedSavedContactStatus: PreResolvedContactStatus = PreResolvedContactStatus.NotAttempted,
    ): (String, String) -> Boolean {
        val hasContactsPermission = contactsResolver.hasReadContactsPermission()
        if (!quarantineMode.isEnabled || !hasContactsPermission) {
            return { _, _ -> false }
        }
        val savedStatusBySender =
            when (preResolvedSavedContactStatus) {
                is PreResolvedContactStatus.Resolved ->
                    preResolvedSavedContactStatus.statusBySender ?: return { _, _ -> false }

                PreResolvedContactStatus.NotAttempted -> {
                    val phoneSenders =
                        collectUnknownSenderPhoneCandidates(
                            quarantineMode = quarantineMode,
                            messages = messages,
                            normalizedOutboundSenders = normalizedOutboundSenders,
                            hasContactsPermission = hasContactsPermission,
                        )
                    if (phoneSenders.isEmpty()) {
                        return { _, _ -> false }
                    }
                    runCatching { contactsResolver.resolveSavedContactStatus(phoneSenders) }
                        .getOrNull()
                        ?: return { _, _ -> false }
                }
            }
        return { sender, body ->
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(sender)
            val hasOutboundParticipation =
                normalized.isNotBlank() && normalized in normalizedOutboundSenders
            UnknownSenderQuarantinePolicy.shouldQuarantine(
                UnknownSenderQuarantineInput(
                    senderAddress = sender,
                    quarantineMode = quarantineMode,
                    messageBody = body,
                    hasReadContactsPermission = hasContactsPermission,
                    hasOutboundParticipation = hasOutboundParticipation,
                    isSavedContact = savedStatusBySender[sender] != false,
                ),
            )
        }
    }

    private fun collectUnknownSenderPhoneCandidates(
        quarantineMode: UnknownSenderQuarantineMode,
        messages: List<QuarantineCandidateMessageProjection>,
        normalizedOutboundSenders: Set<String>,
        hasContactsPermission: Boolean,
    ): List<String> =
        messages
            .asSequence()
            .take(scanConfig.maxMessagesToScan)
            .filter { message ->
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(message.senderAddress)
                UnknownSenderQuarantinePolicy.shouldQuarantine(
                    UnknownSenderQuarantineInput(
                        senderAddress = message.senderAddress,
                        quarantineMode = quarantineMode,
                        messageBody = message.previewBody,
                        hasReadContactsPermission = hasContactsPermission,
                        hasOutboundParticipation = normalized.isNotBlank() && normalized in normalizedOutboundSenders,
                    ),
                )
            }.map { it.senderAddress }
            .distinct()
            .toList()

    private fun isQuarantinedItemVisible(
        item: QuarantinedMessageItem,
        visibility: BlockingVaultVisibility,
        resolvedMetasBySmsId: Map<String, MessageMetaEntity>,
    ): Boolean {
        if (visibility == BlockingVaultVisibility.Unrestricted) return true
        if (resolvedMetasBySmsId[item.smsId]?.storageState == MessageStorageState.VAULT_OWNED) {
            return false
        }
        return visibility.isAddressVisible(item.senderAddress)
    }

    private suspend fun filterVisibleQuarantinedItems(
        uniqueItems: List<QuarantinedMessageItem>,
        visibility: BlockingVaultVisibility,
    ): List<QuarantinedMessageItem> =
        when (visibility) {
            BlockingVaultVisibility.Unrestricted -> uniqueItems
            BlockingVaultVisibility.FailClosed -> emptyList()
            is BlockingVaultVisibility.Filtered -> {
                val resolvedMetas =
                    resolveVaultTrashMetasWithReconciliation(
                        smsIds = uniqueItems.map { it.smsId },
                        vaultTrashDao = vaultTrashDao,
                        reconcileProviderUri = null,
                    )
                uniqueItems.filter { isQuarantinedItemVisible(it, visibility, resolvedMetas) }
            }
        }

    suspend fun restoreQuarantinedMessage(
        item: QuarantinedMessageItem,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val visibility = resolveVaultVisibility()
        if (visibility != BlockingVaultVisibility.Unrestricted) {
            if (visibility == BlockingVaultVisibility.FailClosed) return
            val resolvedMetas =
                resolveVaultTrashMetasWithReconciliation(
                    smsIds = listOf(item.smsId),
                    vaultTrashDao = vaultTrashDao,
                    reconcileProviderUri = null,
                )
            if (!isQuarantinedItemVisible(item, visibility, resolvedMetas)) return
        }
        val reason = item.reason
        val deletedSenderRule =
            if (reason is QuarantineReason.BlockedRule && reason.ruleKind == BlockingRuleKind.SENDER) {
                blockRuleDao
                    .getRuleById(reason.ruleId)
                    ?.takeIf { BlockingVaultPolicy.isBlockRuleEntityVisible(it, visibility) }
            } else {
                null
            }
        val db = database
        val runWrites: suspend () -> Unit = {
            executeSingleRestoreWrites(
                singleMessageOverrideDao = singleMessageOverrideDao,
                classificationAuditDao = resolvedClassificationAuditDao,
                passbookDao = passbookDao,
                blockRuleDao = blockRuleDao,
                item = item,
                senderRuleIdToDelete = deletedSenderRule?.ruleId,
                nowEpochMillis = nowEpochMillis,
            )
        }
        if (db != null) db.withTransaction { runWrites() } else runWrites()
        restoredOverrideVersion.value = restoredOverrideVersion.value + 1L
        if (deletedSenderRule != null && deletedSenderRule.isEnabled && deletedSenderRule.isNumericSenderRule()) {
            mirrorSystemUnblockIfEnabled(deletedSenderRule.pattern)
        }
    }

    suspend fun restoreQuarantinedMessages(
        items: List<QuarantinedMessageItem>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): BatchRestoreResult {
        val uniqueItems = items.distinctBy { it.smsId }
        if (uniqueItems.isEmpty()) return BatchRestoreResult(restoredCount = 0, preservedBroadRuleKinds = emptySet())
        val visibility = resolveVaultVisibility()
        val visibleItems = filterVisibleQuarantinedItems(uniqueItems, visibility)
        if (visibleItems.isEmpty()) return BatchRestoreResult(restoredCount = 0, preservedBroadRuleKinds = emptySet())
        val overrides =
            visibleItems.map { item ->
                SingleMessageOverrideEntity(
                    messageId = item.smsId,
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = null,
                    updatedAtEpochMs = nowEpochMillis,
                )
            }
        val (senderRuleIdsToDelete, preservedBroadKinds) = collectRestoreRuleTargets(visibleItems)
        val visibleSenderRulesToDelete =
            if (senderRuleIdsToDelete.isEmpty()) {
                emptyList()
            } else {
                blockRuleDao
                    .getRulesByIds(senderRuleIdsToDelete)
                    .filter { BlockingVaultPolicy.isBlockRuleEntityVisible(it, visibility) }
            }
        val ruleIdsToDelete = visibleSenderRulesToDelete.map { it.ruleId }
        val deletedNumericSenderRules =
            visibleSenderRulesToDelete.filter { it.isEnabled && it.isNumericSenderRule() }
        val smsIds = visibleItems.map { it.smsId }
        runInTransactionIfAvailable {
            executeRestoreWrites(overrides, smsIds, ruleIdsToDelete, nowEpochMillis)
        }
        restoredOverrideVersion.value = restoredOverrideVersion.value + 1L
        mirrorSystemChangesIfEnabled(
            numbersToUnblock = deletedNumericSenderRules.map { it.pattern },
        )
        return BatchRestoreResult(
            restoredCount = visibleItems.size,
            preservedBroadRuleKinds = preservedBroadKinds,
        )
    }

    private fun collectRestoreRuleTargets(items: List<QuarantinedMessageItem>): Pair<List<String>, Set<BlockingRuleKind>> {
        val senderRuleIdsToDelete = LinkedHashSet<String>()
        val preservedBroadKinds = LinkedHashSet<BlockingRuleKind>()
        for (item in items) {
            val reason = item.reason
            if (reason is QuarantineReason.BlockedRule) {
                if (reason.ruleKind == BlockingRuleKind.SENDER) {
                    senderRuleIdsToDelete += reason.ruleId
                } else {
                    preservedBroadKinds += reason.ruleKind
                }
            }
        }
        return senderRuleIdsToDelete.toList() to preservedBroadKinds
    }

    private suspend fun executeRestoreWrites(
        overrides: List<SingleMessageOverrideEntity>,
        smsIds: List<String>,
        ruleIdsToDelete: List<String>,
        nowEpochMillis: Long,
    ) {
        singleMessageOverrideDao?.upsertOverridesInTransaction(overrides)
        resolvedClassificationAuditDao?.let { persistRestoredAudits(it, smsIds, nowEpochMillis) }
        val existingMessages = passbookDao?.getSmsByIds(smsIds).orEmpty()
        if (existingMessages.isNotEmpty()) {
            val updatedMessages =
                existingMessages.map { existing ->
                    existing.copy(
                        category = SmsCategory.PERSONAL.name,
                        updatedAt = nowEpochMillis,
                    )
                }
            passbookDao?.upsertSmsMessages(updatedMessages)
        }
        if (ruleIdsToDelete.isNotEmpty()) {
            blockRuleDao.deleteRulesByIds(ruleIdsToDelete)
        }
    }

    private suspend fun loadRestoredOverrideMessageIds(candidateMessageIds: List<String>): Set<String> {
        if (candidateMessageIds.isEmpty()) return emptySet()
        val overrideDao = singleMessageOverrideDao ?: return emptySet()
        return overrideDao
            .getByMessageIdsChunked(candidateMessageIds)
            .asSequence()
            .filterNot { it.targetCategory.equals(SmsCategory.SPAM.name, ignoreCase = true) }
            .map { it.messageId }
            .toHashSet()
    }

    suspend fun deleteQuarantinedMessage(
        smsId: String,
        mode: QuarantineBatchDeleteMode = QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN,
    ): BatchDeleteResult = deleteQuarantinedMessages(smsIds = listOf(smsId), mode = mode)

    suspend fun deleteQuarantinedMessages(
        smsIds: List<String>,
        mode: QuarantineBatchDeleteMode = QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN,
    ): BatchDeleteResult {
        val uniqueIds = smsIds.distinct()
        if (uniqueIds.isEmpty()) {
            return BatchDeleteResult(
                affectedCount = 0,
                movedToRecycleBinCount = 0,
                orphanedCount = 0,
            )
        }
        val visibility = resolveVaultVisibility()
        val partition = partitionQuarantinedMetaIds(uniqueIds, visibility)
        return when (mode) {
            QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN ->
                moveQuarantinedMessagesToRecycleBin(partition)

            QuarantineBatchDeleteMode.DELETE_PERMANENTLY ->
                permanentlyDeleteQuarantinedMessages(partition)
        }
    }

    private data class QuarantinedMetaPartition(
        val allowedSmsIds: List<String>,
        val providerBackedMetaIds: List<Long>,
        val trashOwnedMetaIds: List<Long>,
        val vaultOwnedMetaIds: List<Long>,
        val orphanedCount: Int,
    ) {
        val trackedMetaCount: Int
            get() = providerBackedMetaIds.size + trashOwnedMetaIds.size + vaultOwnedMetaIds.size

        val hasTrackedMetas: Boolean
            get() = trackedMetaCount > 0
    }

    private suspend fun partitionQuarantinedMetaIds(
        uniqueIds: List<String>,
        visibility: BlockingVaultVisibility,
    ): QuarantinedMetaPartition {
        val resolvedMetasBySmsId =
            resolveVaultTrashMetasWithReconciliation(
                smsIds = uniqueIds,
                vaultTrashDao = vaultTrashDao,
                reconcileProviderUri = reconcileProviderUri,
            )
        val allowVaultOwned = visibility == BlockingVaultVisibility.Unrestricted
        val allowedSmsIds = ArrayList<String>(uniqueIds.size)
        val providerBackedMetaIds = LinkedHashSet<Long>()
        val trashOwnedMetaIds = LinkedHashSet<Long>()
        val vaultOwnedMetaIds = LinkedHashSet<Long>()
        var orphanedCount = 0
        for (smsId in uniqueIds) {
            val meta = resolvedMetasBySmsId[smsId]
            if (meta == null) {
                allowedSmsIds += smsId
                orphanedCount++
                continue
            }
            when (meta.storageState) {
                MessageStorageState.PROVIDER_BACKED -> {
                    allowedSmsIds += smsId
                    providerBackedMetaIds += meta.messageMetaId
                }

                MessageStorageState.TRASH_OWNED -> {
                    allowedSmsIds += smsId
                    trashOwnedMetaIds += meta.messageMetaId
                }

                MessageStorageState.VAULT_OWNED -> {
                    if (allowVaultOwned) {
                        allowedSmsIds += smsId
                        vaultOwnedMetaIds += meta.messageMetaId
                    }
                }
            }
        }
        return QuarantinedMetaPartition(
            allowedSmsIds = allowedSmsIds,
            providerBackedMetaIds = providerBackedMetaIds.toList(),
            trashOwnedMetaIds = trashOwnedMetaIds.toList(),
            vaultOwnedMetaIds = vaultOwnedMetaIds.toList(),
            orphanedCount = orphanedCount,
        )
    }

    private suspend fun moveQuarantinedMessagesToRecycleBin(partition: QuarantinedMetaPartition): BatchDeleteResult {
        val idsToMoveToTrash = partition.providerBackedMetaIds + partition.vaultOwnedMetaIds
        if (idsToMoveToTrash.isNotEmpty()) {
            val stateMachine =
                checkNotNull(vaultTrashStateMachine) {
                    "VaultTrashStateMachine is required to move quarantined messages to Recycle Bin."
                }
            stateMachine.moveToTrash(idsToMoveToTrash)
        }
        if (partition.allowedSmsIds.isNotEmpty()) {
            passbookDao?.deleteMessagesAndDerivedByIds(partition.allowedSmsIds)
        }
        val movedCount = idsToMoveToTrash.size + partition.trashOwnedMetaIds.size
        return BatchDeleteResult(
            affectedCount = partition.allowedSmsIds.size,
            movedToRecycleBinCount = movedCount,
            orphanedCount = partition.orphanedCount,
        )
    }

    private suspend fun permanentlyDeleteQuarantinedMessages(partition: QuarantinedMetaPartition): BatchDeleteResult {
        if (partition.hasTrackedMetas) {
            val stateMachine =
                checkNotNull(vaultTrashStateMachine) {
                    "VaultTrashStateMachine is required to permanently delete quarantined messages."
                }
            if (partition.providerBackedMetaIds.isNotEmpty()) {
                stateMachine.moveToTrash(partition.providerBackedMetaIds)
                stateMachine.emptyRecycleBin(partition.providerBackedMetaIds)
            }
            if (partition.trashOwnedMetaIds.isNotEmpty()) {
                stateMachine.emptyRecycleBin(partition.trashOwnedMetaIds)
            }
            if (partition.vaultOwnedMetaIds.isNotEmpty()) {
                stateMachine.purgeVaultMessagesPermanently(partition.vaultOwnedMetaIds)
            }
        }
        if (partition.allowedSmsIds.isNotEmpty()) {
            passbookDao?.deleteMessagesAndDerivedByIds(partition.allowedSmsIds)
        }
        return BatchDeleteResult(
            affectedCount = partition.allowedSmsIds.size,
            movedToRecycleBinCount = 0,
            orphanedCount = partition.orphanedCount,
        )
    }

    suspend fun addRule(
        type: BlockRuleType,
        rawPattern: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): BlockRuleItem =
        addRule(
            kind = BlockingRuleKind.fromBlockRuleType(type),
            rawPattern = rawPattern,
            nowEpochMillis = nowEpochMillis,
        )

    suspend fun addRule(
        kind: BlockingRuleKind,
        rawPattern: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): BlockRuleItem {
        val (displayPattern, normalized) = normalizeRuleForStorage(kind, rawPattern)
        val visibility = resolveVaultVisibility()
        if (!visibility.isBlockRuleVisible(kind, displayPattern, normalized)) {
            throw IllegalStateException("Cannot modify block rule while Private Vault is locked.")
        }
        val entity =
            runInTransactionIfAvailable {
                val existing =
                    blockRuleDao
                        .getRulesByTypeUnordered(kind.storageType)
                        .firstOrNull { it.normalizedPattern == normalized }
                if (existing != null && !BlockingVaultPolicy.isBlockRuleEntityVisible(existing, visibility)) {
                    throw IllegalStateException("Cannot modify block rule while Private Vault is locked.")
                }
                val upserted =
                    BlockRuleEntity(
                        ruleId = existing?.ruleId ?: UUID.randomUUID().toString(),
                        ruleType = kind.storageType,
                        pattern = displayPattern,
                        normalizedPattern = normalized,
                        createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowEpochMillis,
                        updatedAtEpochMillis = nowEpochMillis,
                        isEnabled = true,
                    )
                blockRuleDao.upsertRule(upserted)
                if (kind == BlockingRuleKind.SENDER) {
                    removeMatchingTrustedSendersInTransaction(
                        senderAddresses = listOf(displayPattern, normalized),
                        nowEpochMillis = nowEpochMillis,
                    )
                }
                upserted
            }
        latestPreviewSnapshot = null
        purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis)
        if (kind == BlockingRuleKind.SENDER && SystemBlocklistSyncCoordinator.isNumericSyncableSender(displayPattern)) {
            mirrorSystemBlockIfEnabled(displayPattern)
        }
        return BlockRuleItem(
            ruleId = entity.ruleId,
            type = kind.legacyType,
            pattern = entity.pattern,
            createdAtEpochMillis = entity.createdAtEpochMillis,
            kind = kind,
            isEnabled = entity.isEnabled,
        )
    }

    private suspend fun <T> runInTransactionIfAvailable(block: suspend () -> T): T {
        val db = database
        return if (db != null) {
            db.withTransaction { block() }
        } else {
            block()
        }
    }

    suspend fun blockQuarantinedSenders(
        senderAddresses: List<String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): BatchBlockSendersResult {
        val (uniqueSenders, skippedInvalidCount) = normalizeUniqueSenderAddresses(senderAddresses)
        val visibility = resolveVaultVisibility()
        val visibleSenders =
            uniqueSenders.filter { (normalized, displayPattern) ->
                visibility.isBlockRuleVisible(
                    kind = BlockingRuleKind.SENDER,
                    displayPattern = displayPattern,
                    normalizedPattern = normalized,
                )
            }
        if (visibleSenders.isEmpty()) {
            return BatchBlockSendersResult(
                blockedCount = 0,
                reEnabledCount = 0,
                alreadyBlockedCount = 0,
                skippedInvalidCount = skippedInvalidCount,
            )
        }
        val outcome =
            runInTransactionIfAvailable {
                upsertEnabledSenderRules(
                    uniqueSenders = visibleSenders,
                    skippedInvalidCount = skippedInvalidCount,
                    visibility = visibility,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        if (outcome.result.newlyActiveCount > 0 || outcome.result.removedTrustedSenders.isNotEmpty()) {
            latestPreviewSnapshot = null
            purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis)
            if (outcome.numericSenderPatternsToMirror.isNotEmpty()) {
                mirrorSystemChangesIfEnabled(numbersToBlock = outcome.numericSenderPatternsToMirror)
            }
        }
        return outcome.result
    }

    private fun normalizeUniqueSenderAddresses(senderAddresses: List<String>): Pair<Map<String, String>, Int> {
        val uniqueSenders = LinkedHashMap<String, String>()
        var skippedInvalidCount = 0
        for (rawAddress in senderAddresses) {
            val cleaned = rawAddress.trim()
            val normalized =
                if (cleaned.isEmpty()) {
                    ""
                } else {
                    BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, cleaned)
                }
            if (normalized.isBlank()) {
                skippedInvalidCount += 1
            } else {
                uniqueSenders.putIfAbsent(normalized, cleaned)
            }
        }
        return uniqueSenders to skippedInvalidCount
    }

    private data class UpsertEnabledSenderRulesOutcome(
        val result: BatchBlockSendersResult,
        val numericSenderPatternsToMirror: List<String>,
    )

    private suspend fun upsertEnabledSenderRules(
        uniqueSenders: Map<String, String>,
        skippedInvalidCount: Int,
        visibility: BlockingVaultVisibility,
        nowEpochMillis: Long,
    ): UpsertEnabledSenderRulesOutcome {
        val existingByNormalized =
            blockRuleDao
                .getRulesByTypeUnordered(BlockingRuleKind.SENDER.storageType)
                .associateBy { it.normalizedPattern }
        val entitiesToUpsert = mutableListOf<BlockRuleEntity>()
        val createdRuleIds = mutableListOf<String>()
        val reEnabledRuleIds = mutableListOf<String>()
        val numericSenderPatternsToMirror = mutableListOf<String>()
        var alreadyBlockedCount = 0
        for ((normalized, displayPattern) in uniqueSenders) {
            val existing = existingByNormalized[normalized]
            if (existing != null && !BlockingVaultPolicy.isBlockRuleEntityVisible(existing, visibility)) {
                continue
            }
            when {
                existing != null && existing.isEnabled -> alreadyBlockedCount += 1
                existing != null -> {
                    val updatedEntity =
                        existing.copy(
                            isEnabled = true,
                            updatedAtEpochMillis = nowEpochMillis,
                        )
                    entitiesToUpsert.add(updatedEntity)
                    reEnabledRuleIds.add(existing.ruleId)
                    if (updatedEntity.isNumericSenderRule()) {
                        numericSenderPatternsToMirror.add(updatedEntity.pattern)
                    }
                }

                else -> {
                    val newEntity = buildEnabledSenderRuleEntity(displayPattern, normalized, nowEpochMillis)
                    entitiesToUpsert.add(newEntity)
                    createdRuleIds.add(newEntity.ruleId)
                    if (newEntity.isNumericSenderRule()) {
                        numericSenderPatternsToMirror.add(newEntity.pattern)
                    }
                }
            }
        }
        persistSenderRuleEntities(entitiesToUpsert)
        val removedTrustedSenders =
            removeMatchingTrustedSendersInTransaction(
                senderAddresses = uniqueSenders.values,
                nowEpochMillis = nowEpochMillis,
            )
        return UpsertEnabledSenderRulesOutcome(
            result =
                BatchBlockSendersResult(
                    blockedCount = createdRuleIds.size,
                    reEnabledCount = reEnabledRuleIds.size,
                    alreadyBlockedCount = alreadyBlockedCount,
                    skippedInvalidCount = skippedInvalidCount,
                    createdRuleIds = createdRuleIds,
                    reEnabledRuleIds = reEnabledRuleIds,
                    removedTrustedSenders = removedTrustedSenders,
                ),
            numericSenderPatternsToMirror = numericSenderPatternsToMirror,
        )
    }

    private suspend fun removeMatchingTrustedSendersInTransaction(
        senderAddresses: Collection<String>,
        nowEpochMillis: Long,
    ): List<String> {
        val candidateKeys = buildTrustedMatchKeys(senderAddresses)
        if (candidateKeys.isEmpty()) return emptyList()
        return trustedSenderStore.removeTrustedSendersMatchingKeys(
            candidateKeys = candidateKeys,
            nowEpochMillis = nowEpochMillis,
        )
    }

    private fun buildTrustedMatchKeys(senderAddresses: Collection<String>): Set<String> {
        val keys = HashSet<String>(senderAddresses.size)
        for (address in senderAddresses) {
            val key = TrustedSenderMatcher.normalizeComparisonKey(address)
            if (key.isNotEmpty()) {
                keys.add(key)
            }
            val headerSuffix = TrustedSenderMatcher.extractHeaderSuffix(address)
            if (headerSuffix != null) {
                keys.add(headerSuffix)
            }
        }
        return keys
    }

    private fun buildEnabledSenderRuleEntity(
        displayPattern: String,
        normalized: String,
        nowEpochMillis: Long,
    ): BlockRuleEntity =
        BlockRuleEntity(
            ruleId = UUID.randomUUID().toString(),
            ruleType = BlockingRuleKind.SENDER.storageType,
            pattern = displayPattern,
            normalizedPattern = normalized,
            createdAtEpochMillis = nowEpochMillis,
            updatedAtEpochMillis = nowEpochMillis,
            isEnabled = true,
        )

    private suspend fun persistSenderRuleEntities(entitiesToUpsert: List<BlockRuleEntity>) {
        if (entitiesToUpsert.size == 1) {
            blockRuleDao.upsertRule(entitiesToUpsert.first())
        } else if (entitiesToUpsert.isNotEmpty()) {
            blockRuleDao.upsertRules(entitiesToUpsert)
        }
    }

    suspend fun rollbackBlockedSenders(
        createdRuleIds: List<String>,
        reEnabledRuleIds: List<String>,
        removedTrustedSenders: List<String> = emptyList(),
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): RollbackBlockedSendersResult {
        val uniqueCreatedIds = createdRuleIds.distinct()
        val uniqueReEnabledIds = reEnabledRuleIds.distinct().filterNot { it in uniqueCreatedIds }
        val uniqueRemovedTrustedSenders =
            removedTrustedSenders.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (uniqueCreatedIds.isEmpty() && uniqueReEnabledIds.isEmpty() && uniqueRemovedTrustedSenders.isEmpty()) {
            return RollbackBlockedSendersResult(0, 0, 0)
        }
        val visibility = resolveVaultVisibility()
        val visibleExistingRulesById = loadVisibleRulesById(uniqueCreatedIds + uniqueReEnabledIds, visibility)
        val visibleCreatedIds = uniqueCreatedIds.filter { it in visibleExistingRulesById }
        val visibleReEnabledIds = uniqueReEnabledIds.filter { it in visibleExistingRulesById }
        val visibleRemovedTrustedSenders =
            BlockingVaultPolicy.filterVisibleTrustedSenders(uniqueRemovedTrustedSenders, visibility)
        if (visibleCreatedIds.isEmpty() && visibleReEnabledIds.isEmpty() && visibleRemovedTrustedSenders.isEmpty()) {
            return RollbackBlockedSendersResult(0, 0, 0)
        }
        val rulesToUnblock =
            visibleExistingRulesById.values.filter { it.isEnabled && it.isNumericSenderRule() }
        val result =
            runInTransactionIfAvailable {
                rollbackSenderRulesInternal(
                    createdRuleIds = visibleCreatedIds,
                    reEnabledRuleIds = visibleReEnabledIds,
                    removedTrustedSenders = visibleRemovedTrustedSenders,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        if (result.hasAnyReverted) {
            latestPreviewSnapshot = null
            if (rulesToUnblock.isNotEmpty()) {
                mirrorSystemChangesIfEnabled(numbersToUnblock = rulesToUnblock.map { it.pattern })
            }
        }
        return result
    }

    private suspend fun loadVisibleRulesById(
        ruleIds: List<String>,
        visibility: BlockingVaultVisibility,
    ): Map<String, BlockRuleEntity> =
        if (ruleIds.isEmpty()) {
            emptyMap()
        } else {
            blockRuleDao
                .getRulesByIds(ruleIds)
                .filter { BlockingVaultPolicy.isBlockRuleEntityVisible(it, visibility) }
                .associateBy { it.ruleId }
        }

    private suspend fun rollbackSenderRulesInternal(
        createdRuleIds: List<String>,
        reEnabledRuleIds: List<String>,
        removedTrustedSenders: List<String>,
        nowEpochMillis: Long,
    ): RollbackBlockedSendersResult {
        val deletedCount =
            if (createdRuleIds.isNotEmpty()) {
                blockRuleDao.deleteRulesByIds(createdRuleIds)
            } else {
                0
            }
        val disabledCount =
            if (reEnabledRuleIds.isNotEmpty()) {
                blockRuleDao.updateRulesEnabled(
                    ruleIds = reEnabledRuleIds,
                    isEnabled = false,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            } else {
                0
            }
        val restoredTrustedCount = restoreTrustedSendersInTransaction(removedTrustedSenders, nowEpochMillis)
        return RollbackBlockedSendersResult(
            deletedRuleCount = deletedCount,
            disabledRuleCount = disabledCount,
            restoredTrustedSenderCount = restoredTrustedCount,
        )
    }

    private suspend fun restoreTrustedSendersInTransaction(
        removedTrustedSenders: List<String>,
        nowEpochMillis: Long,
    ): Int {
        var restoredCount = 0
        for (trustedSender in removedTrustedSenders) {
            when (val result = trustedSenderStore.addTrustedSender(trustedSender, nowEpochMillis)) {
                TrustedSenderMutationResult.Success -> restoredCount += 1
                is TrustedSenderMutationResult.StorageError ->
                    throw result.cause ?: IllegalStateException("Failed to restore trusted sender during rollback")
                TrustedSenderMutationResult.Duplicate,
                TrustedSenderMutationResult.Invalid,
                TrustedSenderMutationResult.NotFound,
                -> Unit
            }
        }
        return restoredCount
    }

    suspend fun setRuleEnabled(
        ruleId: String,
        enabled: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val visibility = resolveVaultVisibility()
        val (existing, updatedRows) =
            runInTransactionIfAvailable {
                val current = blockRuleDao.getRuleById(ruleId)
                if (current == null || !BlockingVaultPolicy.isBlockRuleEntityVisible(current, visibility)) {
                    return@runInTransactionIfAvailable null to 0
                }
                val rows =
                    blockRuleDao.updateRuleEnabled(
                        ruleId = ruleId,
                        isEnabled = enabled,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                val isEnabledSenderRule =
                    enabled && current.ruleType == BlockingRuleKind.SENDER.storageType
                if (rows > 0 && isEnabledSenderRule) {
                    removeMatchingTrustedSendersInTransaction(
                        senderAddresses = listOf(current.pattern, current.normalizedPattern),
                        nowEpochMillis = nowEpochMillis,
                    )
                }
                current to rows
            }
        if (updatedRows > 0) {
            latestPreviewSnapshot = null
            if (enabled) {
                purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis)
            }
            if (existing != null && existing.isNumericSenderRule()) {
                if (enabled) {
                    mirrorSystemBlockIfEnabled(existing.pattern)
                } else {
                    mirrorSystemUnblockIfEnabled(existing.pattern)
                }
            }
        }
        return updatedRows > 0
    }

    suspend fun updateRule(
        ruleId: String,
        kind: BlockingRuleKind,
        rawPattern: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): BlockRuleItem {
        val (displayPattern, normalized) = normalizeRuleForStorage(kind, rawPattern)
        val visibility = resolveVaultVisibility()
        if (!visibility.isBlockRuleVisible(kind, displayPattern, normalized)) {
            throw IllegalStateException("Cannot modify block rule while Private Vault is locked.")
        }
        val existing =
            runInTransactionIfAvailable {
                val current = blockRuleDao.getRuleById(ruleId)
                require(current != null && BlockingVaultPolicy.isBlockRuleEntityVisible(current, visibility)) {
                    "Block rule not found: $ruleId"
                }
                val duplicate =
                    blockRuleDao
                        .getRulesByTypeUnordered(kind.storageType)
                        .firstOrNull { it.normalizedPattern == normalized && it.ruleId != ruleId }
                if (duplicate != null) {
                    if (!BlockingVaultPolicy.isBlockRuleEntityVisible(duplicate, visibility)) {
                        throw IllegalStateException("Cannot modify block rule while Private Vault is locked.")
                    }
                    throw DuplicateBlockRuleException()
                }
                try {
                    blockRuleDao.updateRulePattern(
                        ruleId = ruleId,
                        ruleType = kind.storageType,
                        pattern = displayPattern,
                        normalizedPattern = normalized,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                } catch (constraintException: SQLiteConstraintException) {
                    throw DuplicateBlockRuleException().apply { initCause(constraintException) }
                }
                if (current.isEnabled && kind == BlockingRuleKind.SENDER) {
                    removeMatchingTrustedSendersInTransaction(
                        senderAddresses = listOf(displayPattern, normalized),
                        nowEpochMillis = nowEpochMillis,
                    )
                }
                current
            }
        latestPreviewSnapshot = null
        if (existing.isEnabled) {
            purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis)
            mirrorUpdatedRuleToSystemIfEnabled(
                previous = existing,
                newKind = kind,
                newDisplayPattern = displayPattern,
            )
        }
        return BlockRuleItem(
            ruleId = existing.ruleId,
            type = kind.legacyType,
            pattern = displayPattern,
            createdAtEpochMillis = existing.createdAtEpochMillis,
            kind = kind,
            isEnabled = existing.isEnabled,
        )
    }

    suspend fun getAllRulesSnapshot(): List<BlockRuleItem> {
        val visibility = resolveVaultVisibility()
        return blockRuleDao
            .getAllRules()
            .filter { entity -> BlockingVaultPolicy.isBlockRuleEntityVisible(entity, visibility) }
            .mapNotNull { entity -> entity.toDomainOrNull() }
    }

    suspend fun applyBlocklistImport(
        parsed: ParsedBlocklistImport,
        mode: BlocklistImportMode,
        nowEpochMillis: Long = System.currentTimeMillis(),
        reEnableDisabledDuplicates: Boolean = false,
        deferDerivedArtifactPurge: Boolean = false,
    ): BlocklistImportApplyResult {
        val visibility = resolveVaultVisibility()
        val previousEnabledNumericSenders = loadEnabledNumericSenderRules(visibility)
        val applier =
            BlocklistImportApplier(
                blockRuleDao = blockRuleDao,
                trustedSenderStore = trustedSenderStore,
                database = database,
                visibility = visibility,
            )
        val result =
            applier.apply(
                parsed = parsed,
                mode = mode,
                nowEpochMillis = nowEpochMillis,
                reEnableDisabledDuplicates = reEnableDisabledDuplicates,
            )
        latestPreviewSnapshot = null
        if (!deferDerivedArtifactPurge) {
            purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis)
        }
        mirrorBlocklistImportToSystemIfEnabled(previousEnabledNumericSenders, visibility)
        return result
    }

    internal suspend fun purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis: Long = System.currentTimeMillis()) {
        val savedContactChecker =
            object : SavedContactMembershipChecker {
                override fun isSavedContact(senderAddress: String): Boolean = contactsResolver.isSavedContact(senderAddress)

                override fun isSavedContactBatch(addresses: Collection<String>): Map<String, Boolean> =
                    contactsResolver.resolveSavedContactStatus(addresses)
            }
        BlockedDerivedArtifactPurger.purgeForActiveBlockRules(
            blockRuleMatcher = blockRuleMatcher,
            extractedOfferDao = resolvedExtractedOfferDao,
            reminderScheduleDao = resolvedReminderScheduleDao,
            passbookDao = passbookDao,
            purgeRemindersForSourceMessageIds = purgeRemindersForSourceMessageIds,
            purgeRemindersForNormalizedSenderKeys = purgeRemindersForNormalizedSenderKeys,
            nowEpochMillis = nowEpochMillis,
            savedContactMembershipChecker = savedContactChecker,
        )
    }

    internal fun normalizeRuleForStorage(
        kind: BlockingRuleKind,
        rawPattern: String,
    ): Pair<String, String> {
        if (kind.isExtended) {
            return when (val result = ExtendedBlockRuleMatcher.validateAndNormalize(kind, rawPattern)) {
                is ExtendedRuleValidationResult.Valid ->
                    result.rule.displayPattern to result.rule.normalizedPattern

                is ExtendedRuleValidationResult.Invalid ->
                    throw IllegalArgumentException(result.message)
            }
        }
        val cleaned = rawPattern.trim()
        require(cleaned.isNotEmpty()) { "Pattern cannot be blank" }
        if (kind == BlockingRuleKind.KEYWORD) {
            require(cleaned.length >= MIN_KEYWORD_RULE_LENGTH) {
                "Keyword must be at least $MIN_KEYWORD_RULE_LENGTH characters"
            }
        }
        return cleaned to BlockRuleMatcher.normalizePattern(kind.legacyType, cleaned)
    }

    suspend fun removeRule(ruleId: String) {
        val visibility = resolveVaultVisibility()
        val existing = blockRuleDao.getRuleById(ruleId) ?: return
        if (!BlockingVaultPolicy.isBlockRuleEntityVisible(existing, visibility)) return
        blockRuleDao.deleteRuleById(ruleId)
        latestPreviewSnapshot = null
        if (existing.isEnabled && existing.isNumericSenderRule()) {
            mirrorSystemUnblockIfEnabled(existing.pattern)
        }
    }

    suspend fun setRulesEnabled(
        ruleIds: List<String>,
        enabled: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): BatchToggleRulesResult {
        val uniqueIds = ruleIds.distinct()
        if (uniqueIds.isEmpty()) return BatchToggleRulesResult(updatedCount = 0)
        val visibility = resolveVaultVisibility()
        val (existingRules, updatedRows) =
            runInTransactionIfAvailable {
                val existing =
                    blockRuleDao
                        .getRulesByIds(uniqueIds)
                        .filter { BlockingVaultPolicy.isBlockRuleEntityVisible(it, visibility) }
                if (existing.isEmpty()) {
                    emptyList<BlockRuleEntity>() to 0
                } else {
                    val existingIds = existing.map { it.ruleId }
                    val rows =
                        blockRuleDao.updateRulesEnabled(
                            ruleIds = existingIds,
                            isEnabled = enabled,
                            updatedAtEpochMillis = nowEpochMillis,
                        )
                    if (rows > 0 && enabled) {
                        val senderAddresses =
                            existing
                                .asSequence()
                                .filter { it.ruleType == BlockingRuleKind.SENDER.storageType }
                                .flatMap { sequenceOf(it.pattern, it.normalizedPattern) }
                                .toList()
                        if (senderAddresses.isNotEmpty()) {
                            removeMatchingTrustedSendersInTransaction(
                                senderAddresses = senderAddresses,
                                nowEpochMillis = nowEpochMillis,
                            )
                        }
                    }
                    existing to rows
                }
            }
        if (updatedRows > 0) {
            latestPreviewSnapshot = null
            if (enabled) {
                purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis)
            }
            val numericPatterns =
                existingRules
                    .asSequence()
                    .filter { it.isNumericSenderRule() }
                    .map { it.pattern }
                    .toList()
            if (numericPatterns.isNotEmpty()) {
                mirrorSystemChangesIfEnabled(
                    numbersToBlock = if (enabled) numericPatterns else emptyList(),
                    numbersToUnblock = if (enabled) emptyList() else numericPatterns,
                )
            }
        }
        return BatchToggleRulesResult(updatedCount = updatedRows)
    }

    suspend fun removeRules(ruleIds: List<String>): BatchDeleteRulesResult {
        val uniqueIds = ruleIds.distinct()
        if (uniqueIds.isEmpty()) return BatchDeleteRulesResult(deletedRules = emptyList())
        val visibility = resolveVaultVisibility()
        val deletedRules =
            runInTransactionIfAvailable {
                val existing =
                    blockRuleDao
                        .getRulesByIds(uniqueIds)
                        .filter { BlockingVaultPolicy.isBlockRuleEntityVisible(it, visibility) }
                if (existing.isEmpty()) {
                    emptyList()
                } else {
                    blockRuleDao.deleteRulesByIds(existing.map { it.ruleId })
                    existing
                }
            }
        if (deletedRules.isNotEmpty()) {
            latestPreviewSnapshot = null
            val numericPatternsToUnblock =
                deletedRules
                    .asSequence()
                    .filter { it.isEnabled && it.isNumericSenderRule() }
                    .map { it.pattern }
                    .toList()
            if (numericPatternsToUnblock.isNotEmpty()) {
                mirrorSystemChangesIfEnabled(numbersToUnblock = numericPatternsToUnblock)
            }
        }
        return BatchDeleteRulesResult(deletedRules = deletedRules)
    }

    suspend fun restoreDeletedRules(
        rules: List<BlockRuleEntity>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): RestoreDeletedRulesResult {
        val visibility = resolveVaultVisibility()
        val uniqueRules =
            rules
                .distinctBy { it.ruleId }
                .filter { BlockingVaultPolicy.isBlockRuleEntityVisible(it, visibility) }
        if (uniqueRules.isEmpty()) return RestoreDeletedRulesResult(restoredCount = 0)
        runInTransactionIfAvailable {
            blockRuleDao.upsertRulesInTransaction(uniqueRules)
            val enabledSenderAddresses =
                uniqueRules
                    .asSequence()
                    .filter { it.isEnabled && it.ruleType == BlockingRuleKind.SENDER.storageType }
                    .flatMap { sequenceOf(it.pattern, it.normalizedPattern) }
                    .toList()
            if (enabledSenderAddresses.isNotEmpty()) {
                removeMatchingTrustedSendersInTransaction(
                    senderAddresses = enabledSenderAddresses,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }
        latestPreviewSnapshot = null
        if (uniqueRules.any { it.isEnabled }) {
            purgeDerivedArtifactsForActiveBlockRules(nowEpochMillis)
        }
        val numericPatternsToBlock =
            uniqueRules
                .asSequence()
                .filter { it.isEnabled && it.isNumericSenderRule() }
                .map { it.pattern }
                .toList()
        if (numericPatternsToBlock.isNotEmpty()) {
            mirrorSystemChangesIfEnabled(numbersToBlock = numericPatternsToBlock)
        }
        return RestoreDeletedRulesResult(restoredCount = uniqueRules.size)
    }

    private suspend fun loadVisibleSenderRules(visibility: BlockingVaultVisibility): List<BlockRuleEntity> =
        blockRuleDao
            .getRulesByTypeUnordered(BlockingRuleKind.SENDER.storageType)
            .filter { entity -> BlockingVaultPolicy.isBlockRuleEntityVisible(entity, visibility) }

    private suspend fun loadExistingSenderDedupKeys(visibility: BlockingVaultVisibility): Set<String> =
        buildSenderDedupKeys(loadVisibleSenderRules(visibility))

    private suspend fun loadEnabledNumericSenderRules(visibility: BlockingVaultVisibility): List<BlockRuleEntity> =
        blockRuleDao
            .getRulesByTypeUnordered(BlockingRuleKind.SENDER.storageType)
            .filter { entity ->
                entity.isEnabled &&
                    entity.isNumericSenderRule() &&
                    BlockingVaultPolicy.isBlockRuleEntityVisible(entity, visibility)
            }

    private fun buildSenderDedupKeys(rules: List<BlockRuleEntity>): Set<String> = SystemBlocklistSyncCoordinator.buildSenderDedupKeys(rules)

    private fun buildTrustedSenderDedupKeys(trustedSenders: List<String>): Set<String> =
        buildSet(trustedSenders.size * 2) {
            for (sender in trustedSenders) {
                addAll(SystemBlocklistSyncCoordinator.extractSenderDedupKeys(sender))
            }
        }

    private fun isSystemEntryTrusted(
        entry: SystemBlockedNumberEntry,
        compiledTrustedSenders: CompiledTrustedSenders,
        trustedDedupKeys: Set<String>,
    ): Boolean {
        if (compiledTrustedSenders.isEmpty && trustedDedupKeys.isEmpty()) return false
        if (compiledTrustedSenders.isTrusted(entry.originalNumber)) return true
        val e164 = entry.e164Number
        if (e164 != null && compiledTrustedSenders.isTrusted(e164)) return true
        return SystemBlocklistSyncCoordinator.extractEntryDedupKeys(entry).any { it in trustedDedupKeys }
    }

    private fun isRuleTrusted(
        rule: BlockRuleEntity,
        compiledTrustedSenders: CompiledTrustedSenders,
        trustedDedupKeys: Set<String>,
    ): Boolean {
        if (compiledTrustedSenders.isEmpty && trustedDedupKeys.isEmpty()) return false
        if (compiledTrustedSenders.isTrusted(rule.pattern) || compiledTrustedSenders.isTrusted(rule.normalizedPattern)) {
            return true
        }
        val keys =
            SystemBlocklistSyncCoordinator.extractSenderDedupKeys(rule.pattern) +
                SystemBlocklistSyncCoordinator.extractSenderDedupKeys(rule.normalizedPattern)
        return keys.any { it in trustedDedupKeys }
    }

    private suspend fun mirrorBlocklistImportToSystemIfEnabled(
        previousEnabledNumericSenders: List<BlockRuleEntity>,
        visibility: BlockingVaultVisibility,
    ) {
        if (!isSystemBlocklistSyncEnabled() || visibility == BlockingVaultVisibility.FailClosed) return
        val currentEnabledNumericSenders = loadEnabledNumericSenderRules(visibility)
        val trustedSenders =
            BlockingVaultPolicy.filterVisibleTrustedSenders(
                senders = trustedSenderStore.getTrustedSenders(),
                visibility = visibility,
            )
        val compiledTrustedSenders = TrustedSenderMatcher.compile(trustedSenders)
        val trustedDedupKeys = buildTrustedSenderDedupKeys(trustedSenders)
        val previousKeys = buildSenderDedupKeys(previousEnabledNumericSenders)
        val currentKeys = buildSenderDedupKeys(currentEnabledNumericSenders)
        val numbersToBlock =
            currentEnabledNumericSenders
                .filter { rule ->
                    if (isRuleTrusted(rule, compiledTrustedSenders, trustedDedupKeys)) return@filter false
                    val keys =
                        SystemBlocklistSyncCoordinator.extractSenderDedupKeys(rule.pattern) +
                            SystemBlocklistSyncCoordinator.extractSenderDedupKeys(rule.normalizedPattern)
                    keys.isNotEmpty() && keys.none { it in previousKeys }
                }.map { it.pattern }
        val numbersToUnblock =
            previousEnabledNumericSenders
                .filter { rule ->
                    val keys =
                        SystemBlocklistSyncCoordinator.extractSenderDedupKeys(rule.pattern) +
                            SystemBlocklistSyncCoordinator.extractSenderDedupKeys(rule.normalizedPattern)
                    keys.isNotEmpty() && keys.none { it in currentKeys }
                }.map { it.pattern }
        mirrorSystemChangesIfEnabled(
            numbersToBlock = numbersToBlock,
            numbersToUnblock = numbersToUnblock,
        )
    }

    private suspend fun mirrorUpdatedRuleToSystemIfEnabled(
        previous: BlockRuleEntity,
        newKind: BlockingRuleKind,
        newDisplayPattern: String,
    ) {
        val wasNumericSender = previous.isNumericSenderRule()
        val isNowNumericSender =
            newKind == BlockingRuleKind.SENDER &&
                SystemBlocklistSyncCoordinator.isNumericSyncableSender(newDisplayPattern)
        val sameSender =
            wasNumericSender &&
                isNowNumericSender &&
                SystemBlocklistSyncCoordinator
                    .extractSenderDedupKeys(previous.pattern)
                    .any { it in SystemBlocklistSyncCoordinator.extractSenderDedupKeys(newDisplayPattern) }
        mirrorSystemChangesIfEnabled(
            numbersToBlock = if (isNowNumericSender && !sameSender) listOf(newDisplayPattern) else emptyList(),
            numbersToUnblock = if (wasNumericSender && !sameSender) listOf(previous.pattern) else emptyList(),
        )
    }

    private suspend fun mirrorSystemBlockIfEnabled(rawNumber: String) {
        mirrorSystemChangesIfEnabled(numbersToBlock = listOf(rawNumber))
    }

    private suspend fun mirrorSystemUnblockIfEnabled(rawNumber: String) {
        mirrorSystemChangesIfEnabled(numbersToUnblock = listOf(rawNumber))
    }

    private suspend fun mirrorSystemChangesIfEnabled(
        numbersToBlock: List<String> = emptyList(),
        numbersToUnblock: List<String> = emptyList(),
    ) {
        val outcome =
            systemBlocklistSyncCoordinator.mirrorChangesIfEnabled(
                numbersToBlock = numbersToBlock,
                numbersToUnblock = numbersToUnblock,
                syncEnabledOverride = isSystemBlocklistSyncEnabled(),
            )
        val failureReason = outcome.firstFailureReason
        if (failureReason != null) {
            recordSystemSyncIssue(failureReason)
        } else if (outcome.attemptedAnyWrite) {
            lastSystemSyncIssue.value = null
        }
    }

    private fun BlockRuleEntity.isNumericSenderRule(): Boolean = SystemBlocklistSyncCoordinator.isNumericSenderRule(this)

    internal fun invalidateDraftPreviewSnapshot() {
        latestPreviewSnapshot = null
    }

    internal suspend fun loadDraftRulePreviewSnapshot(): DraftRulePreviewSnapshot {
        latestPreviewSnapshot?.let { return it }
        val messageDao =
            passbookDao
                ?: return DraftRulePreviewSnapshot(
                    candidates = emptyList(),
                    compiledTrustedSenders = CompiledTrustedSenders.EMPTY,
                )
        val candidates =
            messageDao
                .observeRecentQuarantineCandidates(scanConfig.maxMessagesToScan)
                .first()
        val compiledTrustedSenders = TrustedSenderMatcher.compile(getTrustedSenders())
        return DraftRulePreviewSnapshot(
            candidates = candidates,
            compiledTrustedSenders = compiledTrustedSenders,
        )
    }

    suspend fun previewDraftRuleMatches(
        kind: BlockingRuleKind,
        rawPattern: String,
    ): DraftRulePreviewState =
        previewDraftRuleMatches(
            kind = kind,
            rawPattern = rawPattern,
            snapshot = null,
        )

    internal suspend fun previewDraftRuleMatches(
        kind: BlockingRuleKind,
        rawPattern: String,
        snapshot: DraftRulePreviewSnapshot?,
    ): DraftRulePreviewState =
        previewDraftRuleMatchesWithSnapshot(
            kind = kind,
            rawPattern = rawPattern,
            snapshot = snapshot,
        ).second

    internal suspend fun previewDraftRuleMatchesWithSnapshot(
        kind: BlockingRuleKind,
        rawPattern: String,
        snapshot: DraftRulePreviewSnapshot?,
    ): Pair<DraftRulePreviewSnapshot?, DraftRulePreviewState> {
        when (val validation = DraftRulePreviewEvaluator.validateDraft(kind, rawPattern)) {
            DraftPreviewValidation.Idle -> return snapshot to DraftRulePreviewState.Idle
            is DraftPreviewValidation.Invalid ->
                return snapshot to
                    DraftRulePreviewState.InvalidPattern(
                        message = validation.message,
                        messageRes = validation.messageRes,
                    )

            is DraftPreviewValidation.Ready -> Unit
        }
        val baseSnapshot = snapshot ?: loadDraftRulePreviewSnapshot()
        val needsSavedContacts = kind == BlockingRuleKind.KEYWORD || kind == BlockingRuleKind.REGEX
        val enrichedSnapshot =
            if (needsSavedContacts) {
                resolveSnapshotSavedContactStatus(baseSnapshot)
            } else {
                baseSnapshot
            }
        val state =
            DraftRulePreviewEvaluator.evaluate(
                kind = kind,
                rawPattern = rawPattern,
                messages = enrichedSnapshot.candidates,
                matcher = blockRuleMatcher,
                compiledTrustedSenders = enrichedSnapshot.compiledTrustedSenders,
                savedContactStatusBySender =
                    if (needsSavedContacts) {
                        enrichedSnapshot.savedContactStatusBySender.orEmpty()
                    } else {
                        emptyMap()
                    },
            )
        return enrichedSnapshot to state
    }

    internal fun resolveSnapshotSavedContactStatus(snapshot: DraftRulePreviewSnapshot): DraftRulePreviewSnapshot {
        if (snapshot.savedContactStatusBySender != null) return snapshot
        val resolved = resolveSavedContactStatusForCandidatesOrNull(snapshot.candidates) ?: return snapshot
        return snapshot.copy(savedContactStatusBySender = resolved)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun resolveSavedContactStatusForCandidatesOrNull(messages: List<QuarantineCandidateMessageProjection>): Map<String, Boolean>? {
        if (messages.isEmpty()) return emptyMap()
        val candidateSenders =
            messages
                .asSequence()
                .take(scanConfig.maxMessagesToScan)
                .map { it.senderAddress }
                .filter { it.isNotBlank() }
                .distinct()
                .toList()
        if (candidateSenders.isEmpty()) return emptyMap()
        return try {
            contactsResolver.resolveSavedContactStatus(candidateSenders)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun loadRecentMessagesForRuleSimulator(limit: Int = DEFAULT_SIMULATOR_RECENT_LIMIT): List<BlockingRuleSimulationSampleSms> {
        if (limit <= 0) return emptyList()
        val messageDao = passbookDao ?: return emptyList()
        val visibility = resolveVaultVisibility()
        if (visibility is BlockingVaultVisibility.FailClosed) return emptyList()
        val isVaultedAddress =
            (visibility as? BlockingVaultVisibility.Filtered)?.snapshot?.asVaultedAddressPredicate()
        return messageDao
            .getRecentMessagesSnapshot(limit * SIMULATOR_RECENT_FETCH_MULTIPLIER)
            .asSequence()
            .filter { msg -> msg.senderAddress.isNotBlank() || msg.previewBody.isNotBlank() }
            .filterNot { msg -> isVaultedAddress?.invoke(msg.senderAddress) == true }
            .take(limit)
            .map { msg ->
                BlockingRuleSimulationSampleSms(
                    smsId = msg.smsId,
                    senderAddress = msg.senderAddress,
                    body = msg.previewBody,
                    timestampEpochMillis = msg.timestampEpochMillis,
                    storedCategory = msg.category.takeIf { it.isNotBlank() },
                )
            }.toList()
    }

    @Suppress("TooGenericExceptionCaught")
    suspend fun simulateMessageBlocking(
        senderAddress: String,
        messageBody: String,
        storedSmsCategory: String? = null,
    ): BlockingRuleSimulationResult {
        val visibility = resolveVaultVisibility()
        val visibleRules =
            blockRuleDao
                .getAllRules()
                .filter { entity -> BlockingVaultPolicy.isBlockRuleEntityVisible(entity, visibility) }
        val visibleTrustedSenders =
            BlockingVaultPolicy.filterVisibleTrustedSenders(
                senders = trustedSenderStore.getTrustedSenders(),
                visibility = visibility,
            )
        val unknownSenderMode = observeUnknownSenderQuarantineMode().first()
        val hasReadContactsPermission = contactsResolver.hasReadContactsPermission()
        val trimmedSender = senderAddress.trim()
        val isSavedContact =
            if (hasReadContactsPermission &&
                trimmedSender.isNotEmpty() &&
                UnknownSenderQuarantinePolicy.isPhoneLookupCandidate(trimmedSender)
            ) {
                try {
                    contactsResolver.resolveSavedContactStatus(listOf(trimmedSender))[trimmedSender] == true
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    false
                }
            } else {
                false
            }
        val hasOutboundParticipation =
            resolveOutboundParticipationForSimulator(
                senderAddress = trimmedSender,
                visibility = visibility,
            )
        return BlockingRuleSimulatorEvaluator.evaluate(
            BlockingRuleSimulationInput(
                senderAddress = trimmedSender,
                messageBody = messageBody,
                visibleRules = visibleRules,
                visibleTrustedSenders = visibleTrustedSenders,
                unknownSenderMode = unknownSenderMode,
                hasReadContactsPermission = hasReadContactsPermission,
                isSavedContact = isSavedContact,
                hasOutboundParticipation = hasOutboundParticipation,
                storedSmsCategory = storedSmsCategory,
            ),
        )
    }

    private suspend fun resolveOutboundParticipationForSimulator(
        senderAddress: String,
        visibility: BlockingVaultVisibility,
    ): Boolean {
        if (senderAddress.isEmpty() || visibility is BlockingVaultVisibility.FailClosed) return false
        val isVaultedAddress =
            (visibility as? BlockingVaultVisibility.Filtered)?.snapshot?.asVaultedAddressPredicate()
        if (isVaultedAddress?.invoke(senderAddress) == true) return false
        val normalizedCandidate = SenderAddressNormalizer.DEFAULT.normalize(senderAddress)
        if (normalizedCandidate.isBlank()) return false
        val outboundSenders = observeOutboundParticipatedSenders().first()
        return outboundSenders.any { outbound ->
            isVaultedAddress?.invoke(outbound) != true &&
                SenderAddressNormalizer.DEFAULT.normalize(outbound) == normalizedCandidate
        }
    }

    companion object {
        const val KEY_QUARANTINE_UNKNOWN_SENDERS = "blocking_quarantine_unknown_senders"
        const val KEY_SYNC_SYSTEM_BLOCKLIST = SystemBlocklistSyncCoordinator.KEY_SYNC_SYSTEM_BLOCKLIST
        const val MIN_KEYWORD_RULE_LENGTH = 2
        private const val DEFAULT_SIMULATOR_RECENT_LIMIT = 10
        private const val SIMULATOR_RECENT_FETCH_MULTIPLIER = 3
    }
}

private const val RESTORED_FROM_QUARANTINE_RULE_ID = "user.quarantine_restore"
private const val RESTORED_AUDIT_RULE_PACK_VERSION = "user-override"
private const val RESTORED_AUDIT_CONFIDENCE = 0.99

@Suppress("LongParameterList")
private suspend fun executeSingleRestoreWrites(
    singleMessageOverrideDao: SingleMessageOverrideDao?,
    classificationAuditDao: ClassificationAuditDao?,
    passbookDao: PassbookDao?,
    blockRuleDao: BlockRuleDao,
    item: QuarantinedMessageItem,
    senderRuleIdToDelete: String?,
    nowEpochMillis: Long,
) {
    singleMessageOverrideDao?.upsertOverride(
        SingleMessageOverrideEntity(
            messageId = item.smsId,
            targetCategory = SmsCategory.PERSONAL.name,
            customFolderName = null,
            updatedAtEpochMs = nowEpochMillis,
        ),
    )
    classificationAuditDao?.let { persistRestoredAudits(it, listOf(item.smsId), nowEpochMillis) }
    val existing = passbookDao?.getSmsById(item.smsId)
    if (existing != null) {
        passbookDao.upsertSmsMessages(
            listOf(
                existing.copy(
                    category = SmsCategory.PERSONAL.name,
                    updatedAt = nowEpochMillis,
                ),
            ),
        )
    }
    if (senderRuleIdToDelete != null) {
        blockRuleDao.deleteRuleById(senderRuleIdToDelete)
    }
}

private suspend fun persistRestoredAudits(
    auditDao: ClassificationAuditDao,
    smsIds: List<String>,
    nowEpochMillis: Long,
) {
    if (smsIds.isEmpty()) return
    val existingById = auditDao.getByMessageIdsChunked(smsIds).associateBy { it.messageId }
    val updatedAudits =
        smsIds.map { smsId ->
            val existing = existingById[smsId]
            existing?.copy(
                category = SmsCategory.PERSONAL.name,
                customFolderName = null,
                phishingFlagged = false,
                passbookEligible = false,
                winningRuleId = RESTORED_FROM_QUARANTINE_RULE_ID,
                visibleInAllMessages = true,
                evaluatedAtEpochMs = nowEpochMillis,
            ) ?: ClassificationAuditEntity(
                messageId = smsId,
                category = SmsCategory.PERSONAL.name,
                customFolderName = null,
                labelsCsv = "",
                transactionScore = 0.0,
                promotionScore = 0.0,
                confidence = RESTORED_AUDIT_CONFIDENCE,
                traiSuffix = "UNKNOWN",
                traiPriorWeight = 0.0,
                winningRuleId = RESTORED_FROM_QUARANTINE_RULE_ID,
                rulePackVersion = RESTORED_AUDIT_RULE_PACK_VERSION,
                normalizedTemplateHash = "",
                phishingFlagged = false,
                passbookEligible = false,
                visibleInAllMessages = true,
                evaluatedAtEpochMs = nowEpochMillis,
            )
        }
    auditDao.upsertAll(updatedAudits)
}

private fun BlockRuleEntity.toDomainOrNull(): BlockRuleItem? {
    val parsedKind = BlockingRuleKind.fromStorageType(ruleType) ?: return null
    return BlockRuleItem(
        ruleId = ruleId,
        type = parsedKind.legacyType,
        pattern = pattern,
        createdAtEpochMillis = createdAtEpochMillis,
        kind = parsedKind,
        isEnabled = isEnabled,
    )
}

@Module
@InstallIn(SingletonComponent::class)
object BlockingModule {
    @Provides
    @Singleton
    fun provideReport1909Dispatcher(impl: TelephonyReport1909Dispatcher): Report1909Dispatcher = impl
}
