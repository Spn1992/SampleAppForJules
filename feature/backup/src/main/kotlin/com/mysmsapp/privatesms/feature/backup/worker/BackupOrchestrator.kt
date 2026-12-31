package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.DriveOAuthTokenSnapshot
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.CanonicalMessageIdCodec
import com.mysmsapp.privatesms.feature.backup.ExtractedManifestBlobs
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.ParsedCanonicalMessageId
import com.mysmsapp.privatesms.feature.backup.PassbookCsvImportedTransactionBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualRecurringOccurrenceBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookRefundLinkBackupDataSource
import com.mysmsapp.privatesms.feature.backup.PendingScheduledMmsAttachmentBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsBackupRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.buildReferencedBlobStorageIds
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.VerifiedDriveArchiveBlobIndex
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveVerificationResult
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult
import com.mysmsapp.privatesms.feature.backup.storageIdOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.UUID
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

@Serializable
enum class BackupRunTrigger {
    MANUAL,
    SCHEDULED,
    VERIFY,
}

@Serializable
enum class BackupRunDestination {
    SAF,
    SAF_AND_DRIVE,
}

@Serializable
enum class BackupRunOutcome {
    SUCCESS,
    PARTIAL,
    FAILED,
    SKIPPED_UNCHANGED,
}

@Serializable
data class BackupRunHistoryEntry(
    val timestampEpochMs: Long,
    val trigger: BackupRunTrigger,
    val destination: BackupRunDestination,
    val archiveFileName: String? = null,
    val archiveSizeBytes: Long = 0L,
    val messageCount: Int = 0,
    val outcome: BackupRunOutcome,
    val failureCategory: String? = null,
)

interface BackupConfigRepository {
    fun getSafFolderConfig(): SafFolderConfig?

    fun updateSafFolderConfig(config: SafFolderConfig?)

    fun getDriveSyncStatus(): DriveSyncStatus

    fun updateDriveSyncStatus(status: DriveSyncStatus)

    fun getScheduleConfig(): BackupScheduleConfig

    fun updateScheduleConfig(config: BackupScheduleConfig)

    fun getContentSelection(): BackupContentSelection = BackupContentSelection()

    fun updateContentSelection(selection: BackupContentSelection) {}

    fun getBackupRunHistory(): List<BackupRunHistoryEntry> = emptyList()

    fun appendBackupRunHistoryEntry(entry: BackupRunHistoryEntry) {}

    fun getLastBackupWatermark(): String? = null

    fun updateLastBackupWatermark(watermark: String?) {}

    fun getLastSafBackupWatermark(): String? = getLastBackupWatermark()

    fun updateLastSafBackupWatermark(watermark: String?) = updateLastBackupWatermark(watermark)

    fun getLastDriveBackupWatermark(): String? = null

    fun updateLastDriveBackupWatermark(watermark: String?) {}

    suspend fun computePreExportChangeWatermark(
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
    ): String? = null

    suspend fun computeChangeWatermark(
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
        dataSource: StreamingBackupDataSource,
    ): String? = computePreExportChangeWatermark(nowEpochMs, contentSelection)

    fun getPassphraseChars(): CharArray

    fun updatePassphraseChars(passphrase: CharArray) {}

    fun getPrintableRecoveryKey(): String

    fun getDriveAccessToken(): String?

    fun updateDriveAccessToken(token: String?)

    fun getDriveRefreshToken(): String? = null

    fun getDriveAccessTokenExpiresAtEpochMs(): Long? = null

    fun getDriveOAuthTokens(): DriveOAuthTokenSnapshot =
        DriveOAuthTokenSnapshot(
            accessToken = getDriveAccessToken(),
            refreshToken = getDriveRefreshToken(),
            expiresAtEpochMs = getDriveAccessTokenExpiresAtEpochMs(),
        )

    fun updateDriveOAuthTokens(
        accessToken: String?,
        refreshToken: String?,
        expiresAtEpochMs: Long?,
    ) {
        updateDriveAccessToken(accessToken)
    }

    fun getPendingDriveOAuthRequest(): PendingDriveOAuthRequest? = null

    fun setPendingDriveOAuthRequest(request: PendingDriveOAuthRequest?) {}

    fun consumePendingDriveOAuthRedirectUri(): String? = DriveOAuthRedirectBridge.consumePendingRedirect()

    fun consumeCredentialRecoveryNotice(): Boolean = false

    fun getVerifiedDriveArchiveBlobIndex(): VerifiedDriveArchiveBlobIndex? = null

    fun clearAll() {}

    fun isUnmeteredWifiConnected(): Boolean

    fun isNetworkAvailable(): Boolean

    suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload

    suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource =
        StreamingBackupDataSource.fromPayload(collectCurrentPayload(nowEpochMs))
}

data class BackupExecutionReport(
    val safResult: SafWriteAndVerifyResult,
    val driveMirrored: Boolean,
    val driveError: DriveOAuthErrorType = DriveOAuthErrorType.NONE,
    val driveErrorDiagnosticCode: String? = null,
    val newBlobsEncrypted: Int = 0,
    val existingBlobsSkipped: Int = 0,
    val driveBlobsUploaded: Int = 0,
    val driveBlobsSkipped: Int = 0,
    val driveBlobsPruned: Int = 0,
    val messageCount: Int = 0,
    val senderRuleCount: Int = 0,
    val financeRecordCount: Int = 0,
    val skippedUnchanged: Boolean = false,
)

