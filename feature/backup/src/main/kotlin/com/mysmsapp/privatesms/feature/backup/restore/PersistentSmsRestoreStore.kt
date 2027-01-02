package com.mysmsapp.privatesms.feature.backup.restore

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.OperationApplicationException
import android.database.Cursor
import android.net.Uri
import android.os.RemoteException
import android.provider.Telephony
import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.common.CreditCardCycleCalculator
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleValidator
import com.mysmsapp.privatesms.core.database.BlockedDerivedArtifactPurger
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedFinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedStatementBatchEntity
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PassbookIouEntryEntity
import com.mysmsapp.privatesms.core.database.PassbookIouSettlementLinkEntity
import com.mysmsapp.privatesms.core.database.PassbookManualAccountEntity
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringOccurrenceEntity
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringTemplateEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PassbookNetWorthSnapshotEntity
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalContributionEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalLinkEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.ThreadAutoDeleteEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.DeliveryTitleNormalizer
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.PassbookAccountReconciliationCheckpointWireRecord
import com.mysmsapp.privatesms.core.model.PassbookCategorySplitWireRecord
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookManualCashExpenseWireRecord
import com.mysmsapp.privatesms.core.model.PassbookMergedDuplicateLinkWireRecord
import com.mysmsapp.privatesms.core.model.PassbookRefundLinkWireRecord
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SavedContactMembershipChecker
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.model.decodeAccountReconciliationCheckpoints
import com.mysmsapp.privatesms.core.model.encodeAccountReconciliationCheckpoints
import com.mysmsapp.privatesms.core.model.normalizeReconciliationStatus
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.getIntOrDefault
import com.mysmsapp.privatesms.core.telephony.getLongOrDefault
import com.mysmsapp.privatesms.core.telephony.getLongOrNull
import com.mysmsapp.privatesms.core.telephony.getStringOrEmpty
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveScopeSummary
import com.mysmsapp.privatesms.feature.backup.BackupDeviceDataReader
import com.mysmsapp.privatesms.feature.backup.BackupExternalPreferencesContributor
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.BackupVaultIsolationPolicy
import com.mysmsapp.privatesms.feature.backup.BlockRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.CanonicalMessageIdCodec
import com.mysmsapp.privatesms.feature.backup.ConversationNotificationPreferenceBackupRecord
import com.mysmsapp.privatesms.feature.backup.CustomFolderBackupRecord
import com.mysmsapp.privatesms.feature.backup.CustomSmsParserRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.KeywordSortingRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.MmsThreadAddressBatchResolver
import com.mysmsapp.privatesms.feature.backup.PassbookAccountNicknameBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCategoryOverrideBackupRecord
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
import com.mysmsapp.privatesms.feature.backup.PassbookRefundLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSavingsGoalBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSavingsGoalContributionBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSavingsGoalLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSmartReminderBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionAnnotationBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledMmsAttachmentBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsBackupRecord
import com.mysmsapp.privatesms.feature.backup.PinnedMessageBackupRecord
import com.mysmsapp.privatesms.feature.backup.SavedOfferBookmarkBackupRecord
import com.mysmsapp.privatesms.feature.backup.ScopedSenderRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.SingleMessageOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.StarredMessageBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadAutoDeleteTimerBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadCustomizationBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadTriageStateBackupRecord
import com.mysmsapp.privatesms.feature.backup.Trai1909ReportBackupRecord
import com.mysmsapp.privatesms.feature.backup.TrustedSenderBackupRecord
import com.mysmsapp.privatesms.feature.backup.VaultPreRegisteredContactsBackupCodec
import com.mysmsapp.privatesms.feature.backup.canonicalMmsThreadAddressKey
import com.mysmsapp.privatesms.feature.backup.toFinanceTransactionRecord
import com.mysmsapp.privatesms.feature.backup.toReminderRecord
import com.mysmsapp.privatesms.feature.backup.toSenderRuleRecord
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Production [SmsRestoreStore] that persists merged SMS rows into [Telephony.Sms] when the app
 * holds the default SMS role, and persists classification audits, reminders, sender rules, and
 * finance passbook records into the SQLCipher-encrypted [PrivateSmsDatabase].
 */