@Suppress("LargeClass")
class BackupOrchestrator
    @Suppress("LongParameterList")
    constructor(
        private val configRepository: BackupConfigRepository,
        private val safStorage: SafBackupStorage,
        private val driveSyncClient: DriveSyncClient,
        private val logger: PrivacySafeLogger,
        private val argon2Config: Argon2idConfig = Argon2idConfig(),
        private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
        private val driveOAuthClient: DriveOAuthClient = NoOpDriveOAuthClient,
        private val maxConcurrentDriveBlobUploads: Int = DEFAULT_MAX_CONCURRENT_DRIVE_UPLOADS,
    ) {
        init {
            require(maxConcurrentDriveBlobUploads >= 1) { "maxConcurrentDriveBlobUploads must be >= 1" }
        }

        fun hasConfiguredSafFolder(): Boolean = configRepository.getSafFolderConfig() != null

        fun isManualSchedule(): Boolean =
            configRepository.getScheduleConfig().frequency == com.mysmsapp.privatesms.core.model.ScheduleFrequency.MANUAL

        /**
         * Executes a bounded-memory end-to-end encrypted `PSMSBK01` streaming backup with sidecar MMS blobs:
         * 1. Seeds known per-blob encryption keys from retained `PSMSBK01` archives in the primary SAF folder.
         * 2. Streams SMS, MMS metadata, address roles, rules, reminders, finance records, and a blob reference
         *    table as NDJSON through Tink `AES256_GCM_HKDF_1MB` (`StreamingBackupEngine` + `DualSlotEnvelopeManager`).
         * 3. Computes canonical SHA-256 digests of each MMS binary part via `PartPayloadHasher` and encrypts
         *    only newly added parts into `blobs/<sha256>.psmsblob` with a fresh random per-blob `AES256_GCM_HKDF_1MB`
         *    key and AAD bound to `(sha256, backupId)`.
         * 4. Immediately decrypt-verifies the written `.psmsbak` archive, rotates archives beyond `keepLastN`,
         *    and runs safe mark-and-sweep garbage collection on `blobs/`.
         * 5. Optionally mirrors only missing encrypted blobs and the new `.psmsbak` archive to Google Drive
         *    without failing the primary SAF backup if OAuth or connectivity fails.
         */
        @Suppress("LongMethod", "CyclomaticComplexMethod", "TooGenericExceptionCaught")
        suspend fun runBackupNow(
            nowEpochMs: Long,
            trigger: BackupRunTrigger = BackupRunTrigger.MANUAL,
        ): BackupExecutionReport =
            withContext(dispatcherProvider.io) {
                val safConfig =
                    configRepository.getSafFolderConfig()
                        ?: run {
                            val error = IllegalStateException("Primary SAF backup folder is not configured")
                            configRepository.appendBackupRunHistoryEntry(
                                BackupRunHistoryEntry(
                                    timestampEpochMs = nowEpochMs,
                                    trigger = trigger,
                                    destination = BackupRunDestination.SAF,
                                    outcome = BackupRunOutcome.FAILED,
                                    failureCategory = classifyBackupFailureCategory(error),
                                ),
                            )
                            throw error
                        }

                val passphrase = configRepository.getPassphraseChars()
                val recoveryKey = RecoveryKey.parse(configRepository.getPrintableRecoveryKey())
                val schedule = configRepository.getScheduleConfig()
                val contentSelection = configRepository.getContentSelection()
                val scopeFilter = contentSelection.resolveScopeFilter(nowEpochMs)
                val backupId = UUID.randomUUID()

                var newBlobsEncrypted = 0
                var existingBlobsSkipped = 0
                var smsCount = 0
                var mmsCount = 0
                var senderRuleCount = 0
                var financeRecordCount = 0
                var driveSyncEnabled = false
                val referencedBlobTable = LinkedHashMap<String, SidecarBlobReference>()

                try {
                    val driveStatus = configRepository.getDriveSyncStatus()
                    driveSyncEnabled = driveStatus.enabled && driveSyncClient.isSupportedInFlavor
                    val retentionPolicy = schedule.toRetentionPolicy()
                    var preExportWatermark: String? = null
                    if (trigger == BackupRunTrigger.SCHEDULED && schedule.skipScheduledIfUnchanged) {
                        val skipCheck =
                            ScheduledBackupSkipWatermarkHelper.trySkipScheduledBackupIfUnchanged(
                                configRepository = configRepository,
                                safStorage = safStorage,
                                logger = logger,
                                safConfig = safConfig,
                                contentSelection = contentSelection,
                                driveSyncEnabled = driveSyncEnabled,
                                driveStatus = driveStatus,
                                nowEpochMs = nowEpochMs,
                            )
                        preExportWatermark = skipCheck.computedWatermark
                        if (skipCheck.skippedReport != null) {
                            return@withContext skipCheck.skippedReport
                        }
                        if (skipCheck.driveCatchUpOnly) {
                            val catchUpReport =
                                tryRunDriveCatchUpOnly(
                                    safConfig = safConfig,
                                    schedule = schedule,
                                    driveStatus = driveStatus,
                                    passphrase = passphrase,
                                    recoveryKey = recoveryKey,
                                    existingArchiveCount = skipCheck.existingArchiveCount,
                                    computedWatermark = skipCheck.computedWatermark,
                                    nowEpochMs = nowEpochMs,
                                    trigger = trigger,
                                )
                            if (catchUpReport != null) {
                                return@withContext catchUpReport
                            }
                        }
                    }
                    val blobIndex = safStorage.openBlobIndex(safConfig.treeUri)
                    val preScannedArchiveBlobs =
                        safStorage.scanRetainedArchiveBlobs(
                            treeUri = safConfig.treeUri,
                            passphrase = passphrase,
                            recoveryKey = recoveryKey,
                            blobIndex = blobIndex,
                            retentionPolicy = retentionPolicy,
                            nowEpochMs = nowEpochMs,
                        )
                    val existingBlobRefs = preScannedArchiveBlobs.existingBlobRefs
                    var exportPassWatermark: String? = null
                    val safResult =
                        configRepository.openStreamingBackupSource(nowEpochMs).use { dataSource ->
                            val writeResult =
                                safStorage.writeStreamVerifyAndRotateSuspend(
                                    treeUri = safConfig.treeUri,
                                    passphrase = passphrase,
                                    recoveryKey = recoveryKey,
                                    argon2Config = argon2Config,
                                    backupId = backupId,
                                    keepLastN = schedule.keepLastN,
                                    nowEpochMs = nowEpochMs,
                                    blobIndex = blobIndex,
                                    preScannedArchiveBlobs = preScannedArchiveBlobs,
                                    newArchiveReferencedBlobShasProvider = {
                                        buildReferencedBlobStorageIds(referencedBlobTable)
                                    },
                                    retentionPolicy = retentionPolicy,
                                ) { plaintextOut ->
                                    val ndjsonWriter = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
                                    val allowedSettings = filterSettingsForBackup(dataSource, contentSelection)
                                    val simSubscriptions = dataSource.loadSimSubscriptions()
                                    ndjsonWriter.writeRecord(
                                        NdjsonArchiveRecord.Header(
                                            schemaVersion = dataSource.schemaVersion,
                                            backupId = backupId.toString(),
                                            createdAtEpochMs = dataSource.createdAtEpochMs,
                                            appVersion = dataSource.appVersion,
                                            settings = allowedSettings,
                                            simSubscriptions = simSubscriptions,
                                            scopeSummary = contentSelection.toArchiveScopeSummary(scopeFilter),
                                        ),
                                    )

                                    val starredMessages = dataSource.starredMessages().toList()
                                    val pinnedMessages = dataSource.pinnedMessages().toList()
                                    val singleMessageOverrides = dataSource.singleMessageOverrides().toList()
                                    val savedOfferBookmarks = dataSource.savedOfferBookmarks().toList()
                                    val reminders =
                                        if (contentSelection.includeReminders) {
                                            dataSource.reminders().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val passbookTransactionOverrides =
                                        if (contentSelection.includeFinance) {
                                            dataSource.passbookTransactionOverrides().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val passbookCategoryOverrides =
                                        if (contentSelection.includeFinance) {
                                            dataSource.passbookCategoryOverrides().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val passbookTransactionAnnotations =
                                        if (contentSelection.includeFinance) {
                                            dataSource.passbookTransactionAnnotations().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val passbookRefundLinks =
                                        if (contentSelection.includeFinance && dataSource is PassbookRefundLinkBackupDataSource) {
                                            dataSource.passbookRefundLinks().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val passbookMergedDuplicateLinks =
                                        if (contentSelection.includeFinance) {
                                            dataSource.passbookMergedDuplicateLinks().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val passbookDismissedDuplicatePairs =
                                        if (contentSelection.includeFinance) {
                                            dataSource.passbookDismissedDuplicatePairs().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val passbookSmartReminders =
                                        if (contentSelection.includeFinance) {
                                            dataSource.passbookSmartReminders().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val passbookIouEntries =
                                        if (contentSelection.includeFinance) {
                                            dataSource.passbookIouEntries().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val passbookIouSettlementLinks =
                                        if (contentSelection.includeFinance) {
                                            dataSource.passbookIouSettlementLinks().toList()
                                        } else {
                                            emptyList()
                                        }
                                    val referencedSmsProviderIds = HashSet<Long>()
                                    val referencedMmsProviderIds = HashSet<Long>()
                                    for (starred in starredMessages) {
                                        if (!isCanonicalFingerprint(starred.messageFingerprint)) {
                                            collectReferencedProviderId(
                                                CanonicalMessageIdCodec.parse(starred.messageId),
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                    }
                                    for (pinned in pinnedMessages) {
                                        if (!isCanonicalFingerprint(pinned.messageFingerprint)) {
                                            collectReferencedProviderId(
                                                CanonicalMessageIdCodec.parse(pinned.messageId),
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                    }
                                    for (overrideRecord in singleMessageOverrides) {
                                        if (!isCanonicalFingerprint(overrideRecord.messageFingerprint)) {
                                            collectReferencedProviderId(
                                                CanonicalMessageIdCodec.parse(overrideRecord.messageId),
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                    }
                                    for (savedOffer in savedOfferBookmarks) {
                                        if (!isCanonicalFingerprint(savedOffer.sourceMessageFingerprint)) {
                                            collectReferencedProviderId(
                                                CanonicalMessageIdCodec.parse(savedOffer.sourceSmsId),
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                    }
                                    for (txOverride in passbookTransactionOverrides) {
                                        if (!isCanonicalFingerprint(txOverride.sourceMessageFingerprint)) {
                                            collectReferencedProviderId(
                                                CanonicalMessageIdCodec.parseTransactionId(txOverride.transactionId),
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                    }
                                    for (categoryOverride in passbookCategoryOverrides) {
                                        if (!isCanonicalFingerprint(categoryOverride.sourceMessageFingerprint)) {
                                            collectReferencedProviderId(
                                                CanonicalMessageIdCodec.parseTransactionId(categoryOverride.transactionId),
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                    }
                                    for (annotation in passbookTransactionAnnotations) {
                                        if (!isCanonicalFingerprint(annotation.sourceMessageFingerprint)) {
                                            collectReferencedProviderId(
                                                CanonicalMessageIdCodec.parseTransactionId(annotation.transactionId),
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                    }
                                    for (refundLink in passbookRefundLinks) {
                                        if (!isCanonicalFingerprint(refundLink.refundSourceMessageFingerprint)) {
                                            collectReferencedProviderId(
                                                CanonicalMessageIdCodec.parseTransactionId(refundLink.refundTransactionId),
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                        if (!isCanonicalFingerprint(refundLink.debitSourceMessageFingerprint)) {
                                            collectReferencedProviderId(
                                                CanonicalMessageIdCodec.parseTransactionId(refundLink.debitTransactionId),
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                    }
                                    for (mergedLink in passbookMergedDuplicateLinks) {
                                        collectMergedDuplicateLinkReferencedProviderIds(
                                            mergedLink = mergedLink,
                                            referencedSmsProviderIds = referencedSmsProviderIds,
                                            referencedMmsProviderIds = referencedMmsProviderIds,
                                        )
                                    }
                                    for (dismissedPair in passbookDismissedDuplicatePairs) {
                                        collectDismissedDuplicatePairReferencedProviderIds(
                                            dismissedPair = dismissedPair,
                                            referencedSmsProviderIds = referencedSmsProviderIds,
                                            referencedMmsProviderIds = referencedMmsProviderIds,
                                        )
                                    }
                                    for (smartReminder in passbookSmartReminders) {
                                        collectSmartReminderReferencedProviderIds(
                                            reminder = smartReminder,
                                            referencedSmsProviderIds = referencedSmsProviderIds,
                                            referencedMmsProviderIds = referencedMmsProviderIds,
                                        )
                                    }
                                    for (iouEntry in passbookIouEntries) {
                                        collectIouEntryReferencedProviderIds(
                                            entry = iouEntry,
                                            referencedSmsProviderIds = referencedSmsProviderIds,
                                            referencedMmsProviderIds = referencedMmsProviderIds,
                                        )
                                    }
                                    for (settlementLink in passbookIouSettlementLinks) {
                                        collectIouSettlementLinkReferencedProviderIds(
                                            link = settlementLink,
                                            referencedSmsProviderIds = referencedSmsProviderIds,
                                            referencedMmsProviderIds = referencedMmsProviderIds,
                                        )
                                    }
                                    val financeTransactions =
                                        if (contentSelection.includeFinance) {
                                            dataSource.financeTransactions().toList()
                                        } else {
                                            emptyList()
                                        }
                                    for (finance in financeTransactions) {
                                        currentCoroutineContext().ensureActive()
                                        collectFinanceReferencedProviderIds(
                                            finance = finance,
                                            referencedSmsProviderIds = referencedSmsProviderIds,
                                            referencedMmsProviderIds = referencedMmsProviderIds,
                                        )
                                    }
                                    val reminderSourceMessageIds = HashMap<String, Long>()
                                    val reminderLifecycleById =
                                        HashMap<String, com.mysmsapp.privatesms.feature.backup.ReminderLifecycleMetadata>()
                                    for (reminder in reminders) {
                                        dataSource.reminderLifecycleMetadata(reminder.id)?.let { lifecycle ->
                                            reminderLifecycleById[reminder.id] = lifecycle
                                        }
                                        val srcId = dataSource.reminderSourceMessageId(reminder.id)?.takeIf { it > 0L }
                                        if (srcId != null) {
                                            reminderSourceMessageIds[reminder.id] = srcId
                                            referencedSmsProviderIds.add(srcId)
                                            referencedMmsProviderIds.add(srcId)
                                        } else {
                                            val parsedFp = CanonicalMessageIdCodec.parse(reminder.sourceMessageFingerprint.orEmpty())
                                            collectReferencedProviderId(
                                                parsedFp,
                                                referencedSmsProviderIds,
                                                referencedMmsProviderIds,
                                            )
                                        }
                                        collectReminderReferencedProviderIds(
                                            reminder = reminder,
                                            referencedSmsProviderIds = referencedSmsProviderIds,
                                            referencedMmsProviderIds = referencedMmsProviderIds,
                                        )
                                    }
                                    val smsFingerprintsByProviderId = HashMap<Long, String>(referencedSmsProviderIds.size)
                                    val mmsFingerprintsByProviderId = HashMap<Long, String>(referencedMmsProviderIds.size)
                                    val exportedSmsProviderIds = HashSet<Long>()
                                    val exportedMmsProviderIds = HashSet<Long>()
                                    val exportedThreadIds = HashSet<Long>()

                                    dataSource.smsMessages().collect { sms ->
                                        val providerId = sms.providerMessageId
                                        val threadId = providerId?.let { dataSource.smsThreadId(it) }
                                        if (!scopeFilter.matchesMessage(sms.timestampEpochMs, threadId)) return@collect
                                        if (providerId != null) exportedSmsProviderIds.add(providerId)
                                        if (threadId != null && threadId > 0L) exportedThreadIds.add(threadId)
                                        val customFolderName = providerId?.let { dataSource.smsCustomFolderName(it) }
                                        if (providerId != null && providerId in referencedSmsProviderIds) {
                                            smsFingerprintsByProviderId[providerId] = MessageDeduplicator.messageFingerprint(sms)
                                        }
                                        ndjsonWriter.writeRecord(
                                            NdjsonArchiveRecord.Sms(
                                                record = sms,
                                                customFolderName = customFolderName,
                                            ),
                                        )
                                        smsCount++
                                    }

                                    dataSource.mmsMessages().collect { mmsSource ->
                                        if (!scopeFilter.matchesMessage(mmsSource.timestampEpochMs, mmsSource.threadId)) return@collect
                                        mmsSource.threadId?.takeIf { it > 0L }?.let { exportedThreadIds.add(it) }
                                        val resolvedParts = ArrayList<MmsPartRecord>(mmsSource.parts.size)
                                        for (part in mmsSource.parts) {
                                            val streamOpener = part.openBinaryStream
                                            if (streamOpener != null && contentSelection.includeMmsAttachments) {
                                                val resolvedBlob =
                                                    hashAndEnsureSidecarBlobEncrypted(
                                                        contentType = part.contentType,
                                                        openPlaintextStream = streamOpener,
                                                        blobIndex = blobIndex,
                                                        existingBlobRefs = existingBlobRefs,
                                                        referencedBlobTable = referencedBlobTable,
                                                        backupId = backupId,
                                                    )
                                                newBlobsEncrypted += resolvedBlob.delta.newlyEncrypted
                                                existingBlobsSkipped += resolvedBlob.delta.existingSkipped
                                                resolvedParts.add(
                                                    MmsPartRecord(
                                                        seq = part.seq,
                                                        contentType = part.contentType,
                                                        fileName = part.fileName,
                                                        inlineText = part.inlineText,
                                                        blobSha256 = resolvedBlob.sha256Hex,
                                                        byteSize = resolvedBlob.plaintextByteSize,
                                                    ),
                                                )
                                            } else if (streamOpener == null) {
                                                val textBytes =
                                                    part.inlineText
                                                        ?.toByteArray(Charsets.UTF_8)
                                                        ?.size
                                                        ?.toLong() ?: 0L
                                                resolvedParts.add(
                                                    MmsPartRecord(
                                                        seq = part.seq,
                                                        contentType = part.contentType,
                                                        fileName = part.fileName,
                                                        inlineText = part.inlineText,
                                                        blobSha256 = null,
                                                        byteSize = textBytes,
                                                    ),
                                                )
                                            }
                                        }

                                        val mmsRecord =
                                            MmsMessageRecord(
                                                timestampEpochMs = mmsSource.timestampEpochMs,
                                                messageBox = mmsSource.messageBox,
                                                messageId = mmsSource.messageId,
                                                subject = mmsSource.subject,
                                                addresses = mmsSource.addresses,
                                                parts = resolvedParts,
                                                simSlot = mmsSource.simSlot,
                                                isStarred = mmsSource.isStarred,
                                                category = mmsSource.category,
                                                labels = mmsSource.labels,
                                                providerMessageId = mmsSource.providerMessageId,
                                            )
                                        val mmsProviderId = mmsRecord.providerMessageId
                                        if (mmsProviderId != null) {
                                            exportedMmsProviderIds.add(mmsProviderId)
                                        }
                                        if (mmsProviderId != null && mmsProviderId in referencedMmsProviderIds) {
                                            mmsFingerprintsByProviderId[mmsProviderId] = MessageDeduplicator.mmsFingerprint(mmsRecord)
                                        }
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.Mms(mmsRecord))
                                        mmsCount++
                                    }

                                    if (contentSelection.includeRules) {
                                        var emittedScopedRules = false
                                        dataSource.scopedSenderRules().collect { scopedRule ->
                                            emittedScopedRules = true
                                            ndjsonWriter.writeRecord(
                                                NdjsonArchiveRecord.Rule(
                                                    record = scopedRule.toLegacySenderRuleRecord(),
                                                    ruleId = scopedRule.ruleId,
                                                    displaySender = scopedRule.displaySender,
                                                    scope = scopedRule.scope,
                                                    customFolderName = scopedRule.customFolderName,
                                                    normalizedTemplateHash = scopedRule.normalizedTemplateHash,
                                                    scopedCompositeKey = scopedRule.scopedCompositeKey,
                                                    intentLabelsCsv = scopedRule.intentLabelsCsv,
                                                    createdAtEpochMs = scopedRule.createdAtEpochMs,
                                                ),
                                            )
                                            senderRuleCount++
                                        }
                                        if (!emittedScopedRules) {
                                            dataSource.senderRules().collect { rule ->
                                                ndjsonWriter.writeRecord(NdjsonArchiveRecord.Rule(rule))
                                                senderRuleCount++
                                            }
                                        }
                                        dataSource.blockRules().collect { blockRule ->
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.BlockRule(blockRule))
                                        }
                                        dataSource.keywordSortingRules().collect { keywordRule ->
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.KeywordSortingRule(keywordRule))
                                        }
                                        dataSource.customFolders().collect { customFolder ->
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.CustomFolder(customFolder))
                                        }
                                        dataSource.trustedSenders().collect { trustedSender ->
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.TrustedSender(trustedSender))
                                        }
                                        dataSource.trai1909Reports().collect { report ->
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.Trai1909Report(report))
                                        }
                                    }
                                    emitEnrichedMessageRecords(
                                        records = starredMessages,
                                        ndjsonWriter = ndjsonWriter,
                                        scopeFilter = scopeFilter,
                                        exportedSmsProviderIds = exportedSmsProviderIds,
                                        exportedMmsProviderIds = exportedMmsProviderIds,
                                        smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                        mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                        messageId = { it.messageId },
                                        messageFingerprint = { it.messageFingerprint },
                                        protocol = { it.protocol },
                                        withEnrichment = { record, resolvedFingerprint, resolvedProtocol ->
                                            record.copy(
                                                messageFingerprint = resolvedFingerprint,
                                                protocol = resolvedProtocol,
                                            )
                                        },
                                        wrapRecord = { NdjsonArchiveRecord.StarredMessage(it) },
                                    )
                                    emitEnrichedMessageRecords(
                                        records = pinnedMessages,
                                        ndjsonWriter = ndjsonWriter,
                                        scopeFilter = scopeFilter,
                                        exportedSmsProviderIds = exportedSmsProviderIds,
                                        exportedMmsProviderIds = exportedMmsProviderIds,
                                        smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                        mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                        messageId = { it.messageId },
                                        messageFingerprint = { it.messageFingerprint },
                                        protocol = { it.protocol },
                                        withEnrichment = { record, resolvedFingerprint, resolvedProtocol ->
                                            record.copy(
                                                messageFingerprint = resolvedFingerprint,
                                                protocol = resolvedProtocol,
                                            )
                                        },
                                        wrapRecord = { enrichedWithFingerprint ->
                                            val resolvedAddressKey =
                                                enrichedWithFingerprint.normalizedAddressKey
                                                    ?: dataSource.resolveThreadNormalizedAddressKey(enrichedWithFingerprint.threadId)
                                            val enriched =
                                                if (resolvedAddressKey != enrichedWithFingerprint.normalizedAddressKey) {
                                                    enrichedWithFingerprint.copy(normalizedAddressKey = resolvedAddressKey)
                                                } else {
                                                    enrichedWithFingerprint
                                                }
                                            NdjsonArchiveRecord.PinnedMessage(enriched)
                                        },
                                    )
                                    emitEnrichedMessageRecords(
                                        records = singleMessageOverrides,
                                        ndjsonWriter = ndjsonWriter,
                                        scopeFilter = scopeFilter,
                                        exportedSmsProviderIds = exportedSmsProviderIds,
                                        exportedMmsProviderIds = exportedMmsProviderIds,
                                        smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                        mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                        messageId = { it.messageId },
                                        messageFingerprint = { it.messageFingerprint },
                                        protocol = { it.protocol },
                                        withEnrichment = { record, resolvedFingerprint, resolvedProtocol ->
                                            record.copy(
                                                messageFingerprint = resolvedFingerprint,
                                                protocol = resolvedProtocol,
                                            )
                                        },
                                        wrapRecord = { NdjsonArchiveRecord.SingleMessageOverride(it) },
                                    )
                                    dataSource.threadTriageStates().collect { triageState ->
                                        if (!matchesScopedThreadMetadata(
                                                threadId = parseThreadIdFromKey(triageState.threadKey),
                                                timestampEpochMs = triageState.updatedAtMillis,
                                                scopeFilter = scopeFilter,
                                                exportedThreadIds = exportedThreadIds,
                                            )
                                        ) {
                                            return@collect
                                        }
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.ThreadTriageState(triageState))
                                    }
                                    dataSource.conversationNotificationPreferences().collect { notificationPref ->
                                        if (!matchesScopedThreadMetadata(
                                                threadId = parseThreadIdFromKey(notificationPref.threadKey),
                                                timestampEpochMs = notificationPref.updatedAtEpochMillis,
                                                scopeFilter = scopeFilter,
                                                exportedThreadIds = exportedThreadIds,
                                            )
                                        ) {
                                            return@collect
                                        }
                                        ndjsonWriter.writeRecord(
                                            NdjsonArchiveRecord.ConversationNotificationPreference(notificationPref),
                                        )
                                    }
                                    dataSource.threadCustomizations().collect { customization ->
                                        if (!matchesScopedThreadMetadata(
                                                threadId = parseThreadIdFromKey(customization.threadKey),
                                                timestampEpochMs = customization.updatedAtEpochMillis,
                                                scopeFilter = scopeFilter,
                                                exportedThreadIds = exportedThreadIds,
                                            )
                                        ) {
                                            return@collect
                                        }
                                        ndjsonWriter.writeRecord(
                                            NdjsonArchiveRecord.ThreadCustomization(customization),
                                        )
                                    }
                                    dataSource.threadAutoDeleteTimers().collect { timer ->
                                        if (!matchesScopedThreadMetadata(
                                                threadId = parseThreadIdFromKey(timer.threadKey),
                                                timestampEpochMs = timer.updatedAtEpochMillis,
                                                scopeFilter = scopeFilter,
                                                exportedThreadIds = exportedThreadIds,
                                            )
                                        ) {
                                            return@collect
                                        }
                                        ndjsonWriter.writeRecord(
                                            NdjsonArchiveRecord.ThreadAutoDeleteTimer(timer),
                                        )
                                    }
                                    val scheduledMmsOpener = dataSource as? ScheduledMmsAttachmentStreamProvider
                                    dataSource.pendingScheduledSms().collect { scheduledSms ->
                                        if (!scopeFilter.isUnfiltered) {
                                            val matchesThread =
                                                !scopeFilter.hasThreadFilter ||
                                                    scheduledSms.conversationId in scopeFilter.includedThreadIds
                                            val matchesDate =
                                                !scopeFilter.hasDateBounds ||
                                                    scopeFilter.matchesTimestamp(scheduledSms.scheduledForEpochMillis)
                                            if (!matchesThread || !matchesDate) return@collect
                                        }
                                        val (resolvedRecord, delta) =
                                            resolvePendingScheduledSmsForBackup(
                                                record = scheduledSms,
                                                attachmentOpener = scheduledMmsOpener,
                                                blobIndex = blobIndex,
                                                existingBlobRefs = existingBlobRefs,
                                                referencedBlobTable = referencedBlobTable,
                                                backupId = backupId,
                                                includeMmsAttachments = contentSelection.includeMmsAttachments,
                                            )
                                        newBlobsEncrypted += delta.newlyEncrypted
                                        existingBlobsSkipped += delta.existingSkipped
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PendingScheduledSms(resolvedRecord))
                                    }
                                    for (savedOffer in savedOfferBookmarks) {
                                        val parsed = CanonicalMessageIdCodec.parse(savedOffer.sourceSmsId)
                                        if (!scopeFilter.isUnfiltered &&
                                            !isParsedMessageExported(parsed, exportedSmsProviderIds, exportedMmsProviderIds)
                                        ) {
                                            continue
                                        }
                                        val enriched =
                                            if (isCanonicalFingerprint(savedOffer.sourceMessageFingerprint)) {
                                                savedOffer
                                            } else {
                                                val (resolvedFp, resolvedProtocol) =
                                                    resolveFingerprintAndProtocol(
                                                        parsed = parsed,
                                                        existingProtocol = savedOffer.protocol,
                                                        smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                        mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                    )
                                                savedOffer.copy(
                                                    sourceMessageFingerprint = resolvedFp,
                                                    protocol = resolvedProtocol,
                                                )
                                            }
                                        if (!scopeFilter.isUnfiltered && !isCanonicalFingerprint(enriched.sourceMessageFingerprint)) {
                                            continue
                                        }
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.SavedOfferBookmark(enriched))
                                    }
                                    if (contentSelection.includeReminders) {
                                        for (reminder in reminders) {
                                            val srcId = reminderSourceMessageIds[reminder.id]
                                            val parsedFromFp =
                                                if (srcId == null) {
                                                    CanonicalMessageIdCodec.parse(reminder.sourceMessageFingerprint.orEmpty())
                                                } else {
                                                    null
                                                }
                                            val (resolvedFp, resolvedProtocol) =
                                                when {
                                                    srcId != null -> {
                                                        val smsFp = smsFingerprintsByProviderId[srcId]
                                                        val mmsFp = mmsFingerprintsByProviderId[srcId]
                                                        when {
                                                            smsFp != null -> smsFp to CanonicalMessageIdCodec.PROTOCOL_SMS
                                                            mmsFp != null -> mmsFp to CanonicalMessageIdCodec.PROTOCOL_MMS
                                                            else -> null to null
                                                        }
                                                    }
                                                    parsedFromFp != null ->
                                                        resolveFingerprintAndProtocol(
                                                            parsed = parsedFromFp,
                                                            existingProtocol = null,
                                                            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                        )
                                                    else -> null to null
                                                }
                                            val lifecycle = reminderLifecycleById[reminder.id]
                                            if (!scopeFilter.isUnfiltered) {
                                                val keepReminder =
                                                    when {
                                                        srcId != null ->
                                                            (srcId in exportedSmsProviderIds || srcId in exportedMmsProviderIds) &&
                                                                isCanonicalFingerprint(resolvedFp)
                                                        parsedFromFp != null ->
                                                            isParsedMessageExported(
                                                                parsedFromFp,
                                                                exportedSmsProviderIds,
                                                                exportedMmsProviderIds,
                                                            ) &&
                                                                isCanonicalFingerprint(resolvedFp)
                                                        else -> {
                                                            val effectiveTs =
                                                                reminder.dueEpochMs.takeIf { it > 0L }
                                                                    ?: lifecycle?.updatedAtEpochMillis
                                                                    ?: lifecycle?.createdAtEpochMillis
                                                                    ?: 0L
                                                            matchesScopedStandaloneRecord(effectiveTs, scopeFilter)
                                                        }
                                                    }
                                                if (!keepReminder) continue
                                            }
                                            val enrichedReminder =
                                                enrichReminderRecord(
                                                    reminder = reminder,
                                                    smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                    mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                )
                                            ndjsonWriter.writeRecord(
                                                NdjsonArchiveRecord.Reminder(
                                                    record = enrichedReminder,
                                                    sourceMessageId = srcId,
                                                    sourceMessageFingerprint = resolvedFp,
                                                    protocol = resolvedProtocol,
                                                    userModifiedAtEpochMillis = lifecycle?.userModifiedAtEpochMillis,
                                                    createdAtEpochMillis = lifecycle?.createdAtEpochMillis,
                                                    updatedAtEpochMillis = lifecycle?.updatedAtEpochMillis,
                                                ),
                                            )
                                        }
                                    }
                                    if (contentSelection.includeFinance) {
                                        for (finance in financeTransactions) {
                                            currentCoroutineContext().ensureActive()
                                            val enrichedRecord =
                                                enrichFinanceRecord(
                                                    finance = finance,
                                                    smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                    mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                )
                                            if (!shouldExportFinanceRecord(
                                                    finance = finance,
                                                    enrichedRecord = enrichedRecord,
                                                    scopeFilter = scopeFilter,
                                                    exportedSmsProviderIds = exportedSmsProviderIds,
                                                    exportedMmsProviderIds = exportedMmsProviderIds,
                                                )
                                            ) {
                                                continue
                                            }
                                            ndjsonWriter.writeRecord(enrichedRecord)
                                            financeRecordCount++
                                        }
                                        for (txOverride in passbookTransactionOverrides) {
                                            val enriched =
                                                if (isCanonicalFingerprint(txOverride.sourceMessageFingerprint)) {
                                                    txOverride
                                                } else {
                                                    val (resolvedFp, resolvedProtocol) =
                                                        resolveFingerprintAndProtocol(
                                                            parsed = CanonicalMessageIdCodec.parseTransactionId(txOverride.transactionId),
                                                            existingProtocol = txOverride.protocol,
                                                            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                        )
                                                    txOverride.copy(
                                                        sourceMessageFingerprint = resolvedFp,
                                                        protocol = resolvedProtocol,
                                                    )
                                                }
                                            if (!shouldExportTransactionScopedPassbookRecord(
                                                    transactionId = txOverride.transactionId,
                                                    protocol = txOverride.protocol,
                                                    enrichedFingerprint = enriched.sourceMessageFingerprint,
                                                    updatedAtEpochMs = txOverride.updatedAtEpochMillis,
                                                    scopeFilter = scopeFilter,
                                                    exportedSmsProviderIds = exportedSmsProviderIds,
                                                    exportedMmsProviderIds = exportedMmsProviderIds,
                                                )
                                            ) {
                                                continue
                                            }
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookTransactionOverride(enriched))
                                        }
                                        for (categoryOverride in passbookCategoryOverrides) {
                                            val enriched =
                                                if (isCanonicalFingerprint(categoryOverride.sourceMessageFingerprint)) {
                                                    categoryOverride
                                                } else {
                                                    val parsedId =
                                                        CanonicalMessageIdCodec.parseTransactionId(categoryOverride.transactionId)
                                                    val (resolvedFp, resolvedProtocol) =
                                                        resolveFingerprintAndProtocol(
                                                            parsed = parsedId,
                                                            existingProtocol = categoryOverride.protocol,
                                                            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                        )
                                                    categoryOverride.copy(
                                                        sourceMessageFingerprint = resolvedFp,
                                                        protocol = resolvedProtocol,
                                                    )
                                                }
                                            if (!shouldExportTransactionScopedPassbookRecord(
                                                    transactionId = categoryOverride.transactionId,
                                                    protocol = categoryOverride.protocol,
                                                    enrichedFingerprint = enriched.sourceMessageFingerprint,
                                                    updatedAtEpochMs = categoryOverride.updatedAtEpochMillis,
                                                    scopeFilter = scopeFilter,
                                                    exportedSmsProviderIds = exportedSmsProviderIds,
                                                    exportedMmsProviderIds = exportedMmsProviderIds,
                                                )
                                            ) {
                                                continue
                                            }
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookCategoryOverride(enriched))
                                        }
                                        dataSource.passbookMonthlyBudgets().collect { monthlyBudget ->
                                            if (!scopeFilter.isUnfiltered) {
                                                val isRecurringBudget =
                                                    monthlyBudget.yearMonth.trim() == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                                                val matchesMonth =
                                                    isRecurringBudget ||
                                                        scopeFilter.matchesYearMonth(
                                                            yearMonth = monthlyBudget.yearMonth,
                                                            fallbackUpdatedAtEpochMs = monthlyBudget.updatedAtEpochMillis,
                                                        )
                                                if (scopeFilter.hasThreadFilter || !matchesMonth) {
                                                    return@collect
                                                }
                                            }
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookMonthlyBudget(monthlyBudget))
                                        }
                                        dataSource.passbookManualCashExpenses().collect { manualCashExpense ->
                                            if (!matchesScopedStandaloneRecord(manualCashExpense.occurredAtEpochMillis, scopeFilter)) {
                                                return@collect
                                            }
                                            ndjsonWriter.writeRecord(
                                                NdjsonArchiveRecord.PassbookManualCashExpense(manualCashExpense),
                                            )
                                        }
                                        for (annotation in passbookTransactionAnnotations) {
                                            val enriched =
                                                if (isCanonicalFingerprint(annotation.sourceMessageFingerprint)) {
                                                    annotation
                                                } else {
                                                    val (resolvedFp, resolvedProtocol) =
                                                        resolveFingerprintAndProtocol(
                                                            parsed = CanonicalMessageIdCodec.parseTransactionId(annotation.transactionId),
                                                            existingProtocol = annotation.protocol,
                                                            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                        )
                                                    annotation.copy(
                                                        sourceMessageFingerprint = resolvedFp,
                                                        protocol = resolvedProtocol,
                                                    )
                                                }
                                            if (!shouldExportTransactionScopedPassbookRecord(
                                                    transactionId = annotation.transactionId,
                                                    protocol = annotation.protocol,
                                                    enrichedFingerprint = enriched.sourceMessageFingerprint,
                                                    updatedAtEpochMs = annotation.updatedAtEpochMillis,
                                                    scopeFilter = scopeFilter,
                                                    exportedSmsProviderIds = exportedSmsProviderIds,
                                                    exportedMmsProviderIds = exportedMmsProviderIds,
                                                )
                                            ) {
                                                continue
                                            }
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookTransactionAnnotation(enriched))
                                        }
                                        dataSource.passbookHiddenAccounts().collect { hiddenAccount ->
                                            if (scopeFilter.hasThreadFilter) return@collect
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookHiddenAccount(hiddenAccount))
                                        }
                                        dataSource.passbookAccountNicknames().collect { accountNickname ->
                                            if (scopeFilter.hasThreadFilter) return@collect
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookAccountNickname(accountNickname))
                                        }
                                        for (refundLink in passbookRefundLinks) {
                                            val enriched =
                                                enrichRefundLinkRecord(
                                                    refundLink = refundLink,
                                                    smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                    mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                )
                                            if (!shouldExportRefundLink(
                                                    refundLink = refundLink,
                                                    enriched = enriched,
                                                    scopeFilter = scopeFilter,
                                                    exportedSmsProviderIds = exportedSmsProviderIds,
                                                    exportedMmsProviderIds = exportedMmsProviderIds,
                                                )
                                            ) {
                                                continue
                                            }
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookRefundLink(enriched))
                                        }
                                        for (mergedLink in passbookMergedDuplicateLinks) {
                                            val enriched =
                                                enrichMergedDuplicateLinkRecord(
                                                    mergedLink = mergedLink,
                                                    smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                    mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                )
                                            if (!shouldExportMergedDuplicateLink(
                                                    mergedLink = mergedLink,
                                                    enriched = enriched,
                                                    scopeFilter = scopeFilter,
                                                    exportedSmsProviderIds = exportedSmsProviderIds,
                                                    exportedMmsProviderIds = exportedMmsProviderIds,
                                                )
                                            ) {
                                                continue
                                            }
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookMergedDuplicateLink(enriched))
                                        }
                                        for (dismissedPair in passbookDismissedDuplicatePairs) {
                                            val enriched =
                                                enrichDismissedDuplicatePairRecord(
                                                    dismissedPair = dismissedPair,
                                                    smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                    mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                )
                                            if (!shouldExportDismissedDuplicatePair(
                                                    dismissedPair = dismissedPair,
                                                    enriched = enriched,
                                                    scopeFilter = scopeFilter,
                                                    exportedSmsProviderIds = exportedSmsProviderIds,
                                                    exportedMmsProviderIds = exportedMmsProviderIds,
                                                )
                                            ) {
                                                continue
                                            }
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookDismissedDuplicatePair(enriched))
                                        }
                                        dataSource.passbookRecurringCommitments().collect { commitment ->
                                            if (!matchesScopedStandaloneRecord(commitment.updatedAtEpochMillis, scopeFilter)) {
                                                return@collect
                                            }
                                            ndjsonWriter.writeRecord(
                                                NdjsonArchiveRecord.PassbookRecurringCommitment(commitment),
                                            )
                                        }
                                        PassbookManualRecurringBackupExporter.writeRecords(
                                            dataSource = dataSource,
                                            ndjsonWriter = ndjsonWriter,
                                            scopeFilter = scopeFilter,
                                        )
                                        writePassbookSavingsGoalRecords(
                                            dataSource = dataSource,
                                            ndjsonWriter = ndjsonWriter,
                                            scopeFilter = scopeFilter,
                                        )
                                        writePassbookIouRecords(
                                            iouEntries = passbookIouEntries,
                                            settlementLinks = passbookIouSettlementLinks,
                                            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                            ndjsonWriter = ndjsonWriter,
                                            scopeFilter = scopeFilter,
                                        )
                                        writePassbookNetWorthAndCsvRecords(
                                            dataSource = dataSource,
                                            ndjsonWriter = ndjsonWriter,
                                            scopeFilter = scopeFilter,
                                        )
                                        PassbookReceiptBackupEmitter.writeRecords(
                                            dataSource = dataSource,
                                            smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                            mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                            ndjsonWriter = ndjsonWriter,
                                            scopeFilter = scopeFilter,
                                        )
                                        CustomSmsParserRuleBackupEmitter.writeRecords(
                                            dataSource = dataSource,
                                            ndjsonWriter = ndjsonWriter,
                                            scopeFilter = scopeFilter,
                                        )
                                        for (smartReminder in passbookSmartReminders) {
                                            val enriched =
                                                enrichSmartReminderRecord(
                                                    reminder = smartReminder,
                                                    smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                    mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                )
                                            if (!shouldExportSmartReminder(
                                                    reminder = smartReminder,
                                                    enriched = enriched,
                                                    scopeFilter = scopeFilter,
                                                    exportedSmsProviderIds = exportedSmsProviderIds,
                                                    exportedMmsProviderIds = exportedMmsProviderIds,
                                                )
                                            ) {
                                                continue
                                            }
                                            ndjsonWriter.writeRecord(
                                                NdjsonArchiveRecord.PassbookSmartReminder(enriched),
                                            )
                                        }
                                    }
                                    val vaultBlobDelta =
                                        writeVaultAndTrashRecords(
                                            dataSource = dataSource,
                                            ndjsonWriter = ndjsonWriter,
                                            blobIndex = blobIndex,
                                            existingBlobRefs = existingBlobRefs,
                                            referencedBlobTable = referencedBlobTable,
                                            backupId = backupId,
                                            includeMmsAttachments = contentSelection.includeMmsAttachments,
                                            scopeFilter = scopeFilter,
                                        )
                                    newBlobsEncrypted += vaultBlobDelta.newlyEncrypted
                                    existingBlobsSkipped += vaultBlobDelta.existingSkipped
                                    for (blobRef in referencedBlobTable.values) {
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.BlobRef(blobRef))
                                    }
                                    ndjsonWriter.flush()
                                }
                            if (preExportWatermark == null) {
                                exportPassWatermark =
                                    ScheduledBackupSkipWatermarkHelper.computeWatermarkFromOpenSourceFailOpen(
                                        configRepository = configRepository,
                                        logger = logger,
                                        nowEpochMs = nowEpochMs,
                                        contentSelection = contentSelection,
                                        dataSource = dataSource,
                                    )
                            }
                            writeResult
                        }

                    val messageCount = smsCount + mmsCount

                    configRepository.updateSafFolderConfig(
                        safConfig.copy(
                            hasPersistedReadWritePermission = true,
                            lastVerifiedEpochMs = nowEpochMs,
                            lastArchiveSizeBytes = safResult.writtenEntry.sizeBytes,
                            lastArchiveFileName = safResult.writtenEntry.name,
                        ),
                    )
                    val watermarkToPersist = preExportWatermark ?: exportPassWatermark
                    if (!watermarkToPersist.isNullOrBlank()) {
                        configRepository.updateLastSafBackupWatermark(watermarkToPersist)
                    }

                    if (!driveSyncEnabled) {
                        val report =
                            BackupExecutionReport(
                                safResult = safResult,
                                driveMirrored = false,
                                newBlobsEncrypted = newBlobsEncrypted,
                                existingBlobsSkipped = existingBlobsSkipped,
                                messageCount = messageCount,
                                senderRuleCount = senderRuleCount,
                                financeRecordCount = financeRecordCount,
                            )
                        recordCompletedBackupRun(nowEpochMs, trigger, driveSyncEnabled = false, report = report)
                        return@withContext report
                    }

                    // Respect Wi-Fi-only preference for optional Drive mirror without blocking offline SAF backups.
                    val networkReady =
                        if (schedule.wifiOnlyForDriveMirror) {
                            configRepository.isUnmeteredWifiConnected()
                        } else {
                            configRepository.isNetworkAvailable()
                        }

                    if (!networkReady) {
                        logger.info("drive_mirror_deferred_offline")
                        configRepository.updateDriveSyncStatus(
                            driveStatus.copy(lastErrorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE),
                        )
                        val report =
                            BackupExecutionReport(
                                safResult = safResult,
                                driveMirrored = false,
                                driveError = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                                newBlobsEncrypted = newBlobsEncrypted,
                                existingBlobsSkipped = existingBlobsSkipped,
                                messageCount = messageCount,
                                senderRuleCount = senderRuleCount,
                                financeRecordCount = financeRecordCount,
                            )
                        recordCompletedBackupRun(nowEpochMs, trigger, driveSyncEnabled = true, report = report)
                        return@withContext report
                    }

                    val report =
                        mirrorBackupToDrive(
                            configRepository = configRepository,
                            safStorage = safStorage,
                            driveSyncClient = driveSyncClient,
                            driveOAuthClient = driveOAuthClient,
                            logger = logger,
                            maxConcurrentDriveBlobUploads = maxConcurrentDriveBlobUploads,
                            safConfig = safConfig,
                            schedule = schedule,
                            driveStatus = driveStatus,
                            safResult = safResult,
                            referencedBlobTable = referencedBlobTable,
                            blobIndex = blobIndex,
                            passphrase = passphrase,
                            recoveryKey = recoveryKey,
                            nowEpochMs = nowEpochMs,
                            counts =
                                BackupExecutionCounts(
                                    newBlobsEncrypted = newBlobsEncrypted,
                                    existingBlobsSkipped = existingBlobsSkipped,
                                    messageCount = messageCount,
                                    senderRuleCount = senderRuleCount,
                                    financeRecordCount = financeRecordCount,
                                ),
                        )
                    if (report.driveMirrored && !watermarkToPersist.isNullOrBlank()) {
                        configRepository.updateLastDriveBackupWatermark(watermarkToPersist)
                    }
                    recordCompletedBackupRun(nowEpochMs, trigger, driveSyncEnabled = true, report = report)
                    report
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val destination =
                        if (driveSyncEnabled) BackupRunDestination.SAF_AND_DRIVE else BackupRunDestination.SAF
                    recordBackupRunFailure(nowEpochMs, trigger, destination, e)
                    throw e
                } finally {
                    SecretMemory.zeroize(passphrase)
                }
            }

        /**
         * Verifies the latest `.psmsbak` archive in the configured primary SAF folder without
         * writing plaintext bytes to disk, updates [SafFolderConfig.lastVerifiedEpochMs] on
         * success, and records a [BackupRunTrigger.VERIFY] entry in the bounded run history.
         */
        @Suppress("TooGenericExceptionCaught")
        suspend fun verifyLatestBackup(nowEpochMs: Long): SafArchiveVerificationResult =
            withContext(dispatcherProvider.io) {
                val safConfig =
                    configRepository.getSafFolderConfig()
                        ?: run {
                            val error = IllegalStateException("Primary SAF backup folder is not configured")
                            recordBackupRunFailure(nowEpochMs, BackupRunTrigger.VERIFY, BackupRunDestination.SAF, error)
                            throw error
                        }

                val passphrase = configRepository.getPassphraseChars()
                val recoveryKey = RecoveryKey.parse(configRepository.getPrintableRecoveryKey())
                try {
                    val result = safStorage.verifyLatestBackup(safConfig.treeUri, passphrase, recoveryKey)
                    val resolvedVerifiedEpochMs =
                        when {
                            result.archiveCreatedAtEpochMs > 0L -> result.archiveCreatedAtEpochMs
                            result.verifiedEntry.lastModifiedEpochMs > 0L -> result.verifiedEntry.lastModifiedEpochMs
                            else -> safConfig.lastVerifiedEpochMs
                        }
                    configRepository.updateSafFolderConfig(
                        safConfig.copy(
                            hasPersistedReadWritePermission = true,
                            lastVerifiedEpochMs = resolvedVerifiedEpochMs,
                            lastArchiveSizeBytes = result.verifiedEntry.sizeBytes,
                            lastArchiveFileName = result.verifiedEntry.name,
                        ),
                    )
                    configRepository.appendBackupRunHistoryEntry(
                        BackupRunHistoryEntry(
                            timestampEpochMs = nowEpochMs,
                            trigger = BackupRunTrigger.VERIFY,
                            destination = BackupRunDestination.SAF,
                            archiveFileName = result.verifiedEntry.name,
                            archiveSizeBytes = result.verifiedEntry.sizeBytes,
                            messageCount = 0,
                            outcome = BackupRunOutcome.SUCCESS,
                            failureCategory = null,
                        ),
                    )
                    result
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    recordBackupRunFailure(nowEpochMs, BackupRunTrigger.VERIFY, BackupRunDestination.SAF, e)
                    throw e
                } finally {
                    SecretMemory.zeroize(passphrase)
                }
            }

        @Suppress("LongParameterList")
        private suspend fun tryRunDriveCatchUpOnly(
            safConfig: SafFolderConfig,
            schedule: BackupScheduleConfig,
            driveStatus: DriveSyncStatus,
            passphrase: CharArray,
            recoveryKey: RecoveryKey,
            existingArchiveCount: Int,
            computedWatermark: String?,
            nowEpochMs: Long,
            trigger: BackupRunTrigger,
        ): BackupExecutionReport? {
            val verifiedLocal =
                DriveCatchUpMirrorHelper.verifyLatestArchiveForDriveCatchUp(
                    safStorage = safStorage,
                    logger = logger,
                    treeUri = safConfig.treeUri,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    existingArchiveCount = existingArchiveCount,
                ) ?: return null

            val networkReady =
                if (schedule.wifiOnlyForDriveMirror) {
                    configRepository.isUnmeteredWifiConnected()
                } else {
                    configRepository.isNetworkAvailable()
                }
            if (!networkReady) {
                logger.info("drive_mirror_deferred_offline")
                configRepository.updateDriveSyncStatus(
                    driveStatus.copy(lastErrorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE),
                )
                val deferredReport =
                    BackupExecutionReport(
                        safResult = verifiedLocal.safResult,
                        driveMirrored = false,
                        driveError = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    )
                recordCompletedBackupRun(nowEpochMs, trigger, driveSyncEnabled = true, report = deferredReport)
                return deferredReport
            }

            val report =
                mirrorBackupToDrive(
                    configRepository = configRepository,
                    safStorage = safStorage,
                    driveSyncClient = driveSyncClient,
                    driveOAuthClient = driveOAuthClient,
                    logger = logger,
                    maxConcurrentDriveBlobUploads = maxConcurrentDriveBlobUploads,
                    safConfig = safConfig,
                    schedule = schedule,
                    driveStatus = driveStatus,
                    safResult = verifiedLocal.safResult,
                    referencedBlobTable = verifiedLocal.referencedBlobTable,
                    blobIndex = safStorage.openBlobIndex(safConfig.treeUri),
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    nowEpochMs = nowEpochMs,
                    counts = BackupExecutionCounts(0, 0, 0, 0, 0),
                )
            if (report.driveMirrored && !computedWatermark.isNullOrBlank()) {
                configRepository.updateLastDriveBackupWatermark(computedWatermark)
            }
            recordCompletedBackupRun(nowEpochMs, trigger, driveSyncEnabled = true, report = report)
            return report
        }

        private fun recordBackupRunFailure(
            nowEpochMs: Long,
            trigger: BackupRunTrigger,
            destination: BackupRunDestination,
            error: Throwable,
        ) {
            configRepository.appendBackupRunHistoryEntry(
                BackupRunHistoryEntry(
                    timestampEpochMs = nowEpochMs,
                    trigger = trigger,
                    destination = destination,
                    outcome = BackupRunOutcome.FAILED,
                    failureCategory = classifyBackupFailureCategory(error),
                ),
            )
        }

        fun recordScheduledBackupFailure(
            nowEpochMs: Long,
            failureCategory: String,
        ) {
            configRepository.appendBackupRunHistoryEntry(
                BackupRunHistoryEntry(
                    timestampEpochMs = nowEpochMs,
                    trigger = BackupRunTrigger.SCHEDULED,
                    destination = BackupRunDestination.SAF,
                    outcome = BackupRunOutcome.FAILED,
                    failureCategory = failureCategory,
                ),
            )
        }

        private fun recordCompletedBackupRun(
            nowEpochMs: Long,
            trigger: BackupRunTrigger,
            driveSyncEnabled: Boolean,
            report: BackupExecutionReport,
        ) {
            val destination =
                if (driveSyncEnabled) {
                    BackupRunDestination.SAF_AND_DRIVE
                } else {
                    BackupRunDestination.SAF
                }
            val outcome =
                if (driveSyncEnabled && !report.driveMirrored) {
                    BackupRunOutcome.PARTIAL
                } else {
                    BackupRunOutcome.SUCCESS
                }
            val failureCategory =
                if (outcome == BackupRunOutcome.PARTIAL) {
                    classifyDriveFailureCategory(report.driveError, report.driveErrorDiagnosticCode)
                } else {
                    null
                }
            configRepository.appendBackupRunHistoryEntry(
                BackupRunHistoryEntry(
                    timestampEpochMs = nowEpochMs,
                    trigger = trigger,
                    destination = destination,
                    archiveFileName = report.safResult.writtenEntry.name,
                    archiveSizeBytes = report.safResult.writtenEntry.sizeBytes,
                    messageCount = report.messageCount,
                    outcome = outcome,
                    failureCategory = failureCategory,
                ),
            )
        }

        @Suppress("LongParameterList")
        private inline fun <T> emitEnrichedMessageRecords(
            records: List<T>,
            ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
            scopeFilter: BackupScopeFilter,
            exportedSmsProviderIds: Set<Long>,
            exportedMmsProviderIds: Set<Long>,
            smsFingerprintsByProviderId: Map<Long, String>,
            mmsFingerprintsByProviderId: Map<Long, String>,
            messageId: (T) -> String,
            messageFingerprint: (T) -> String?,
            protocol: (T) -> String?,
            withEnrichment: (T, String?, String?) -> T,
            wrapRecord: (T) -> NdjsonArchiveRecord,
        ) {
            for (record in records) {
                val parsed = CanonicalMessageIdCodec.parse(messageId(record))
                if (!scopeFilter.isUnfiltered &&
                    !isParsedMessageExported(parsed, exportedSmsProviderIds, exportedMmsProviderIds)
                ) {
                    continue
                }
                val enriched =
                    if (isCanonicalFingerprint(messageFingerprint(record))) {
                        record
                    } else {
                        val (resolvedFingerprint, resolvedProtocol) =
                            resolveEnrichedMessageFingerprintAndProtocol(
                                parsed = parsed,
                                existingProtocol = protocol(record),
                                smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                            )
                        withEnrichment(record, resolvedFingerprint, resolvedProtocol)
                    }
                if (!scopeFilter.isUnfiltered && !isCanonicalFingerprint(messageFingerprint(enriched))) {
                    continue
                }
                ndjsonWriter.writeRecord(wrapRecord(enriched))
            }
        }

        private fun resolveEnrichedMessageFingerprintAndProtocol(
            parsed: ParsedCanonicalMessageId?,
            existingProtocol: String?,
            smsFingerprintsByProviderId: Map<Long, String>,
            mmsFingerprintsByProviderId: Map<Long, String>,
        ): Pair<String?, String?> {
            if (parsed == null) return null to existingProtocol
            val resolvedFingerprint =
                when (parsed.protocol) {
                    CanonicalMessageIdCodec.PROTOCOL_MMS -> mmsFingerprintsByProviderId[parsed.providerId]
                    CanonicalMessageIdCodec.PROTOCOL_SMS ->
                        smsFingerprintsByProviderId[parsed.providerId]
                            ?: mmsFingerprintsByProviderId[parsed.providerId]
                    else -> null
                }
            val resolvedProtocol =
                when {
                    parsed.protocol == CanonicalMessageIdCodec.PROTOCOL_MMS ->
                        CanonicalMessageIdCodec.PROTOCOL_MMS
                    smsFingerprintsByProviderId.containsKey(parsed.providerId) ->
                        CanonicalMessageIdCodec.PROTOCOL_SMS
                    mmsFingerprintsByProviderId.containsKey(parsed.providerId) ->
                        CanonicalMessageIdCodec.PROTOCOL_MMS
                    else -> existingProtocol ?: parsed.protocol
                }
            return resolvedFingerprint to resolvedProtocol
        }

        companion object {
            const val DEFAULT_MAX_CONCURRENT_DRIVE_UPLOADS = 4
            const val FAILURE_CATEGORY_FOLDER_PERMISSION = "Folder access expired"
            const val FAILURE_CATEGORY_FOLDER_NOT_CONFIGURED = "Backup folder not configured"
            const val FAILURE_CATEGORY_ARCHIVE_VERIFICATION = "Archive verification failed"
            const val FAILURE_CATEGORY_STORAGE_IO = "Storage unavailable"
            const val FAILURE_CATEGORY_DRIVE_RECONNECT = "Google Drive reconnect needed"
            const val FAILURE_CATEGORY_DRIVE_OFFLINE = "Google Drive sync deferred offline"
            const val FAILURE_CATEGORY_DRIVE_SYNC = "Google Drive sync failed"
            const val FAILURE_CATEGORY_UNEXPECTED = "Backup failed"
        }
    }

private object DriveCatchUpMirrorHelper {
    data class VerifiedLocalArchive(
        val safResult: SafWriteAndVerifyResult,
        val referencedBlobTable: Map<String, SidecarBlobReference>,
    )

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    fun verifyLatestArchiveForDriveCatchUp(
        safStorage: SafBackupStorage,
        logger: PrivacySafeLogger,
        treeUri: String,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        existingArchiveCount: Int,
    ): VerifiedLocalArchive? =
        try {
            val verification = safStorage.verifyLatestBackup(treeUri, passphrase, recoveryKey)
            val referencedBlobTable =
                if (verification.verifiedBlobCount == 0) {
                    emptyMap()
                } else {
                    val extracted =
                        extractManifestBlobsPreferSlot2(
                            safStorage = safStorage,
                            treeUri = treeUri,
                            archiveUri = verification.verifiedEntry.uriString,
                            passphrase = passphrase,
                            recoveryKey = recoveryKey,
                        )
                    buildVerifiedBlobTable(extracted)
                }
            VerifiedLocalArchive(
                safResult =
                    SafWriteAndVerifyResult(
                        writtenEntry = verification.verifiedEntry,
                        verifiedPayloadSha256 = verification.verifiedPayloadSha256,
                        rotatedOutCount = 0,
                        retainedArchiveCount = existingArchiveCount.coerceAtLeast(1),
                        prunedBlobCount = 0,
                    ),
                referencedBlobTable = referencedBlobTable,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            logger.warn("drive_catchup_local_archive_verification_failed_fallback_full")
            null
        }

    private fun extractManifestBlobsPreferSlot2(
        safStorage: SafBackupStorage,
        treeUri: String,
        archiveUri: String,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): ExtractedManifestBlobs {
        val engine = StreamingBackupEngine()
        return try {
            safStorage.openBackupStream(treeUri, archiveUri).use { raw ->
                engine.readAuthenticatedStream(
                    encryptedInputStream = raw,
                    credential = StreamingUnlockCredential.PrintableRecoveryKey(recoveryKey),
                ) { decrypted, _ ->
                    BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
                }
            }
        } catch (_: GeneralSecurityException) {
            val passphraseCopy = passphrase.copyOf()
            try {
                safStorage.openBackupStream(treeUri, archiveUri).use { retryRaw ->
                    engine.readAuthenticatedStream(
                        encryptedInputStream = retryRaw,
                        credential = StreamingUnlockCredential.Passphrase(passphraseCopy),
                    ) { decrypted, _ ->
                        BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
                    }
                }
            } finally {
                SecretMemory.zeroize(passphraseCopy)
            }
        }
    }

    private fun buildVerifiedBlobTable(extracted: ExtractedManifestBlobs): Map<String, SidecarBlobReference> {
        val table = LinkedHashMap<String, SidecarBlobReference>(extracted.referencedBlobShas.size)
        for (sha in extracted.referencedBlobShas) {
            val ref =
                extracted.blobReferencesBySha[sha]
                    ?: throw GeneralSecurityException("Drive catch-up archive missing blob key reference")
            table[sha] = ref
        }
        return table
    }
}

private object ScheduledBackupSkipWatermarkHelper {
    data class SkipCheckResult(
        val computedWatermark: String?,
        val skippedReport: BackupExecutionReport?,
        val driveCatchUpOnly: Boolean = false,
        val existingArchiveCount: Int = 0,
    )

    @Suppress("TooGenericExceptionCaught")
    suspend fun computeWatermarkFromOpenSourceFailOpen(
        configRepository: BackupConfigRepository,
        logger: PrivacySafeLogger,
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
        dataSource: StreamingBackupDataSource,
    ): String? =
        try {
            configRepository
                .computeChangeWatermark(nowEpochMs, contentSelection, dataSource)
                ?.takeIf { it.isNotBlank() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            logger.warn("backup_watermark_query_failed_fail_open")
            null
        }

    @Suppress("TooGenericExceptionCaught")
    suspend fun computeWatermarkFailOpen(
        configRepository: BackupConfigRepository,
        logger: PrivacySafeLogger,
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
    ): String? =
        try {
            configRepository
                .computePreExportChangeWatermark(nowEpochMs, contentSelection)
                ?.takeIf { it.isNotBlank() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            logger.warn("backup_watermark_query_failed_fail_open")
            null
        }

    @Suppress("TooGenericExceptionCaught", "LongParameterList")
    suspend fun trySkipScheduledBackupIfUnchanged(
        configRepository: BackupConfigRepository,
        safStorage: SafBackupStorage,
        logger: PrivacySafeLogger,
        safConfig: SafFolderConfig,
        contentSelection: BackupContentSelection,
        driveSyncEnabled: Boolean,
        driveStatus: DriveSyncStatus,
        nowEpochMs: Long,
    ): SkipCheckResult {
        val computedWatermark =
            computeWatermarkFailOpen(configRepository, logger, nowEpochMs, contentSelection)
                ?: return SkipCheckResult(computedWatermark = null, skippedReport = null)
        val savedSafWatermark =
            configRepository.getLastSafBackupWatermark()?.takeIf { it.isNotBlank() }
                ?: return SkipCheckResult(computedWatermark = computedWatermark, skippedReport = null)
        if (safConfig.lastVerifiedEpochMs == null || computedWatermark != savedSafWatermark) {
            return SkipCheckResult(computedWatermark = computedWatermark, skippedReport = null)
        }
        val existingArchives =
            try {
                safStorage.listBackups(safConfig.treeUri)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                logger.warn("backup_skip_check_list_archives_failed_fail_open")
                return SkipCheckResult(computedWatermark = computedWatermark, skippedReport = null)
            }
        val latestArchive =
            existingArchives.firstOrNull()
                ?: return SkipCheckResult(computedWatermark = computedWatermark, skippedReport = null)
        if (driveSyncEnabled && !isDriveUpToDate(configRepository, driveStatus, computedWatermark)) {
            return SkipCheckResult(
                computedWatermark = computedWatermark,
                skippedReport = null,
                driveCatchUpOnly = true,
                existingArchiveCount = existingArchives.size,
            )
        }
        val skippedReport =
            recordSkippedUnchangedRun(
                configRepository = configRepository,
                logger = logger,
                latestArchive = latestArchive,
                retainedArchiveCount = existingArchives.size,
                driveSyncEnabled = driveSyncEnabled,
                nowEpochMs = nowEpochMs,
            )
        return SkipCheckResult(computedWatermark = computedWatermark, skippedReport = skippedReport)
    }

    private fun isDriveUpToDate(
        configRepository: BackupConfigRepository,
        driveStatus: DriveSyncStatus,
        computedWatermark: String,
    ): Boolean {
        val savedDriveWatermark = configRepository.getLastDriveBackupWatermark()?.takeIf { it.isNotBlank() }
        val scopeMatches =
            driveStatus.grantedScopeMode == null || driveStatus.grantedScopeMode == driveStatus.scopeMode
        return savedDriveWatermark == computedWatermark &&
            driveStatus.lastErrorType == DriveOAuthErrorType.NONE &&
            driveStatus.lastSyncedEpochMs != null &&
            scopeMatches
    }

    @Suppress("LongParameterList")
    private fun recordSkippedUnchangedRun(
        configRepository: BackupConfigRepository,
        logger: PrivacySafeLogger,
        latestArchive: com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry,
        retainedArchiveCount: Int,
        driveSyncEnabled: Boolean,
        nowEpochMs: Long,
    ): BackupExecutionReport {
        val destination = if (driveSyncEnabled) BackupRunDestination.SAF_AND_DRIVE else BackupRunDestination.SAF
        configRepository.appendBackupRunHistoryEntry(
            BackupRunHistoryEntry(
                timestampEpochMs = nowEpochMs,
                trigger = BackupRunTrigger.SCHEDULED,
                destination = destination,
                archiveFileName = latestArchive.name,
                archiveSizeBytes = latestArchive.sizeBytes,
                messageCount = 0,
                outcome = BackupRunOutcome.SKIPPED_UNCHANGED,
                failureCategory = null,
            ),
        )
        logger.info("scheduled_backup_skipped_unchanged")
        return BackupExecutionReport(
            safResult =
                SafWriteAndVerifyResult(
                    writtenEntry = latestArchive,
                    verifiedPayloadSha256 = "",
                    rotatedOutCount = 0,
                    retainedArchiveCount = retainedArchiveCount,
                    prunedBlobCount = 0,
                ),
            driveMirrored = false,
            skippedUnchanged = true,
        )
    }
}

internal fun classifyBackupFailureCategory(error: Throwable): String =
    when (error) {
        is SecurityException -> BackupOrchestrator.FAILURE_CATEGORY_FOLDER_PERMISSION
        is IllegalStateException -> BackupOrchestrator.FAILURE_CATEGORY_FOLDER_NOT_CONFIGURED
        is GeneralSecurityException -> BackupOrchestrator.FAILURE_CATEGORY_ARCHIVE_VERIFICATION
        is IOException -> BackupOrchestrator.FAILURE_CATEGORY_STORAGE_IO
        else -> BackupOrchestrator.FAILURE_CATEGORY_UNEXPECTED
    }

internal fun classifyDriveFailureCategory(
    errorType: DriveOAuthErrorType,
    diagnosticCode: String?,
): String =
    when (errorType) {
        DriveOAuthErrorType.INVALID_GRANT,
        DriveOAuthErrorType.CLIENT_USER_MISMATCH,
        DriveOAuthErrorType.INSUFFICIENT_SCOPE,
        -> BackupOrchestrator.FAILURE_CATEGORY_DRIVE_RECONNECT
        DriveOAuthErrorType.NETWORK_UNAVAILABLE -> BackupOrchestrator.FAILURE_CATEGORY_DRIVE_OFFLINE
        DriveOAuthErrorType.NONE ->
            if (!diagnosticCode.isNullOrBlank()) {
                BackupOrchestrator.FAILURE_CATEGORY_DRIVE_SYNC
            } else {
                BackupOrchestrator.FAILURE_CATEGORY_DRIVE_SYNC
            }
    }

@Suppress("LongParameterList")
private fun resolvePendingScheduledSmsForBackup(
    record: PendingScheduledSmsBackupRecord,
    attachmentOpener: ScheduledMmsAttachmentStreamProvider?,
    blobIndex: com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    referencedBlobTable: MutableMap<String, SidecarBlobReference>,
    backupId: UUID,
    includeMmsAttachments: Boolean,
): Pair<PendingScheduledSmsBackupRecord, SidecarBlobCountsDelta> {
    if (!record.isMms || record.attachments.isEmpty()) {
        return record to SidecarBlobCountsDelta()
    }
    var newlyEncrypted = 0
    var existingSkipped = 0
    val resolvedAttachments = ArrayList<PendingScheduledMmsAttachmentBackupRecord>(record.attachments.size)
    for (att in record.attachments) {
        val (resolved, delta) =
            resolveScheduledMmsAttachmentForBackup(
                scheduleUuid = record.scheduleUuid,
                att = att,
                attachmentOpener = attachmentOpener,
                blobIndex = blobIndex,
                existingBlobRefs = existingBlobRefs,
                referencedBlobTable = referencedBlobTable,
                backupId = backupId,
                includeMmsAttachments = includeMmsAttachments,
            )
        newlyEncrypted += delta.newlyEncrypted
        existingSkipped += delta.existingSkipped
        resolvedAttachments.add(resolved)
    }
    return record.copy(attachments = resolvedAttachments) to
        SidecarBlobCountsDelta(newlyEncrypted = newlyEncrypted, existingSkipped = existingSkipped)
}

@Suppress("LongParameterList")
private fun resolveScheduledMmsAttachmentForBackup(
    scheduleUuid: String,
    att: PendingScheduledMmsAttachmentBackupRecord,
    attachmentOpener: ScheduledMmsAttachmentStreamProvider?,
    blobIndex: com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    referencedBlobTable: MutableMap<String, SidecarBlobReference>,
    backupId: UUID,
    includeMmsAttachments: Boolean,
): Pair<PendingScheduledMmsAttachmentBackupRecord, SidecarBlobCountsDelta> {
    if (!includeMmsAttachments) {
        return att.copy(blobSha256 = null) to SidecarBlobCountsDelta()
    }
    val knownSha =
        att.blobSha256
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.length == 64 }
    val streamOpener = attachmentOpener?.openScheduledMmsAttachmentStream(scheduleUuid, att.sortOrder)
    if (streamOpener == null) {
        val reused =
            reuseExistingScheduledBlob(
                knownSha = knownSha,
                blobIndex = blobIndex,
                existingBlobRefs = existingBlobRefs,
                referencedBlobTable = referencedBlobTable,
            )
        return att.copy(blobSha256 = knownSha) to SidecarBlobCountsDelta(existingSkipped = reused)
    }
    val knownSize = att.plaintextByteSize.takeIf { it >= 0L }
    if (knownSha != null && knownSize != null) {
        val delta =
            ensureSidecarBlobEncrypted(
                sha256Hex = knownSha,
                contentType = att.contentType,
                openPlaintextStream = streamOpener,
                blobIndex = blobIndex,
                existingBlobRefs = existingBlobRefs,
                referencedBlobTable = referencedBlobTable,
                backupId = backupId,
            )
        return att.copy(blobSha256 = knownSha, plaintextByteSize = knownSize) to delta
    }
    val resolved =
        hashAndEnsureSidecarBlobEncrypted(
            contentType = att.contentType,
            openPlaintextStream = streamOpener,
            blobIndex = blobIndex,
            existingBlobRefs = existingBlobRefs,
            referencedBlobTable = referencedBlobTable,
            backupId = backupId,
        )
    return att.copy(blobSha256 = resolved.sha256Hex, plaintextByteSize = resolved.plaintextByteSize) to resolved.delta
}

private fun reuseExistingScheduledBlob(
    knownSha: String?,
    blobIndex: com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    referencedBlobTable: MutableMap<String, SidecarBlobReference>,
): Int {
    if (knownSha == null || referencedBlobTable.containsKey(knownSha)) return 0
    val ref = existingBlobRefs[knownSha] ?: return 0
    val storageId = ref.storageIdOrNull()
    val existsLocally = (storageId != null && blobIndex.contains(storageId)) || blobIndex.contains(knownSha)
    if (!existsLocally) return 0
    referencedBlobTable[knownSha] = ref
    return 1
}

private object PassbookManualRecurringBackupExporter {
    suspend fun writeRecords(
        dataSource: StreamingBackupDataSource,
        ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
        scopeFilter: BackupScopeFilter,
    ) {
        if (scopeFilter.hasThreadFilter) return
        if (scopeFilter.isUnfiltered) {
            dataSource.passbookManualRecurringTemplates().collect { template ->
                currentCoroutineContext().ensureActive()
                ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookManualRecurringTemplate(template))
            }
            dataSource.passbookManualRecurringOccurrences().collect { occurrence ->
                currentCoroutineContext().ensureActive()
                ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookManualRecurringOccurrence(occurrence))
            }
            return
        }
        val requiredTemplateIds = HashSet<String>()
        val allOccurrences = ArrayList<PassbookManualRecurringOccurrenceBackupRecord>()
        dataSource.passbookManualRecurringOccurrences().collect { occurrence ->
            currentCoroutineContext().ensureActive()
            allOccurrences.add(occurrence)
            if (scopeFilter.matchesTimestamp(occurrence.processedAtEpochMillis)) {
                requiredTemplateIds.add(occurrence.templateId)
            }
        }
        val emittedTemplateIds = HashSet<String>()
        dataSource.passbookManualRecurringTemplates().collect { template ->
            currentCoroutineContext().ensureActive()
            if (template.id in requiredTemplateIds || scopeFilter.matchesTimestamp(template.updatedAtEpochMillis)) {
                emittedTemplateIds.add(template.id)
                ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookManualRecurringTemplate(template))
            }
        }
        for (occurrence in allOccurrences) {
            currentCoroutineContext().ensureActive()
            if (occurrence.templateId in emittedTemplateIds) {
                ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookManualRecurringOccurrence(occurrence))
            }
        }
    }
}

private suspend fun writePassbookSavingsGoalRecords(
    dataSource: StreamingBackupDataSource,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    scopeFilter: BackupScopeFilter,
) {
    if (scopeFilter.hasThreadFilter) return
    val goals = dataSource.passbookSavingsGoals().toList()
    val contributions = dataSource.passbookSavingsGoalContributions().toList()
    val (includedGoals, includedContributions) =
        selectScopedSavingsGoalsAndContributions(
            goals = goals,
            contributions = contributions,
            scopeFilter = scopeFilter,
        )
    for (goal in includedGoals) {
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookSavingsGoal(goal))
    }
    for (contribution in includedContributions) {
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookSavingsGoalContribution(contribution))
    }
}

@Suppress("LongParameterList")
private fun writePassbookIouRecords(
    iouEntries: List<com.mysmsapp.privatesms.feature.backup.PassbookIouEntryBackupRecord>,
    settlementLinks: List<com.mysmsapp.privatesms.feature.backup.PassbookIouSettlementLinkBackupRecord>,
    smsFingerprintsByProviderId: Map<Long, String>,
    mmsFingerprintsByProviderId: Map<Long, String>,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    scopeFilter: BackupScopeFilter,
) {
    if (scopeFilter.hasThreadFilter) return
    val (includedEntries, includedLinks) =
        selectScopedIouEntriesAndSettlementLinks(
            entries = iouEntries,
            links = settlementLinks,
            scopeFilter = scopeFilter,
        )
    for (entry in includedEntries) {
        val enriched =
            enrichIouEntryRecord(
                entry = entry,
                smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
            )
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookIouEntry(enriched))
    }
    for (link in includedLinks) {
        val enriched =
            enrichIouSettlementLinkRecord(
                link = link,
                smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
            )
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookIouSettlementLink(enriched))
    }
}

private suspend fun writePassbookNetWorthAndCsvRecords(
    dataSource: StreamingBackupDataSource,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    scopeFilter: BackupScopeFilter,
) {
    if (scopeFilter.hasThreadFilter) return
    dataSource.passbookManualAccounts().collect { manualAccount ->
        if (!matchesScopedStandaloneRecord(manualAccount.updatedAtEpochMillis, scopeFilter)) {
            return@collect
        }
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookManualAccount(manualAccount))
    }
    dataSource.passbookNetWorthSnapshots().collect { snapshot ->
        if (!scopeFilter.isUnfiltered &&
            !scopeFilter.matchesYearMonth(
                yearMonth = snapshot.monthKey,
                fallbackUpdatedAtEpochMs = snapshot.capturedAtEpochMillis,
            )
        ) {
            return@collect
        }
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookNetWorthSnapshot(snapshot))
    }
    writePassbookCsvImportRecords(
        dataSource = dataSource,
        ndjsonWriter = ndjsonWriter,
        scopeFilter = scopeFilter,
    )
}

private object PassbookReceiptBackupEmitter {
    suspend fun writeRecords(
        dataSource: StreamingBackupDataSource,
        smsFingerprintsByProviderId: Map<Long, String>,
        mmsFingerprintsByProviderId: Map<Long, String>,
        ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
        scopeFilter: BackupScopeFilter,
    ) {
        if (scopeFilter.hasThreadFilter) return
        dataSource.passbookReceiptAttachments().collect { attachment ->
            currentCoroutineContext().ensureActive()
            if (!matchesScopedStandaloneRecord(attachment.updatedAtEpochMillis, scopeFilter)) {
                return@collect
            }
            val enriched =
                if (attachment.sourceSmsFingerprint.isNullOrBlank()) {
                    val parsed = CanonicalMessageIdCodec.parseTransactionId(attachment.transactionId)
                    val fingerprint =
                        when (parsed?.protocol) {
                            CanonicalMessageIdCodec.PROTOCOL_SMS -> smsFingerprintsByProviderId[parsed.providerId]
                            CanonicalMessageIdCodec.PROTOCOL_MMS -> mmsFingerprintsByProviderId[parsed.providerId]
                            else -> null
                        }
                    if (fingerprint != null) {
                        attachment.copy(
                            sourceSmsFingerprint = fingerprint,
                            sourceSmsProtocol = parsed?.protocol,
                        )
                    } else {
                        attachment
                    }
                } else {
                    attachment
                }
            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookReceiptAttachment(enriched))
        }
    }
}