@Singleton
class PersistentSmsRestoreStore : SmsRestoreStore {
    private val context: Context
    private val databaseProvider: Provider<PrivateSmsDatabase>
    private val smsRoleController: SmsRoleController
    private val logger: PrivacySafeLogger
    private val scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>?
    private val dispatcherProvider: DispatcherProvider
    private val attachmentCrypto: TinkStreamingAttachmentCrypto?
    private val clockMillis: () -> Long
    private val addressNormalizer = SenderAddressNormalizer()
    private val mmsAndVaultHelper: PersistentMmsAndVaultRestoreHelper
    private val externalPreferencesContributors: Set<BackupExternalPreferencesContributor>
    private val passbookDaoProvider: () -> PassbookDao
    private val receiptVaultCryptoProvider: () -> PassbookReceiptVaultCrypto
    private val scopedInboxRepositoryProvider: Provider<ScopedInboxRepository>?
    private val savedContactMembershipChecker: SavedContactMembershipChecker
    private val cachedReceiptVaultCrypto: PassbookReceiptVaultCrypto by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        receiptVaultCryptoProvider()
    }

    @Inject
    @Suppress("LongParameterList")
    constructor(
        @ApplicationContext context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>,
        dispatcherProvider: DispatcherProvider,
        providerGateway: TelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        scopedInboxRepositoryProvider: Provider<ScopedInboxRepository>,
    ) : this(
        context = context,
        databaseProvider = databaseProvider,
        smsRoleController = smsRoleController,
        logger = logger,
        scheduleCoordinatorProvider = scheduleCoordinatorProvider,
        dispatcherProvider = dispatcherProvider,
        providerGateway = providerGateway,
        attachmentCrypto = attachmentCrypto,
        externalPreferencesContributors = emptySet(),
        scopedInboxRepositoryProvider = scopedInboxRepositoryProvider,
    )

    @Suppress("LongParameterList")
    constructor(
        context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>?,
        dispatcherProvider: DispatcherProvider,
        providerGateway: TelephonyProviderGateway?,
        attachmentCrypto: TinkStreamingAttachmentCrypto?,
        externalPreferencesContributors: Set<BackupExternalPreferencesContributor>,
        clockMillis: () -> Long = System::currentTimeMillis,
        passbookDaoProvider: () -> PassbookDao = {
            databaseProvider.get().passbookDao()
        },
        receiptVaultCryptoProvider: () -> PassbookReceiptVaultCrypto = {
            PassbookReceiptVaultCrypto(context)
        },
        scopedInboxRepositoryProvider: Provider<ScopedInboxRepository>? = null,
        savedContactMembershipChecker: SavedContactMembershipChecker = SavedContactMembershipChecker.EMPTY,
    ) {
        this.context = context
        this.databaseProvider = databaseProvider
        this.smsRoleController = smsRoleController
        this.logger = logger
        this.scheduleCoordinatorProvider = scheduleCoordinatorProvider
        this.dispatcherProvider = dispatcherProvider
        this.attachmentCrypto = attachmentCrypto
        this.clockMillis = clockMillis
        this.externalPreferencesContributors = externalPreferencesContributors
        this.passbookDaoProvider = passbookDaoProvider
        this.receiptVaultCryptoProvider = receiptVaultCryptoProvider
        this.scopedInboxRepositoryProvider = scopedInboxRepositoryProvider
        this.savedContactMembershipChecker = savedContactMembershipChecker
        this.mmsAndVaultHelper =
            PersistentMmsAndVaultRestoreHelper(
                databaseProvider = databaseProvider,
                providerGateway = providerGateway,
                attachmentCrypto = attachmentCrypto,
                smsRoleController = smsRoleController,
                logger = logger,
                ioDispatcher = dispatcherProvider.io,
            )
    }

    @Suppress("LongParameterList")
    constructor(
        context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>,
        dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
        clockMillis: () -> Long = System::currentTimeMillis,
    ) : this(
        context = context,
        databaseProvider = databaseProvider,
        smsRoleController = smsRoleController,
        logger = logger,
        scheduleCoordinatorProvider = scheduleCoordinatorProvider,
        dispatcherProvider = dispatcherProvider,
        providerGateway = null,
        attachmentCrypto = null,
        externalPreferencesContributors = emptySet(),
        clockMillis = clockMillis,
    )

    @Suppress("LongParameterList")
    constructor(
        context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
        providerGateway: TelephonyProviderGateway? = null,
        attachmentCrypto: TinkStreamingAttachmentCrypto? = null,
        clockMillis: () -> Long = System::currentTimeMillis,
    ) : this(
        context = context,
        databaseProvider = databaseProvider,
        smsRoleController = smsRoleController,
        logger = logger,
        scheduleCoordinatorProvider = null,
        dispatcherProvider = dispatcherProvider,
        providerGateway = providerGateway,
        attachmentCrypto = attachmentCrypto,
        externalPreferencesContributors = emptySet(),
        clockMillis = clockMillis,
    )

    private class SmsRestoreSessionIndex(
        val providerIdByFingerprint: MutableMap<String, Long?>,
        val providerIdBySlot: MutableMap<String, Long?>,
        val fingerprintBySlot: MutableMap<String, String>,
        val threadIdByNormalizedAddress: MutableMap<String, Long>,
    ) {
        val indexedMmsThreadIds: MutableSet<Long> = HashSet()
        var lastIndexedSmsId: Long = 0L
        var lastIndexedMmsId: Long = 0L
        var hasInsertedSinceThreadScan: Boolean = false

        fun clear() {
            providerIdByFingerprint.clear()
            providerIdBySlot.clear()
            fingerprintBySlot.clear()
            threadIdByNormalizedAddress.clear()
            indexedMmsThreadIds.clear()
            lastIndexedSmsId = 0L
            lastIndexedMmsId = 0L
            hasInsertedSinceThreadScan = false
        }
    }

    private data class PendingInsert(
        val incoming: SmsMessageRecord,
        val customFolderName: String?,
        val fingerprint: String,
        val slotKey: String,
        val values: ContentValues,
    )

    private data class PendingOverwrite(
        val existingId: Long?,
        val oldFingerprint: String?,
        val incoming: SmsMessageRecord,
        val customFolderName: String?,
        val fingerprint: String,
        val slotKey: String,
        val values: ContentValues,
    )

    private data class ClassificationMetadataLink(
        val localProviderId: Long,
        val record: SmsMessageRecord,
        val customFolderName: String?,
    )

    private object RestoreTransactionContextKey : CoroutineContext.Key<RestoreTransactionContextElement>

    private class RestoreTransactionContextElement : AbstractCoroutineContextElement(RestoreTransactionContextKey)

    override suspend fun <T> runInRestoreTransaction(block: suspend () -> T): T =
        databaseProvider.get().withTransaction {
            withContext(RestoreTransactionContextElement()) {
                block()
            }
        }

    private suspend fun <T> withRestoreIoContext(block: suspend () -> T): T =
        if (coroutineContext[RestoreTransactionContextKey] != null || databaseProvider.get().inTransaction()) {
            block()
        } else {
            withContext(dispatcherProvider.io) {
                block()
            }
        }

    private inner class PersistentSmsRestoreSession : SmsRestoreSession {
        private var index: SmsRestoreSessionIndex? = null

        override suspend fun isSmsStoreEmpty(): Boolean =
            withRestoreIoContext {
                val existing = index
                if (existing != null) {
                    return@withRestoreIoContext existing.providerIdByFingerprint.isEmpty() && existing.providerIdBySlot.isEmpty()
                }
                val built = buildStreamingSessionIndex()
                index = built
                built.providerIdByFingerprint.isEmpty() && built.providerIdBySlot.isEmpty()
            }

        override suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean =
            withRestoreIoContext {
                val activeIndex = index ?: buildStreamingSessionIndex().also { index = it }
                hasSmsConflictInIndex(activeIndex, record)
            }

        override suspend fun classifySmsForPreview(record: SmsMessageRecord): SmsPreviewMatchStatus =
            withRestoreIoContext {
                val activeIndex = index ?: buildStreamingSessionIndex().also { index = it }
                classifySmsForPreviewInIndex(activeIndex, record)
            }

        override suspend fun mergeSmsBatch(
            batch: List<SmsMessageRecord>,
            conflictPolicy: ConflictResolutionPolicy,
        ): SmsBatchMergeStats =
            withRestoreIoContext {
                val activeIndex = index ?: buildStreamingSessionIndex().also { index = it }
                mergeSmsBatchWithIndex(activeIndex, batch.map { it to null }, conflictPolicy)
            }

        override suspend fun mergeSmsBatchWithCustomFolders(
            batch: List<Pair<SmsMessageRecord, String?>>,
            conflictPolicy: ConflictResolutionPolicy,
        ): SmsBatchMergeStats =
            withRestoreIoContext {
                val activeIndex = index ?: buildStreamingSessionIndex().also { index = it }
                mergeSmsBatchWithIndex(activeIndex, batch, conflictPolicy)
            }

        override fun resolveSmsProviderIdByFingerprint(fingerprint: String): Long? = index?.providerIdByFingerprint?.get(fingerprint)

        override fun resolveThreadIdByNormalizedAddress(normalizedAddress: String): Long? {
            val normalized =
                if (normalizedAddress.contains(',')) {
                    canonicalMmsThreadAddressKey(normalizedAddress.split(','), addressNormalizer).orEmpty()
                } else {
                    addressNormalizer.normalize(normalizedAddress)
                }
            if (normalized.isEmpty()) return null
            val activeIndex = index ?: buildStreamingSessionIndex().also { index = it }
            activeIndex.threadIdByNormalizedAddress[normalized]?.let { return it }
            if (activeIndex.hasInsertedSinceThreadScan || hasInsertedMmsSinceThreadScan) {
                refreshThreadIdMap(activeIndex)
                activeIndex.hasInsertedSinceThreadScan = false
                hasInsertedMmsSinceThreadScan = false
            }
            return activeIndex.threadIdByNormalizedAddress[normalized]
        }

        override fun close() {
            index?.clear()
            index = null
            mmsAndVaultHelper.endSession()
        }
    }

    private val sessionLock = Any()

    @Volatile
    private var sessionActive: Boolean = false

    @Volatile
    private var sessionIndex: SmsRestoreSessionIndex? = null

    @Volatile
    private var hasInsertedMmsSinceThreadScan: Boolean = false

    override fun canWriteSmsToDevice(): Boolean = smsRoleController.isSmsRoleHeld()

    override suspend fun isSmsStoreEmpty(): Boolean =
        withRestoreIoContext {
            try {
                val cursor =
                    try {
                        context.contentResolver.query(
                            Telephony.Sms.CONTENT_URI,
                            EMPTY_CHECK_PROJECTION,
                            null,
                            null,
                            "${Telephony.Sms._ID} ASC LIMIT 1",
                        )
                    } catch (_: IllegalArgumentException) {
                        context.contentResolver.query(
                            Telephony.Sms.CONTENT_URI,
                            EMPTY_CHECK_PROJECTION,
                            null,
                            null,
                            null,
                        )
                    } ?: return@withRestoreIoContext true
                cursor.use { !it.moveToFirst() }
            } catch (_: SecurityException) {
                true
            }
        }

    override fun openSmsRestoreSession(): SmsRestoreSession {
        hasInsertedMmsSinceThreadScan = false
        mmsAndVaultHelper.beginSession()
        return PersistentSmsRestoreSession()
    }

    override fun beginRestoreSession() {
        synchronized(sessionLock) {
            sessionActive = true
            sessionIndex = null
            hasInsertedMmsSinceThreadScan = false
        }
        mmsAndVaultHelper.beginSession()
    }

    override fun endRestoreSession() {
        synchronized(sessionLock) {
            sessionActive = false
            sessionIndex?.clear()
            sessionIndex = null
            hasInsertedMmsSinceThreadScan = false
        }
        mmsAndVaultHelper.endSession()
    }

    override fun supportsStreamingMmsPersistence(): Boolean = mmsAndVaultHelper.supportsStreamingMms()

    override suspend fun insertRestoredMms(
        record: MmsMessageRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        plaintextAttachmentSource: PlaintextAttachmentSource?,
    ): MmsRestoreRecordResult =
        withRestoreIoContext {
            val result =
                mmsAndVaultHelper.insertRestoredMms(
                    record = record,
                    blobTable = blobTable,
                    blobSource = blobSource,
                    plaintextAttachmentSource = plaintextAttachmentSource,
                )
            if (result.inserted) {
                hasInsertedMmsSinceThreadScan = true
                sessionIndex?.hasInsertedSinceThreadScan = true
            }
            result
        }

    override suspend fun restoreVaultTrashSms(record: VaultTrashSmsRecord): VaultTrashRestoreItemResult =
        withRestoreIoContext {
            mmsAndVaultHelper.restoreVaultTrashSms(record)
        }

    override suspend fun restoreVaultTrashMms(
        record: VaultTrashMmsRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): VaultTrashRestoreItemResult =
        withRestoreIoContext {
            mmsAndVaultHelper.restoreVaultTrashMms(record, blobTable, blobSource)
        }

    override suspend fun restoreVaultedThread(
        record: VaultedThreadRecord,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Boolean =
        withRestoreIoContext {
            mmsAndVaultHelper.restoreVaultedThread(record, resolveThreadIdByNormalizedAddress)
        }

    override suspend fun restoreSuppressionTombstone(
        record: SuppressionTombstoneRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): Boolean =
        withRestoreIoContext {
            mmsAndVaultHelper.restoreSuppressionTombstone(record, resolveSmsProviderId)
        }

    override suspend fun restoreVaultTrashSmsBatch(records: List<VaultTrashSmsRecord>): VaultTrashBatchRestoreResult =
        withRestoreIoContext {
            mmsAndVaultHelper.restoreVaultTrashSmsBatch(records)
        }

    override suspend fun restoreVaultTrashMmsBatch(
        records: List<VaultTrashMmsRecord>,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): VaultTrashBatchRestoreResult =
        withRestoreIoContext {
            mmsAndVaultHelper.restoreVaultTrashMmsBatch(records, blobTable, blobSource)
        }

    override suspend fun restoreVaultedThreadsAndTombstonesBatch(
        vaultedThreads: List<VaultedThreadRecord>,
        tombstones: List<SuppressionTombstoneRecord>,
        resolveSmsProviderId: (String) -> Long?,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Pair<Int, Int> =
        withRestoreIoContext {
            mmsAndVaultHelper.restoreVaultedThreadsAndTombstonesBatch(
                vaultedThreads = vaultedThreads,
                tombstones = tombstones,
                resolveSmsProviderId = resolveSmsProviderId,
                resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
            )
        }

    override suspend fun restoreAppSettings(settings: Map<String, String>): Int =
        restoreAppSettings(settings = settings, isAddressVaulted = null)

    @Suppress("TooGenericExceptionCaught")
    override suspend fun restoreAppSettings(
        settings: Map<String, String>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int {
        val allowed = BackupSettingsAllowlist.filterAllowed(settings)
        if (allowed.isEmpty()) return 0
        return withRestoreIoContext {
            val externalKeys = externalPreferencesContributors.flatMapTo(HashSet()) { it.managedKeys }
            val metadataEntries = allowed.filterKeys { it !in externalKeys }
            var restoredCount = 0
            if (metadataEntries.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val dao = databaseProvider.get().appMetadataDao()
                val existingByKey = dao.getByKeys(metadataEntries.keys.toList()).associateBy { it.metadataKey }
                val entities =
                    metadataEntries.mapNotNull { (key, value) ->
                        val effectiveValue =
                            resolveMergedAppSettingValue(
                                key = key,
                                existingValue = existingByKey[key]?.metadataValue,
                                restoredValue = value,
                                isAddressVaulted = isAddressVaulted,
                            ) ?: return@mapNotNull null
                        AppMetadataEntity(
                            metadataKey = key,
                            metadataValue = effectiveValue,
                            createdAtEpochMillis = existingByKey[key]?.createdAtEpochMillis ?: now,
                            updatedAtEpochMillis = now,
                        )
                    }
                for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                    dao.upsertAll(chunk)
                }
                if (entities.any { it.metadataKey.startsWith(PromoOptOutStore.KEY_PREFIX) }) {
                    PromoOptOutStore.invalidateAllCaches()
                }
                restoredCount += entities.size
            }
            for (contributor in externalPreferencesContributors) {
                val subset = allowed.filterKeys { it in contributor.managedKeys }
                if (subset.isEmpty()) continue
                restoredCount +=
                    try {
                        contributor.restorePreferences(subset)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        logger.warn(event = "restore_external_preferences_failed")
                        0
                    }
            }
            restoredCount
        }
    }

    override suspend fun restoreBlockRulesBatch(rules: List<BlockRuleBackupRecord>): Int =
        restoreBlockRulesBatch(rules = rules, isAddressVaulted = null)

    override suspend fun restoreBlockRulesBatch(
        rules: List<BlockRuleBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int {
        if (rules.isEmpty()) return 0
        return withRestoreIoContext {
            val dao = databaseProvider.get().blockRuleDao()
            val existingById =
                if (isAddressVaulted != null) {
                    dao
                        .getRulesByIds(rules.mapNotNull { it.ruleId.trim().takeIf(String::isNotEmpty) })
                        .associateBy { it.ruleId }
                } else {
                    emptyMap()
                }
            var skippedCount = 0
            val entities =
                rules.mapNotNull { record ->
                    buildRestoredBlockRuleEntity(
                        record = record,
                        existingById = existingById,
                        isAddressVaulted = isAddressVaulted,
                        onInvalid = { skippedCount++ },
                    )
                }
            if (skippedCount > 0) {
                logger.warn(
                    event = "restore_block_rules_skipped_invalid",
                    attributes = mapOf("skippedCount" to skippedCount.toString()),
                )
            }
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertRulesInTransaction(chunk)
            }
            entities.size
        }
    }

    @Suppress("ReturnCount")
    private fun buildRestoredBlockRuleEntity(
        record: BlockRuleBackupRecord,
        existingById: Map<String, BlockRuleEntity>,
        isAddressVaulted: ((String) -> Boolean)?,
        onInvalid: () -> Unit,
    ): BlockRuleEntity? {
        val ruleId = record.ruleId.trim()
        if (ruleId.isEmpty()) {
            onInvalid()
            return null
        }
        val validated =
            BlockRuleValidator.validateAndNormalize(
                rawRuleType = record.ruleType,
                rawPattern = record.pattern,
            )
        if (validated == null) {
            onInvalid()
            return null
        }
        if (isBlockRuleRestoreBlockedByVault(
                displayPattern = validated.displayPattern,
                normalizedPattern = validated.normalizedPattern,
                existing = existingById[ruleId],
                isAddressVaulted = isAddressVaulted,
            )
        ) {
            return null
        }
        return BlockRuleEntity(
            ruleId = ruleId,
            ruleType = validated.ruleType,
            pattern = validated.displayPattern,
            normalizedPattern = validated.normalizedPattern,
            createdAtEpochMillis = record.createdAtEpochMillis,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
            isEnabled = record.isEnabled,
        )
    }

    private fun isBlockRuleRestoreBlockedByVault(
        displayPattern: String,
        normalizedPattern: String,
        existing: BlockRuleEntity?,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Boolean {
        if (isAddressVaulted == null) return false
        if (BackupVaultIsolationPolicy.isBlockRuleVaulted(
                pattern = displayPattern,
                normalizedPattern = normalizedPattern,
                isVaultedAddress = isAddressVaulted,
            )
        ) {
            return true
        }
        return existing != null &&
            BackupVaultIsolationPolicy.isBlockRuleVaulted(
                pattern = existing.pattern,
                normalizedPattern = existing.normalizedPattern,
                isVaultedAddress = isAddressVaulted,
            )
    }

    override suspend fun purgeDerivedArtifactsForActiveBlockRules() {
        withRestoreIoContext {
            val db = databaseProvider.get()
            val coordinatorProvider = scheduleCoordinatorProvider
            BlockedDerivedArtifactPurger.purgeForActiveBlockRules(
                blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()),
                extractedOfferDao = db.extractedOfferDao(),
                reminderScheduleDao = db.reminderScheduleDao(),
                passbookDao = passbookDaoProvider(),
                purgeRemindersForSourceMessageIds =
                    coordinatorProvider?.let { provider ->
                        { sourceMessageIds, nowEpochMillis ->
                            provider.get().purgeRemindersForSourceMessageIds(
                                sourceMessageIds = sourceMessageIds,
                                nowEpochMillis = nowEpochMillis,
                            )
                        }
                    },
                purgeRemindersForNormalizedSenderKeys =
                    coordinatorProvider?.let { provider ->
                        { normalizedSenderKeys, nowEpochMillis ->
                            provider.get().purgeRemindersForNormalizedSenderKeys(
                                normalizedSenderKeys = normalizedSenderKeys,
                                nowEpochMillis = nowEpochMillis,
                            )
                        }
                    },
                nowEpochMillis = clockMillis(),
                savedContactMembershipChecker = savedContactMembershipChecker,
            )
        }
    }

    override suspend fun restoreKeywordSortingRulesBatch(rules: List<KeywordSortingRuleBackupRecord>): Int {
        if (rules.isEmpty()) return 0
        return withRestoreIoContext {
            val dao = databaseProvider.get().keywordSortingRuleDao()
            val entities =
                rules.map { record ->
                    KeywordSortingRuleEntity(
                        ruleId = record.ruleId,
                        keyword = record.keyword,
                        targetCategory = record.targetCategory,
                        customFolderName = record.customFolderName,
                        matchMode = record.matchMode,
                        isEnabled = record.isEnabled,
                        priority = record.priority,
                        createdAtEpochMs = record.createdAtEpochMs,
                        updatedAtEpochMs = record.updatedAtEpochMs,
                    )
                }
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertAll(chunk)
            }
            entities.size
        }
    }

    override suspend fun restoreCustomFoldersBatch(folders: List<CustomFolderBackupRecord>): Int {
        if (folders.isEmpty()) return 0
        return withRestoreIoContext {
            val dao = databaseProvider.get().customFolderDao()
            val entities =
                folders.map { record ->
                    CustomFolderEntity(
                        folderId = record.folderId,
                        displayName = record.displayName,
                        normalizedName = record.normalizedName,
                        createdAtEpochMillis = record.createdAtEpochMillis,
                        updatedAtEpochMillis = record.updatedAtEpochMillis,
                        iconKey = record.iconKey,
                        accentColorKey = record.accentColorKey,
                        sortOrder = record.sortOrder,
                    )
                }
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertFoldersInTransaction(chunk)
            }
            entities.size
        }
    }

    override suspend fun restoreStarredMessagesBatch(
        items: List<StarredMessageBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (items.isEmpty()) return 0
        return withRestoreIoContext {
            val entities =
                items.mapNotNull { record ->
                    val resolvedMessageId =
                        resolveRelinkedMessageId(
                            originalMessageId = record.messageId,
                            fingerprint = record.messageFingerprint,
                            protocol = record.protocol,
                            resolveSmsProviderId = resolveSmsProviderId,
                        ) ?: return@mapNotNull null
                    StarredMessageEntity(
                        messageId = resolvedMessageId,
                        starredAtEpochMillis = record.starredAtEpochMillis,
                    )
                }
            if (entities.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().starredMessageDao()
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.starAll(chunk)
            }
            entities.size
        }
    }

    override suspend fun restorePinnedMessagesBatch(
        items: List<PinnedMessageBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        if (items.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates = parsePinnedRestoreCandidates(items, resolveSmsProviderId)
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val db = databaseProvider.get()
            val vaultTrashDao = db.vaultTrashDao()
            val vaultSnapshot = loadPinnedRestoreVaultSnapshotOrNull(db, vaultTrashDao) ?: return@withRestoreIoContext 0
            val lookupState = loadPinnedRestoreVaultLookup(vaultTrashDao, candidates)
            val vaultedProviderThreadIds =
                resolveVaultedProviderThreadIds(vaultSnapshot, resolveThreadIdByNormalizedAddress)
            val survivingCandidates =
                candidates.filter { candidate ->
                    val key = candidate.protocol to candidate.providerId
                    key !in lookupState.tombstonedKeys && key !in lookupState.nonProviderBackedKeys
                }
            if (survivingCandidates.isEmpty()) return@withRestoreIoContext 0
            val providerThreadIds = resolveProviderThreadIdsBatch(survivingCandidates)
            val entities =
                collectNonVaultedRestoredPinnedEntities(
                    survivingCandidates = survivingCandidates,
                    lookupState = lookupState,
                    providerThreadIds = providerThreadIds,
                    vaultSnapshot = vaultSnapshot,
                    vaultedProviderThreadIds = vaultedProviderThreadIds,
                    resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
                )
            if (entities.isEmpty()) return@withRestoreIoContext 0
            val dao = db.pinnedMessageDao()
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.pinMessages(chunk)
            }
            entities.size
        }
    }

    override suspend fun currentOnDeviceVaultScope(): OnDeviceVaultScope? =
        withRestoreIoContext {
            val db = databaseProvider.get()
            val snapshot =
                loadPinnedRestoreVaultSnapshotOrNull(db, db.vaultTrashDao())
                    ?: return@withRestoreIoContext null
            val keys = LinkedHashSet<String>(snapshot.vaultedThreads.size + snapshot.vaultedNormalizedAddresses.size)
            for (rule in snapshot.vaultedThreads) {
                RestoreMetadataKeyNormalizer
                    .normalizeAddressOrGroupKeyOrNull(rule.normalizedAddressKey)
                    ?.let(keys::add)
            }
            for (address in snapshot.vaultedNormalizedAddresses) {
                RestoreMetadataKeyNormalizer
                    .normalizeAddressOrGroupKeyOrNull(address)
                    ?.let(keys::add)
            }
            OnDeviceVaultScope(
                conversationKeys = keys,
                threadIds = snapshot.vaultedThreadIds,
            )
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loadPinnedRestoreVaultSnapshotOrNull(
        db: PrivateSmsDatabase,
        vaultTrashDao: VaultTrashDao,
    ): VaultMembershipSnapshot? =
        try {
            VaultMembershipResolver(
                vaultTrashDao = vaultTrashDao,
                appMetadataDao = db.appMetadataDao(),
            ).loadSnapshot()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fail closed on database or JSON decode errors so Vault pins are never restored.
            null
        }

    private fun resolveVaultedProviderThreadIds(
        vaultSnapshot: VaultMembershipSnapshot,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Set<Long> {
        if (vaultSnapshot.vaultedNormalizedAddresses.isEmpty()) {
            return vaultSnapshot.vaultedThreadIds
        }
        return buildSet(vaultSnapshot.vaultedThreadIds.size + vaultSnapshot.vaultedNormalizedAddresses.size) {
            addAll(vaultSnapshot.vaultedThreadIds)
            for (normalizedAddress in vaultSnapshot.vaultedNormalizedAddresses) {
                resolveThreadIdByNormalizedAddress(normalizedAddress)
                    ?.takeIf { it > 0L }
                    ?.let(::add)
            }
        }
    }

    @Suppress("LongParameterList")
    private fun collectNonVaultedRestoredPinnedEntities(
        survivingCandidates: List<ParsedPinnedRestoreCandidate>,
        lookupState: PinnedRestoreVaultLookup,
        providerThreadIds: Map<Pair<MessageProtocol, Long>, Long>,
        vaultSnapshot: VaultMembershipSnapshot,
        vaultedProviderThreadIds: Set<Long>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): List<PinnedMessageEntity> {
        val entitiesByCompositeKey = LinkedHashMap<Pair<Long, String>, PinnedMessageEntity>(survivingCandidates.size)
        for (candidate in survivingCandidates) {
            val key = candidate.protocol to candidate.providerId
            val entity =
                buildRestoredPinnedEntity(
                    candidate = candidate,
                    lookupState = lookupState,
                    providerThreadId = providerThreadIds[key],
                    resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
                ) ?: continue
            if (isRestoredPinnedEntityVaulted(entity, candidate, lookupState, key, vaultSnapshot, vaultedProviderThreadIds)) {
                continue
            }
            val compositeKey = entity.threadId to entity.messageId
            val existing = entitiesByCompositeKey[compositeKey]
            if (existing == null || entity.pinnedAtEpochMillis >= existing.pinnedAtEpochMillis) {
                entitiesByCompositeKey[compositeKey] = entity
            }
        }
        return entitiesByCompositeKey.values.toList()
    }

    @Suppress("LongParameterList")
    private fun isRestoredPinnedEntityVaulted(
        entity: PinnedMessageEntity,
        candidate: ParsedPinnedRestoreCandidate,
        lookupState: PinnedRestoreVaultLookup,
        key: Pair<MessageProtocol, Long>,
        vaultSnapshot: VaultMembershipSnapshot,
        vaultedProviderThreadIds: Set<Long>,
    ): Boolean =
        entity.threadId in vaultedProviderThreadIds ||
            vaultSnapshot.isVaulted(entity.threadId, candidate.record.normalizedAddressKey) ||
            vaultSnapshot.isVaulted(entity.threadId, lookupState.metaNormalizedAddressByKey[key])

    private fun parsePinnedRestoreCandidates(
        items: List<PinnedMessageBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): List<ParsedPinnedRestoreCandidate> =
        items.mapNotNull { record ->
            val resolvedMessageId =
                resolveRelinkedMessageId(
                    originalMessageId = record.messageId,
                    fingerprint = record.messageFingerprint,
                    protocol = record.protocol,
                    resolveSmsProviderId = resolveSmsProviderId,
                ) ?: return@mapNotNull null
            val parsed = CanonicalMessageIdCodec.parse(resolvedMessageId) ?: return@mapNotNull null
            val protocol = toMessageProtocolOrNull(parsed.protocol) ?: return@mapNotNull null
            ParsedPinnedRestoreCandidate(
                record = record,
                resolvedMessageId = resolvedMessageId,
                protocol = protocol,
                providerId = parsed.providerId,
            )
        }

    private suspend fun loadPinnedRestoreVaultLookup(
        vaultTrashDao: VaultTrashDao,
        candidates: List<ParsedPinnedRestoreCandidate>,
    ): PinnedRestoreVaultLookup {
        val providerIdsByProtocol =
            candidates
                .groupBy({ it.protocol }, { it.providerId })
                .mapValues { (_, ids) -> ids.distinct() }
        val tombstonedKeys = HashSet<Pair<MessageProtocol, Long>>()
        val nonProviderBackedKeys = HashSet<Pair<MessageProtocol, Long>>()
        val providerBackedMetaKeys = HashSet<Pair<MessageProtocol, Long>>()
        val metaThreadIdByKey = HashMap<Pair<MessageProtocol, Long>, Long>()
        val metaNormalizedAddressByKey = HashMap<Pair<MessageProtocol, Long>, String>()

        for ((protocol, providerIds) in providerIdsByProtocol) {
            for (tombstone in vaultTrashDao.findTombstonesByProviderIds(protocol, providerIds)) {
                tombstonedKeys.add(protocol to tombstone.suppressedProviderId)
            }
            for (meta in vaultTrashDao.findByProviderMessages(protocol, providerIds)) {
                val providerId = meta.providerMessageId ?: continue
                val key = protocol to providerId
                if (meta.storageState != MessageStorageState.PROVIDER_BACKED) {
                    nonProviderBackedKeys.add(key)
                    continue
                }
                providerBackedMetaKeys.add(key)
                if (meta.threadId > 0L && key !in metaThreadIdByKey) {
                    metaThreadIdByKey[key] = meta.threadId
                }
                val normalizedAddr = meta.normalizedAddress.ifBlank { SenderAddressNormalizer.DEFAULT.normalize(meta.address) }
                if (normalizedAddr.isNotEmpty() && key !in metaNormalizedAddressByKey) {
                    metaNormalizedAddressByKey[key] = normalizedAddr
                }
            }
        }
        return PinnedRestoreVaultLookup(
            tombstonedKeys = tombstonedKeys,
            nonProviderBackedKeys = nonProviderBackedKeys,
            providerBackedMetaKeys = providerBackedMetaKeys,
            metaThreadIdByKey = metaThreadIdByKey,
            metaNormalizedAddressByKey = metaNormalizedAddressByKey,
        )
    }

    private fun buildRestoredPinnedEntity(
        candidate: ParsedPinnedRestoreCandidate,
        lookupState: PinnedRestoreVaultLookup,
        providerThreadId: Long?,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): PinnedMessageEntity? {
        val key = candidate.protocol to candidate.providerId
        val hasProviderBackedMeta = key in lookupState.providerBackedMetaKeys
        val record = candidate.record
        if (record.messageFingerprint.isNullOrBlank() &&
            providerThreadId == null &&
            !hasProviderBackedMeta
        ) {
            return null
        }
        val resolvedThreadId =
            providerThreadId
                ?: lookupState.metaThreadIdByKey[key]
                ?: record.normalizedAddressKey
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(resolveThreadIdByNormalizedAddress)
                    ?.takeIf { it > 0L }
                ?: return null
        return PinnedMessageEntity(
            threadId = resolvedThreadId,
            messageId = candidate.resolvedMessageId,
            previewText = record.previewText,
            messageTimestampEpochMillis = record.messageTimestampEpochMillis,
            pinnedAtEpochMillis = record.pinnedAtEpochMillis,
        )
    }

    private fun resolveProviderThreadIdsBatch(candidates: List<ParsedPinnedRestoreCandidate>): Map<Pair<MessageProtocol, Long>, Long> {
        val providerIdsByProtocol =
            candidates
                .filter { it.providerId > 0L }
                .groupBy({ it.protocol }, { it.providerId })
                .mapValues { (_, ids) -> ids.distinct() }
        if (providerIdsByProtocol.isEmpty()) return emptyMap()

        val resolved = HashMap<Pair<MessageProtocol, Long>, Long>()
        for ((protocol, providerIds) in providerIdsByProtocol) {
            resolveProtocolProviderThreadIds(protocol, providerIds, resolved)
        }
        return resolved
    }

    private fun resolveProtocolProviderThreadIds(
        protocol: MessageProtocol,
        providerIds: List<Long>,
        resolved: MutableMap<Pair<MessageProtocol, Long>, Long>,
    ) {
        var batchSupported = true
        for (chunk in providerIds.chunked(PINNED_PROVIDER_THREAD_LOOKUP_CHUNK_SIZE)) {
            if (batchSupported && tryQueryProviderThreadIdsChunk(protocol, chunk, resolved)) {
                continue
            }
            batchSupported = false
            for (providerId in chunk) {
                queryProviderThreadId(protocol, providerId)?.let { threadId ->
                    resolved[protocol to providerId] = threadId
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun tryQueryProviderThreadIdsChunk(
        protocol: MessageProtocol,
        chunk: List<Long>,
        resolved: MutableMap<Pair<MessageProtocol, Long>, Long>,
    ): Boolean {
        val contentUri =
            when (protocol) {
                MessageProtocol.SMS -> Telephony.Sms.CONTENT_URI
                MessageProtocol.MMS -> Telephony.Mms.CONTENT_URI
            }
        val idColumn =
            when (protocol) {
                MessageProtocol.SMS -> Telephony.Sms._ID
                MessageProtocol.MMS -> Telephony.Mms._ID
            }
        val threadIdColumn =
            when (protocol) {
                MessageProtocol.SMS -> Telephony.Sms.THREAD_ID
                MessageProtocol.MMS -> Telephony.Mms.THREAD_ID
            }
        val idSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "$idColumn IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()

        return try {
            context.contentResolver
                .query(
                    contentUri,
                    arrayOf(idColumn, threadIdColumn),
                    selection,
                    selectionArgs,
                    null,
                )?.use { cursor ->
                    readProviderThreadIdsCursor(cursor, protocol, idSet, resolved)
                } ?: false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun readProviderThreadIdsCursor(
        cursor: Cursor,
        protocol: MessageProtocol,
        idSet: Set<Long>,
        resolved: MutableMap<Pair<MessageProtocol, Long>, Long>,
    ): Boolean {
        val idColumn =
            when (protocol) {
                MessageProtocol.SMS -> Telephony.Sms._ID
                MessageProtocol.MMS -> Telephony.Mms._ID
            }
        val threadIdColumn =
            when (protocol) {
                MessageProtocol.SMS -> Telephony.Sms.THREAD_ID
                MessageProtocol.MMS -> Telephony.Mms.THREAD_ID
            }
        val idCol = cursor.getColumnIndex(idColumn)
        val threadIdCol = cursor.getColumnIndex(threadIdColumn)
        if (idCol < 0 || threadIdCol < 0) return false

        while (cursor.moveToNext()) {
            if (cursor.isNull(idCol) || cursor.isNull(threadIdCol)) continue
            val providerId = cursor.getLong(idCol)
            if (providerId !in idSet) continue
            val threadId = cursor.getLong(threadIdCol)
            if (threadId > 0L) {
                resolved[protocol to providerId] = threadId
            }
        }
        return true
    }

    private fun toMessageProtocolOrNull(protocol: String): MessageProtocol? =
        when (protocol) {
            CanonicalMessageIdCodec.PROTOCOL_SMS -> MessageProtocol.SMS
            CanonicalMessageIdCodec.PROTOCOL_MMS -> MessageProtocol.MMS
            else -> null
        }

    private fun queryProviderThreadId(
        protocol: MessageProtocol,
        providerId: Long,
    ): Long? {
        if (providerId <= 0L) return null
        val uri =
            when (protocol) {
                MessageProtocol.SMS -> ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId)
                MessageProtocol.MMS -> ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, providerId)
            }
        return runCatching {
            context.contentResolver
                .query(uri, arrayOf(Telephony.Sms.THREAD_ID), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) {
                        cursor.getLong(0).takeIf { it > 0L }
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    override suspend fun restoreSingleMessageOverridesBatch(
        items: List<SingleMessageOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (items.isEmpty()) return 0
        return withRestoreIoContext {
            val entities =
                items.mapNotNull { record ->
                    val resolvedMessageId =
                        resolveRelinkedMessageId(
                            originalMessageId = record.messageId,
                            fingerprint = record.messageFingerprint,
                            protocol = record.protocol,
                            resolveSmsProviderId = resolveSmsProviderId,
                        ) ?: return@mapNotNull null
                    SingleMessageOverrideEntity(
                        messageId = resolvedMessageId,
                        targetCategory = record.targetCategory,
                        customFolderName = record.customFolderName,
                        updatedAtEpochMs = record.updatedAtEpochMs,
                    )
                }
            if (entities.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().singleMessageOverrideDao()
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertOverridesInTransaction(chunk)
            }
            entities.size
        }
    }

    override suspend fun restoreThreadTriageStatesBatch(
        states: List<ThreadTriageStateBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int =
        restoreThreadTriageStatesBatch(
            states = states,
            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
            isConversationAllowed = null,
        )

    override suspend fun restoreThreadTriageStatesBatch(
        states: List<ThreadTriageStateBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int {
        if (states.isEmpty()) return 0
        return withRestoreIoContext {
            val entities =
                states.mapNotNull { record ->
                    val remappedKey =
                        remapThreadTriageKey(
                            rawThreadKey = record.threadKey,
                            normalizedAddressKey = record.normalizedAddressKey,
                            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
                            isConversationAllowed = isConversationAllowed,
                        ) ?: return@mapNotNull null
                    ThreadTriageStateEntity(
                        threadKey = remappedKey,
                        isPinned = record.isPinned,
                        pinnedAtMillis = record.pinnedAtMillis ?: 0L,
                        isStarred = record.isStarred,
                        isArchived = record.isArchived,
                        isMuted = record.isMuted,
                        updatedAtMillis = record.updatedAtMillis,
                    )
                }
            if (entities.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().threadTriageStateDao()
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertAll(chunk)
            }
            entities.size
        }
    }

    override suspend fun restoreConversationNotificationPreferencesBatch(
        preferences: List<ConversationNotificationPreferenceBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int =
        restoreConversationNotificationPreferencesBatch(
            preferences = preferences,
            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
            isConversationAllowed = null,
        )

    override suspend fun restoreConversationNotificationPreferencesBatch(
        preferences: List<ConversationNotificationPreferenceBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int {
        if (preferences.isEmpty()) return 0
        return withRestoreIoContext {
            val entities =
                preferences.mapNotNull { record ->
                    val remappedKey =
                        remapThreadTriageKey(
                            rawThreadKey = record.threadKey,
                            normalizedAddressKey = record.normalizedAddressKey,
                            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
                            isConversationAllowed = isConversationAllowed,
                        ) ?: return@mapNotNull null
                    val isMutedRecord =
                        record.isMuted ||
                            ConversationAlertLevel.fromStorageValue(record.alertLevel) == ConversationAlertLevel.MUTED
                    val mutedUntilEpochMillis =
                        if (isMutedRecord) {
                            record.mutedUntilEpochMillis?.takeIf { it > 0L }
                        } else {
                            null
                        }
                    val vibrationPattern =
                        ConversationVibrationPattern
                            .fromStorageValue(record.vibrationPattern)
                            .takeIf { it != ConversationVibrationPattern.DEFAULT }
                            ?.name
                    ConversationNotificationPreferenceEntity(
                        threadKey = remappedKey,
                        alertLevel = record.alertLevel,
                        isMuted = record.isMuted,
                        soundUri = record.soundUri,
                        vibrationEnabled = record.vibrationEnabled,
                        bypassDnd = record.bypassDnd,
                        customChannelId = null,
                        updatedAtEpochMillis = record.updatedAtEpochMillis,
                        mutedUntilEpochMillis = mutedUntilEpochMillis,
                        vibrationPattern = vibrationPattern,
                    )
                }
            if (entities.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().conversationNotificationPreferenceDao()
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertAll(chunk)
            }
            entities.size
        }
    }

    override suspend fun restoreThreadAutoDeleteTimersBatch(
        timers: List<ThreadAutoDeleteTimerBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int =
        restoreThreadAutoDeleteTimersBatch(
            timers = timers,
            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
            isConversationAllowed = null,
        )

    override suspend fun restoreThreadAutoDeleteTimersBatch(
        timers: List<ThreadAutoDeleteTimerBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int {
        if (timers.isEmpty()) return 0
        return withRestoreIoContext {
            val entities =
                timers.mapNotNull { record ->
                    val window = ThreadAutoDeleteWindow.fromDays(record.retentionDays)
                    val validDays = window.days ?: return@mapNotNull null
                    val remappedKey =
                        remapThreadTriageKey(
                            rawThreadKey = record.threadKey,
                            normalizedAddressKey = record.normalizedAddressKey,
                            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
                            isConversationAllowed = isConversationAllowed,
                        ) ?: return@mapNotNull null
                    ThreadAutoDeleteEntity(
                        threadKey = remappedKey,
                        retentionDays = validDays,
                        updatedAtEpochMillis = record.updatedAtEpochMillis,
                    )
                }
            if (entities.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().threadAutoDeleteDao()
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertAll(chunk)
            }
            entities.size
        }
    }

    override suspend fun restoreThreadCustomizationsBatch(
        customizations: List<ThreadCustomizationBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int =
        restoreThreadCustomizationsBatch(
            customizations = customizations,
            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
            isConversationAllowed = null,
        )

    override suspend fun restoreThreadCustomizationsBatch(
        customizations: List<ThreadCustomizationBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int {
        if (customizations.isEmpty()) return 0
        return withRestoreIoContext {
            val nowMs = System.currentTimeMillis()
            val entities = ArrayList<AppMetadataEntity>(customizations.size * 2)
            var restoredCount = 0
            for (record in customizations) {
                val remappedThreadKey =
                    remapThreadTriageKey(
                        rawThreadKey = record.threadKey,
                        normalizedAddressKey = record.normalizedAddressKey,
                        resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
                        isConversationAllowed = isConversationAllowed,
                    ) ?: continue
                val timestampMs = record.updatedAtEpochMillis.takeIf { it > 0L } ?: nowMs
                if (appendThreadCustomizationMetadataEntities(record, remappedThreadKey, timestampMs, entities)) {
                    restoredCount++
                }
            }
            if (entities.isEmpty()) return@withRestoreIoContext 0
            val metadataDao = databaseProvider.get().appMetadataDao()
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                metadataDao.upsertAll(chunk)
            }
            restoredCount
        }
    }

    private fun appendThreadCustomizationMetadataEntities(
        record: ThreadCustomizationBackupRecord,
        remappedThreadKey: String,
        timestampMs: Long,
        destination: MutableList<AppMetadataEntity>,
    ): Boolean {
        val initialSize = destination.size

        fun addEntry(
            prefix: String,
            value: String,
        ) {
            destination +=
                AppMetadataEntity(
                    metadataKey = "$prefix$remappedThreadKey",
                    metadataValue = value,
                    createdAtEpochMillis = timestampMs,
                    updatedAtEpochMillis = timestampMs,
                )
        }
        record.customGroupName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.take(MAX_GROUP_NAME_LENGTH)
            ?.let { addEntry(BackupSettingsAllowlist.GROUP_CUSTOM_NAME_KEY_PREFIX, it) }
        record.chatThemeColor
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { addEntry(BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX, it) }
        record.chatWallpaper
            ?.let(BackupSettingsAllowlist::normalizeBackupWallpaperValue)
            ?.let { addEntry(BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX, it) }
        record.repeatUnreadIntervalMinutes
            ?.takeIf { it in BackupSettingsAllowlist.REPEAT_UNREAD_INTERVAL_MINUTES_RANGE }
            ?.let { addEntry(BackupSettingsAllowlist.CHAT_REPEAT_INTERVAL_KEY_PREFIX, it.toString()) }
        record.pinnedSubscriptionId
            ?.takeIf { it >= 0 }
            ?.let { addEntry(BackupSettingsAllowlist.THREAD_SIM_KEY_PREFIX, it.toString()) }
        record.conversationSignatureOverride
            ?.let(BackupSettingsAllowlist::normalizeConversationSignatureOverrideValue)
            ?.let { addEntry(BackupSettingsAllowlist.THREAD_SIGNATURE_KEY_PREFIX, it) }
        return destination.size > initialSize
    }

    override suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int =
        restorePendingScheduledSmsBatch(
            records = records,
            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
            blobTable = emptyMap(),
            blobSource = null,
        ).restoredCount

    override suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): ScheduledSmsBatchRestoreResult =
        restorePendingScheduledSmsBatch(
            records = records,
            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
            blobTable = blobTable,
            blobSource = blobSource,
            isConversationAllowed = null,
        )

    @Suppress("TooGenericExceptionCaught")
    override suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): ScheduledSmsBatchRestoreResult {
        if (records.isEmpty()) return ScheduledSmsBatchRestoreResult()
        return withRestoreIoContext {
            val database = databaseProvider.get()
            val dao = database.scheduledMessageLedgerDao()
            val nowMs = clockMillis()
            var restoredCount = 0
            var armedScheduledCount = 0
            var attachmentsRestored = 0
            var missingAttachments = 0
            val warnings = mutableListOf<String>()

            for (chunk in records.chunked(DB_BATCH_CHUNK_SIZE)) {
                val stagedChunk =
                    stagePendingScheduledChunk(
                        chunk = chunk,
                        resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
                        blobTable = blobTable,
                        blobSource = blobSource,
                        nowMs = nowMs,
                        isConversationAllowed = isConversationAllowed,
                    )
                if (stagedChunk.isEmpty()) continue
                persistStagedPendingScheduledChunk(database = database, dao = dao, stagedChunk = stagedChunk)
                for (staged in stagedChunk) {
                    val outcome = staged.outcome
                    restoredCount++
                    if (outcome.armed) armedScheduledCount++
                    attachmentsRestored += outcome.attachmentsRestored
                    missingAttachments += outcome.missingAttachments
                    outcome.warning?.let { warnings.add(it) }
                }
            }
            if (armedScheduledCount > 0) {
                scheduleCoordinatorProvider?.get()?.let { coordinator ->
                    runCatching {
                        coordinator.reconcileAll(ReconcileReason.BACKUP_RESTORED, nowEpochMillis = nowMs)
                    }.onFailure {
                        logger.warn(event = "restore_scheduled_sms_reconcile_failed")
                    }
                }
            }
            ScheduledSmsBatchRestoreResult(
                restoredCount = restoredCount,
                attachmentsRestored = attachmentsRestored,
                missingAttachments = missingAttachments,
                warnings = warnings,
            )
        }
    }

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private suspend fun stagePendingScheduledChunk(
        chunk: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        nowMs: Long,
        isConversationAllowed: ((String) -> Boolean)? = null,
    ): List<StagedPendingScheduledRecord> {
        val stagedRecords = ArrayList<StagedPendingScheduledRecord>(chunk.size)
        val stagedPaths = ArrayList<String>()
        try {
            for (record in chunk) {
                val staged =
                    stageSinglePendingScheduledRecord(
                        record = record,
                        resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
                        blobTable = blobTable,
                        blobSource = blobSource,
                        nowMs = nowMs,
                        isConversationAllowed = isConversationAllowed,
                    ) ?: continue
                stagedRecords += staged
                staged.stagedAttachments.forEach { stagedPaths += it.relativeFilePath }
            }
            return stagedRecords
        } catch (t: Throwable) {
            deleteWrittenTinkAttachments(attachmentCrypto, stagedPaths)
            throw t
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun persistStagedPendingScheduledChunk(
        database: PrivateSmsDatabase,
        dao: com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao,
        stagedChunk: List<StagedPendingScheduledRecord>,
    ) {
        try {
            database.withTransaction {
                for (staged in stagedChunk) {
                    dao.replaceScheduledMessageWithPartsAndAttachments(
                        staged.messageEntity,
                        staged.partEntities,
                        staged.stagedAttachments,
                    )
                }
            }
        } catch (t: Throwable) {
            val stagedPaths = stagedChunk.flatMap { record -> record.stagedAttachments.map { it.relativeFilePath } }
            deleteWrittenTinkAttachments(attachmentCrypto, stagedPaths)
            throw t
        }
    }

    @Suppress("LongParameterList")
    private suspend fun stageSinglePendingScheduledRecord(
        record: PendingScheduledSmsBackupRecord,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        nowMs: Long,
        isConversationAllowed: ((String) -> Boolean)? = null,
    ): StagedPendingScheduledRecord? {
        if (record.scheduleUuid.isBlank() || record.recipientAddress.isBlank()) return null
        if (isConversationAllowed != null) {
            val conversationKey = RestoreMetadataKeyNormalizer.pendingScheduledSmsKeyOrNull(record) ?: return null
            if (!isConversationAllowed(conversationKey)) return null
        }
        val expectedAttachmentCount = if (record.isMms) maxOf(record.attachmentCount, record.attachments.size) else 0
        val attachmentOutcome =
            if (expectedAttachmentCount > 0) {
                restoreScheduledMmsAttachments(record, expectedAttachmentCount, blobTable, blobSource, nowMs)
            } else {
                ScheduledMmsAttachmentsRestoreOutcome()
            }
        val isFailedDueToMissingAttachments = attachmentOutcome.missingCount > 0
        val recurrence = NormalizedRecurrenceState.from(record)
        val holdReason = ScheduledRestoreHoldReason.resolve(record, recurrence, isFailedDueToMissingAttachments, nowMs)
        val entities =
            toRestoredScheduledEntities(
                record = record,
                recurrence = recurrence,
                resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
                expectedAttachmentCount = expectedAttachmentCount,
                failedMissingAttachments = isFailedDueToMissingAttachments,
                holdReason = holdReason,
                nowMs = nowMs,
            )
        if (entities == null) {
            deleteWrittenTinkAttachments(attachmentCrypto, attachmentOutcome.entities.map { it.relativeFilePath })
            return null
        }
        val (messageEntity, partEntities) = entities
        val stagedAttachments = if (isFailedDueToMissingAttachments) emptyList() else attachmentOutcome.entities
        return StagedPendingScheduledRecord(
            messageEntity = messageEntity,
            partEntities = partEntities,
            stagedAttachments = stagedAttachments,
            outcome =
                SingleScheduledRestoreOutcome(
                    armed = !isFailedDueToMissingAttachments && holdReason == null,
                    attachmentsRestored = stagedAttachments.size,
                    missingAttachments = attachmentOutcome.missingCount,
                    warning =
                        buildScheduledRestoreWarning(
                            record = record,
                            isFailedDueToMissingAttachments = isFailedDueToMissingAttachments,
                            missingAttachmentCount = attachmentOutcome.missingCount,
                            holdReason = holdReason,
                        ),
                ),
        )
    }

    private fun buildScheduledRestoreWarning(
        record: PendingScheduledSmsBackupRecord,
        isFailedDueToMissingAttachments: Boolean,
        missingAttachmentCount: Int,
        holdReason: ScheduledRestoreHoldReason?,
    ): String? =
        when {
            isFailedDueToMissingAttachments ->
                "Scheduled MMS ${record.scheduleUuid.take(SCHEDULE_WARNING_UUID_PREFIX_LEN)} " +
                    "was restored in FAILED state because $missingAttachmentCount " +
                    "attachment blob(s) were unavailable."
            holdReason != null -> {
                val kindLabel = if (record.isMms) "Scheduled MMS" else "Scheduled SMS"
                "$kindLabel ${record.scheduleUuid.take(SCHEDULE_WARNING_UUID_PREFIX_LEN)} ${holdReason.warningSuffix}"
            }
            else -> null
        }

    private suspend fun restoreScheduledMmsAttachments(
        record: PendingScheduledSmsBackupRecord,
        expectedCount: Int,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        nowMs: Long,
    ): ScheduledMmsAttachmentsRestoreOutcome {
        val crypto = attachmentCrypto
        val ordered = record.attachments.sortedBy { it.sortOrder }
        val canonicalScheduleUuid = record.scheduleUuid.trim().lowercase(Locale.ROOT)
        val restored = ArrayList<ScheduledMessageAttachmentEntity>(ordered.size)
        var missingCount = (expectedCount - ordered.size).coerceAtLeast(0)

        for (att in ordered) {
            val entity =
                try {
                    restoreSingleScheduledMmsAttachment(
                        scheduleUuid = record.scheduleUuid,
                        canonicalScheduleUuid = canonicalScheduleUuid,
                        att = att,
                        blobTable = blobTable,
                        blobSource = blobSource,
                        crypto = crypto,
                        nowMs = nowMs,
                    )
                } catch (ce: CancellationException) {
                    deleteWrittenTinkAttachments(crypto, restored.map { it.relativeFilePath })
                    throw ce
                }
            if (entity == null) {
                missingCount++
            } else {
                restored += entity
            }
        }
        if (missingCount > 0) {
            deleteWrittenTinkAttachments(crypto, restored.map { it.relativeFilePath })
            return ScheduledMmsAttachmentsRestoreOutcome(entities = emptyList(), missingCount = missingCount)
        }
        return ScheduledMmsAttachmentsRestoreOutcome(entities = restored, missingCount = 0)
    }

    @Suppress("TooGenericExceptionCaught", "LongParameterList", "ReturnCount")
    private suspend fun restoreSingleScheduledMmsAttachment(
        scheduleUuid: String,
        canonicalScheduleUuid: String,
        att: PendingScheduledMmsAttachmentBackupRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        crypto: TinkStreamingAttachmentCrypto?,
        nowMs: Long,
    ): ScheduledMessageAttachmentEntity? {
        if (blobSource == null || crypto == null) return null
        val sha =
            att.blobSha256
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.length == SHA256_HEX_LEN }
                ?: return null
        val blobRef = blobTable[sha] ?: return null
        if (!blobSource.blobExistsSuspend(blobRef)) return null

        val attachmentUuid = UUID.randomUUID().toString().lowercase(Locale.ROOT)
        val aad = "$SCHEDULED_MMS_AAD_PREFIX$canonicalScheduleUuid:$attachmentUuid"
        val encrypted =
            try {
                streamSidecarBlobToTinkAttachment(
                    blobSource = blobSource,
                    blobRef = blobRef,
                    blobSha256 = sha,
                    attachmentCrypto = crypto,
                    associatedData = aad,
                    ioDispatcher = dispatcherProvider.io,
                    attachmentFileStem = "$SCHEDULED_MMS_FILE_STEM_PREFIX$attachmentUuid",
                    subdirectory = TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME,
                    restoreContextLabel = "scheduled MMS restore",
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                return null
            }
        return ScheduledMessageAttachmentEntity(
            attachmentUuid = attachmentUuid,
            scheduleUuid = scheduleUuid,
            sortOrder = att.sortOrder,
            contentType = att.contentType,
            displayName = att.displayName.takeIf { it.isNotBlank() } ?: DEFAULT_SCHEDULED_ATTACHMENT_NAME,
            relativeFilePath = encrypted.relativeFilePath,
            plaintextSha256 = encrypted.plaintextSha256,
            ciphertextSha256 = encrypted.ciphertextSha256,
            plaintextByteSize = encrypted.plaintextByteSize,
            associatedData = encrypted.associatedData,
            createdAtEpochMillis = nowMs,
        )
    }

    @Suppress("LongParameterList")
    private fun toRestoredScheduledEntities(
        record: PendingScheduledSmsBackupRecord,
        recurrence: NormalizedRecurrenceState,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        expectedAttachmentCount: Int = 0,
        failedMissingAttachments: Boolean = false,
        holdReason: ScheduledRestoreHoldReason? = null,
        nowMs: Long = clockMillis(),
    ): Pair<ScheduledMessageEntity, List<ScheduledMessagePartEntity>>? {
        if (record.scheduleUuid.isBlank() || record.recipientAddress.isBlank()) return null
        val groupRecipients = record.groupRecipients.map { it.trim() }.filter { it.isNotEmpty() }
        val remappedConversationId =
            resolveRestoredScheduledConversationId(
                record = record,
                groupRecipients = groupRecipients,
                resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
            )
        val targetState =
            when {
                failedMissingAttachments -> ScheduledMessageState.FAILED.name
                holdReason != null -> ScheduledMessageState.NEEDS_ATTENTION.name
                else -> ScheduledMessageState.SCHEDULED.name
            }
        val messageEntity =
            ScheduledMessageEntity(
                scheduleUuid = record.scheduleUuid,
                conversationId = remappedConversationId,
                recipientAddress = record.recipientAddress,
                recipientDisplayName = record.recipientDisplayName,
                bodyText = record.bodyText,
                subId = record.subId,
                simLabel = record.simLabel,
                scheduledForEpochMillis = record.scheduledForEpochMillis,
                exactAlarmGranted = record.exactAlarmGranted,
                state = targetState,
                attemptCount = 0,
                providerMessageUri = null,
                createdAtEpochMillis = record.createdAtEpochMillis,
                updatedAtEpochMillis = if (failedMissingAttachments || holdReason != null) nowMs else record.updatedAtEpochMillis,
                recurrenceRule = recurrence.rule,
                recurrenceEndEpochMillis = recurrence.endEpochMillis,
                recurrenceMaxOccurrences = recurrence.maxOccurrences,
                recurrenceCompletedCount = recurrence.completedCount,
                isMms = record.isMms,
                mmsSubject = if (record.isMms) record.mmsSubject else null,
                groupRecipientsJson = if (record.isMms) ScheduledMessageRecipientsCodec.encode(groupRecipients) else null,
                attachmentCount = if (record.isMms) expectedAttachmentCount else 0,
                askBeforeSending = record.askBeforeSending,
            )
        val partEntities = buildRestoredScheduledParts(record, failedMissingAttachments, holdReason, nowMs)
        return messageEntity to partEntities
    }

    private fun resolveRestoredScheduledConversationId(
        record: PendingScheduledSmsBackupRecord,
        groupRecipients: List<String>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Long {
        val normalizedAddr =
            if (groupRecipients.size > 1) {
                canonicalMmsThreadAddressKey(groupRecipients, addressNormalizer)
            } else {
                record.normalizedRecipientAddress?.trim()?.takeIf { it.isNotEmpty() }
                    ?: addressNormalizer.normalize(record.recipientAddress).takeIf { it.isNotEmpty() }
            }
        return normalizedAddr?.let { resolveThreadIdByNormalizedAddress(it) }?.takeIf { it > 0L }
            ?: record.conversationId
    }

    private fun buildRestoredScheduledParts(
        record: PendingScheduledSmsBackupRecord,
        failedMissingAttachments: Boolean,
        holdReason: ScheduledRestoreHoldReason?,
        nowMs: Long,
    ): List<ScheduledMessagePartEntity> {
        val failureReason =
            when {
                failedMissingAttachments -> ScheduledSmsRadioDispatcher.FAILURE_REASON_STAGED_ATTACHMENT_UNAVAILABLE
                holdReason != null -> holdReason.failureReason
                else -> null
            }
        val markPartsFailed = failureReason != null
        if (record.parts.isEmpty() && markPartsFailed) {
            return listOf(
                ScheduledMessagePartEntity(
                    scheduleUuid = record.scheduleUuid,
                    partIndex = 0,
                    totalParts = 1,
                    charStartOffset = 0,
                    charEndOffset = record.bodyText.length,
                    state = ScheduledMessagePartState.FAILED.name,
                    requestCode = 0,
                    attemptCount = 0,
                    dispatchedAtEpochMillis = null,
                    completedAtEpochMillis = nowMs,
                    radioResultCode = null,
                    failureReason = failureReason,
                    createdAtEpochMillis = record.createdAtEpochMillis,
                    updatedAtEpochMillis = nowMs,
                ),
            )
        }
        return record.parts.map { part ->
            ScheduledMessagePartEntity(
                scheduleUuid = record.scheduleUuid,
                partIndex = part.partIndex,
                totalParts = part.totalParts,
                charStartOffset = part.charStartOffset,
                charEndOffset = part.charEndOffset,
                state = if (markPartsFailed) ScheduledMessagePartState.FAILED.name else part.state,
                requestCode = part.requestCode,
                attemptCount = 0,
                dispatchedAtEpochMillis = null,
                completedAtEpochMillis = if (markPartsFailed) nowMs else null,
                radioResultCode = null,
                failureReason = failureReason,
                createdAtEpochMillis = part.createdAtEpochMillis,
                updatedAtEpochMillis = if (markPartsFailed) nowMs else part.updatedAtEpochMillis,
            )
        }
    }

    private fun remapThreadTriageKey(
        rawThreadKey: String,
        normalizedAddressKey: String?,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)? = null,
    ): String? {
        val trimmedKey = rawThreadKey.trim()
        if (trimmedKey.isEmpty()) return null
        if (isConversationAllowed != null) {
            val conversationKey =
                RestoreMetadataKeyNormalizer.threadRecordKeyOrNull(trimmedKey, normalizedAddressKey)
                    ?: return null
            if (!isConversationAllowed(conversationKey)) return null
        }
        if (!trimmedKey.startsWith(THREAD_KEY_PREFIX)) {
            return trimmedKey
        }
        val addressKey = normalizedAddressKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val targetThreadId = resolveThreadIdByNormalizedAddress(addressKey)?.takeIf { it > 0L } ?: return null
        return "$THREAD_KEY_PREFIX$targetThreadId"
    }

    private fun resolveProviderIdByFingerprint(
        fingerprint: String?,
        protocol: String?,
        resolveSmsProviderId: (String) -> Long?,
    ): Long? {
        val fp = fingerprint?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            protocol.equals(CanonicalMessageIdCodec.PROTOCOL_MMS, ignoreCase = true) ->
                mmsAndVaultHelper.findMmsProviderIdByFingerprint(fp)
            protocol.equals(CanonicalMessageIdCodec.PROTOCOL_SMS, ignoreCase = true) ->
                resolveSmsProviderId(fp)
            protocol.isNullOrBlank() ->
                resolveSmsProviderId(fp) ?: mmsAndVaultHelper.findMmsProviderIdByFingerprint(fp)
            else -> null
        }
    }

    private fun resolveRelinkedMessageId(
        originalMessageId: String,
        fingerprint: String?,
        protocol: String?,
        resolveSmsProviderId: (String) -> Long?,
    ): String? {
        val fp = fingerprint?.trim()?.takeIf { it.isNotEmpty() }
        if (fp == null) {
            return originalMessageId.trim().takeIf { it.isNotEmpty() }
        }
        val resolvedProviderId = resolveProviderIdByFingerprint(fp, protocol, resolveSmsProviderId) ?: return null
        return CanonicalMessageIdCodec.formatForProtocol(
            originalMessageId = originalMessageId,
            protocol = protocol,
            newProviderId = resolvedProviderId,
        )
    }

    private fun resolveRelinkedTransactionId(
        originalTransactionId: String,
        fingerprint: String?,
        protocol: String?,
        resolveSmsProviderId: (String) -> Long?,
    ): String? {
        val fp = fingerprint?.trim()?.takeIf { it.isNotEmpty() }
        if (fp == null) {
            return originalTransactionId.trim().takeIf { it.isNotEmpty() }
        }
        val resolvedProviderId = resolveProviderIdByFingerprint(fp, protocol, resolveSmsProviderId) ?: return null
        return CanonicalMessageIdCodec.formatTransactionIdForProtocol(
            originalTransactionId = originalTransactionId,
            protocol = protocol,
            newProviderId = resolvedProviderId,
        )
    }

    override suspend fun classifySmsForPreview(record: SmsMessageRecord): SmsPreviewMatchStatus =
        withRestoreIoContext {
            classifySmsForPreviewInIndex(getOrCreateSessionIndex(), record)
        }

    override suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean =
        withRestoreIoContext {
            hasSmsConflictInIndex(getOrCreateSessionIndex(), record)
        }

    private fun classifySmsForPreviewInIndex(
        index: SmsRestoreSessionIndex,
        record: SmsMessageRecord,
    ): SmsPreviewMatchStatus {
        val fp = MessageDeduplicator.messageFingerprint(record)
        if (index.providerIdByFingerprint.containsKey(fp)) {
            return SmsPreviewMatchStatus.EXACT_DUPLICATE
        }
        val slotKey = MessageDeduplicator.slotIdentityKey(record)
        return if (index.providerIdBySlot.containsKey(slotKey)) {
            SmsPreviewMatchStatus.SLOT_CONFLICT
        } else {
            SmsPreviewMatchStatus.NEW
        }
    }

    private fun hasSmsConflictInIndex(
        index: SmsRestoreSessionIndex,
        record: SmsMessageRecord,
    ): Boolean = classifySmsForPreviewInIndex(index, record) == SmsPreviewMatchStatus.SLOT_CONFLICT

    override suspend fun currentMessages(): List<SmsMessageRecord> =
        withRestoreIoContext {
            try {
                BackupDeviceDataReader.readTelephonySmsMessages(context.contentResolver)
            } catch (_: SecurityException) {
                emptyList()
            }
        }

    override suspend fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        mergeSmsBatch(messages, ConflictResolutionPolicy.KEEP_EXISTING)
    }

    override suspend fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats =
        withRestoreIoContext {
            mergeSmsBatchWithIndex(getOrCreateSessionIndex(), batch.map { it to null }, conflictPolicy)
        }

    private class BatchMergeState {
        var insertedCount = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0
        val metadataLinksToPersist = mutableListOf<ClassificationMetadataLink>()
        val pendingInserts = ArrayList<PendingInsert>(INSERT_BATCH_CHUNK_SIZE)
        val pendingInsertFingerprints = HashSet<String>(INSERT_BATCH_CHUNK_SIZE * 2)
        val pendingInsertSlots = HashSet<String>(INSERT_BATCH_CHUNK_SIZE * 2)
        val pendingOverwrites = ArrayList<PendingOverwrite>(INSERT_BATCH_CHUNK_SIZE)
        val pendingOverwriteFingerprints = HashSet<String>(INSERT_BATCH_CHUNK_SIZE * 2)
        val pendingOverwriteSlots = HashSet<String>(INSERT_BATCH_CHUNK_SIZE * 2)
    }

    private suspend fun mergeSmsBatchWithIndex(
        index: SmsRestoreSessionIndex,
        batch: List<Pair<SmsMessageRecord, String?>>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats =
        withRestoreIoContext {
            if (!smsRoleController.isSmsRoleHeld()) {
                logger.warn(event = "restore_sms_skipped_not_default_role")
                return@withRestoreIoContext SmsBatchMergeStats()
            }

            val state = BatchMergeState()
            for ((incoming, customFolderName) in batch) {
                processIncomingSmsInBatch(incoming, customFolderName, index, conflictPolicy, state)
            }
            flushPendingInsertBatch(index, state)
            flushPendingOverwriteBatch(index, state)

            if (state.metadataLinksToPersist.isNotEmpty()) {
                persistClassificationMetadata(state.metadataLinksToPersist)
            }

            logger.info(
                event = "restore_telephony_persisted",
                attributes =
                    mapOf(
                        "insertedCount" to state.insertedCount.toString(),
                        "duplicatesSkipped" to state.duplicatesSkipped.toString(),
                        "conflictsOverwritten" to state.conflictsOverwritten.toString(),
                    ),
            )

            SmsBatchMergeStats(
                inserted = state.insertedCount,
                duplicatesSkipped = state.duplicatesSkipped,
                conflictsPreserved = state.conflictsPreserved,
                conflictsOverwritten = state.conflictsOverwritten,
            )
        }

    private fun processIncomingSmsInBatch(
        incoming: SmsMessageRecord,
        customFolderName: String?,
        index: SmsRestoreSessionIndex,
        conflictPolicy: ConflictResolutionPolicy,
        state: BatchMergeState,
    ) {
        val fp = MessageDeduplicator.messageFingerprint(incoming)
        val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
        if (fp in state.pendingInsertFingerprints || slotKey in state.pendingInsertSlots) {
            flushPendingInsertBatch(index, state)
        }
        if (fp in state.pendingOverwriteFingerprints || slotKey in state.pendingOverwriteSlots) {
            flushPendingOverwriteBatch(index, state)
        }

        if (index.providerIdByFingerprint.containsKey(fp)) {
            state.duplicatesSkipped++
            val existingLocalId = index.providerIdByFingerprint[fp]
            if (existingLocalId != null && hasRestorableClassificationMetadata(incoming, customFolderName)) {
                state.metadataLinksToPersist += ClassificationMetadataLink(existingLocalId, incoming, customFolderName)
            }
            return
        }

        if (index.providerIdBySlot.containsKey(slotKey)) {
            handleSlotConflictInBatch(incoming, customFolderName, fp, slotKey, index, conflictPolicy, state)
            return
        }

        state.pendingInserts.add(
            PendingInsert(
                incoming = incoming,
                customFolderName = customFolderName,
                fingerprint = fp,
                slotKey = slotKey,
                values = toSmsContentValues(incoming),
            ),
        )
        state.pendingInsertFingerprints.add(fp)
        state.pendingInsertSlots.add(slotKey)
        if (state.pendingInserts.size >= INSERT_BATCH_CHUNK_SIZE) {
            flushPendingInsertBatch(index, state)
        }
    }

    @Suppress("LongParameterList")
    private fun handleSlotConflictInBatch(
        incoming: SmsMessageRecord,
        customFolderName: String?,
        fp: String,
        slotKey: String,
        index: SmsRestoreSessionIndex,
        conflictPolicy: ConflictResolutionPolicy,
        state: BatchMergeState,
    ) {
        if (conflictPolicy != ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
            state.conflictsPreserved++
            return
        }
        val existingId = index.providerIdBySlot[slotKey]
        val oldFp = index.fingerprintBySlot[slotKey]
        state.pendingOverwrites.add(
            PendingOverwrite(
                existingId = existingId,
                oldFingerprint = oldFp,
                incoming = incoming,
                customFolderName = customFolderName,
                fingerprint = fp,
                slotKey = slotKey,
                values = toSmsContentValues(incoming),
            ),
        )
        state.pendingOverwriteFingerprints.add(fp)
        if (oldFp != null) {
            state.pendingOverwriteFingerprints.add(oldFp)
        }
        state.pendingOverwriteSlots.add(slotKey)
        if (state.pendingOverwrites.size >= INSERT_BATCH_CHUNK_SIZE) {
            flushPendingOverwriteBatch(index, state)
        }
    }

    private fun recordOverwrittenRow(
        item: PendingOverwrite,
        providerMessageId: Long?,
        index: SmsRestoreSessionIndex,
        state: BatchMergeState,
    ) {
        state.conflictsOverwritten++
        if (item.oldFingerprint != null) {
            index.providerIdByFingerprint.remove(item.oldFingerprint)
        }
        index.providerIdByFingerprint[item.fingerprint] = providerMessageId
        index.providerIdBySlot[item.slotKey] = providerMessageId
        index.fingerprintBySlot[item.slotKey] = item.fingerprint
        if (providerMessageId != null && hasRestorableClassificationMetadata(item.incoming, item.customFolderName)) {
            state.metadataLinksToPersist += ClassificationMetadataLink(providerMessageId, item.incoming, item.customFolderName)
        }
    }

    private fun recordInsertedRow(
        item: PendingInsert,
        insertedUri: Uri?,
        index: SmsRestoreSessionIndex,
        state: BatchMergeState,
    ) {
        if (insertedUri == null) return
        state.insertedCount++
        val newLocalId = parseInsertedId(insertedUri)
        index.providerIdByFingerprint[item.fingerprint] = newLocalId
        index.providerIdBySlot[item.slotKey] = newLocalId
        index.fingerprintBySlot[item.slotKey] = item.fingerprint
        index.hasInsertedSinceThreadScan = true
        if (newLocalId != null && hasRestorableClassificationMetadata(item.incoming, item.customFolderName)) {
            state.metadataLinksToPersist += ClassificationMetadataLink(newLocalId, item.incoming, item.customFolderName)
        }
    }

    private fun refreshThreadIdMap(index: SmsRestoreSessionIndex) {
        runCatching {
            querySmsThreadRefreshCursor(index.lastIndexedSmsId)?.use { cursor ->
                val idCol = cursor.getColumnIndex(Telephony.Sms._ID)
                val threadIdCol = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                val addressCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                if (threadIdCol < 0 || addressCol < 0) return@use
                while (cursor.moveToNext()) {
                    val smsId = cursor.getLongOrNull(idCol)
                    if (smsId != null && smsId > index.lastIndexedSmsId) {
                        index.lastIndexedSmsId = smsId
                    }
                    val threadId = cursor.getLongOrNull(threadIdCol) ?: continue
                    if (threadId <= 0L) continue
                    val normalized = addressNormalizer.normalize(cursor.getStringOrEmpty(addressCol))
                    if (normalized.isNotEmpty()) {
                        index.threadIdByNormalizedAddress[normalized] = threadId
                    }
                }
            }
        }
        indexMmsThreads(index, incremental = true)
    }

    private fun querySmsThreadRefreshCursor(lastIndexedSmsId: Long): Cursor? {
        val selection = if (lastIndexedSmsId > 0L) "${Telephony.Sms._ID} > ?" else null
        val selectionArgs = if (lastIndexedSmsId > 0L) arrayOf(lastIndexedSmsId.toString()) else null
        return try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                THREAD_ADDRESS_PROJECTION,
                selection,
                selectionArgs,
                null,
            )
        } catch (_: IllegalArgumentException) {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                THREAD_ADDRESS_PROJECTION,
                null,
                null,
                null,
            )
        }
    }

    private fun indexMmsThreads(
        index: SmsRestoreSessionIndex,
        incremental: Boolean = false,
    ) {
        val minMmsId = if (incremental) index.lastIndexedMmsId else 0L
        val mmsCursor = queryMmsThreadCursor(minMmsId) ?: return
        val representativeMmsIdByThreadId = collectUnindexedMmsRepresentativeIds(mmsCursor, index)
        if (representativeMmsIdByThreadId.isEmpty()) return
        val addressesByMmsId =
            MmsThreadAddressBatchResolver.resolveMmsAddressesBatch(
                contentResolver = context.contentResolver,
                mmsIds = representativeMmsIdByThreadId.values.toList(),
            )
        for ((threadId, mmsId) in representativeMmsIdByThreadId) {
            val rawAddresses = addressesByMmsId[mmsId].orEmpty()
            val canonicalKey = canonicalMmsThreadAddressKey(rawAddresses, addressNormalizer) ?: continue
            index.threadIdByNormalizedAddress.putIfAbsent(canonicalKey, threadId)
            index.indexedMmsThreadIds.add(threadId)
        }
    }

    private fun collectUnindexedMmsRepresentativeIds(
        mmsCursor: Cursor,
        index: SmsRestoreSessionIndex,
    ): LinkedHashMap<Long, Long> {
        val representativeMmsIdByThreadId = LinkedHashMap<Long, Long>()
        mmsCursor.use { cursor ->
            val idCol = cursor.getColumnIndex(Telephony.Mms._ID)
            val threadIdCol = cursor.getColumnIndex(Telephony.Mms.THREAD_ID)
            if (idCol < 0 || threadIdCol < 0) return representativeMmsIdByThreadId
            while (cursor.moveToNext()) {
                val mmsId = cursor.getLongOrNull(idCol) ?: -1L
                val threadId = cursor.getLongOrNull(threadIdCol) ?: -1L
                if (mmsId > index.lastIndexedMmsId) {
                    index.lastIndexedMmsId = mmsId
                }
                if (mmsId > 0L && threadId > 0L && threadId !in index.indexedMmsThreadIds) {
                    representativeMmsIdByThreadId.putIfAbsent(threadId, mmsId)
                }
            }
        }
        return representativeMmsIdByThreadId
    }

    private fun queryMmsThreadCursor(minMmsId: Long = 0L): Cursor? {
        val selection = if (minMmsId > 0L) "${Telephony.Mms._ID} > ?" else null
        val selectionArgs = if (minMmsId > 0L) arrayOf(minMmsId.toString()) else null
        return try {
            try {
                context.contentResolver.query(
                    Telephony.Mms.CONTENT_URI,
                    MMS_THREAD_PROJECTION,
                    selection,
                    selectionArgs,
                    null,
                )
            } catch (_: IllegalArgumentException) {
                context.contentResolver.query(Telephony.Mms.CONTENT_URI, null, null, null, null)
            }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun flushPendingInsertBatch(
        index: SmsRestoreSessionIndex,
        state: BatchMergeState,
    ) {
        if (state.pendingInserts.isEmpty()) return
        val results = tryApplyInsertBatch(state.pendingInserts)
        if (results != null) {
            for (i in state.pendingInserts.indices) {
                recordInsertedRow(state.pendingInserts[i], results.getOrNull(i)?.uri, index, state)
            }
        } else {
            for (item in state.pendingInserts) {
                val insertedUri =
                    runCatching {
                        context.contentResolver.insert(Telephony.Sms.CONTENT_URI, item.values)
                    }.getOrNull()
                recordInsertedRow(item, insertedUri, index, state)
            }
        }
        state.pendingInserts.clear()
        state.pendingInsertFingerprints.clear()
        state.pendingInsertSlots.clear()
    }

    private fun flushPendingOverwriteBatch(
        index: SmsRestoreSessionIndex,
        state: BatchMergeState,
    ) {
        if (state.pendingOverwrites.isEmpty()) return
        val batchable = state.pendingOverwrites.filter { it.existingId != null }
        val results = if (batchable.isNotEmpty()) tryApplyOverwriteBatch(batchable) else null
        var batchIdx = 0
        for (item in state.pendingOverwrites) {
            val batchResult =
                if (item.existingId != null) {
                    val result = results?.getOrNull(batchIdx)
                    batchIdx++
                    result
                } else {
                    null
                }
            val updatedCount = batchResult?.count ?: 0
            if (updatedCount > 0) {
                recordOverwrittenRow(item, item.existingId, index, state)
            } else {
                val fallback =
                    overwriteConflictingRow(
                        existingId = item.existingId,
                        incoming = item.incoming,
                        skipUpdateAttempt = batchResult != null,
                    )
                if (fallback.succeeded) {
                    recordOverwrittenRow(item, fallback.providerMessageId, index, state)
                }
            }
        }
        state.pendingOverwrites.clear()
        state.pendingOverwriteFingerprints.clear()
        state.pendingOverwriteSlots.clear()
    }

    private fun tryApplyOverwriteBatch(pendingOverwrites: List<PendingOverwrite>): Array<android.content.ContentProviderResult>? {
        val authority = Telephony.Sms.CONTENT_URI.authority ?: return null
        val ops = ArrayList<ContentProviderOperation>(pendingOverwrites.size)
        for (item in pendingOverwrites) {
            val existingId = item.existingId ?: return null
            val targetUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, existingId)
            ops.add(
                ContentProviderOperation
                    .newUpdate(targetUri)
                    .withValues(item.values)
                    .build(),
            )
        }
        return try {
            context.contentResolver.applyBatch(authority, ops)
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: OperationApplicationException) {
            null
        } catch (_: RemoteException) {
            null
        }
    }

    private fun tryApplyInsertBatch(pendingInserts: List<PendingInsert>): Array<android.content.ContentProviderResult>? {
        val authority = Telephony.Sms.CONTENT_URI.authority ?: return null
        val ops = ArrayList<ContentProviderOperation>(pendingInserts.size)
        for (item in pendingInserts) {
            ops.add(
                ContentProviderOperation
                    .newInsert(Telephony.Sms.CONTENT_URI)
                    .withValues(item.values)
                    .build(),
            )
        }
        return try {
            context.contentResolver.applyBatch(authority, ops)
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: OperationApplicationException) {
            null
        }
    }

    private data class OverwriteOutcome(
        val succeeded: Boolean,
        val providerMessageId: Long?,
    )

    private fun overwriteConflictingRow(
        existingId: Long?,
        incoming: SmsMessageRecord,
        skipUpdateAttempt: Boolean = false,
    ): OverwriteOutcome {
        val values = toSmsContentValues(incoming)
        if (existingId != null) {
            val targetUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, existingId)
            if (!skipUpdateAttempt) {
                val updatedRows =
                    runCatching {
                        context.contentResolver.update(targetUri, values, null, null)
                    }.getOrDefault(0)
                if (updatedRows > 0) {
                    return OverwriteOutcome(succeeded = true, providerMessageId = existingId)
                }
            }
            runCatching {
                context.contentResolver.delete(targetUri, null, null)
            }
        }
        val insertedUri =
            runCatching {
                context.contentResolver.insert(Telephony.Sms.CONTENT_URI, values)
            }.getOrNull() ?: return OverwriteOutcome(succeeded = false, providerMessageId = null)
        return OverwriteOutcome(succeeded = true, providerMessageId = parseInsertedId(insertedUri))
    }

    private fun getOrCreateSessionIndex(): SmsRestoreSessionIndex =
        synchronized(sessionLock) {
            val cached = sessionIndex
            if (cached != null) {
                return cached
            }
            val built = buildStreamingSessionIndex()
            if (sessionActive) {
                sessionIndex = built
            }
            built
        }

    private data class SmsIndexColumnIndices(
        val idCol: Int,
        val threadIdCol: Int,
        val addressCol: Int,
        val bodyCol: Int,
        val dateCol: Int,
        val dateSentCol: Int,
        val typeCol: Int,
    )

    private fun buildStreamingSessionIndex(): SmsRestoreSessionIndex {
        val cursor = querySmsIndexCursor()
        val index = cursor?.use(::populateSmsSessionIndex) ?: emptySessionIndex()
        indexMmsThreads(index)
        return index
    }

    private fun populateSmsSessionIndex(cursor: Cursor): SmsRestoreSessionIndex {
        if (!cursor.moveToFirst()) return emptySessionIndex()
        val initialCapacity = (cursor.count.coerceAtLeast(16) * 4) / 3 + 1
        val built =
            SmsRestoreSessionIndex(
                providerIdByFingerprint = HashMap(initialCapacity),
                providerIdBySlot = HashMap(initialCapacity),
                fingerprintBySlot = HashMap(initialCapacity),
                threadIdByNormalizedAddress = HashMap(),
            )
        val cols =
            SmsIndexColumnIndices(
                idCol = cursor.getColumnIndex(Telephony.Sms._ID),
                threadIdCol = cursor.getColumnIndex(Telephony.Sms.THREAD_ID),
                addressCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS),
                bodyCol = cursor.getColumnIndex(Telephony.Sms.BODY),
                dateCol = cursor.getColumnIndex(Telephony.Sms.DATE),
                dateSentCol = cursor.getColumnIndex(Telephony.Sms.DATE_SENT),
                typeCol = cursor.getColumnIndex(Telephony.Sms.TYPE),
            )
        do {
            indexSmsCursorRow(cursor, cols, built)
        } while (cursor.moveToNext())
        return built
    }

    private fun emptySessionIndex(): SmsRestoreSessionIndex =
        SmsRestoreSessionIndex(
            providerIdByFingerprint = HashMap(),
            providerIdBySlot = HashMap(),
            fingerprintBySlot = HashMap(),
            threadIdByNormalizedAddress = HashMap(),
        )

    private fun querySmsIndexCursor(): Cursor? =
        try {
            try {
                context.contentResolver.query(Telephony.Sms.CONTENT_URI, INDEX_SMS_PROJECTION, null, null, null)
            } catch (_: IllegalArgumentException) {
                context.contentResolver.query(Telephony.Sms.CONTENT_URI, null, null, null, null)
            }
        } catch (_: SecurityException) {
            null
        }

    private fun indexSmsCursorRow(
        c: Cursor,
        cols: SmsIndexColumnIndices,
        index: SmsRestoreSessionIndex,
    ) {
        val id = c.getLongOrNull(cols.idCol)
        if (id != null && id > index.lastIndexedSmsId) {
            index.lastIndexedSmsId = id
        }
        val threadId = c.getLongOrNull(cols.threadIdCol)
        val address = c.getStringOrEmpty(cols.addressCol).trim()
        val body = c.getStringOrEmpty(cols.bodyCol)
        val date = c.getLongOrDefault(cols.dateCol, 0L)
        val dateSent = c.getLongOrDefault(cols.dateSentCol, 0L)
        val effectiveDate = if (date > 0L) date else dateSent
        val rawType = c.getIntOrDefault(cols.typeCol, Telephony.Sms.MESSAGE_TYPE_INBOX)
        val messageType = if (rawType > 0) rawType else Telephony.Sms.MESSAGE_TYPE_INBOX

        val fp = MessageDeduplicator.messageFingerprint(address, effectiveDate, body, messageType)
        val slot = MessageDeduplicator.slotIdentityKey(address, effectiveDate, messageType)
        index.providerIdByFingerprint[fp] = id
        index.providerIdBySlot[slot] = id
        index.fingerprintBySlot[slot] = fp
        if (threadId != null && threadId > 0L) {
            val normalizedAddress = addressNormalizer.normalize(address)
            if (normalizedAddress.isNotEmpty()) {
                index.threadIdByNormalizedAddress[normalizedAddress] = threadId
            }
        }
    }

    override suspend fun currentSenderRules(): List<SenderRuleRecord> =
        withRestoreIoContext {
            val db = databaseProvider.get()
            db.scopedMoveRuleDao().getAllRules().map { it.toSenderRuleRecord() }
        }

    override suspend fun replaceSenderRules(rules: List<SenderRuleRecord>) {
        replaceSenderRules(rules = rules, isAddressVaulted = null)
    }

    override suspend fun replaceSenderRules(
        rules: List<SenderRuleRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ) {
        if (rules.isEmpty()) return
        withRestoreIoContext {
            val db = databaseProvider.get()
            val dao = db.scopedMoveRuleDao()
            val existingBySender = dao.getAllRules().associateBy { it.normalizedSender }
            val entities =
                rules.mapNotNull { rule ->
                    if (isAddressVaulted != null &&
                        BackupVaultIsolationPolicy.isSenderRuleVaulted(
                            normalizedSender = rule.senderPattern,
                            displaySender = rule.senderPattern,
                            isVaultedAddress = isAddressVaulted,
                        )
                    ) {
                        return@mapNotNull null
                    }
                    val existing = existingBySender[rule.senderPattern]
                    if (existing != null &&
                        isAddressVaulted != null &&
                        BackupVaultIsolationPolicy.isSenderRuleVaulted(
                            normalizedSender = existing.normalizedSender,
                            displaySender = existing.displaySender,
                            isVaultedAddress = isAddressVaulted,
                        )
                    ) {
                        return@mapNotNull null
                    }
                    val resolvedCategory = parseCategory(rule.targetCategory)
                    if (existing != null) {
                        existing.copy(
                            targetCategory = resolvedCategory.name,
                            updatedAtEpochMs = maxOf(existing.updatedAtEpochMs, rule.updatedAtEpochMs),
                        )
                    } else {
                        ScopedMoveRuleEntity(
                            ruleId = "restored_${rule.senderPattern}",
                            normalizedSender = rule.senderPattern,
                            displaySender = rule.senderPattern,
                            scope = RuleScope.ALL_NON_OTP.name,
                            targetCategory = resolvedCategory.name,
                            customFolderName = null,
                            normalizedTemplateHash = "",
                            scopedCompositeKey = "ALL_NON_OTP:${rule.senderPattern}",
                            intentLabelsCsv = "",
                            createdAtEpochMs = rule.updatedAtEpochMs,
                            updatedAtEpochMs = rule.updatedAtEpochMs,
                        )
                    }
                }
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertRulesInTransaction(chunk)
            }
        }
    }

    override suspend fun replaceScopedSenderRules(rules: List<ScopedSenderRuleBackupRecord>) {
        replaceScopedSenderRules(rules = rules, isAddressVaulted = null)
    }

    override suspend fun replaceScopedSenderRules(
        rules: List<ScopedSenderRuleBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ) {
        if (rules.isEmpty()) return
        withRestoreIoContext {
            val dao = databaseProvider.get().scopedMoveRuleDao()
            val existingRules = dao.getAllRules()
            val existingByCompositeKey = existingRules.associateBy { it.scopedCompositeKey }
            val existingById = existingRules.associateBy { it.ruleId }
            val entities =
                rules.mapNotNull { rule ->
                    if (isAddressVaulted != null &&
                        BackupVaultIsolationPolicy.isSenderRuleVaulted(
                            normalizedSender = rule.normalizedSender,
                            displaySender = rule.displaySender,
                            isVaultedAddress = isAddressVaulted,
                        )
                    ) {
                        return@mapNotNull null
                    }
                    val existing = existingByCompositeKey[rule.scopedCompositeKey] ?: existingById[rule.ruleId]
                    if (existing != null &&
                        isAddressVaulted != null &&
                        BackupVaultIsolationPolicy.isSenderRuleVaulted(
                            normalizedSender = existing.normalizedSender,
                            displaySender = existing.displaySender,
                            isVaultedAddress = isAddressVaulted,
                        )
                    ) {
                        return@mapNotNull null
                    }
                    val resolvedCategory = parseCategory(rule.targetCategory)
                    val resolvedScope =
                        RuleScope.entries
                            .firstOrNull { it.name.equals(rule.scope.trim(), ignoreCase = true) }
                            ?.name ?: RuleScope.ALL_NON_OTP.name
                    if (existing != null && existing.updatedAtEpochMs > rule.updatedAtEpochMs) {
                        existing
                    } else {
                        ScopedMoveRuleEntity(
                            ruleId = rule.ruleId,
                            normalizedSender = rule.normalizedSender,
                            displaySender = rule.displaySender,
                            scope = resolvedScope,
                            targetCategory = resolvedCategory.name,
                            customFolderName = rule.customFolderName,
                            normalizedTemplateHash = rule.normalizedTemplateHash.orEmpty(),
                            scopedCompositeKey = rule.scopedCompositeKey,
                            intentLabelsCsv = rule.intentLabelsCsv,
                            createdAtEpochMs = rule.createdAtEpochMs,
                            updatedAtEpochMs = rule.updatedAtEpochMs,
                        )
                    }
                }
            for (chunk in entities.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertRulesInTransaction(chunk)
            }
        }
    }

    override suspend fun currentReminders(): List<ReminderRecord> =
        withRestoreIoContext {
            val db = databaseProvider.get()
            db
                .reminderScheduleDao()
                .observeAllRemindersWithSchedules()
                .first()
                .map { it.toReminderRecord() }
        }

    override suspend fun currentRestorableReminders(): List<RestorableReminderRecord> =
        withRestoreIoContext {
            val db = databaseProvider.get()
            db
                .reminderScheduleDao()
                .observeAllRemindersWithSchedules()
                .first()
                .map { bundle ->
                    RestorableReminderRecord(
                        record = bundle.toReminderRecord(),
                        sourceMessageId = bundle.reminder.sourceMessageId,
                        userModifiedAtEpochMillis = bundle.reminder.userModifiedAtEpochMillis,
                        createdAtEpochMillis = bundle.reminder.createdAtEpochMillis,
                        updatedAtEpochMillis = bundle.reminder.updatedAtEpochMillis,
                    )
                }
        }

    override suspend fun replaceReminders(reminders: List<ReminderRecord>) {
        replaceRemindersWithSourceLinks(
            reminders = reminders.map { RestorableReminderRecord(it) },
            resolveSmsProviderId = { null },
        )
    }

    override suspend fun replaceRemindersWithSourceLinks(
        reminders: List<RestorableReminderRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ) {
        if (reminders.isEmpty()) return
        withRestoreIoContext {
            val dao = databaseProvider.get().reminderScheduleDao()
            val existingById =
                dao
                    .observeAllRemindersWithSchedules()
                    .first()
                    .associateBy { it.reminder.reminderId }
            val (seenPaymentIds, seenReminderTxnPairs) = collectExistingReminderPaymentKeys(existingById)

            for (chunk in reminders.chunked(DB_BATCH_CHUNK_SIZE)) {
                val reminderEntities = ArrayList<ReminderEntity>(chunk.size)
                val scheduleEntities = ArrayList<ReminderScheduleEntity>(chunk.size)
                val paymentEntities = ArrayList<ReminderPaymentEntity>()
                for (item in chunk) {
                    val record = item.record
                    val existingBundle = existingById[record.id]
                    val resolvedType = parseReminderType(record.reminderType)
                    val resolvedStatus = parseReminderStatus(record.status)
                    val resolvedSourceMessageId =
                        resolveRestoredReminderSourceMessageId(item, existingBundle, resolveSmsProviderId)
                    val existingReminder = existingBundle?.reminder
                    val keepExistingUserEdit = shouldKeepExistingReminderUserEdit(existingReminder, item)
                    reminderEntities.add(
                        buildRestoredReminderEntity(
                            item = item,
                            existing = existingReminder,
                            resolvedType = resolvedType,
                            resolvedStatus = resolvedStatus,
                            resolvedSourceMessageId = resolvedSourceMessageId,
                            keepExistingUserEdit = keepExistingUserEdit,
                            resolveSmsProviderId = resolveSmsProviderId,
                        ),
                    )
                    if (!keepExistingUserEdit) {
                        scheduleEntities.addAll(
                            buildRestoredReminderScheduleEntities(record, existingBundle?.schedules.orEmpty(), resolvedStatus),
                        )
                    }
                    paymentEntities.addAll(
                        buildRestoredReminderPaymentEntities(
                            record = record,
                            seenPaymentIds = seenPaymentIds,
                            seenReminderTxnPairs = seenReminderTxnPairs,
                            existingEditAt = existingReminder?.userModifiedAtEpochMillis,
                            incomingEditAt = item.userModifiedAtEpochMillis,
                            resolveSmsProviderId = resolveSmsProviderId,
                        ),
                    )
                }
                dao.upsertRemindersWithSchedulesAndPaymentsBatch(reminderEntities, scheduleEntities, paymentEntities)
            }

            // Keep reminder alarm reconciliation outside any open SQLite write transaction.
            reconcileRestoredReminderAlarms()
        }
    }

    private fun resolveRestoredReminderSourceMessageId(
        item: RestorableReminderRecord,
        existingBundle: com.mysmsapp.privatesms.core.database.ReminderWithSchedules?,
        resolveSmsProviderId: (String) -> Long?,
    ): Long? =
        if (!item.sourceMessageFingerprint.isNullOrBlank()) {
            resolveProviderIdByFingerprint(
                fingerprint = item.sourceMessageFingerprint,
                protocol = item.protocol,
                resolveSmsProviderId = resolveSmsProviderId,
            )
        } else {
            existingBundle?.reminder?.sourceMessageId
        }

    private fun collectExistingReminderPaymentKeys(
        existingById: Map<String, com.mysmsapp.privatesms.core.database.ReminderWithSchedules>,
    ): Pair<MutableSet<String>, MutableSet<Pair<String, String>>> {
        val seenPaymentIds = HashSet<String>()
        val seenReminderTxnPairs = HashSet<Pair<String, String>>()
        for (existingBundle in existingById.values) {
            for (existingPayment in existingBundle.payments) {
                seenPaymentIds.add(existingPayment.paymentId)
                existingPayment.linkedTransactionId
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { txnId -> seenReminderTxnPairs.add(existingPayment.reminderId to txnId) }
            }
        }
        return seenPaymentIds to seenReminderTxnPairs
    }

    private suspend fun reconcileRestoredReminderAlarms() {
        scheduleCoordinatorProvider?.get()?.let { coordinator ->
            runCatching {
                coordinator.reconcileAll(ReconcileReason.BACKUP_RESTORED)
            }.onFailure {
                logger.warn(event = "restore_reminder_reconcile_failed")
            }
        }
    }

    private fun shouldKeepExistingReminderUserEdit(
        existing: ReminderEntity?,
        incoming: RestorableReminderRecord,
    ): Boolean {
        val existingEditAt = existing?.userModifiedAtEpochMillis ?: return false
        val incomingEditAt = incoming.userModifiedAtEpochMillis ?: return true
        return existingEditAt >= incomingEditAt
    }

    private fun mergeUserModifiedAt(
        existingEditAt: Long?,
        incomingEditAt: Long?,
    ): Long? =
        when {
            existingEditAt == null -> incomingEditAt
            incomingEditAt == null -> existingEditAt
            else -> maxOf(existingEditAt, incomingEditAt)
        }

    private fun mergeReconciledWatermark(
        existing: ReminderEntity,
        incoming: ReminderRecord,
        resolvedIncomingLastReconciledTransactionId: String?,
    ): Pair<Long?, String?> {
        val existingTs = existing.lastReconciledPaymentEpochMillis
        val incomingTs = incoming.lastReconciledPaymentEpochMillis
        return when {
            existingTs == null && incomingTs == null ->
                null to (resolvedIncomingLastReconciledTransactionId ?: existing.lastReconciledTransactionId)
            existingTs == null ->
                incomingTs to (resolvedIncomingLastReconciledTransactionId ?: existing.lastReconciledTransactionId)
            incomingTs == null ->
                existingTs to (existing.lastReconciledTransactionId ?: resolvedIncomingLastReconciledTransactionId)
            incomingTs > existingTs ->
                incomingTs to (resolvedIncomingLastReconciledTransactionId ?: existing.lastReconciledTransactionId)
            else ->
                existingTs to (existing.lastReconciledTransactionId ?: resolvedIncomingLastReconciledTransactionId)
        }
    }

    private fun resolveRestoredMatchedTransactionId(
        resolvedStatus: ReminderStatus,
        record: ReminderRecord,
        existing: ReminderEntity?,
        resolveSmsProviderId: (String) -> Long?,
    ): String? {
        if (resolvedStatus != ReminderStatus.COMPLETED) return null
        val relinkedIncoming =
            record.matchedTransactionId
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { originalId ->
                    resolveRelinkedTransactionId(
                        originalTransactionId = originalId,
                        fingerprint = record.matchedTransactionMessageFingerprint,
                        protocol = record.matchedTransactionProtocol,
                        resolveSmsProviderId = resolveSmsProviderId,
                    )
                }
        return relinkedIncoming
            ?: existing?.matchedTransactionId?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun resolveRestoredDeliveryStage(
        resolvedType: ReminderType,
        resolvedStatus: ReminderStatus,
        record: ReminderRecord,
        existing: ReminderEntity?,
        userModifiedAtEpochMillis: Long?,
    ): String? {
        if (resolvedType != ReminderType.DELIVERY) return null
        if (resolvedStatus == ReminderStatus.COMPLETED) return DeliveryStage.DELIVERED.name
        val incomingStage = parseOpenDeliveryStage(record.deliveryStage)
        val existingStage = parseOpenDeliveryStage(existing?.deliveryStage)
        val inferredLegacyStage =
            DeliveryTitleNormalizer
                .inferLegacyDeliveryStage(
                    title = record.title,
                    userModifiedAtEpochMillis = userModifiedAtEpochMillis,
                )?.name
        return incomingStage ?: existingStage ?: inferredLegacyStage ?: DeliveryStage.SCHEDULED.name
    }

    private fun parseOpenDeliveryStage(rawStage: String?): String? {
        val parsed =
            rawStage
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { runCatching { DeliveryStage.valueOf(it) }.getOrNull() }
                ?: return null
        return when (parsed) {
            DeliveryStage.SCHEDULED, DeliveryStage.OUT_FOR_DELIVERY -> parsed.name
            DeliveryStage.DELIVERED -> DeliveryStage.SCHEDULED.name
        }
    }

    @Suppress("LongParameterList")
    private fun buildRestoredReminderEntity(
        item: RestorableReminderRecord,
        existing: ReminderEntity?,
        resolvedType: ReminderType,
        resolvedStatus: ReminderStatus,
        resolvedSourceMessageId: Long?,
        keepExistingUserEdit: Boolean,
        resolveSmsProviderId: (String) -> Long?,
    ): ReminderEntity {
        val record = item.record
        val resolvedMatchedTransactionId =
            resolveRestoredMatchedTransactionId(
                resolvedStatus = resolvedStatus,
                record = record,
                existing = existing,
                resolveSmsProviderId = resolveSmsProviderId,
            )
        val resolvedLastReconciledTransactionId =
            resolveRestoredLastReconciledTransactionId(record, resolveSmsProviderId)
        val resolvedDeliveryStage =
            resolveRestoredDeliveryStage(
                resolvedType = resolvedType,
                resolvedStatus = resolvedStatus,
                record = record,
                existing = existing,
                userModifiedAtEpochMillis = item.userModifiedAtEpochMillis,
            )
        if (existing != null) {
            return mergeRestoredReminderEntity(
                item = item,
                existing = existing,
                resolvedType = resolvedType,
                resolvedStatus = resolvedStatus,
                resolvedSourceMessageId = resolvedSourceMessageId,
                keepExistingUserEdit = keepExistingUserEdit,
                resolvedMatchedTransactionId = resolvedMatchedTransactionId,
                resolvedLastReconciledTransactionId = resolvedLastReconciledTransactionId,
                resolvedDeliveryStage = resolvedDeliveryStage,
            )
        }
        return ReminderEntity(
            reminderId = record.id,
            sourceMessageId = resolvedSourceMessageId,
            reminderType = resolvedType.name,
            title = record.title,
            providerName = record.providerName,
            eventEpochMillis = record.dueEpochMs,
            amountPaise = record.amountMinorUnits,
            referenceCode = record.sourceMessageFingerprint,
            status = resolvedStatus.name,
            recurrenceRule = record.recurrenceRule,
            createdAtEpochMillis = item.createdAtEpochMillis ?: record.dueEpochMs,
            updatedAtEpochMillis = item.updatedAtEpochMillis ?: record.dueEpochMs,
            userModifiedAtEpochMillis = item.userModifiedAtEpochMillis,
            matchedTransactionId = resolvedMatchedTransactionId,
            lastReconciledPaymentEpochMillis = record.lastReconciledPaymentEpochMillis,
            lastReconciledTransactionId = resolvedLastReconciledTransactionId,
            deliveryStage = resolvedDeliveryStage,
        )
    }

    private fun resolveRestoredLastReconciledTransactionId(
        record: ReminderRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): String? =
        record.lastReconciledTransactionId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { originalId ->
                resolveRelinkedTransactionId(
                    originalTransactionId = originalId,
                    fingerprint = record.lastReconciledTransactionMessageFingerprint,
                    protocol = record.lastReconciledTransactionProtocol,
                    resolveSmsProviderId = resolveSmsProviderId,
                )
            }

    @Suppress("LongParameterList")
    private fun mergeRestoredReminderEntity(
        item: RestorableReminderRecord,
        existing: ReminderEntity,
        resolvedType: ReminderType,
        resolvedStatus: ReminderStatus,
        resolvedSourceMessageId: Long?,
        keepExistingUserEdit: Boolean,
        resolvedMatchedTransactionId: String?,
        resolvedLastReconciledTransactionId: String?,
        resolvedDeliveryStage: String?,
    ): ReminderEntity {
        if (keepExistingUserEdit) {
            return existing.copy(
                sourceMessageId = existing.sourceMessageId ?: resolvedSourceMessageId,
            )
        }
        val record = item.record
        val mergedUserModifiedAt = mergeUserModifiedAt(existing.userModifiedAtEpochMillis, item.userModifiedAtEpochMillis)
        val mergedCreatedAt =
            item.createdAtEpochMillis?.let { minOf(existing.createdAtEpochMillis, it) }
                ?: existing.createdAtEpochMillis
        val mergedUpdatedAt =
            maxOf(
                existing.updatedAtEpochMillis,
                item.updatedAtEpochMillis ?: record.dueEpochMs,
            )
        val (mergedWatermarkEpochMillis, mergedWatermarkTransactionId) =
            mergeReconciledWatermark(existing, record, resolvedLastReconciledTransactionId)
        return existing.copy(
            sourceMessageId = resolvedSourceMessageId,
            reminderType = resolvedType.name,
            title = record.title,
            providerName = record.providerName ?: existing.providerName,
            eventEpochMillis = record.dueEpochMs,
            amountPaise = record.amountMinorUnits,
            referenceCode = record.sourceMessageFingerprint ?: existing.referenceCode,
            status = resolvedStatus.name,
            recurrenceRule = record.recurrenceRule ?: existing.recurrenceRule,
            createdAtEpochMillis = mergedCreatedAt,
            updatedAtEpochMillis = mergedUpdatedAt,
            userModifiedAtEpochMillis = mergedUserModifiedAt,
            matchedTransactionId = resolvedMatchedTransactionId,
            lastReconciledPaymentEpochMillis = mergedWatermarkEpochMillis,
            lastReconciledTransactionId = mergedWatermarkTransactionId,
            deliveryStage = resolvedDeliveryStage,
        )
    }

    private fun buildRestoredReminderScheduleEntities(
        record: ReminderRecord,
        existingSchedules: List<ReminderScheduleEntity>,
        resolvedStatus: ReminderStatus,
    ): List<ReminderScheduleEntity> {
        val existingSchedulesById = existingSchedules.associateBy { it.scheduleId }
        return if (record.schedules.isNotEmpty()) {
            record.schedules.map { sched ->
                val normalizedScheduleId = normalizeScheduleUuid(record.id, sched.scheduleId)
                val existingSched =
                    existingSchedulesById[normalizedScheduleId]
                        ?: existingSchedulesById[sched.scheduleId]
                ReminderScheduleEntity(
                    scheduleId = normalizedScheduleId,
                    reminderId = record.id,
                    triggerEpochMillis = sched.triggerEpochMillis,
                    exactAlarmGranted = existingSched?.exactAlarmGranted ?: false,
                    firedAtEpochMillis = sched.firedAtEpochMillis,
                    firedInDirectBoot = existingSched?.firedInDirectBoot ?: false,
                    snoozedUntilMillis = sched.snoozedUntilMillis,
                    createdAtEpochMillis = existingSched?.createdAtEpochMillis ?: record.dueEpochMs,
                    updatedAtEpochMillis =
                        maxOf(
                            existingSched?.updatedAtEpochMillis ?: 0L,
                            record.dueEpochMs,
                        ),
                )
            }
        } else if (resolvedStatus == ReminderStatus.ACTIVE && existingSchedulesById.isEmpty()) {
            listOf(
                ReminderScheduleEntity(
                    scheduleId = synthesizeLegacyScheduleUuid(record.id, record.dueEpochMs),
                    reminderId = record.id,
                    triggerEpochMillis = record.dueEpochMs,
                    exactAlarmGranted = false,
                    firedAtEpochMillis = null,
                    firedInDirectBoot = false,
                    snoozedUntilMillis = null,
                    createdAtEpochMillis = record.dueEpochMs,
                    updatedAtEpochMillis = record.dueEpochMs,
                ),
            )
        } else {
            emptyList()
        }
    }

    private fun shouldRestoreReminderPayment(
        paymentCreatedAtEpochMillis: Long,
        existingEditAt: Long?,
        incomingEditAt: Long?,
    ): Boolean {
        if (existingEditAt == null) return true
        if (incomingEditAt != null && existingEditAt <= incomingEditAt) return true
        return paymentCreatedAtEpochMillis > existingEditAt
    }

    @Suppress("LongParameterList")
    private fun buildRestoredReminderPaymentEntities(
        record: ReminderRecord,
        seenPaymentIds: MutableSet<String>,
        seenReminderTxnPairs: MutableSet<Pair<String, String>>,
        existingEditAt: Long?,
        incomingEditAt: Long?,
        resolveSmsProviderId: (String) -> Long?,
    ): List<ReminderPaymentEntity> {
        if (record.payments.isEmpty()) return emptyList()
        val restored = ArrayList<ReminderPaymentEntity>(record.payments.size)
        for (payment in record.payments) {
            val paymentId = payment.paymentId.trim()
            if (paymentId.isEmpty() || payment.amountPaise <= 0L) continue
            if (!shouldRestoreReminderPayment(payment.createdAtEpochMillis, existingEditAt, incomingEditAt)) continue
            val linkedTransactionId =
                payment.linkedTransactionId
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { originalId ->
                        resolveRelinkedTransactionId(
                            originalTransactionId = originalId,
                            fingerprint = payment.linkedTransactionMessageFingerprint,
                            protocol = payment.linkedTransactionProtocol,
                            resolveSmsProviderId = resolveSmsProviderId,
                        )
                    }
            val reminderTxnKey = linkedTransactionId?.let { record.id to it }
            val isDuplicate =
                paymentId in seenPaymentIds || (reminderTxnKey != null && reminderTxnKey in seenReminderTxnPairs)
            if (isDuplicate) continue
            seenPaymentIds.add(paymentId)
            reminderTxnKey?.let(seenReminderTxnPairs::add)
            restored.add(toRestoredReminderPaymentEntity(record.id, paymentId, payment, linkedTransactionId))
        }
        return restored
    }

    private fun toRestoredReminderPaymentEntity(
        reminderId: String,
        paymentId: String,
        payment: com.mysmsapp.privatesms.core.model.ReminderPaymentRecord,
        linkedTransactionId: String?,
    ): ReminderPaymentEntity {
        val normalizedSourceType =
            if (payment.sourceType.equals(ReminderPaymentSource.AUTO_RECONCILED, ignoreCase = true)) {
                ReminderPaymentSource.AUTO_RECONCILED
            } else {
                ReminderPaymentSource.MANUAL
            }
        return ReminderPaymentEntity(
            paymentId = paymentId,
            reminderId = reminderId,
            amountPaise = payment.amountPaise,
            paidAtEpochMillis = payment.paidAtEpochMillis,
            sourceType = normalizedSourceType,
            note = payment.note?.trim()?.takeIf { it.isNotEmpty() },
            linkedTransactionId = linkedTransactionId,
            cycleEventEpochMillis = payment.cycleEventEpochMillis,
            createdAtEpochMillis = payment.createdAtEpochMillis,
        )
    }

    override suspend fun currentFinanceTransactions(): List<FinanceTransactionRecord> =
        withRestoreIoContext {
            val db = databaseProvider.get()
            val accountsById = db.passbookDao().getAccountsSnapshot().associateBy { it.accountId }
            db.passbookDao().getTransactionsSnapshot().map {
                it.toFinanceTransactionRecord(accountsById[it.accountId])
            }
        }

    override suspend fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {
        replaceFinanceTransactionsWithSourceLinks(transactions = transactions, resolveSmsProviderId = { null })
    }

    @Suppress("CyclomaticComplexMethod")
    override suspend fun replaceFinanceTransactionsWithSourceLinks(
        transactions: List<FinanceTransactionRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (transactions.isEmpty()) return 0
        return withRestoreIoContext {
            val dao = passbookDaoProvider()
            val existingTransactionIds = dao.getTransactionIdsSnapshot().toHashSet()
            val existingAccountsByKey =
                dao
                    .getAccountsSnapshot()
                    .associateBy { Triple(it.institution, it.last4, it.accountKind) }
            val parentSmsMeta = mutableListOf<SmsMessageMetaEntity>()
            val entities = mutableListOf<FinancialTransactionEntity>()
            val seenRemappedIds = HashSet<String>(transactions.size * 2)
            val restoredCardConfigsByAccountId = HashMap<String, Pair<Long?, Int?>>()

            for (tx in transactions) {
                val mapped =
                    mapRestoredFinanceTransaction(
                        tx = tx,
                        existingAccountsByKey = existingAccountsByKey,
                        resolveSmsProviderId = resolveSmsProviderId,
                    ) ?: continue
                val accountId = mapped.second.accountId
                val incomingLimit = tx.totalCreditLimitPaise?.takeIf { it > 0L }
                val incomingCycleDay = tx.billingCycleDay?.takeIf { it in 1..28 }
                if (incomingLimit != null || incomingCycleDay != null) {
                    val prev = restoredCardConfigsByAccountId[accountId]
                    restoredCardConfigsByAccountId[accountId] =
                        (incomingLimit ?: prev?.first) to (incomingCycleDay ?: prev?.second)
                }
                val entityId = mapped.second.id
                if (entityId in existingTransactionIds || !seenRemappedIds.add(entityId)) continue
                parentSmsMeta += mapped.first
                entities += mapped.second
            }

            val accountEntities =
                buildRestoredAccountEntities(
                    transactions = entities,
                    existingAccountsByKey = existingAccountsByKey,
                    restoredCardConfigsByAccountId = restoredCardConfigsByAccountId,
                )
            if (parentSmsMeta.isNotEmpty()) dao.insertSmsMessagesIgnore(parentSmsMeta)
            if (accountEntities.isNotEmpty()) dao.upsertAccounts(accountEntities)
            if (entities.isNotEmpty()) dao.upsertTransactions(entities)
            entities.size
        }
    }

    override suspend fun restorePassbookTransactionOverridesBatch(
        overrides: List<PassbookTransactionOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (overrides.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates =
                overrides.mapNotNull { record ->
                    val txId =
                        resolveRelinkedTransactionId(
                            originalTransactionId = record.transactionId,
                            fingerprint = record.sourceMessageFingerprint,
                            protocol = record.protocol,
                            resolveSmsProviderId = resolveSmsProviderId,
                        ) ?: return@mapNotNull null
                    txId to record
                }
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookDao()
            val existingByTxId =
                dao
                    .getOverridesByTransactionIds(candidates.map { it.first })
                    .associateByTo(mutableMapOf()) { it.transactionId }
            val pendingByTxId = LinkedHashMap<String, UserTransactionOverrideEntity>()
            var restored = 0
            for ((txId, record) in candidates) {
                val existing = existingByTxId[txId]
                if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) {
                    continue
                }
                val parsedState =
                    record.overriddenState
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { raw ->
                            FinancialTransactionState.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                        }
                val entity =
                    UserTransactionOverrideEntity(
                        transactionId = txId,
                        overriddenState = parsedState,
                        overriddenMerchantName = record.overriddenMerchantName,
                        updatedAtEpochMillis = record.updatedAtEpochMillis,
                        overriddenAmountPaise = record.overriddenAmountPaise?.takeIf { it > 0L },
                    )
                existingByTxId[txId] = entity
                pendingByTxId[txId] = entity
                restored++
            }
            for (chunk in pendingByTxId.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertUserOverrides(chunk)
            }
            restored
        }
    }

    override suspend fun restorePassbookCategoryOverridesBatch(
        overrides: List<PassbookCategoryOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (overrides.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates =
                overrides.mapNotNull { record ->
                    val txId =
                        resolveRelinkedTransactionId(
                            originalTransactionId = record.transactionId,
                            fingerprint = record.sourceMessageFingerprint,
                            protocol = record.protocol,
                            resolveSmsProviderId = resolveSmsProviderId,
                        ) ?: return@mapNotNull null
                    val category = record.categoryName.trim()
                    if (category.isEmpty()) return@mapNotNull null
                    PassbookCategoryOverrideEntity(
                        transactionId = txId,
                        categoryName = category,
                        updatedAtEpochMillis = record.updatedAtEpochMillis,
                    )
                }
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookCategoryOverrideDao()
            val existingByTxId =
                dao
                    .getByTransactionIds(candidates.map { it.transactionId })
                    .associateByTo(mutableMapOf()) { it.transactionId }
            val pendingByTxId = LinkedHashMap<String, PassbookCategoryOverrideEntity>()
            var restored = 0
            for (candidate in candidates) {
                val existing = existingByTxId[candidate.transactionId]
                if (existing != null && existing.updatedAtEpochMillis > candidate.updatedAtEpochMillis) {
                    continue
                }
                existingByTxId[candidate.transactionId] = candidate
                pendingByTxId[candidate.transactionId] = candidate
                restored++
            }
            for (chunk in pendingByTxId.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertAll(chunk)
            }
            restored
        }
    }

    override suspend fun restoreTrustedSendersBatch(senders: List<TrustedSenderBackupRecord>): Int =
        restoreTrustedSendersBatch(senders = senders, isAddressVaulted = null)

    override suspend fun restoreTrustedSendersBatch(
        senders: List<TrustedSenderBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int {
        if (senders.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates = filterTrustedSenderRestoreCandidates(senders, isAddressVaulted)
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().trustedSenderDao()
            val existingByNormalized =
                dao
                    .getByNormalizedAddresses(candidates.map { it.first.first })
                    .associateByTo(mutableMapOf()) { BlockRuleMatcher.normalizeTrustedSenderAddress(it.normalizedAddress) }
            val existingVaultedIds = loadVaultedTrustedSenderIds(dao, isAddressVaulted)
            val pendingByNormalized = LinkedHashMap<String, TrustedSenderEntity>()
            var restored = 0
            for ((keys, record) in candidates) {
                val (normalized, display, trustedId) = keys
                val existing = existingByNormalized[normalized]
                if (isTrustedSenderCandidateSkipped(trustedId, existing, record, existingVaultedIds)) continue
                val entity =
                    TrustedSenderEntity(
                        trustedId = existing?.trustedId ?: trustedId,
                        displayAddress = display,
                        normalizedAddress = normalized,
                        note = record.note,
                        createdAtEpochMillis = existing?.createdAtEpochMillis ?: record.createdAtEpochMillis,
                        updatedAtEpochMillis = record.updatedAtEpochMillis,
                    )
                existingByNormalized[normalized] = entity
                pendingByNormalized[normalized] = entity
                restored++
            }
            if (pendingByNormalized.isNotEmpty()) {
                for (chunk in pendingByNormalized.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                    dao.upsertAll(chunk)
                }
            }
            restored
        }
    }

    private fun filterTrustedSenderRestoreCandidates(
        senders: List<TrustedSenderBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): List<Pair<Triple<String, String, String>, TrustedSenderBackupRecord>> =
        senders.mapNotNull { record ->
            val normalized = BlockRuleMatcher.normalizeTrustedSenderAddress(record.normalizedAddress)
            val display = record.displayAddress.trim()
            val trustedId = record.trustedId.trim()
            if (normalized.isEmpty() || display.isEmpty() || trustedId.isEmpty()) return@mapNotNull null
            if (isAddressVaulted != null &&
                BackupVaultIsolationPolicy.isTrustedSenderVaulted(
                    normalizedAddress = normalized,
                    displayAddress = display,
                    isVaultedAddress = isAddressVaulted,
                )
            ) {
                return@mapNotNull null
            }
            Triple(normalized, display, trustedId) to record
        }

    private fun isTrustedSenderCandidateSkipped(
        trustedId: String,
        existing: TrustedSenderEntity?,
        record: TrustedSenderBackupRecord,
        existingVaultedIds: Set<String>,
    ): Boolean =
        trustedId in existingVaultedIds ||
            (existing != null && existing.trustedId in existingVaultedIds) ||
            (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis)

    private suspend fun loadVaultedTrustedSenderIds(
        dao: TrustedSenderDao,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Set<String> {
        if (isAddressVaulted == null) return emptySet()
        return dao
            .getAll()
            .filter { entity ->
                BackupVaultIsolationPolicy.isTrustedSenderVaulted(
                    normalizedAddress = entity.normalizedAddress,
                    displayAddress = entity.displayAddress,
                    isVaultedAddress = isAddressVaulted,
                )
            }.mapTo(HashSet()) { it.trustedId }
    }

    override suspend fun restoreTrai1909ReportsBatch(reports: List<Trai1909ReportBackupRecord>): Int =
        restoreTrai1909ReportsBatch(reports = reports, isAddressVaulted = null)

    override suspend fun restoreTrai1909ReportsBatch(
        reports: List<Trai1909ReportBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int {
        if (reports.isEmpty()) return 0
        return withRestoreIoContext {
            val validReports =
                reports.filter { record ->
                    record.reportId.trim().isNotEmpty() && record.senderAddress.trim().isNotEmpty()
                }
            if (validReports.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().trai1909ReportDao()
            val existingById =
                dao
                    .getByIds(validReports.map { it.reportId.trim() })
                    .associateByTo(mutableMapOf()) { it.reportId }
            val pendingById = LinkedHashMap<String, Trai1909ReportEntity>()
            for (record in validReports) {
                val merged =
                    mergeTrai1909ReportEntity(
                        record = record,
                        existingById = existingById,
                        isAddressVaulted = isAddressVaulted,
                    ) ?: continue
                existingById[merged.reportId] = merged
                pendingById[merged.reportId] = merged
            }
            if (pendingById.isNotEmpty()) {
                for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                    dao.upsertAll(chunk)
                }
            }
            pendingById.size
        }
    }

    private fun mergeTrai1909ReportEntity(
        record: Trai1909ReportBackupRecord,
        existingById: Map<String, Trai1909ReportEntity>,
        isAddressVaulted: ((String) -> Boolean)? = null,
    ): Trai1909ReportEntity? {
        val reportId = record.reportId.trim()
        val senderAddress = record.senderAddress.trim()
        if (reportId.isEmpty() || senderAddress.isEmpty()) return null
        val existing = existingById[reportId]
        val normalizedSender =
            record.normalizedSender.trim().ifEmpty { addressNormalizer.normalize(senderAddress) }
        if (isTrai1909ReportRestoreBlockedByVault(
                senderAddress = senderAddress,
                normalizedSender = normalizedSender,
                existing = existing,
                isAddressVaulted = isAddressVaulted,
            )
        ) {
            return null
        }
        val normalizedStatus = Trai1909ReportStatus.fromStorageValue(record.status)
        val existingStatus = existing?.let { Trai1909ReportStatus.fromStorageValue(it.status) }
        if (existingStatus == Trai1909ReportStatus.ACKNOWLEDGED &&
            normalizedStatus != Trai1909ReportStatus.ACKNOWLEDGED
        ) {
            return null
        }
        if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) {
            return null
        }
        val isAcknowledged = normalizedStatus == Trai1909ReportStatus.ACKNOWLEDGED
        val carrierReferenceId =
            record.carrierReferenceId?.trim()?.takeIf { it.isNotEmpty() }
                ?: existing?.carrierReferenceId?.trim()?.takeIf { it.isNotEmpty() }
        val failureReason =
            if (isAcknowledged) {
                null
            } else {
                record.failureReason?.trim()?.takeIf { it.isNotEmpty() }
            }
        val acknowledgedAtEpochMillis =
            if (isAcknowledged) {
                record.acknowledgedAtEpochMillis ?: existing?.acknowledgedAtEpochMillis
            } else {
                null
            }
        return Trai1909ReportEntity(
            reportId = reportId,
            senderAddress = senderAddress,
            normalizedSender = normalizedSender,
            complaintExcerpt = record.complaintExcerpt,
            dispatchedPayload = record.dispatchedPayload,
            status = normalizedStatus.name,
            failureReason = failureReason,
            carrierReferenceId = carrierReferenceId,
            createdAtEpochMillis = existing?.createdAtEpochMillis ?: record.createdAtEpochMillis,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
            acknowledgedAtEpochMillis = acknowledgedAtEpochMillis,
        )
    }

    private fun isTrai1909ReportRestoreBlockedByVault(
        senderAddress: String,
        normalizedSender: String,
        existing: Trai1909ReportEntity?,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Boolean {
        if (isAddressVaulted == null) return false
        if (BackupVaultIsolationPolicy.isTrai1909ReportVaulted(
                senderAddress = senderAddress,
                normalizedSender = normalizedSender,
                isVaultedAddress = isAddressVaulted,
            )
        ) {
            return true
        }
        return existing != null &&
            BackupVaultIsolationPolicy.isTrai1909ReportVaulted(
                senderAddress = existing.senderAddress,
                normalizedSender = existing.normalizedSender,
                isVaultedAddress = isAddressVaulted,
            )
    }

    override suspend fun restorePassbookMonthlyBudgetsBatch(budgets: List<PassbookMonthlyBudgetBackupRecord>): Int {
        if (budgets.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates =
                budgets.mapNotNull { record ->
                    val scopeKey = record.scopeKey.trim()
                    val yearMonth = record.yearMonth.trim()
                    if (scopeKey.isEmpty() || record.limitPaise <= 0L) return@mapNotNull null
                    (scopeKey to yearMonth) to record
                }
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookMonthlyBudgetDao()
            val existingByKey =
                dao
                    .getByScopeKeysAndYearMonths(
                        scopeKeys = candidates.map { it.first.first },
                        yearMonths = candidates.map { it.first.second },
                    ).associateByTo(mutableMapOf()) { it.scopeKey to it.yearMonth }
            val pendingByKey = LinkedHashMap<Pair<String, String>, PassbookMonthlyBudgetEntity>()
            var restored = 0
            for ((key, record) in candidates) {
                val existing = existingByKey[key]
                if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) {
                    continue
                }
                val entity = buildRestoredMonthlyBudgetEntity(key.first, key.second, record)
                existingByKey[key] = entity
                pendingByKey[key] = entity
                restored++
            }
            for (chunk in pendingByKey.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertAll(chunk)
            }
            restored
        }
    }

    private fun buildRestoredMonthlyBudgetEntity(
        scopeKey: String,
        yearMonth: String,
        record: PassbookMonthlyBudgetBackupRecord,
    ): PassbookMonthlyBudgetEntity {
        val normalizedRolloverPolicy =
            when (record.rolloverPolicy.trim().uppercase()) {
                PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY ->
                    PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY
                PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_AND_DEFICIT ->
                    PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_AND_DEFICIT
                else -> PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_NONE
            }
        val normalizedRolloverStart =
            if (normalizedRolloverPolicy == PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_NONE) {
                null
            } else {
                record.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
            }
        return PassbookMonthlyBudgetEntity(
            scopeKey = scopeKey,
            yearMonth = yearMonth,
            limitPaise = record.limitPaise,
            dismissedAlertLevel = record.dismissedAlertLevel,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
            dismissedYearMonth = record.dismissedYearMonth?.trim()?.takeIf { it.isNotEmpty() },
            rolloverPolicy = normalizedRolloverPolicy,
            rolloverStartYearMonth = normalizedRolloverStart,
        )
    }

    override suspend fun restorePassbookRecurringCommitmentsBatch(commitments: List<PassbookRecurringCommitmentBackupRecord>): Int {
        if (commitments.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates =
                commitments.mapNotNull { record ->
                    val merchantKey = record.merchantKey.trim()
                    val lifecycleState = record.lifecycleState.trim()
                    if (merchantKey.isEmpty() || lifecycleState.isEmpty()) return@mapNotNull null
                    (merchantKey to lifecycleState) to record
                }
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookRecurringCommitmentDao()
            val existingByKey =
                dao
                    .getByMerchantKeys(candidates.map { it.first.first })
                    .associateByTo(mutableMapOf()) { it.merchantKey }
            val pendingByKey = LinkedHashMap<String, PassbookRecurringCommitmentEntity>()
            var restored = 0
            for ((keys, record) in candidates) {
                val (merchantKey, lifecycleState) = keys
                val existing = existingByKey[merchantKey]
                if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) {
                    continue
                }
                val entity =
                    PassbookRecurringCommitmentEntity(
                        merchantKey = merchantKey,
                        lifecycleState = lifecycleState,
                        remainingInstallments = record.remainingInstallments?.takeIf { it >= 0 },
                        cadenceOverride = record.cadenceOverride?.trim()?.ifEmpty { null },
                        commitmentKindOverride = record.commitmentKindOverride?.trim()?.ifEmpty { null },
                        updatedAtEpochMillis = record.updatedAtEpochMillis,
                    )
                existingByKey[merchantKey] = entity
                pendingByKey[merchantKey] = entity
                restored++
            }
            if (pendingByKey.isNotEmpty()) {
                for (chunk in pendingByKey.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                    dao.upsertAll(chunk)
                }
            }
            restored
        }
    }

    override suspend fun restorePassbookManualRecurringTemplatesBatch(templates: List<PassbookManualRecurringTemplateBackupRecord>): Int {
        if (templates.isEmpty()) return 0
        return withRestoreIoContext {
            val candidateIds = templates.mapNotNull { it.id.trim().takeIf(String::isNotEmpty) }.distinct()
            if (candidateIds.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookManualRecurringTemplateDao()
            val existingById = dao.getTemplatesByIds(candidateIds).associateByTo(mutableMapOf()) { it.id }
            val pendingById = LinkedHashMap<String, PassbookManualRecurringTemplateEntity>()
            var restored = 0
            for (record in templates) {
                val entity = toSanitizedManualRecurringTemplateEntity(record, existingById) ?: continue
                existingById[entity.id] = entity
                pendingById[entity.id] = entity
                restored++
            }
            for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertTemplates(chunk)
            }
            restored
        }
    }

    private fun toSanitizedManualRecurringTemplateEntity(
        record: PassbookManualRecurringTemplateBackupRecord,
        existingById: Map<String, PassbookManualRecurringTemplateEntity>,
    ): PassbookManualRecurringTemplateEntity? {
        val id = record.id.trim()
        val merchantName = record.merchantName.trim()
        val startDate = parseIsoLocalDateOrNull(record.startDateIso)
        val cadence = normalizeManualRecurringCadence(record.cadence)
        val hasCoreFields = id.isNotEmpty() && merchantName.isNotEmpty() && record.amountPaise > 0L
        if (!hasCoreFields || startDate == null || cadence == null) return null
        val updatedAt = record.updatedAtEpochMillis.coerceAtLeast(0L)
        val existing = existingById[id]
        if (existing != null && existing.updatedAtEpochMillis > updatedAt) return null
        val endDate = parseIsoLocalDateOrNull(record.endDateIso)?.takeIf { !it.isBefore(startDate) }
        val lastProcessed = parseIsoLocalDateOrNull(record.lastProcessedDueDateIso)
        return PassbookManualRecurringTemplateEntity(
            id = id,
            direction = PassbookLocalMetadataJsonCodec.normalizeManualCashDirection(record.direction).name,
            merchantName = merchantName,
            amountPaise = record.amountPaise,
            categoryKey = record.categoryKey?.trim()?.takeIf(String::isNotEmpty),
            cadence = cadence,
            startDateIso = startDate.toString(),
            endDateIso = endDate?.toString(),
            remainingCount = record.remainingCount?.takeIf { it >= 0 },
            postingMode = normalizeManualRecurringPostingMode(record.postingMode),
            lifecycleState = normalizeManualRecurringLifecycleState(record.lifecycleState),
            note = record.note.trim(),
            tagsJson = normalizeManualRecurringTagsJson(record.tagsJson),
            lastProcessedDueDateIso = lastProcessed?.toString(),
            createdAtEpochMillis = record.createdAtEpochMillis.coerceAtLeast(0L),
            updatedAtEpochMillis = updatedAt,
        )
    }

    override suspend fun restorePassbookManualRecurringOccurrencesBatch(
        occurrences: List<PassbookManualRecurringOccurrenceBackupRecord>,
    ): Int {
        if (occurrences.isEmpty()) return 0
        return withRestoreIoContext {
            val candidateTemplateIds =
                occurrences.mapNotNull { it.templateId.trim().takeIf(String::isNotEmpty) }.distinct()
            if (candidateTemplateIds.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookManualRecurringTemplateDao()
            val existingTemplateIds = dao.getExistingTemplateIds(candidateTemplateIds).toHashSet()
            if (existingTemplateIds.isEmpty()) return@withRestoreIoContext 0
            val matchedOccurrences = occurrences.filter { it.templateId.trim() in existingTemplateIds }
            if (matchedOccurrences.isEmpty()) return@withRestoreIoContext 0
            val candidateKeys =
                matchedOccurrences.mapNotNull { it.occurrenceKey.trim().takeIf(String::isNotEmpty) }.distinct()
            val existingByKey = dao.getOccurrencesByKeys(candidateKeys).associateByTo(mutableMapOf()) { it.occurrenceKey }
            val pendingByKey = LinkedHashMap<String, PassbookManualRecurringOccurrenceEntity>()
            val pendingByComposite = LinkedHashMap<Pair<String, String>, PassbookManualRecurringOccurrenceEntity>()
            var restored = 0
            for (record in matchedOccurrences) {
                val entity =
                    toSanitizedManualRecurringOccurrenceEntity(
                        record = record,
                        existingTemplateIds = existingTemplateIds,
                        existingByKey = existingByKey,
                    ) ?: continue
                val composite = entity.templateId to entity.dueLocalDateIso
                val priorForComposite = pendingByComposite[composite]
                if (priorForComposite != null && priorForComposite.processedAtEpochMillis > entity.processedAtEpochMillis) {
                    continue
                }
                if (priorForComposite != null && priorForComposite.occurrenceKey != entity.occurrenceKey) {
                    pendingByKey.remove(priorForComposite.occurrenceKey)
                }
                existingByKey[entity.occurrenceKey] = entity
                pendingByKey[entity.occurrenceKey] = entity
                pendingByComposite[composite] = entity
                restored++
            }
            for (chunk in pendingByKey.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertOccurrences(chunk)
            }
            restored
        }
    }

    override suspend fun reconcileDateScopedPassbookManualRecurringHistory(
        restoredTemplates: List<PassbookManualRecurringTemplateBackupRecord>,
        scopeSummary: BackupArchiveScopeSummary,
    ): Int {
        val windowStartEpochMs = scopeSummary.startEpochMs ?: return 0
        val maxArchiveUpdatedAtById = ManualRecurringRestoreReconciler.indexLatestUpdatedAtById(restoredTemplates)
        if (maxArchiveUpdatedAtById.isEmpty()) return 0
        return withRestoreIoContext {
            val dao = databaseProvider.get().passbookManualRecurringTemplateDao()
            val persistedTemplates =
                dao.getTemplatesByIds(maxArchiveUpdatedAtById.keys.toList()).filter { entity ->
                    val archiveUpdatedAt = maxArchiveUpdatedAtById[entity.id]
                    archiveUpdatedAt != null && entity.updatedAtEpochMillis <= archiveUpdatedAt
                }
            if (persistedTemplates.isEmpty()) return@withRestoreIoContext 0
            val persistedIds = persistedTemplates.mapTo(HashSet()) { it.id }
            val existingOccurrences = dao.getAllOccurrencesSnapshot().filter { it.templateId in persistedIds }
            val toInsert =
                ManualRecurringRestoreReconciler.collectMissingPreWindowOccurrences(
                    templates = persistedTemplates,
                    windowStartEpochMs = windowStartEpochMs,
                    existingOccurrences = existingOccurrences,
                )
            for (chunk in toInsert.chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertOccurrences(chunk)
            }
            toInsert.size
        }
    }

    private fun toSanitizedManualRecurringOccurrenceEntity(
        record: PassbookManualRecurringOccurrenceBackupRecord,
        existingTemplateIds: Set<String>,
        existingByKey: Map<String, PassbookManualRecurringOccurrenceEntity>,
    ): PassbookManualRecurringOccurrenceEntity? {
        val occurrenceKey = record.occurrenceKey.trim()
        val templateId = record.templateId.trim()
        val dueDate = parseIsoLocalDateOrNull(record.dueLocalDateIso)
        val status = normalizeManualRecurringOccurrenceStatus(record.status)
        if (occurrenceKey.isEmpty() || templateId !in existingTemplateIds) return null
        if (dueDate == null || status == null) return null
        val processedAt = record.processedAtEpochMillis.coerceAtLeast(0L)
        val existing = existingByKey[occurrenceKey]
        if (existing != null && existing.processedAtEpochMillis > processedAt) return null
        return PassbookManualRecurringOccurrenceEntity(
            occurrenceKey = occurrenceKey,
            templateId = templateId,
            dueLocalDateIso = dueDate.toString(),
            status = status,
            postedExpenseId = record.postedExpenseId?.trim()?.takeIf(String::isNotEmpty),
            processedAtEpochMillis = processedAt,
        )
    }

    override suspend fun restorePassbookSavingsGoalsBatch(goals: List<PassbookSavingsGoalBackupRecord>): Int {
        if (goals.isEmpty()) return 0
        return withRestoreIoContext {
            val validGoals =
                goals.filter { record ->
                    record.goalId.trim().isNotEmpty() &&
                        AccountMaskValidator.redactAccountRuns(record.name).trim().isNotEmpty() &&
                        record.targetAmountPaise > 0L
                }
            if (validGoals.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookSavingsGoalDao()
            val existingById =
                dao
                    .getGoalsByIds(validGoals.map { it.goalId.trim() })
                    .associateByTo(mutableMapOf()) { it.goalId }
            val pendingById = LinkedHashMap<String, PassbookSavingsGoalEntity>()
            val pendingLinksByGoalId = LinkedHashMap<String, List<PassbookSavingsGoalLinkEntity>>()
            var restored = 0
            for (record in validGoals) {
                val entity = toSanitizedSavingsGoalEntity(record, existingById) ?: continue
                existingById[entity.goalId] = entity
                pendingById[entity.goalId] = entity
                pendingLinksByGoalId[entity.goalId] =
                    toSanitizedSavingsGoalLinkEntities(
                        goalId = entity.goalId,
                        links = record.links,
                        fallbackTimestampMillis = entity.updatedAtEpochMillis,
                    )
                restored++
            }
            for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertGoals(chunk)
            }
            for ((goalId, links) in pendingLinksByGoalId) {
                dao.replaceLinksForGoal(goalId = goalId, links = links)
            }
            restored
        }
    }

    private fun toSanitizedSavingsGoalEntity(
        record: PassbookSavingsGoalBackupRecord,
        existingById: Map<String, PassbookSavingsGoalEntity>,
    ): PassbookSavingsGoalEntity? {
        val goalId = record.goalId.trim()
        val sanitizedName = AccountMaskValidator.redactAccountRuns(record.name).trim()
        if (goalId.isEmpty() || sanitizedName.isEmpty() || record.targetAmountPaise <= 0L) return null
        val existing = existingById[goalId]
        if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) return null
        val currencyCode =
            record.currencyCode
                .trim()
                .uppercase()
                .takeIf { it.length == 3 && it.all(Char::isLetter) }
                ?: "INR"
        return PassbookSavingsGoalEntity(
            goalId = goalId,
            name = sanitizedName,
            targetAmountPaise = record.targetAmountPaise,
            currencyCode = currencyCode,
            targetDateEpochMillis = record.targetDateEpochMillis,
            note = sanitizeOptionalSavingsNote(record.note),
            isArchived = record.isArchived,
            createdAtEpochMillis = record.createdAtEpochMillis,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
        )
    }

    private fun toSanitizedSavingsGoalLinkEntities(
        goalId: String,
        links: List<PassbookSavingsGoalLinkBackupRecord>,
        fallbackTimestampMillis: Long,
    ): List<PassbookSavingsGoalLinkEntity> {
        if (links.isEmpty()) return emptyList()
        val deduped = LinkedHashMap<Pair<String, String>, PassbookSavingsGoalLinkEntity>()
        for (link in links) {
            val linkId = link.linkId.trim()
            val linkType = link.linkType.trim().uppercase()
            if (linkId.isEmpty() || linkType !in VALID_SAVINGS_GOAL_LINK_TYPES) continue
            val isTagRule = linkType == SAVINGS_GOAL_LINK_TYPE_TAG_RULE
            val targetId =
                if (isTagRule) {
                    AccountMaskValidator.redactAccountRuns(link.targetId).trim().take(MAX_SAVINGS_GOAL_LINK_TARGET_LENGTH)
                } else {
                    link.targetId.trim().take(MAX_SAVINGS_GOAL_LINK_TARGET_LENGTH)
                }
            if (targetId.isEmpty()) continue
            val key = linkType to if (isTagRule) targetId.lowercase() else targetId
            val createdAt = link.createdAtEpochMillis.takeIf { it > 0L } ?: fallbackTimestampMillis
            val updatedAt = link.updatedAtEpochMillis.takeIf { it > 0L } ?: createdAt
            deduped[key] =
                PassbookSavingsGoalLinkEntity(
                    linkId = linkId,
                    goalId = goalId,
                    linkType = linkType,
                    targetId = targetId,
                    allocationCapPaise = if (isTagRule) null else link.allocationCapPaise?.takeIf { it > 0L },
                    allocationPercentBps =
                        if (isTagRule) {
                            null
                        } else {
                            link.allocationPercentBps?.takeIf { it in 1..MAX_SAVINGS_GOAL_ALLOCATION_BPS }
                        },
                    createdAtEpochMillis = createdAt,
                    updatedAtEpochMillis = updatedAt,
                )
        }
        return deduped.values.toList()
    }

    override suspend fun restorePassbookSavingsGoalContributionsBatch(
        contributions: List<PassbookSavingsGoalContributionBackupRecord>,
    ): Int {
        if (contributions.isEmpty()) return 0
        return withRestoreIoContext {
            val validContributions =
                contributions.filter { record ->
                    record.contributionId.trim().isNotEmpty() &&
                        record.goalId.trim().isNotEmpty() &&
                        record.amountPaise != 0L
                }
            if (validContributions.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookSavingsGoalDao()
            val existingGoalIds =
                dao.getExistingGoalIds(validContributions.map { it.goalId.trim() }).toHashSet()
            if (existingGoalIds.isEmpty()) return@withRestoreIoContext 0
            val matchedContributions =
                validContributions.filter { it.goalId.trim() in existingGoalIds }
            if (matchedContributions.isEmpty()) return@withRestoreIoContext 0
            val existingById =
                dao
                    .getContributionsByIds(matchedContributions.map { it.contributionId.trim() })
                    .associateByTo(mutableMapOf()) { it.contributionId }
            val pendingById = LinkedHashMap<String, PassbookSavingsGoalContributionEntity>()
            var restored = 0
            for (record in matchedContributions) {
                val entity = toSanitizedSavingsGoalContributionEntity(record, existingGoalIds, existingById) ?: continue
                existingById[entity.contributionId] = entity
                pendingById[entity.contributionId] = entity
                restored++
            }
            for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertContributions(chunk)
            }
            restored
        }
    }

    private fun toSanitizedSavingsGoalContributionEntity(
        record: PassbookSavingsGoalContributionBackupRecord,
        existingGoalIds: Set<String>,
        existingById: Map<String, PassbookSavingsGoalContributionEntity>,
    ): PassbookSavingsGoalContributionEntity? {
        val contributionId = record.contributionId.trim()
        val goalId = record.goalId.trim()
        if (contributionId.isEmpty() || goalId !in existingGoalIds || record.amountPaise == 0L) return null
        val existing = existingById[contributionId]
        if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) return null
        return PassbookSavingsGoalContributionEntity(
            contributionId = contributionId,
            goalId = goalId,
            amountPaise = record.amountPaise,
            note = sanitizeOptionalSavingsNote(record.note),
            occurredAtEpochMillis = record.occurredAtEpochMillis,
            createdAtEpochMillis = record.createdAtEpochMillis,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
        )
    }

    private fun sanitizeOptionalSavingsNote(rawNote: String?): String? =
        rawNote
            ?.let { AccountMaskValidator.redactAccountRuns(it).trim() }
            ?.takeIf { it.isNotEmpty() }

    override suspend fun restorePassbookIouEntriesBatch(
        entries: List<PassbookIouEntryBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (entries.isEmpty()) return 0
        return withRestoreIoContext {
            val validEntries =
                entries.filter { record ->
                    record.iouId.trim().isNotEmpty() &&
                        AccountMaskValidator.redactAccountRuns(record.counterpartyName).trim().isNotEmpty() &&
                        record.principalAmountPaise > 0L
                }
            if (validEntries.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookIouDao()
            val existingById =
                dao
                    .getEntriesByIds(validEntries.map { it.iouId.trim() })
                    .associateByTo(mutableMapOf()) { it.iouId }
            val pendingById = LinkedHashMap<String, PassbookIouEntryEntity>()
            var restored = 0
            for (record in validEntries) {
                val entity =
                    toSanitizedIouEntryEntity(
                        record = record,
                        existingById = existingById,
                        resolveSmsProviderId = resolveSmsProviderId,
                    ) ?: continue
                existingById[entity.iouId] = entity
                pendingById[entity.iouId] = entity
                restored++
            }
            for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertEntries(chunk)
            }
            restored
        }
    }

    private fun toSanitizedIouEntryEntity(
        record: PassbookIouEntryBackupRecord,
        existingById: Map<String, PassbookIouEntryEntity>,
        resolveSmsProviderId: (String) -> Long?,
    ): PassbookIouEntryEntity? {
        val iouId = record.iouId.trim()
        val sanitizedName = AccountMaskValidator.redactAccountRuns(record.counterpartyName).trim()
        if (iouId.isEmpty() || sanitizedName.isEmpty() || record.principalAmountPaise <= 0L) return null
        val existing = existingById[iouId]
        if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) return null
        val normalizedKey =
            AccountMaskValidator
                .redactAccountRuns(record.normalizedCounterpartyKey)
                .trim()
                .lowercase(java.util.Locale.ROOT)
                .ifEmpty { sanitizedName.lowercase(java.util.Locale.ROOT) }
        val direction =
            when (record.direction.trim().uppercase(java.util.Locale.ROOT)) {
                "BORROWED" -> "BORROWED"
                else -> "LENT"
            }
        val status =
            when (record.settlementStatus.trim().uppercase(java.util.Locale.ROOT)) {
                "SETTLED" -> "SETTLED"
                else -> "OPEN"
            }
        val currencyCode =
            record.currencyCode
                .trim()
                .uppercase(java.util.Locale.ROOT)
                .takeIf { it.length == 3 && it.all(Char::isLetter) }
                ?: "INR"
        val resolvedSourceTransactionId =
            record.sourceTransactionId
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { rawTxId ->
                    resolveRelinkedTransactionId(
                        originalTransactionId = rawTxId,
                        fingerprint = record.sourceMessageFingerprint,
                        protocol = record.protocol,
                        resolveSmsProviderId = resolveSmsProviderId,
                    )
                }
        return PassbookIouEntryEntity(
            iouId = iouId,
            counterpartyName = sanitizedName,
            normalizedCounterpartyKey = normalizedKey,
            direction = direction,
            principalAmountPaise = record.principalAmountPaise,
            currencyCode = currencyCode,
            sourceTransactionId = resolvedSourceTransactionId,
            dueDateEpochMillis = record.dueDateEpochMillis,
            note = sanitizeOptionalSavingsNote(record.note),
            settlementStatus = status,
            createdAtEpochMillis = record.createdAtEpochMillis,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
            splitGroupId = sanitizeSplitGroupId(record.splitGroupId),
            splitMode = sanitizeSplitMode(record.splitMode),
        )
    }

    private fun sanitizeSplitGroupId(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SPLIT_GROUP_ID_LENGTH)

    private fun sanitizeSplitMode(raw: String?): String? =
        when (raw?.trim()?.uppercase(java.util.Locale.ROOT)) {
            "EQUAL" -> "EQUAL"
            "EXACT" -> "EXACT"
            "PERCENTAGE" -> "PERCENTAGE"
            "SHARES" -> "SHARES"
            else -> null
        }

    override suspend fun restorePassbookIouSettlementLinksBatch(
        links: List<PassbookIouSettlementLinkBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (links.isEmpty()) return 0
        return withRestoreIoContext {
            val validLinks =
                links.filter { record ->
                    record.settlementId.trim().isNotEmpty() &&
                        record.iouId.trim().isNotEmpty() &&
                        record.amountPaise > 0L
                }
            if (validLinks.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookIouDao()
            val existingIouIds =
                dao.getExistingEntryIds(validLinks.map { it.iouId.trim() }).toHashSet()
            if (existingIouIds.isEmpty()) return@withRestoreIoContext 0
            val matchedLinks = validLinks.filter { it.iouId.trim() in existingIouIds }
            if (matchedLinks.isEmpty()) return@withRestoreIoContext 0
            val existingById =
                dao
                    .getSettlementLinksByIds(matchedLinks.map { it.settlementId.trim() })
                    .associateByTo(mutableMapOf()) { it.settlementId }
            val pendingById = LinkedHashMap<String, PassbookIouSettlementLinkEntity>()
            var restored = 0
            for (record in matchedLinks) {
                val entity =
                    toSanitizedIouSettlementLinkEntity(
                        record = record,
                        existingIouIds = existingIouIds,
                        existingById = existingById,
                        resolveSmsProviderId = resolveSmsProviderId,
                    ) ?: continue
                existingById[entity.settlementId] = entity
                pendingById[entity.settlementId] = entity
                restored++
            }
            for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertSettlementLinks(chunk)
            }
            restored
        }
    }

    private fun toSanitizedIouSettlementLinkEntity(
        record: PassbookIouSettlementLinkBackupRecord,
        existingIouIds: Set<String>,
        existingById: Map<String, PassbookIouSettlementLinkEntity>,
        resolveSmsProviderId: (String) -> Long?,
    ): PassbookIouSettlementLinkEntity? {
        val settlementId = record.settlementId.trim()
        val iouId = record.iouId.trim()
        if (settlementId.isEmpty() || iouId !in existingIouIds || record.amountPaise <= 0L) return null
        val existing = existingById[settlementId]
        if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) return null
        val resolvedRepaymentTransactionId =
            record.repaymentTransactionId
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { rawTxId ->
                    resolveRelinkedTransactionId(
                        originalTransactionId = rawTxId,
                        fingerprint = record.sourceMessageFingerprint,
                        protocol = record.protocol,
                        resolveSmsProviderId = resolveSmsProviderId,
                    )
                }
        return PassbookIouSettlementLinkEntity(
            settlementId = settlementId,
            iouId = iouId,
            repaymentTransactionId = resolvedRepaymentTransactionId,
            amountPaise = record.amountPaise,
            note = sanitizeOptionalSavingsNote(record.note),
            settledAtEpochMillis = record.settledAtEpochMillis,
            createdAtEpochMillis = record.createdAtEpochMillis,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
        )
    }

    override suspend fun restorePassbookManualAccountsBatch(accounts: List<PassbookManualAccountBackupRecord>): Int {
        if (accounts.isEmpty()) return 0
        return withRestoreIoContext {
            val accountIds = accounts.mapNotNull { it.accountId.trim().takeIf(String::isNotEmpty) }
            if (accountIds.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookNetWorthDao()
            val existingById =
                dao
                    .getManualAccountsByIds(accountIds)
                    .associateByTo(mutableMapOf()) { it.accountId }
            val pendingById = LinkedHashMap<String, PassbookManualAccountEntity>()
            var restored = 0
            for (record in accounts) {
                val entity = sanitizeManualAccountBackupRecord(record, existingById) ?: continue
                existingById[entity.accountId] = entity
                pendingById[entity.accountId] = entity
                restored++
            }
            for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertManualAccounts(chunk)
            }
            restored
        }
    }

    override suspend fun restorePassbookNetWorthSnapshotsBatch(snapshots: List<PassbookNetWorthSnapshotBackupRecord>): Int {
        if (snapshots.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates = snapshots.mapNotNull(::sanitizeNetWorthSnapshotBackupRecord)
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val database = databaseProvider.get()
            val dao = database.passbookNetWorthDao()
            val existingRows =
                dao.getSnapshotsByIdsOrMonthKeys(
                    snapshotIds = candidates.map { it.snapshotId },
                    monthKeys = candidates.map { it.monthKey },
                )
            val plan = planNetWorthSnapshotMerge(existingRows, candidates)
            if (plan.winners.isNotEmpty() || plan.staleIdsToDelete.isNotEmpty()) {
                database.withTransaction {
                    for (chunk in plan.staleIdsToDelete.chunked(DB_BATCH_CHUNK_SIZE)) {
                        dao.deleteSnapshotsByIds(chunk)
                    }
                    for (chunk in plan.winners.chunked(DB_BATCH_CHUNK_SIZE)) {
                        dao.upsertSnapshots(chunk)
                    }
                }
            }
            plan.winners.size
        }
    }

    private data class NetWorthSnapshotMergePlan(
        val winners: List<PassbookNetWorthSnapshotEntity>,
        val staleIdsToDelete: List<String>,
    )

    private fun planNetWorthSnapshotMerge(
        existingRows: List<PassbookNetWorthSnapshotEntity>,
        candidates: List<PassbookNetWorthSnapshotEntity>,
    ): NetWorthSnapshotMergePlan {
        val persistedIds = existingRows.mapTo(HashSet(existingRows.size)) { it.snapshotId }
        val existingById = existingRows.associateByTo(mutableMapOf()) { it.snapshotId }
        val existingByMonth = existingRows.associateByTo(mutableMapOf()) { it.monthKey }
        val pendingByMonth = LinkedHashMap<String, PassbookNetWorthSnapshotEntity>()
        val staleIdsToDelete = LinkedHashSet<String>()
        for (candidate in candidates) {
            val existingForMonth = existingByMonth[candidate.monthKey]
            val existingForId = existingById[candidate.snapshotId]
            if (isStaleNetWorthSnapshot(candidate, existingForMonth, existingForId)) continue
            if (existingForMonth != null && existingForMonth.snapshotId != candidate.snapshotId) {
                existingById.remove(existingForMonth.snapshotId)
                if (existingForMonth.snapshotId in persistedIds) {
                    staleIdsToDelete.add(existingForMonth.snapshotId)
                }
            }
            if (existingForId != null && existingForId.monthKey != candidate.monthKey) {
                existingByMonth.remove(existingForId.monthKey)
                pendingByMonth.remove(existingForId.monthKey)
            }
            existingById[candidate.snapshotId] = candidate
            existingByMonth[candidate.monthKey] = candidate
            pendingByMonth[candidate.monthKey] = candidate
        }
        return NetWorthSnapshotMergePlan(
            winners = pendingByMonth.values.toList(),
            staleIdsToDelete = staleIdsToDelete.toList(),
        )
    }

    private fun isStaleNetWorthSnapshot(
        candidate: PassbookNetWorthSnapshotEntity,
        existingForMonth: PassbookNetWorthSnapshotEntity?,
        existingForId: PassbookNetWorthSnapshotEntity?,
    ): Boolean {
        val monthNewer = existingForMonth != null && existingForMonth.capturedAtEpochMillis > candidate.capturedAtEpochMillis
        val idNewer = existingForId != null && existingForId.capturedAtEpochMillis > candidate.capturedAtEpochMillis
        return monthNewer || idNewer
    }

    override suspend fun restorePassbookCsvImportBatchesBatch(batches: List<PassbookCsvImportBatchBackupRecord>): Int {
        if (batches.isEmpty()) return 0
        return withRestoreIoContext {
            val batchIds = batches.mapNotNull { it.batchId.trim().takeIf(String::isNotEmpty) }
            if (batchIds.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookCsvImportDao()
            val existingById =
                dao
                    .getBatchesByIds(batchIds)
                    .associateByTo(mutableMapOf()) { it.batchId }
            val pendingById = LinkedHashMap<String, ImportedStatementBatchEntity>()
            var restored = 0
            for (record in batches) {
                val entity = sanitizeCsvImportBatchBackupRecord(record, existingById) ?: continue
                existingById[entity.batchId] = entity
                pendingById[entity.batchId] = entity
                restored++
            }
            for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertBatches(chunk)
            }
            restored
        }
    }

    override suspend fun restorePassbookCsvImportedTransactionsBatch(transactions: List<PassbookCsvImportedTransactionBackupRecord>): Int {
        if (transactions.isEmpty()) return 0
        return withRestoreIoContext {
            val validTransactions =
                transactions.filter { record ->
                    record.id.trim().isNotEmpty() && record.batchId.trim().isNotEmpty()
                }
            if (validTransactions.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookCsvImportDao()
            val existingBatchIds =
                dao.getExistingBatchIds(validTransactions.map { it.batchId.trim() }).toHashSet()
            if (existingBatchIds.isEmpty()) return@withRestoreIoContext 0
            val matchedTransactions = validTransactions.filter { it.batchId.trim() in existingBatchIds }
            if (matchedTransactions.isEmpty()) return@withRestoreIoContext 0
            val existingById =
                dao
                    .getTransactionsByIds(matchedTransactions.map { it.id.trim() })
                    .associateByTo(mutableMapOf()) { it.id }
            val pendingById = LinkedHashMap<String, ImportedFinancialTransactionEntity>()
            var restored = 0
            for (record in matchedTransactions) {
                val entity =
                    sanitizeCsvImportedTransactionBackupRecord(
                        record = record,
                        existingBatchIds = existingBatchIds,
                        existingById = existingById,
                    ) ?: continue
                existingById[entity.id] = entity
                pendingById[entity.id] = entity
                restored++
            }
            for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertTransactions(chunk)
            }
            restored
        }
    }

    override suspend fun restoreCustomSmsParserRulesBatch(rules: List<CustomSmsParserRuleBackupRecord>): Int {
        if (rules.isEmpty()) return 0
        return withRestoreIoContext {
            val nonBlankIdRules = rules.filter { it.ruleId.trim().isNotEmpty() }
            if (nonBlankIdRules.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().customSmsParserRuleDao()
            val existingById =
                nonBlankIdRules
                    .map { it.ruleId.trim() }
                    .distinct()
                    .chunked(DB_BATCH_CHUNK_SIZE)
                    .flatMap { idChunk -> dao.getByIds(idChunk) }
                    .associateByTo(mutableMapOf()) { it.ruleId }
            val pendingById = LinkedHashMap<String, CustomSmsParserRuleEntity>()
            var restored = 0
            for (record in nonBlankIdRules) {
                val entity = toSanitizedCustomSmsParserRuleEntity(record, existingById) ?: continue
                existingById[entity.ruleId] = entity
                pendingById[entity.ruleId] = entity
                restored++
            }
            for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                dao.upsertAll(chunk)
            }
            restored
        }
    }

    override suspend fun rebuildPassbookForRestoredCustomRules() {
        val repository = scopedInboxRepositoryProvider?.get() ?: return
        withRestoreIoContext {
            repository.rebuildPassbookForCustomRules(nowEpochMs = clockMillis())
        }
    }

    private fun toSanitizedCustomSmsParserRuleEntity(
        record: CustomSmsParserRuleBackupRecord,
        existingById: Map<String, CustomSmsParserRuleEntity>,
    ): CustomSmsParserRuleEntity? {
        val ruleId = record.ruleId.trim()
        if (ruleId.isEmpty()) return null
        val matchMode =
            CustomSmsSenderMatchMode.entries.firstOrNull { it.name == record.senderMatchMode.trim() }
                ?: return null
        val accountKind =
            record.accountKind
                ?.trim()
                ?.takeIf(String::isNotEmpty)
                ?.let { candidate -> AccountKind.entries.firstOrNull { it.name == candidate } }
        val createdAt = record.createdAtEpochMillis.coerceAtLeast(0L)
        val updatedAt = record.updatedAtEpochMillis.coerceAtLeast(0L)
        val existing = existingById[ruleId]
        if (existing != null && existing.updatedAtEpochMillis > updatedAt) return null
        val sanitized =
            CustomSmsParserRule(
                ruleId = ruleId,
                senderPattern = record.senderPattern,
                senderMatchMode = matchMode,
                debitKeywords = record.debitKeywords,
                creditKeywords = record.creditKeywords,
                customCurrencyTokens = record.customCurrencyTokens,
                amountTokenIndex = record.amountTokenIndex,
                accountKind = accountKind,
                enabled = record.enabled,
                createdAtEpochMillis = createdAt,
                updatedAtEpochMillis = updatedAt,
            ).sanitized()
        if (sanitized.validate() != null) return null
        return CustomSmsParserRuleEntity.fromDomain(sanitized)
    }

    override suspend fun restorePassbookReceiptAttachmentsBatch(
        attachments: List<PassbookReceiptAttachmentBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (attachments.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates = prepareValidatedReceiptAttachmentCandidates(attachments)
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookReceiptAttachmentDao()
            val existingById = loadExistingReceiptAttachmentsById(dao, candidates)
            val initiallyExistingIds = existingById.keys.toHashSet()
            val pendingById = LinkedHashMap<String, PassbookReceiptAttachmentEntity>()
            val restoredCountById = HashMap<String, Int>()
            for (candidate in candidates) {
                val entity =
                    stagePassbookReceiptAttachment(
                        candidate = candidate,
                        existingById = existingById,
                        resolveSmsProviderId = resolveSmsProviderId,
                    ) ?: continue
                existingById[entity.attachmentId] = entity
                pendingById[entity.attachmentId] = entity
                restoredCountById[entity.attachmentId] = (restoredCountById[entity.attachmentId] ?: 0) + 1
            }
            if (pendingById.isEmpty()) return@withRestoreIoContext 0
            persistStagedPassbookReceiptAttachments(
                dao = dao,
                stagedEntities = pendingById.values.toList(),
                restoredCountById = restoredCountById,
                initiallyExistingIds = initiallyExistingIds,
            )
        }
    }

    private data class ValidatedReceiptAttachmentCandidate(
        val record: PassbookReceiptAttachmentBackupRecord,
        val attachmentId: String,
        val rawTransactionId: String,
        val mimeType: String,
        val displayName: String,
    )

    private fun prepareValidatedReceiptAttachmentCandidates(
        attachments: List<PassbookReceiptAttachmentBackupRecord>,
    ): List<ValidatedReceiptAttachmentCandidate> =
        attachments.mapNotNull { record ->
            val attachmentId = record.attachmentId.trim()
            val rawTransactionId = record.transactionId.trim()
            val mimeType = record.mimeType.trim().lowercase(Locale.ROOT)
            val displayName =
                record.displayName
                    .trim()
                    .ifEmpty { "receipt" }
                    .take(120)
            if (attachmentId.isEmpty() ||
                rawTransactionId.isEmpty() ||
                !PassbookReceiptVaultCrypto.isSupportedMimeType(mimeType)
            ) {
                null
            } else {
                ValidatedReceiptAttachmentCandidate(
                    record = record,
                    attachmentId = attachmentId,
                    rawTransactionId = rawTransactionId,
                    mimeType = mimeType,
                    displayName = displayName,
                )
            }
        }

    private suspend fun loadExistingReceiptAttachmentsById(
        dao: com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentDao,
        candidates: List<ValidatedReceiptAttachmentCandidate>,
    ): MutableMap<String, PassbookReceiptAttachmentEntity> {
        val existingById = mutableMapOf<String, PassbookReceiptAttachmentEntity>()
        val uniqueIds = candidates.map { it.attachmentId }.distinct()
        for (idChunk in uniqueIds.chunked(DB_BATCH_CHUNK_SIZE)) {
            for (existing in dao.getByIds(idChunk)) {
                existingById[existing.attachmentId] = existing
            }
        }
        return existingById
    }

    @Suppress("ReturnCount")
    private fun stagePassbookReceiptAttachment(
        candidate: ValidatedReceiptAttachmentCandidate,
        existingById: Map<String, PassbookReceiptAttachmentEntity>,
        resolveSmsProviderId: (String) -> Long?,
    ): PassbookReceiptAttachmentEntity? {
        val record = candidate.record
        val existing = existingById[candidate.attachmentId]
        if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) {
            return null
        }
        val decodedBytes = decodeAndVerifyReceiptBackupBytes(record) ?: return null
        val relinkedTransactionId =
            resolveRelinkedTransactionId(
                originalTransactionId = candidate.rawTransactionId,
                fingerprint = record.sourceSmsFingerprint,
                protocol = record.sourceSmsProtocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: candidate.rawTransactionId
        val encrypted =
            runCatching {
                cachedReceiptVaultCrypto.encryptAndStore(
                    attachmentId = candidate.attachmentId,
                    mimeType = candidate.mimeType,
                    plaintextBytes = decodedBytes,
                )
            }.getOrNull() ?: return null
        return PassbookReceiptAttachmentEntity(
            attachmentId = candidate.attachmentId,
            transactionId = relinkedTransactionId,
            displayName = candidate.displayName,
            mimeType = candidate.mimeType,
            relativeFilePath = encrypted.relativeFilePath,
            plaintextByteSize = encrypted.plaintextByteSize,
            encryptedByteSize = encrypted.encryptedByteSize,
            sha256Hex = encrypted.sha256Hex,
            imageWidth = record.imageWidth,
            imageHeight = record.imageHeight,
            pageCount = record.pageCount,
            createdAtEpochMillis = record.createdAtEpochMillis,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
        )
    }

    private suspend fun persistStagedPassbookReceiptAttachments(
        dao: com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentDao,
        stagedEntities: List<PassbookReceiptAttachmentEntity>,
        restoredCountById: Map<String, Int>,
        initiallyExistingIds: Set<String>,
    ): Int {
        var restored = 0
        for (chunk in stagedEntities.chunked(DB_BATCH_CHUNK_SIZE)) {
            restored +=
                persistReceiptAttachmentChunk(
                    dao = dao,
                    chunk = chunk,
                    restoredCountById = restoredCountById,
                    initiallyExistingIds = initiallyExistingIds,
                )
        }
        return restored
    }

    private suspend fun persistReceiptAttachmentChunk(
        dao: com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentDao,
        chunk: List<PassbookReceiptAttachmentEntity>,
        restoredCountById: Map<String, Int>,
        initiallyExistingIds: Set<String>,
    ): Int {
        if (runCatching { dao.upsertAll(chunk) }.isSuccess) {
            return chunk.sumOf { restoredCountById.getValue(it.attachmentId) }
        }
        var restored = 0
        for (entity in chunk) {
            if (runCatching { dao.upsert(entity) }.isSuccess) {
                restored += restoredCountById.getValue(entity.attachmentId)
            } else if (entity.attachmentId !in initiallyExistingIds) {
                cachedReceiptVaultCrypto.deleteReceiptFile(entity.relativeFilePath)
            }
        }
        return restored
    }

    private fun decodeAndVerifyReceiptBackupBytes(record: PassbookReceiptAttachmentBackupRecord): ByteArray? {
        val normalizedBase64 = stripAsciiWhitespace(record.payloadBase64)
        val decodedBytes =
            runCatching { Base64.getDecoder().decode(normalizedBase64) }.getOrNull() ?: return null
        if (decodedBytes.isEmpty() || decodedBytes.size > PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES) {
            return null
        }
        val computedSha256 = PassbookReceiptVaultCrypto.computeSha256Hex(decodedBytes)
        if (record.sha256Hex.isNotBlank() &&
            !computedSha256.equals(record.sha256Hex.trim(), ignoreCase = true)
        ) {
            return null
        }
        return decodedBytes
    }

    private fun stripAsciiWhitespace(input: String): String {
        val hasWhitespace = input.any { isAsciiWhitespace(it) }
        if (!hasWhitespace) return input
        return buildString(input.length) {
            for (ch in input) {
                if (!isAsciiWhitespace(ch)) {
                    append(ch)
                }
            }
        }
    }

    private fun isAsciiWhitespace(ch: Char): Boolean = ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000C'

    override suspend fun restorePassbookSmartRemindersBatch(
        reminders: List<PassbookSmartReminderBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (reminders.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates =
                reminders.mapNotNull { record ->
                    buildValidSmartReminderCandidate(
                        record = record,
                        resolveSmsProviderId = resolveSmsProviderId,
                    )
                }
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val dao = databaseProvider.get().passbookDao()
            val existingRows =
                dao.getRemindersByIdsOrLinkedTransactionIds(
                    reminderIds = candidates.map { it.reminderId },
                    linkedTransactionIds = candidates.map { it.linkedTransactionId },
                )
            val persistedIds = existingRows.mapTo(HashSet(existingRows.size)) { it.reminderId }
            val existingById = existingRows.associateByTo(mutableMapOf()) { it.reminderId }
            val existingByLinkedTx = existingRows.associateByTo(mutableMapOf()) { it.linkedTransactionId }
            val pendingById = LinkedHashMap<String, SmartReminderEntity>()
            for (candidate in candidates) {
                mergeSmartReminderCandidate(
                    candidate = candidate,
                    persistedIds = persistedIds,
                    existingById = existingById,
                    existingByLinkedTx = existingByLinkedTx,
                    pendingById = pendingById,
                )
            }
            if (pendingById.isNotEmpty()) {
                for (chunk in pendingById.values.toList().chunked(DB_BATCH_CHUNK_SIZE)) {
                    dao.upsertReminders(chunk)
                }
            }
            pendingById.size
        }
    }

    private fun buildValidSmartReminderCandidate(
        record: PassbookSmartReminderBackupRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): SmartReminderEntity? {
        val reminderId = record.reminderId.trim()
        val originalSourceSmsId = record.sourceSmsId.trim()
        val originalLinkedTxId = record.linkedTransactionId.trim()
        if (reminderId.isEmpty() || originalSourceSmsId.isEmpty() || originalLinkedTxId.isEmpty()) {
            return null
        }
        val parsedState =
            ReminderLifecycleState.entries.firstOrNull {
                it.name.equals(record.state.trim(), ignoreCase = true)
            } ?: return null
        val validatedLast4 =
            runCatching { AccountMaskValidator.requireMaskedLast4(record.accountLast4.trim()) }
                .getOrNull() ?: return null
        val resolvedSourceSmsId =
            resolveRelinkedMessageId(
                originalMessageId = originalSourceSmsId,
                fingerprint = record.sourceMessageFingerprint,
                protocol = record.protocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        val resolvedLinkedTxId =
            resolveRelinkedTransactionId(
                originalTransactionId = originalLinkedTxId,
                fingerprint = record.sourceMessageFingerprint,
                protocol = record.protocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        return SmartReminderEntity(
            reminderId = reminderId,
            sourceSmsId = resolvedSourceSmsId,
            linkedTransactionId = resolvedLinkedTxId,
            title = record.title,
            provider = record.provider,
            amountPaise = record.amountPaise,
            dueAtEpochMillis = record.dueAtEpochMillis,
            umnOrMandateRef = record.umnOrMandateRef,
            accountLast4 = validatedLast4,
            state = parsedState,
            createdAt = record.createdAt,
            updatedAt = record.updatedAt,
        )
    }

    private fun mergeSmartReminderCandidate(
        candidate: SmartReminderEntity,
        persistedIds: Set<String>,
        existingById: MutableMap<String, SmartReminderEntity>,
        existingByLinkedTx: MutableMap<String, SmartReminderEntity>,
        pendingById: LinkedHashMap<String, SmartReminderEntity>,
    ) {
        val existingLinked = existingByLinkedTx[candidate.linkedTransactionId]
        if (existingLinked != null && existingLinked.updatedAt > candidate.updatedAt) {
            return
        }
        val existingSameId = existingById[candidate.reminderId]
        if (existingSameId != null && existingSameId.updatedAt > candidate.updatedAt) {
            return
        }
        val effectiveReminderId =
            if (existingLinked != null && existingLinked.reminderId != candidate.reminderId) {
                if (existingLinked.reminderId in persistedIds) {
                    existingLinked.reminderId
                } else {
                    pendingById.remove(existingLinked.reminderId)
                    existingById.remove(existingLinked.reminderId)
                    candidate.reminderId
                }
            } else {
                candidate.reminderId
            }
        val previousForEffectiveId = existingById[effectiveReminderId]
        if (previousForEffectiveId != null && previousForEffectiveId.linkedTransactionId != candidate.linkedTransactionId) {
            val mapped = existingByLinkedTx[previousForEffectiveId.linkedTransactionId]
            if (mapped?.reminderId == effectiveReminderId) {
                existingByLinkedTx.remove(previousForEffectiveId.linkedTransactionId)
            }
        }
        val entity =
            if (effectiveReminderId == candidate.reminderId) {
                candidate
            } else {
                candidate.copy(reminderId = effectiveReminderId)
            }
        existingById[effectiveReminderId] = entity
        existingByLinkedTx[entity.linkedTransactionId] = entity
        pendingById[effectiveReminderId] = entity
    }

    private suspend fun restorePassbookMetadataBatch(
        records: List<*>,
        metadataKey: String,
        merge: (existingValue: String?) -> PassbookMetadataMergeResult,
    ): Int {
        if (records.isEmpty()) return 0
        return withRestoreIoContext {
            val dao = databaseProvider.get().appMetadataDao()
            val existingRow = dao.getByKey(metadataKey)
            val mergeResult = merge(existingRow?.metadataValue)
            val encodedValue = mergeResult.encodedValue
            if (mergeResult.restoredCount > 0 && encodedValue != null) {
                val now = System.currentTimeMillis()
                dao.upsert(
                    AppMetadataEntity(
                        metadataKey = metadataKey,
                        metadataValue = encodedValue,
                        createdAtEpochMillis = existingRow?.createdAtEpochMillis ?: now,
                        updatedAtEpochMillis = now,
                    ),
                )
            }
            mergeResult.restoredCount
        }
    }

    private suspend fun <TBackup, TWire> restoreTimestampedPassbookMetadataBatch(
        records: List<TBackup>,
        spec: TimestampedPassbookMetadataSpec<TWire>,
        sanitize: (TBackup) -> TWire?,
    ): Int =
        restorePassbookMetadataBatch(
            records = records,
            metadataKey = spec.metadataKey,
        ) { existingValue ->
            val mergedByKey =
                spec
                    .decode(existingValue)
                    .associateByTo(LinkedHashMap(), spec.keyOf)
            var restored = 0
            for (record in records) {
                val sanitized = sanitize(record) ?: continue
                val key = spec.keyOf(sanitized)
                val existing = mergedByKey[key]
                if (existing != null &&
                    (spec.updatedAtOf(existing) > spec.updatedAtOf(sanitized) || existing == sanitized)
                ) {
                    continue
                }
                mergedByKey[key] = sanitized
                restored++
            }
            PassbookMetadataMergeResult(
                restoredCount = restored,
                encodedValue = if (restored > 0) spec.encode(mergedByKey.values) else null,
            )
        }

    override suspend fun restorePassbookManualCashExpensesBatch(expenses: List<PassbookManualCashExpenseBackupRecord>): Int =
        restoreTimestampedPassbookMetadataBatch(
            records = expenses,
            spec = MANUAL_CASH_EXPENSES_METADATA_SPEC,
            sanitize = ::sanitizeManualCashExpense,
        )

    override suspend fun restorePassbookTransactionAnnotationsBatch(
        annotations: List<PassbookTransactionAnnotationBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int =
        restoreTimestampedPassbookMetadataBatch(
            records = annotations,
            spec = TRANSACTION_ANNOTATIONS_METADATA_SPEC,
            sanitize = { record -> sanitizeTransactionAnnotation(record, resolveSmsProviderId) },
        )

    override suspend fun restorePassbookHiddenAccountsBatch(hiddenAccounts: List<PassbookHiddenAccountBackupRecord>): Int =
        restorePassbookMetadataBatch(
            records = hiddenAccounts,
            metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS,
        ) { existingValue ->
            val merged =
                PassbookLocalMetadataJsonCodec
                    .decodeHiddenAccountIds(existingValue)
                    .toMutableSet()
            var restored = 0
            for (record in hiddenAccounts) {
                val accountId = record.accountId.trim()
                if (accountId.isEmpty()) continue
                if (merged.add(accountId)) {
                    restored++
                }
            }
            PassbookMetadataMergeResult(
                restoredCount = restored,
                encodedValue = if (restored > 0) PassbookLocalMetadataJsonCodec.encodeHiddenAccountIds(merged) else null,
            )
        }

    override suspend fun restorePassbookAccountNicknamesBatch(
        nicknames: List<PassbookAccountNicknameBackupRecord>,
        overwriteExisting: Boolean,
    ): Int =
        restorePassbookMetadataBatch(
            records = nicknames,
            metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ACCOUNT_NICKNAMES,
        ) { existingValue ->
            val merged =
                PassbookLocalMetadataJsonCodec
                    .decodeAccountNicknames(existingValue)
                    .toMutableMap()
            var restored = 0
            for (record in nicknames) {
                val accountId = record.accountId.trim()
                val nickname = PassbookLocalMetadataJsonCodec.normalizeAccountNickname(record.nickname)
                if (accountId.isEmpty() || nickname.isEmpty()) continue
                val existing = merged[accountId]
                if (existing == nickname) continue
                if (existing != null && !overwriteExisting) continue
                merged[accountId] = nickname
                restored++
            }
            PassbookMetadataMergeResult(
                restoredCount = restored,
                encodedValue = if (restored > 0) PassbookLocalMetadataJsonCodec.encodeAccountNicknames(merged) else null,
            )
        }

    override suspend fun restorePassbookRefundLinksBatch(
        refundLinks: List<PassbookRefundLinkBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int =
        restoreTimestampedPassbookMetadataBatch(
            records = refundLinks,
            spec = REFUND_LINKS_METADATA_SPEC,
            sanitize = { record -> sanitizeRefundLink(record, resolveSmsProviderId) },
        )

    override suspend fun restorePassbookMergedDuplicateLinksBatch(
        mergedLinks: List<PassbookMergedDuplicateLinkBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int =
        restoreTimestampedPassbookMetadataBatch(
            records = mergedLinks,
            spec = MERGED_DUPLICATE_LINKS_METADATA_SPEC,
            sanitize = { record -> sanitizeMergedDuplicateLink(record, resolveSmsProviderId) },
        )

    override suspend fun restorePassbookDismissedDuplicatePairsBatch(
        dismissedPairs: List<PassbookDismissedDuplicatePairBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int =
        restorePassbookMetadataBatch(
            records = dismissedPairs,
            metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS,
        ) { existingValue ->
            val merged =
                PassbookLocalMetadataJsonCodec
                    .decodeDismissedDuplicatePairKeys(existingValue)
                    .toMutableSet()
            var restored = 0
            for (record in dismissedPairs) {
                val pairKey = sanitizeDismissedDuplicatePairKey(record, resolveSmsProviderId) ?: continue
                if (merged.add(pairKey)) {
                    restored++
                }
            }
            PassbookMetadataMergeResult(
                restoredCount = restored,
                encodedValue =
                    if (restored > 0) {
                        PassbookLocalMetadataJsonCodec.encodeDismissedDuplicatePairKeys(merged)
                    } else {
                        null
                    },
            )
        }

    private fun sanitizeManualCashExpense(record: PassbookManualCashExpenseBackupRecord): PassbookManualCashExpenseWireRecord? =
        com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
            .manualCashExpenseToWireRecordOrNull(record)

    private fun sanitizeTransactionAnnotation(
        record: PassbookTransactionAnnotationBackupRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): PassbookTransactionAnnotationWireRecord? {
        val txId =
            resolveRelinkedTransactionId(
                originalTransactionId = record.transactionId,
                fingerprint = record.sourceMessageFingerprint,
                protocol = record.protocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        val note = record.note.trim()
        val tags = PassbookLocalMetadataJsonCodec.normalizeTagList(record.tags)
        val excludedFromSpend = record.excludedFromSpend
        val personalSharePaise =
            if (excludedFromSpend) null else record.personalSharePaise?.takeIf { it > 0L }
        val categorySplits =
            if (excludedFromSpend) {
                emptyList()
            } else {
                PassbookLocalMetadataJsonCodec.normalizeCategorySplits(
                    record.categorySplits.map { split ->
                        PassbookCategorySplitWireRecord(
                            categoryKey = split.categoryKey,
                            amountPaise = split.amountPaise,
                            note = split.note,
                        )
                    },
                )
            }
        val billedInrOverridePaise = record.billedInrOverridePaise?.takeIf { it > 0L }
        val excludeFromSpendOverride = record.excludeFromSpendOverride
        val reconciliationStatus =
            PassbookLocalMetadataJsonCodec.normalizeReconciliationStatus(record.reconciliationStatus)
        val reconciledAtEpochMillis =
            normalizeReconciledAtEpochMillis(reconciliationStatus, record.reconciledAtEpochMillis)
        val hasContent =
            note.isNotEmpty() ||
                tags.isNotEmpty() ||
                excludedFromSpend ||
                personalSharePaise != null ||
                categorySplits.isNotEmpty() ||
                billedInrOverridePaise != null ||
                excludeFromSpendOverride != null ||
                reconciliationStatus != TransactionReconciliationStatus.UNCLEARED
        if (!hasContent) return null
        return PassbookTransactionAnnotationWireRecord(
            transactionId = txId,
            note = note,
            tags = tags,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
            excludedFromSpend = excludedFromSpend,
            personalSharePaise = personalSharePaise,
            categorySplits = categorySplits,
            billedInrOverridePaise = billedInrOverridePaise,
            excludeFromSpendOverride = excludeFromSpendOverride,
            reconciliationStatus = reconciliationStatus.name,
            reconciledAtEpochMillis = reconciledAtEpochMillis,
        )
    }

    private fun normalizeReconciledAtEpochMillis(
        status: TransactionReconciliationStatus,
        reconciledAtEpochMillis: Long?,
    ): Long? =
        if (status == TransactionReconciliationStatus.RECONCILED) {
            reconciledAtEpochMillis?.takeIf { it > 0L }
        } else {
            null
        }

    private fun resolveMergedAppSettingValue(
        key: String,
        existingValue: String?,
        restoredValue: String,
        isAddressVaulted: ((String) -> Boolean)? = null,
    ): String? {
        if (isAddressVaulted != null) {
            val vaultResolved =
                BackupVaultIsolationPolicy.resolveMetadataEntryForVault(
                    key = key,
                    value = restoredValue,
                    existingValue = existingValue,
                    failClosed = false,
                    isVaultedAddress = isAddressVaulted,
                ) ?: return null
            if (vaultResolved != restoredValue) return vaultResolved
        }
        return when (key) {
            BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY ->
                VaultPreRegisteredContactsBackupCodec.merge(
                    existingJson = existingValue,
                    restoredJson = restoredValue,
                ) ?: restoredValue
            BackupSettingsAllowlist.PASSBOOK_RECONCILIATION_CHECKPOINTS_KEY ->
                mergeReconciliationCheckpointsJson(
                    existingJson = existingValue,
                    restoredJson = restoredValue,
                )
            else -> restoredValue
        }
    }

    private fun mergeReconciliationCheckpointsJson(
        existingJson: String?,
        restoredJson: String,
    ): String {
        val merged = LinkedHashMap<String, PassbookAccountReconciliationCheckpointWireRecord>()
        for (existing in PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints(existingJson)) {
            merged[existing.accountId] = existing
        }
        for (incoming in PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints(restoredJson)) {
            val current = merged[incoming.accountId]
            if (current == null || incoming.lastReconciledAtEpochMillis > current.lastReconciledAtEpochMillis) {
                merged[incoming.accountId] = incoming
            }
        }
        return PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(merged.values)
    }

    private fun sanitizeRefundLink(
        record: PassbookRefundLinkBackupRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): PassbookRefundLinkWireRecord? {
        if (record.appliedAmountPaise <= 0L) return null
        val refundTxId =
            resolveRelinkedTransactionId(
                originalTransactionId = record.refundTransactionId,
                fingerprint = record.refundSourceMessageFingerprint,
                protocol = record.refundProtocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        val debitTxId =
            resolveRelinkedTransactionId(
                originalTransactionId = record.debitTransactionId,
                fingerprint = record.debitSourceMessageFingerprint,
                protocol = record.debitProtocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        if (refundTxId == debitTxId) return null
        return PassbookRefundLinkWireRecord(
            refundTransactionId = refundTxId,
            debitTransactionId = debitTxId,
            appliedAmountPaise = record.appliedAmountPaise,
            updatedAtEpochMillis = record.updatedAtEpochMillis,
        )
    }

    private fun sanitizeMergedDuplicateLink(
        record: PassbookMergedDuplicateLinkBackupRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): PassbookMergedDuplicateLinkWireRecord? {
        val keptTxId =
            resolveRelinkedTransactionId(
                originalTransactionId = record.keptTransactionId,
                fingerprint = record.keptSourceMessageFingerprint,
                protocol = record.keptProtocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        val droppedTxId =
            resolveRelinkedTransactionId(
                originalTransactionId = record.droppedTransactionId,
                fingerprint = record.droppedSourceMessageFingerprint,
                protocol = record.droppedProtocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        if (keptTxId == droppedTxId) return null
        return PassbookMergedDuplicateLinkWireRecord(
            keptTransactionId = keptTxId,
            droppedTransactionId = droppedTxId,
            mergedAtEpochMillis = record.mergedAtEpochMillis.coerceAtLeast(0L),
        )
    }

    private fun sanitizeDismissedDuplicatePairKey(
        record: PassbookDismissedDuplicatePairBackupRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): String? {
        val firstTxId =
            resolveRelinkedTransactionId(
                originalTransactionId = record.firstTransactionId,
                fingerprint = record.firstSourceMessageFingerprint,
                protocol = record.firstProtocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        val secondTxId =
            resolveRelinkedTransactionId(
                originalTransactionId = record.secondTransactionId,
                fingerprint = record.secondSourceMessageFingerprint,
                protocol = record.secondProtocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        return PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey(firstTxId, secondTxId).takeIf { it.isNotEmpty() }
    }

    override suspend fun restoreSavedOfferBookmarksBatch(
        offers: List<SavedOfferBookmarkBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        if (offers.isEmpty()) return 0
        return withRestoreIoContext {
            val candidates =
                offers.mapNotNull { record ->
                    resolveSavedOfferCandidate(record, resolveSmsProviderId)
                }
            if (candidates.isEmpty()) return@withRestoreIoContext 0
            val db = databaseProvider.get()
            val offerDao = db.extractedOfferDao()
            val passbookDao = db.passbookDao()
            val suppressedSmsIds =
                loadSuppressedOfferProviderIds(
                    offerDao = offerDao,
                    protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    candidates = candidates,
                )
            val suppressedMmsIds =
                loadSuppressedOfferProviderIds(
                    offerDao = offerDao,
                    protocol = CanonicalMessageIdCodec.PROTOCOL_MMS,
                    candidates = candidates,
                )
            val unsuppressedCandidates =
                candidates.filterNot { candidate ->
                    isSuppressedOfferCandidate(candidate, suppressedSmsIds, suppressedMmsIds)
                }
            if (unsuppressedCandidates.isEmpty()) return@withRestoreIoContext 0
            val existingUpdatedAtById =
                unsuppressedCandidates
                    .map { it.resolvedOfferId }
                    .distinct()
                    .chunked(OFFER_RESTORE_LOOKUP_CHUNK_SIZE)
                    .flatMap { chunk -> offerDao.getOfferUpdatedAtByIds(chunk) }
                    .associate { it.offerId to it.updatedAtEpochMillis }
            val parentMetas = mutableListOf<SmsMessageMetaEntity>()
            val entities = mutableListOf<ExtractedOfferEntity>()
            for (candidate in unsuppressedCandidates) {
                val mapped = mapRestorableSavedOffer(candidate, existingUpdatedAtById) ?: continue
                parentMetas += mapped.first
                entities += mapped.second
            }
            parentMetas.chunked(DB_BATCH_CHUNK_SIZE).forEach { passbookDao.insertSmsMessagesIgnore(it) }
            entities.chunked(DB_BATCH_CHUNK_SIZE).forEach { offerDao.upsertAll(it) }
            entities.size
        }
    }

    private suspend fun loadSuppressedOfferProviderIds(
        offerDao: ExtractedOfferDao,
        protocol: String,
        candidates: List<ResolvedSavedOfferCandidate>,
    ): Set<Long> {
        val providerIds =
            candidates
                .asSequence()
                .filter { it.suppressionProtocol == protocol }
                .mapNotNull { it.suppressionProviderId }
                .distinct()
                .toList()
        if (providerIds.isEmpty()) return emptySet()
        return providerIds
            .chunked(OFFER_RESTORE_LOOKUP_CHUNK_SIZE)
            .flatMap { chunk -> offerDao.getSuppressedProviderIdsForProtocol(protocol, chunk) }
            .toSet()
    }

    private fun isSuppressedOfferCandidate(
        candidate: ResolvedSavedOfferCandidate,
        suppressedSmsIds: Set<Long>,
        suppressedMmsIds: Set<Long>,
    ): Boolean {
        val providerId = candidate.suppressionProviderId ?: return false
        return when (candidate.suppressionProtocol) {
            CanonicalMessageIdCodec.PROTOCOL_MMS -> providerId in suppressedMmsIds
            CanonicalMessageIdCodec.PROTOCOL_SMS -> providerId in suppressedSmsIds
            else -> false
        }
    }

    private fun resolveSavedOfferCandidate(
        record: SavedOfferBookmarkBackupRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): ResolvedSavedOfferCandidate? {
        val originalOfferId = record.offerId.trim()
        val originalSourceSmsId = record.sourceSmsId.trim()
        if (originalOfferId.isEmpty() || originalSourceSmsId.isEmpty() || !record.isSaved) return null
        val resolvedSourceSmsId =
            resolveRelinkedMessageId(
                originalMessageId = originalSourceSmsId,
                fingerprint = record.sourceMessageFingerprint,
                protocol = record.protocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        val resolvedOfferId =
            if (resolvedSourceSmsId != originalSourceSmsId) {
                ExtractedOfferEntity.deterministicOfferId(resolvedSourceSmsId, record.couponCode)
            } else {
                originalOfferId
            }
        val parsed = CanonicalMessageIdCodec.parse(resolvedSourceSmsId)
        val suppressionProtocol =
            if (parsed == null) {
                null
            } else if (
                parsed.prefix.isEmpty() &&
                record.protocol?.equals(CanonicalMessageIdCodec.PROTOCOL_MMS, ignoreCase = true) == true
            ) {
                CanonicalMessageIdCodec.PROTOCOL_MMS
            } else {
                parsed.protocol
            }
        return ResolvedSavedOfferCandidate(
            record = record,
            resolvedSourceSmsId = resolvedSourceSmsId,
            resolvedOfferId = resolvedOfferId,
            suppressionProtocol = suppressionProtocol,
            suppressionProviderId = parsed?.providerId,
        )
    }

    private fun mapRestorableSavedOffer(
        candidate: ResolvedSavedOfferCandidate,
        existingUpdatedAtById: Map<String, Long>,
    ): Pair<SmsMessageMetaEntity, ExtractedOfferEntity>? {
        val record = candidate.record
        val existingUpdatedAt = existingUpdatedAtById[candidate.resolvedOfferId]
        if (existingUpdatedAt != null && existingUpdatedAt > record.updatedAtEpochMillis) return null
        val parentMeta = buildRestoredParentSmsMeta(candidate.resolvedSourceSmsId, record.senderAddress, record.receivedAtEpochMillis)
        val entity =
            ExtractedOfferEntity(
                offerId = candidate.resolvedOfferId,
                sourceSmsId = candidate.resolvedSourceSmsId,
                senderAddress = record.senderAddress,
                merchantNormalized = record.merchantNormalized,
                merchantDisplayName = record.merchantDisplayName,
                couponCode = record.couponCode,
                discountSummary = record.discountSummary,
                expiryEpochMillis = record.expiryEpochMillis,
                confidence = record.confidence,
                status = record.status,
                sourceBodyPreview = record.sourceBodyPreview,
                receivedAtEpochMillis = record.receivedAtEpochMillis,
                createdAtEpochMillis = record.createdAtEpochMillis,
                updatedAtEpochMillis = record.updatedAtEpochMillis,
                category = record.category,
                isSaved = true,
                savedAtEpochMillis = record.savedAtEpochMillis ?: record.updatedAtEpochMillis,
                normalizedSenderKey = ExtractedOfferEntity.normalizeSenderKey(record.senderAddress),
            )
        return parentMeta to entity
    }

    private data class ResolvedSavedOfferCandidate(
        val record: SavedOfferBookmarkBackupRecord,
        val resolvedSourceSmsId: String,
        val resolvedOfferId: String,
        val suppressionProtocol: String?,
        val suppressionProviderId: Long?,
    )

    private fun resolveRestoredFinanceIds(
        tx: FinanceTransactionRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): Pair<String, String>? {
        val trimmedId = tx.id.trim()
        val trimmedSource = tx.sourceMessageFingerprint.trim()
        if (trimmedId.isEmpty()) return null
        val parsedTxnId = CanonicalMessageIdCodec.parseTransactionId(trimmedId)
        val parsedSource = CanonicalMessageIdCodec.parse(trimmedSource)
        val isTelephonyBacked = parsedTxnId != null || parsedSource != null || !tx.protocol.isNullOrBlank()
        if (!isTelephonyBacked) {
            return trimmedId to trimmedSource.ifEmpty { trimmedId }
        }
        val canonicalFingerprint = trimmedSource.takeIf { it.isNotEmpty() && parsedSource == null } ?: return null
        val remappedTxId =
            resolveRelinkedTransactionId(
                originalTransactionId = trimmedId,
                fingerprint = canonicalFingerprint,
                protocol = tx.protocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        val originalMessageId =
            when {
                parsedSource != null -> trimmedSource
                parsedTxnId != null -> "${parsedTxnId.prefix.removePrefix("txn_")}${parsedTxnId.providerId}"
                else -> ""
            }
        val remappedSourceSmsId =
            resolveRelinkedMessageId(
                originalMessageId = originalMessageId,
                fingerprint = canonicalFingerprint,
                protocol = tx.protocol,
                resolveSmsProviderId = resolveSmsProviderId,
            ) ?: return null
        return remappedTxId to remappedSourceSmsId
    }

    private fun resolveOptionalRelinkedMessageId(
        rawMessageId: String?,
        fingerprint: String?,
        protocol: String?,
        resolveSmsProviderId: (String) -> Long?,
    ): String? {
        val trimmedId = rawMessageId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parsed = CanonicalMessageIdCodec.parse(trimmedId)
        val isTelephonyBacked = parsed != null || !protocol.isNullOrBlank()
        val fp = fingerprint?.trim()?.takeIf { it.isNotEmpty() }
        if (isTelephonyBacked && fp == null) return null
        return resolveRelinkedMessageId(
            originalMessageId = trimmedId,
            fingerprint = fp,
            protocol = protocol,
            resolveSmsProviderId = resolveSmsProviderId,
        )
    }

    private fun resolveOptionalRelinkedTransactionId(
        rawTransactionId: String?,
        fingerprint: String?,
        protocol: String?,
        resolveSmsProviderId: (String) -> Long?,
    ): String? {
        val trimmedId = rawTransactionId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parsed = CanonicalMessageIdCodec.parseTransactionId(trimmedId)
        val isTelephonyBacked = parsed != null || !protocol.isNullOrBlank()
        val fp = fingerprint?.trim()?.takeIf { it.isNotEmpty() }
        if (isTelephonyBacked && fp == null) return null
        return resolveRelinkedTransactionId(
            originalTransactionId = trimmedId,
            fingerprint = fp,
            protocol = protocol,
            resolveSmsProviderId = resolveSmsProviderId,
        )
    }

    private data class RestoredFinancePointerLinks(
        val pairedSourceSmsId: String?,
        val counterpartyAccountId: String?,
        val supersededByTransactionId: String?,
        val matchedMandateId: String?,
    )

    private fun resolveRestoredFinancePointerLinks(
        tx: FinanceTransactionRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): RestoredFinancePointerLinks =
        RestoredFinancePointerLinks(
            pairedSourceSmsId =
                resolveOptionalRelinkedMessageId(
                    rawMessageId = tx.pairedSourceSmsId,
                    fingerprint = tx.pairedSourceMessageFingerprint,
                    protocol = tx.pairedSourceProtocol,
                    resolveSmsProviderId = resolveSmsProviderId,
                ),
            counterpartyAccountId = tx.counterpartyAccountId?.trim()?.ifBlank { null },
            supersededByTransactionId =
                resolveOptionalRelinkedTransactionId(
                    rawTransactionId = tx.supersededByTransactionId,
                    fingerprint = tx.supersededByMessageFingerprint,
                    protocol = tx.supersededByProtocol,
                    resolveSmsProviderId = resolveSmsProviderId,
                ),
            matchedMandateId =
                resolveOptionalRelinkedTransactionId(
                    rawTransactionId = tx.matchedMandateId,
                    fingerprint = tx.matchedMandateMessageFingerprint,
                    protocol = tx.matchedMandateProtocol,
                    resolveSmsProviderId = resolveSmsProviderId,
                ),
        )

    private fun mapRestoredFinanceTransaction(
        tx: FinanceTransactionRecord,
        existingAccountsByKey: Map<Triple<String, String, AccountKind>, FinancialAccountEntity>,
        resolveSmsProviderId: (String) -> Long?,
    ): Pair<SmsMessageMetaEntity, FinancialTransactionEntity>? {
        val (resolvedTxId, sourceId) = resolveRestoredFinanceIds(tx, resolveSmsProviderId) ?: return null
        val safeLast4 = normalizeMaskedLast4(tx.maskedAccountLast4)
        val safeCounterpartyLast4 = tx.counterpartyLast4?.let(::normalizeMaskedLast4OrNull)
        val normalizedInst = tx.institution.trim().ifBlank { "UNKNOWN" }
        val resolvedMerchant = tx.merchantOrPayee?.trim()?.ifBlank { null } ?: normalizedInst
        val resolvedAccountKind = parseAccountKind(tx.accountKind)
        val resolvedState = parseFinancialTransactionState(tx.state)
        val resolvedUmn = tx.umnOrMandateRef?.trim()?.ifBlank { null }
        val resolvedRrn =
            tx.rrn?.trim()?.ifBlank { null }
                ?: tx.referenceId
                    ?.trim()
                    ?.ifBlank { null }
                    ?.takeUnless { it == resolvedUmn }
        val accountKey = Triple(normalizedInst, safeLast4, resolvedAccountKind)
        val resolvedAccountId =
            existingAccountsByKey[accountKey]?.accountId
                ?: "${resolvedAccountKind.name.lowercase(Locale.ROOT)}_${normalizedInst.lowercase(Locale.ROOT)}_$safeLast4"
        val links = resolveRestoredFinancePointerLinks(tx, resolveSmsProviderId)
        val meta = buildRestoredParentSmsMeta(sourceId, normalizedInst, tx.timestampEpochMs)
        val entity =
            FinancialTransactionEntity(
                id = resolvedTxId,
                sourceSmsId = sourceId,
                pairedSourceSmsId = links.pairedSourceSmsId,
                accountId = resolvedAccountId,
                counterpartyAccountId = links.counterpartyAccountId,
                institution = normalizedInst,
                accountKind = resolvedAccountKind,
                last4 = safeLast4,
                counterpartyLast4 = safeCounterpartyLast4,
                state = resolvedState,
                mandateStatus = parseMandateLifecycleStatus(tx.mandateStatus),
                supersededByTransactionId = links.supersededByTransactionId,
                matchedMandateId = links.matchedMandateId,
                umnOrMandateRef = resolvedUmn,
                rrn = resolvedRrn,
                merchantRaw = resolvedMerchant,
                merchantNormalized = resolvedMerchant.lowercase(Locale.ROOT),
                merchantDisplayName = resolvedMerchant,
                amountPaise = tx.amountMinorUnits,
                maxMandateCapPaise = tx.maxMandateCapPaise,
                scheduledDebitEpochMillis = tx.scheduledDebitEpochMillis,
                occurredAtEpochMillis = tx.timestampEpochMs,
                paymentRail = parsePaymentRail(tx.paymentRail),
                direction = resolveRestoredTransactionDirection(tx.isCredit, resolvedState),
                reportedBalanceAfterPaise = tx.availableBalancePaise,
                availableLimitAfterPaise = tx.availableLimitAfterPaise,
                confidence = 1.0f,
                userOverridden = tx.userOverridden,
                createdAt = tx.timestampEpochMs,
                updatedAt = tx.timestampEpochMs,
                currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(tx.currency),
                parsedAmountPaise = tx.parsedAmountPaise?.takeIf { it > 0L },
            )
        return meta to entity
    }

    private fun buildRestoredParentSmsMeta(
        sourceId: String,
        normalizedInst: String,
        timestampEpochMs: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = sourceId,
            senderAddress = normalizedInst,
            previewBody = "",
            timestampEpochMillis = timestampEpochMs,
            simSlot = 1,
            category = SmsCategory.TRANSACTIONS.name,
            createdAt = timestampEpochMs,
            updatedAt = timestampEpochMs,
        )

    private fun resolveRestoredTransactionDirection(
        isCredit: Boolean,
        state: FinancialTransactionState,
    ): TransactionDirection =
        when {
            isCredit -> TransactionDirection.CREDIT
            state == FinancialTransactionState.UPCOMING_MANDATE ||
                state == FinancialTransactionState.MANDATE_REGISTRATION -> TransactionDirection.NOTICE
            state == FinancialTransactionState.INTERNAL_TRANSFER -> TransactionDirection.NEUTRAL
            else -> TransactionDirection.DEBIT
        }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private fun buildRestoredAccountEntities(
        transactions: List<FinancialTransactionEntity>,
        existingAccountsByKey: Map<Triple<String, String, AccountKind>, FinancialAccountEntity>,
        restoredCardConfigsByAccountId: Map<String, Pair<Long?, Int?>> = emptyMap(),
    ): List<FinancialAccountEntity> {
        val referenceTimeEpochMillis =
            maxOf(
                existingAccountsByKey.values.maxOfOrNull { it.lastSmsTimestampMillis } ?: 0L,
                transactions.maxOfOrNull { it.occurredAtEpochMillis } ?: 0L,
            )
        val builtFromTransactions =
            transactions.groupBy { it.accountId }.map { (accountId, txns) ->
                val ordered = txns.sortedBy { it.occurredAtEpochMillis }
                val latest = ordered.last()
                val latestWithBalance =
                    ordered.lastOrNull {
                        it.reportedBalanceAfterPaise != null &&
                            it.currencyCode.equals(FinancialTransaction.DEFAULT_CURRENCY_CODE, ignoreCase = true)
                    }
                val latestWithLimit =
                    ordered.lastOrNull {
                        it.availableLimitAfterPaise != null &&
                            it.currencyCode.equals(FinancialTransaction.DEFAULT_CURRENCY_CODE, ignoreCase = true)
                    }
                val existing = existingAccountsByKey[Triple(latest.institution, latest.last4, latest.accountKind)]
                val restoredConfig = restoredCardConfigsByAccountId[accountId]
                val effectiveBillingCycleDay = restoredConfig?.second ?: existing?.billingCycleDay
                val effectiveRefTime =
                    if (referenceTimeEpochMillis > 0L) {
                        referenceTimeEpochMillis
                    } else {
                        latest.occurredAtEpochMillis
                    }
                val cycleWindow =
                    CreditCardCycleCalculator.activeCycleWindow(
                        referenceTimeEpochMillis = effectiveRefTime,
                        billingCycleDay = effectiveBillingCycleDay,
                    )
                var upiSpendPaise = 0L
                var totalSpendPaise = 0L
                for (txn in ordered) {
                    if (txn.direction != TransactionDirection.DEBIT) continue
                    if (!txn.currencyCode.equals(FinancialTransaction.DEFAULT_CURRENCY_CODE, ignoreCase = true)) {
                        continue
                    }
                    if (txn.occurredAtEpochMillis !in cycleWindow.startInclusiveMillis until cycleWindow.endExclusiveMillis) {
                        continue
                    }
                    if (txn.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND) {
                        upiSpendPaise += txn.amountPaise
                        totalSpendPaise += txn.amountPaise
                    } else if (txn.accountKind.isCreditCard && txn.state == FinancialTransactionState.POSTED_EXPENSE) {
                        totalSpendPaise += txn.amountPaise
                    }
                }
                val anchorTxn =
                    if (latest.accountKind.isCreditCard) {
                        latestWithLimit ?: latest
                    } else {
                        latestWithBalance ?: latest
                    }
                val existingBalancePaise = existing?.reportedBalancePaise
                val resolvedReportedBalancePaise =
                    when {
                        latestWithBalance == null -> existingBalancePaise
                        existing == null || existingBalancePaise == null ->
                            latestWithBalance.reportedBalanceAfterPaise
                        latestWithBalance.occurredAtEpochMillis >= existing.lastSmsTimestampMillis ->
                            latestWithBalance.reportedBalanceAfterPaise
                        else -> existingBalancePaise
                    }
                val existingLimitPaise = existing?.availableCreditLimitPaise
                val resolvedAvailableCreditLimitPaise =
                    when {
                        latestWithLimit == null -> existingLimitPaise
                        existing == null || existingLimitPaise == null ->
                            latestWithLimit.availableLimitAfterPaise
                        latestWithLimit.occurredAtEpochMillis >= existing.lastSmsTimestampMillis ->
                            latestWithLimit.availableLimitAfterPaise
                        else -> existingLimitPaise
                    }
                val (resolvedLastSmsTimestampMillis, resolvedLastSmsId) =
                    if (existing == null || anchorTxn.occurredAtEpochMillis >= existing.lastSmsTimestampMillis) {
                        anchorTxn.occurredAtEpochMillis to anchorTxn.sourceSmsId
                    } else {
                        existing.lastSmsTimestampMillis to existing.lastSmsId
                    }
                FinancialAccountEntity(
                    accountId = accountId,
                    institution = latest.institution,
                    displayName = existing?.displayName ?: "${latest.institution} ··${latest.last4}",
                    accountKind = latest.accountKind,
                    last4 = latest.last4,
                    reportedBalancePaise = resolvedReportedBalancePaise,
                    availableCreditLimitPaise = resolvedAvailableCreditLimitPaise,
                    totalCreditLimitPaise = restoredConfig?.first ?: existing?.totalCreditLimitPaise,
                    cycleUpiSpendPaise = upiSpendPaise,
                    cycleTotalSpendPaise = totalSpendPaise,
                    billingCycleDay = effectiveBillingCycleDay,
                    lastSmsTimestampMillis = resolvedLastSmsTimestampMillis,
                    lastSmsId = resolvedLastSmsId,
                    createdAt = existing?.createdAt ?: ordered.first().occurredAtEpochMillis,
                    updatedAt = maxOf(existing?.updatedAt ?: 0L, latest.occurredAtEpochMillis),
                )
            }
        if (restoredCardConfigsByAccountId.isEmpty()) return builtFromTransactions
        val builtIds = builtFromTransactions.mapTo(HashSet()) { it.accountId }
        val existingById = existingAccountsByKey.values.associateBy { it.accountId }
        val configOnlyUpdates =
            restoredCardConfigsByAccountId.mapNotNull { (accountId, restoredConfig) ->
                if (accountId in builtIds) return@mapNotNull null
                val existing = existingById[accountId] ?: return@mapNotNull null
                val updatedLimit = restoredConfig.first ?: existing.totalCreditLimitPaise
                val updatedCycleDay = restoredConfig.second ?: existing.billingCycleDay
                if (updatedLimit == existing.totalCreditLimitPaise &&
                    updatedCycleDay == existing.billingCycleDay
                ) {
                    return@mapNotNull null
                }
                existing.copy(
                    totalCreditLimitPaise = updatedLimit,
                    billingCycleDay = updatedCycleDay,
                    updatedAt = maxOf(existing.updatedAt, referenceTimeEpochMillis),
                )
            }
        return if (configOnlyUpdates.isEmpty()) builtFromTransactions else builtFromTransactions + configOnlyUpdates
    }

    private fun hasRestorableClassificationMetadata(
        record: SmsMessageRecord,
        customFolderName: String? = null,
    ): Boolean {
        val trimmedCategory = record.category.trim()
        val hasNonDefaultCategory =
            trimmedCategory.isNotEmpty() &&
                !trimmedCategory.equals("Personal", ignoreCase = true)
        val hasCustomFolder = !customFolderName.isNullOrBlank()
        return hasNonDefaultCategory || hasCustomFolder || record.labels.any { it.isNotBlank() }
    }

    private suspend fun persistClassificationMetadata(links: List<ClassificationMetadataLink>) {
        withRestoreIoContext {
            val dao = databaseProvider.get().classificationAuditDao()
            val lookupMessageIds =
                links
                    .map { it.localProviderId }
                    .distinct()
                    .flatMap { id -> listOf(CanonicalMessageIdCodec.smsMessageId(id), id.toString()) }
            val existingById = HashMap<String, ClassificationAuditEntity>(lookupMessageIds.size * 2)
            for (chunk in lookupMessageIds.chunked(AUDIT_LOOKUP_CHUNK_SIZE)) {
                for (entity in dao.getByMessageIds(chunk)) {
                    existingById[entity.messageId] = entity
                }
            }

            val auditsById = LinkedHashMap<String, ClassificationAuditEntity>(links.size * 2)
            for (link in links) {
                val canonicalKey = CanonicalMessageIdCodec.smsMessageId(link.localProviderId)
                val legacyBareKey = link.localProviderId.toString()
                val existing =
                    auditsById[canonicalKey]
                        ?: existingById[canonicalKey]
                        ?: existingById[legacyBareKey]
                auditsById[canonicalKey] =
                    mergeClassificationAudit(canonicalKey, existing, link.record, link.customFolderName)
            }
            if (auditsById.isNotEmpty()) {
                dao.upsertAll(auditsById.values.toList())
            }
        }
    }

    private fun mergeClassificationAudit(
        messageIdKey: String,
        existing: ClassificationAuditEntity?,
        record: SmsMessageRecord,
        incomingCustomFolderName: String?,
    ): ClassificationAuditEntity {
        val existingLabels =
            existing
                ?.labelsCsv
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        val incomingLabels = record.labels.map { it.trim() }.filter { it.isNotEmpty() }
        val mergedLabelsCsv = (existingLabels + incomingLabels).distinct().sorted().joinToString(",")
        val incomingCategory = resolveRestoredCategory(record.category)
        val mergedCategory =
            if (
                existing != null &&
                !existing.category.equals(SmsCategory.PERSONAL.name, ignoreCase = true)
            ) {
                existing.category
            } else {
                incomingCategory
            }
        val normalizedIncomingFolder = incomingCustomFolderName?.trim()?.takeIf { it.isNotEmpty() }
        val mergedCustomFolder = existing?.customFolderName?.takeIf { it.isNotBlank() } ?: normalizedIncomingFolder
        return if (existing != null) {
            existing.copy(
                messageId = messageIdKey,
                category = mergedCategory,
                customFolderName = mergedCustomFolder,
                labelsCsv = mergedLabelsCsv,
                visibleInAllMessages = true,
            )
        } else {
            ClassificationAuditEntity(
                messageId = messageIdKey,
                category = mergedCategory,
                customFolderName = normalizedIncomingFolder,
                labelsCsv = mergedLabelsCsv,
                transactionScore = 0.0,
                promotionScore = 0.0,
                confidence = 1.0,
                traiSuffix = "NONE",
                traiPriorWeight = 0.0,
                winningRuleId = RESTORE_RULE_ID,
                rulePackVersion = RESTORE_RULE_ID,
                normalizedTemplateHash = "",
                phishingFlagged = false,
                passbookEligible = false,
                visibleInAllMessages = true,
                evaluatedAtEpochMs = record.timestampEpochMs,
            )
        }
    }

    private fun resolveRestoredCategory(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return SmsCategory.PERSONAL.name
        val matched = SmsCategory.entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        return matched?.name ?: trimmed
    }

    private fun parseInsertedId(uri: android.net.Uri): Long? = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0L }

    private fun toSmsContentValues(record: SmsMessageRecord): ContentValues =
        ContentValues().apply {
            put(Telephony.Sms.ADDRESS, record.address)
            put(Telephony.Sms.BODY, record.body)
            put(Telephony.Sms.DATE, record.timestampEpochMs)
            put(Telephony.Sms.DATE_SENT, record.timestampEpochMs)
            put(Telephony.Sms.TYPE, MessageDeduplicator.resolvedMessageType(record))
            put(Telephony.Sms.READ, if (record.isRead) 1 else 0)
            put(Telephony.Sms.SEEN, if (record.isSeen) 1 else 0)
            put(Telephony.Sms.LOCKED, if (record.isStarred) 1 else 0)
            put(Telephony.Sms.SUBSCRIPTION_ID, record.simSlot)
        }

    private fun parseCategory(raw: String): SmsCategory =
        SmsCategory.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: SmsCategory.PERSONAL

    private fun parseReminderType(raw: String): ReminderType =
        ReminderType.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: ReminderType.BILL

    private fun parseReminderStatus(raw: String): ReminderStatus =
        ReminderStatus.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: ReminderStatus.ACTIVE

    private fun parseAccountKind(raw: String): AccountKind =
        AccountKind.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: AccountKind.BANK_ACCOUNT

    private fun parseFinancialTransactionState(raw: String): FinancialTransactionState =
        FinancialTransactionState.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: FinancialTransactionState.POSTED_EXPENSE

    private fun parseMandateLifecycleStatus(raw: String): MandateLifecycleStatus =
        MandateLifecycleStatus.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: MandateLifecycleStatus.NONE

    private fun parsePaymentRail(raw: String): PaymentRail =
        PaymentRail.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: PaymentRail.UPI

    private fun normalizeMaskedLast4(raw: String): String = raw.filter { it.isDigit() }.takeLast(4).padStart(4, '0')

    private fun normalizeMaskedLast4OrNull(raw: String): String? {
        val digits = raw.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        return digits.takeLast(4).padStart(4, '0')
    }

    private fun normalizeScheduleUuid(
        reminderId: String,
        rawScheduleId: String,
    ): String {
        val parsed = runCatching { UUID.fromString(rawScheduleId.trim()) }.getOrNull()
        if (parsed != null) {
            return parsed.toString().lowercase(Locale.ROOT)
        }
        return UUID
            .nameUUIDFromBytes(
                "restored-schedule:$reminderId:$rawScheduleId".toByteArray(Charsets.UTF_8),
            ).toString()
            .lowercase(Locale.ROOT)
    }

    private fun synthesizeLegacyScheduleUuid(
        reminderId: String,
        dueEpochMs: Long,
    ): String =
        UUID
            .nameUUIDFromBytes(
                "legacy-reminder-schedule:$reminderId:$dueEpochMs".toByteArray(Charsets.UTF_8),
            ).toString()
            .lowercase(Locale.ROOT)

    companion object {
        private const val RESTORE_RULE_ID = "backup_restore_v1"
        private const val INSERT_BATCH_CHUNK_SIZE = 100
        private const val DB_BATCH_CHUNK_SIZE = 250
        private const val OFFER_RESTORE_LOOKUP_CHUNK_SIZE = 200
        private const val PINNED_PROVIDER_THREAD_LOOKUP_CHUNK_SIZE = 200
        private const val AUDIT_LOOKUP_CHUNK_SIZE = 500
        private const val THREAD_KEY_PREFIX = "thread:"
        private const val MAX_GROUP_NAME_LENGTH = 64
        private const val SHA256_HEX_LEN = 64
        private const val SCHEDULE_WARNING_UUID_PREFIX_LEN = 8
        private const val SCHEDULED_MMS_AAD_PREFIX = "privatesms:scheduled-mms:"
        private const val SCHEDULED_MMS_FILE_STEM_PREFIX = "sched_"
        private const val DEFAULT_SCHEDULED_ATTACHMENT_NAME = "attachment"

        private val EMPTY_CHECK_PROJECTION = arrayOf(Telephony.Sms._ID)
        private val THREAD_ADDRESS_PROJECTION = arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS)
        private val MMS_THREAD_PROJECTION = arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID)

        private val INDEX_SMS_PROJECTION =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
            )

        private val MANUAL_CASH_EXPENSES_METADATA_SPEC =
            TimestampedPassbookMetadataSpec(
                metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
                decode = PassbookLocalMetadataJsonCodec::decodeManualCashExpenses,
                encode = { PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(it.toList()) },
                keyOf = PassbookManualCashExpenseWireRecord::id,
                updatedAtOf = PassbookManualCashExpenseWireRecord::updatedAtEpochMillis,
            )

        private val TRANSACTION_ANNOTATIONS_METADATA_SPEC =
            TimestampedPassbookMetadataSpec(
                metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
                decode = PassbookLocalMetadataJsonCodec::decodeTransactionAnnotations,
                encode = PassbookLocalMetadataJsonCodec::encodeTransactionAnnotations,
                keyOf = PassbookTransactionAnnotationWireRecord::transactionId,
                updatedAtOf = PassbookTransactionAnnotationWireRecord::updatedAtEpochMillis,
            )

        private val REFUND_LINKS_METADATA_SPEC =
            TimestampedPassbookMetadataSpec(
                metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS,
                decode = PassbookLocalMetadataJsonCodec::decodeRefundLinks,
                encode = PassbookLocalMetadataJsonCodec::encodeRefundLinks,
                keyOf = PassbookRefundLinkWireRecord::refundTransactionId,
                updatedAtOf = PassbookRefundLinkWireRecord::updatedAtEpochMillis,
            )

        private val MERGED_DUPLICATE_LINKS_METADATA_SPEC =
            TimestampedPassbookMetadataSpec(
                metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MERGED_DUPLICATE_LINKS,
                decode = PassbookLocalMetadataJsonCodec::decodeMergedDuplicateLinks,
                encode = PassbookLocalMetadataJsonCodec::encodeMergedDuplicateLinks,
                keyOf = PassbookMergedDuplicateLinkWireRecord::droppedTransactionId,
                updatedAtOf = PassbookMergedDuplicateLinkWireRecord::mergedAtEpochMillis,
            )
    }
}

private data class PassbookMetadataMergeResult(
    val restoredCount: Int,
    val encodedValue: String?,
)

private class TimestampedPassbookMetadataSpec<TWire>(
    val metadataKey: String,
    val decode: (String?) -> List<TWire>,
    val encode: (Collection<TWire>) -> String,
    val keyOf: (TWire) -> String,
    val updatedAtOf: (TWire) -> Long,
)

private data class ParsedPinnedRestoreCandidate(
    val record: PinnedMessageBackupRecord,
    val resolvedMessageId: String,
    val protocol: MessageProtocol,
    val providerId: Long,
)

private data class PinnedRestoreVaultLookup(
    val tombstonedKeys: Set<Pair<MessageProtocol, Long>>,
    val nonProviderBackedKeys: Set<Pair<MessageProtocol, Long>>,
    val providerBackedMetaKeys: Set<Pair<MessageProtocol, Long>>,
    val metaThreadIdByKey: Map<Pair<MessageProtocol, Long>, Long>,
    val metaNormalizedAddressByKey: Map<Pair<MessageProtocol, Long>, String> = emptyMap(),
)

private data class StagedPendingScheduledRecord(
    val messageEntity: ScheduledMessageEntity,
    val partEntities: List<ScheduledMessagePartEntity>,
    val stagedAttachments: List<ScheduledMessageAttachmentEntity>,
    val outcome: SingleScheduledRestoreOutcome,
)

private data class SingleScheduledRestoreOutcome(
    val armed: Boolean,
    val attachmentsRestored: Int = 0,
    val missingAttachments: Int = 0,
    val warning: String? = null,
)

private data class ScheduledMmsAttachmentsRestoreOutcome(
    val entities: List<ScheduledMessageAttachmentEntity> = emptyList(),
    val missingCount: Int = 0,
)

private enum class ScheduledRestoreHoldReason(
    val failureReason: String,
    val warningSuffix: String,
) {
    PAST_DUE(
        failureReason = ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_PAST_DUE,
        warningSuffix = "was held in Needs attention because its scheduled time passed before backup restore.",
    ),
    LEGACY_RECURRENCE_UNVERIFIED(
        failureReason = ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_LEGACY_RECURRENCE_UNVERIFIED,
        warningSuffix = "was held in Needs attention because this legacy backup did not record recurring end limits.",
    ),
    RECURRENCE_EXHAUSTED(
        failureReason = ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_RECURRENCE_EXHAUSTED,
        warningSuffix = "was held in Needs attention because its recurring schedule already reached its end limit.",
    ),
    ;

    companion object {
        fun resolve(
            record: PendingScheduledSmsBackupRecord,
            recurrence: NormalizedRecurrenceState,
            isFailedDueToMissingAttachments: Boolean,
            nowMs: Long,
        ): ScheduledRestoreHoldReason? =
            when {
                isFailedDueToMissingAttachments -> null
                recurrence.isExhausted(record.scheduledForEpochMillis) -> RECURRENCE_EXHAUSTED
                record.scheduledForEpochMillis <= nowMs -> PAST_DUE
                recurrence.rule != null && !record.recurrenceBoundsRecorded -> LEGACY_RECURRENCE_UNVERIFIED
                else -> null
            }
    }
}

private data class NormalizedRecurrenceState(
    val rule: String?,
    val endEpochMillis: Long?,
    val maxOccurrences: Int?,
    val completedCount: Int?,
) {
    fun isExhausted(scheduledForEpochMillis: Long): Boolean {
        if (rule == null) return false
        val reachedMax = maxOccurrences != null && (completedCount ?: 0) >= maxOccurrences
        val pastEnd = endEpochMillis != null && scheduledForEpochMillis > endEpochMillis
        return reachedMax || pastEnd
    }

    companion object {
        fun from(record: PendingScheduledSmsBackupRecord): NormalizedRecurrenceState {
            val normalizedRule = ReminderRecurrenceCalculator.normalizeSupportedRule(record.recurrenceRule)
            if (normalizedRule == null) {
                return NormalizedRecurrenceState(
                    rule = null,
                    endEpochMillis = null,
                    maxOccurrences = null,
                    completedCount = null,
                )
            }
            return NormalizedRecurrenceState(
                rule = normalizedRule,
                endEpochMillis = record.recurrenceEndEpochMillis?.takeIf { it > 0L },
                maxOccurrences = record.recurrenceMaxOccurrences?.takeIf { it > 0 },
                completedCount = record.recurrenceCompletedCount?.coerceAtLeast(0),
            )
        }
    }
}

private val VALID_MANUAL_RECURRING_CADENCES: Set<String> =
    setOf("DAILY", "WEEKLY", "MONTHLY", "QUARTERLY", "ANNUAL")
private val VALID_MANUAL_RECURRING_POSTING_MODES: Set<String> =
    setOf("CONFIRM_ON_DUE", "AUTO_POST")
private val VALID_MANUAL_RECURRING_LIFECYCLE_STATES: Set<String> =
    setOf("ACTIVE", "PAUSED", "CANCELLED")
private val VALID_MANUAL_RECURRING_OCCURRENCE_STATUSES: Set<String> =
    setOf("POSTED", "SKIPPED")

private fun parseIsoLocalDateOrNull(raw: String?): java.time.LocalDate? {
    val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return runCatching { java.time.LocalDate.parse(trimmed) }.getOrNull()
}

private fun normalizeManualRecurringCadence(raw: String): String? {
    val normalized = raw.trim().uppercase(java.util.Locale.ROOT)
    return normalized.takeIf { it in VALID_MANUAL_RECURRING_CADENCES }
}

private fun normalizeManualRecurringPostingMode(raw: String): String {
    val normalized = raw.trim().uppercase(java.util.Locale.ROOT)
    return if (normalized in VALID_MANUAL_RECURRING_POSTING_MODES) normalized else "CONFIRM_ON_DUE"
}

private fun normalizeManualRecurringLifecycleState(raw: String): String {
    val normalized = raw.trim().uppercase(java.util.Locale.ROOT)
    return if (normalized in VALID_MANUAL_RECURRING_LIFECYCLE_STATES) normalized else "ACTIVE"
}

private fun normalizeManualRecurringOccurrenceStatus(raw: String): String? {
    val normalized = raw.trim().uppercase(java.util.Locale.ROOT)
    return normalized.takeIf { it in VALID_MANUAL_RECURRING_OCCURRENCE_STATUSES }
}

private fun normalizeManualRecurringTagsJson(raw: String): String = raw.trim().takeIf { it.startsWith("[") && it.endsWith("]") } ?: "[]"

internal object ManualRecurringRestoreReconciler {
    private val INDIA_ZONE: java.time.ZoneId = java.time.ZoneId.of("Asia/Kolkata")
    private const val MAX_RECONCILE_STEPS = 4_000

    fun indexLatestUpdatedAtById(templates: List<PassbookManualRecurringTemplateBackupRecord>): Map<String, Long> {
        val result = LinkedHashMap<String, Long>()
        for (record in templates) {
            val id = record.id.trim()
            if (id.isEmpty()) continue
            val updatedAt = record.updatedAtEpochMillis.coerceAtLeast(0L)
            val existing = result[id]
            if (existing == null || updatedAt > existing) {
                result[id] = updatedAt
            }
        }
        return result
    }

    fun collectMissingPreWindowOccurrences(
        templates: List<PassbookManualRecurringTemplateEntity>,
        windowStartEpochMs: Long,
        existingOccurrences: List<PassbookManualRecurringOccurrenceEntity>,
    ): List<PassbookManualRecurringOccurrenceEntity> {
        val windowStartDate =
            java.time.Instant
                .ofEpochMilli(windowStartEpochMs)
                .atZone(INDIA_ZONE)
                .toLocalDate()
        val existingKeys = existingOccurrences.mapTo(HashSet()) { it.occurrenceKey }
        val existingComposites = existingOccurrences.mapTo(HashSet()) { it.templateId to it.dueLocalDateIso }
        val synthesized = ArrayList<PassbookManualRecurringOccurrenceEntity>()
        for (template in templates) {
            appendMissingForTemplate(
                template = template,
                windowStartDate = windowStartDate,
                existingKeys = existingKeys,
                existingComposites = existingComposites,
                out = synthesized,
            )
        }
        return synthesized
    }

    private fun appendMissingForTemplate(
        template: PassbookManualRecurringTemplateEntity,
        windowStartDate: java.time.LocalDate,
        existingKeys: Set<String>,
        existingComposites: Set<Pair<String, String>>,
        out: MutableList<PassbookManualRecurringOccurrenceEntity>,
    ) {
        val startDate = parseIsoLocalDateOrNull(template.startDateIso) ?: return
        val lastProcessed = parseIsoLocalDateOrNull(template.lastProcessedDueDateIso) ?: return
        val endDate = parseIsoLocalDateOrNull(template.endDateIso)
        val reconcileEnd = resolveReconcileEnd(lastProcessed, windowStartDate, endDate)
        if (reconcileEnd.isBefore(startDate)) return
        var stepIndex = 0
        while (stepIndex < MAX_RECONCILE_STEPS) {
            val candidate = advanceDueDate(startDate, stepIndex, template.cadence) ?: break
            if (candidate.isAfter(reconcileEnd)) break
            val dueDateIso = candidate.toString()
            val occurrenceKey = "${template.id}:$dueDateIso"
            if (occurrenceKey !in existingKeys && (template.id to dueDateIso) !in existingComposites) {
                out.add(
                    PassbookManualRecurringOccurrenceEntity(
                        occurrenceKey = occurrenceKey,
                        templateId = template.id,
                        dueLocalDateIso = dueDateIso,
                        status = "SKIPPED",
                        postedExpenseId = null,
                        processedAtEpochMillis = 0L,
                    ),
                )
            }
            stepIndex += 1
        }
    }

    private fun resolveReconcileEnd(
        lastProcessed: java.time.LocalDate,
        windowStartDate: java.time.LocalDate,
        endDate: java.time.LocalDate?,
    ): java.time.LocalDate {
        val boundedByWindow = if (lastProcessed.isBefore(windowStartDate)) lastProcessed else windowStartDate
        return if (endDate != null && endDate.isBefore(boundedByWindow)) endDate else boundedByWindow
    }

    private fun advanceDueDate(
        anchorStartDate: java.time.LocalDate,
        occurrenceIndex: Int,
        cadence: String,
    ): java.time.LocalDate? =
        when (cadence) {
            "DAILY" -> anchorStartDate.plusDays(occurrenceIndex.toLong())
            "WEEKLY" -> anchorStartDate.plusWeeks(occurrenceIndex.toLong())
            "MONTHLY" -> anchorStartDate.plusMonths(occurrenceIndex.toLong())
            "QUARTERLY" -> anchorStartDate.plusMonths(occurrenceIndex.toLong() * 3L)
            "ANNUAL" -> anchorStartDate.plusYears(occurrenceIndex.toLong())
            else -> null
        }
}

private const val MAX_SPLIT_GROUP_ID_LENGTH = 128
private const val SAVINGS_GOAL_LINK_TYPE_TAG_RULE = "TAG_RULE"
private const val MAX_SAVINGS_GOAL_LINK_TARGET_LENGTH = 128
private const val MAX_SAVINGS_GOAL_ALLOCATION_BPS = 10_000
private val VALID_SAVINGS_GOAL_LINK_TYPES = setOf("SMS_ACCOUNT", "MANUAL_ACCOUNT", "TAG_RULE")