private object CustomSmsParserRuleBackupEmitter {
    suspend fun writeRecords(
        dataSource: StreamingBackupDataSource,
        ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
        scopeFilter: BackupScopeFilter,
    ) {
        if (scopeFilter.hasThreadFilter) return
        dataSource.customSmsParserRules().collect { rule ->
            currentCoroutineContext().ensureActive()
            if (!matchesScopedStandaloneRecord(rule.updatedAtEpochMillis, scopeFilter)) {
                return@collect
            }
            ndjsonWriter.writeRecord(NdjsonArchiveRecord.CustomSmsParserRule(rule))
        }
    }
}

private suspend fun writePassbookCsvImportRecords(
    dataSource: StreamingBackupDataSource,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    scopeFilter: BackupScopeFilter,
) {
    if (scopeFilter.isUnfiltered) {
        dataSource.passbookCsvImportBatches().collect { batch ->
            currentCoroutineContext().ensureActive()
            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookCsvImportBatch(batch))
        }
        dataSource.passbookCsvImportedTransactions().collect { transaction ->
            currentCoroutineContext().ensureActive()
            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookCsvImportedTransaction(transaction))
        }
        return
    }
    val requiredBatchIds = HashSet<String>()
    val matchingTransactions = ArrayList<PassbookCsvImportedTransactionBackupRecord>()
    dataSource.passbookCsvImportedTransactions().collect { transaction ->
        currentCoroutineContext().ensureActive()
        if (scopeFilter.matchesTimestamp(transaction.occurredAtEpochMillis)) {
            requiredBatchIds.add(transaction.batchId)
            matchingTransactions.add(transaction)
        }
    }
    dataSource.passbookCsvImportBatches().collect { batch ->
        currentCoroutineContext().ensureActive()
        if (batch.batchId in requiredBatchIds || scopeFilter.matchesTimestamp(batch.importedAtEpochMillis)) {
            ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookCsvImportBatch(batch))
        }
    }
    for (transaction in matchingTransactions) {
        currentCoroutineContext().ensureActive()
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookCsvImportedTransaction(transaction))
    }
}

private suspend fun filterSettingsForBackup(
    dataSource: StreamingBackupDataSource,
    contentSelection: BackupContentSelection,
): Map<String, String> {
    if (!contentSelection.includeSettings && !contentSelection.includeFinance) return emptyMap()
    return BackupSettingsAllowlist
        .filterAllowed(dataSource.loadSettings())
        .filterKeys { key ->
            if (key in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS) {
                contentSelection.includeFinance
            } else {
                contentSelection.includeSettings
            }
        }
}
