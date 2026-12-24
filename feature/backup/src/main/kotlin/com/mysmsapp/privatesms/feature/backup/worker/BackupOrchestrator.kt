package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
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
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.CanonicalMessageIdCodec
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.PassbookRefundLinkBackupDataSource
import com.mysmsapp.privatesms.feature.backup.PendingScheduledMmsAttachmentBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsBackupRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.buildReferencedBlobStorageIds
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveVerificationResult
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult
import com.mysmsapp.privatesms.feature.backup.storageIdOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.UUID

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

    fun getPassphraseChars(): CharArray

    fun updatePassphraseChars(passphrase: CharArray) {}

    fun getPrintableRecoveryKey(): String

    fun getDriveAccessToken(): String?

    fun updateDriveAccessToken(token: String?)

    fun getDriveRefreshToken(): String? = null

    fun getDriveAccessTokenExpiresAtEpochMs(): Long? = null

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

    fun hasPendingDriveOAuthRedirectUri(): Boolean = DriveOAuthRedirectBridge.hasPendingRedirect()

    fun consumeCredentialRecoveryNotice(): Boolean = false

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
                    val blobIndex = safStorage.openBlobIndex(safConfig.treeUri)
                    val preScannedArchiveBlobs =
                        safStorage.scanRetainedArchiveBlobs(
                            treeUri = safConfig.treeUri,
                            passphrase = passphrase,
                            recoveryKey = recoveryKey,
                            blobIndex = blobIndex,
                            retainedOlderArchiveLimit = (schedule.keepLastN - 1).coerceAtLeast(0),
                        )
                    val existingBlobRefs = preScannedArchiveBlobs.existingBlobRefs
                    val safResult =
                        configRepository.openStreamingBackupSource(nowEpochMs).use { dataSource ->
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
                                val passbookSmartReminders =
                                    if (contentSelection.includeFinance) {
                                        dataSource.passbookSmartReminders().toList()
                                    } else {
                                        emptyList()
                                    }
                                val referencedSmsProviderIds = HashSet<Long>()
                                val referencedMmsProviderIds = HashSet<Long>()
                                for (starred in starredMessages) {
                                    if (starred.messageFingerprint.isNullOrBlank()) {
                                        collectReferencedProviderId(
                                            CanonicalMessageIdCodec.parse(starred.messageId),
                                            referencedSmsProviderIds,
                                            referencedMmsProviderIds,
                                        )
                                    }
                                }
                                for (pinned in pinnedMessages) {
                                    if (pinned.messageFingerprint.isNullOrBlank()) {
                                        collectReferencedProviderId(
                                            CanonicalMessageIdCodec.parse(pinned.messageId),
                                            referencedSmsProviderIds,
                                            referencedMmsProviderIds,
                                        )
                                    }
                                }
                                for (overrideRecord in singleMessageOverrides) {
                                    if (overrideRecord.messageFingerprint.isNullOrBlank()) {
                                        collectReferencedProviderId(
                                            CanonicalMessageIdCodec.parse(overrideRecord.messageId),
                                            referencedSmsProviderIds,
                                            referencedMmsProviderIds,
                                        )
                                    }
                                }
                                for (savedOffer in savedOfferBookmarks) {
                                    if (savedOffer.sourceMessageFingerprint.isNullOrBlank()) {
                                        collectReferencedProviderId(
                                            CanonicalMessageIdCodec.parse(savedOffer.sourceSmsId),
                                            referencedSmsProviderIds,
                                            referencedMmsProviderIds,
                                        )
                                    }
                                }
                                for (txOverride in passbookTransactionOverrides) {
                                    if (txOverride.sourceMessageFingerprint.isNullOrBlank()) {
                                        collectReferencedProviderId(
                                            CanonicalMessageIdCodec.parseTransactionId(txOverride.transactionId),
                                            referencedSmsProviderIds,
                                            referencedMmsProviderIds,
                                        )
                                    }
                                }
                                for (categoryOverride in passbookCategoryOverrides) {
                                    if (categoryOverride.sourceMessageFingerprint.isNullOrBlank()) {
                                        collectReferencedProviderId(
                                            CanonicalMessageIdCodec.parseTransactionId(categoryOverride.transactionId),
                                            referencedSmsProviderIds,
                                            referencedMmsProviderIds,
                                        )
                                    }
                                }
                                for (annotation in passbookTransactionAnnotations) {
                                    if (annotation.sourceMessageFingerprint.isNullOrBlank()) {
                                        collectReferencedProviderId(
                                            CanonicalMessageIdCodec.parseTransactionId(annotation.transactionId),
                                            referencedSmsProviderIds,
                                            referencedMmsProviderIds,
                                        )
                                    }
                                }
                                for (refundLink in passbookRefundLinks) {
                                    if (refundLink.refundSourceMessageFingerprint.isNullOrBlank()) {
                                        collectReferencedProviderId(
                                            CanonicalMessageIdCodec.parseTransactionId(refundLink.refundTransactionId),
                                            referencedSmsProviderIds,
                                            referencedMmsProviderIds,
                                        )
                                    }
                                    if (refundLink.debitSourceMessageFingerprint.isNullOrBlank()) {
                                        collectReferencedProviderId(
                                            CanonicalMessageIdCodec.parseTransactionId(refundLink.debitTransactionId),
                                            referencedSmsProviderIds,
                                            referencedMmsProviderIds,
                                        )
                                    }
                                }
                                for (smartReminder in passbookSmartReminders) {
                                    collectSmartReminderReferencedProviderIds(
                                        reminder = smartReminder,
                                        referencedSmsProviderIds = referencedSmsProviderIds,
                                        referencedMmsProviderIds = referencedMmsProviderIds,
                                    )
                                }
                                if (contentSelection.includeFinance) {
                                    dataSource.financeTransactions().collect { finance ->
                                        collectFinanceReferencedProviderIds(
                                            finance = finance,
                                            referencedSmsProviderIds = referencedSmsProviderIds,
                                            referencedMmsProviderIds = referencedMmsProviderIds,
                                        )
                                    }
                                }
                                val reminderSourceMessageIds = HashMap<String, Long>()
                                val reminderLifecycleById =
                                    HashMap<String, com.mysmsapp.privatesms.feature.backup.ReminderLifecycleMetadata>()
                                for (reminder in reminders) {
                                    dataSource.reminderLifecycleMetadata(reminder.id)?.let { lifecycle ->
                                        reminderLifecycleById[reminder.id] = lifecycle
                                    }
                                    val srcId = dataSource.reminderSourceMessageId(reminder.id)?.takeIf { it > 0L } ?: continue
                                    reminderSourceMessageIds[reminder.id] = srcId
                                    referencedSmsProviderIds.add(srcId)
                                    referencedMmsProviderIds.add(srcId)
                                }
                                val smsFingerprintsByProviderId = HashMap<Long, String>(referencedSmsProviderIds.size)
                                val mmsFingerprintsByProviderId = HashMap<Long, String>(referencedMmsProviderIds.size)

                                dataSource.smsMessages().collect { sms ->
                                    val providerId = sms.providerMessageId
                                    val threadId = providerId?.let { dataSource.smsThreadId(it) }
                                    if (!scopeFilter.matchesMessage(sms.timestampEpochMs, threadId)) return@collect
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
                                    val resolvedParts = ArrayList<MmsPartRecord>(mmsSource.parts.size)
                                    for (part in mmsSource.parts) {
                                        val streamOpener = part.openBinaryStream
                                        if (streamOpener != null && contentSelection.includeMmsAttachments) {
                                            val digest =
                                                streamOpener().use { input ->
                                                    PartPayloadHasher.hashStream(input)
                                                }
                                            val sha256Hex = digest.sha256Hex
                                            val blobDelta =
                                                ensureSidecarBlobEncrypted(
                                                    sha256Hex = sha256Hex,
                                                    contentType = part.contentType,
                                                    openPlaintextStream = streamOpener,
                                                    blobIndex = blobIndex,
                                                    existingBlobRefs = existingBlobRefs,
                                                    referencedBlobTable = referencedBlobTable,
                                                    backupId = backupId,
                                                )
                                            newBlobsEncrypted += blobDelta.newlyEncrypted
                                            existingBlobsSkipped += blobDelta.existingSkipped
                                            resolvedParts.add(
                                                MmsPartRecord(
                                                    seq = part.seq,
                                                    contentType = part.contentType,
                                                    fileName = part.fileName,
                                                    inlineText = part.inlineText,
                                                    blobSha256 = sha256Hex,
                                                    byteSize = digest.byteSize,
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
                                }
                                for (starred in starredMessages) {
                                    val enriched =
                                        if (!starred.messageFingerprint.isNullOrBlank()) {
                                            starred
                                        } else {
                                            val parsed = CanonicalMessageIdCodec.parse(starred.messageId)
                                            val resolvedFingerprint =
                                                when (parsed?.protocol) {
                                                    CanonicalMessageIdCodec.PROTOCOL_MMS -> mmsFingerprintsByProviderId[parsed.providerId]
                                                    CanonicalMessageIdCodec.PROTOCOL_SMS ->
                                                        smsFingerprintsByProviderId[parsed.providerId]
                                                            ?: mmsFingerprintsByProviderId[parsed.providerId]
                                                    else -> null
                                                }
                                            val resolvedProtocol =
                                                when {
                                                    parsed?.protocol == CanonicalMessageIdCodec.PROTOCOL_MMS ->
                                                        CanonicalMessageIdCodec.PROTOCOL_MMS
                                                    parsed != null && smsFingerprintsByProviderId.containsKey(parsed.providerId) ->
                                                        CanonicalMessageIdCodec.PROTOCOL_SMS
                                                    parsed != null && mmsFingerprintsByProviderId.containsKey(parsed.providerId) ->
                                                        CanonicalMessageIdCodec.PROTOCOL_MMS
                                                    else -> starred.protocol ?: parsed?.protocol
                                                }
                                            starred.copy(
                                                messageFingerprint = resolvedFingerprint,
                                                protocol = resolvedProtocol,
                                            )
                                        }
                                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.StarredMessage(enriched))
                                }
                                for (pinned in pinnedMessages) {
                                    val enriched =
                                        if (!pinned.messageFingerprint.isNullOrBlank()) {
                                            pinned
                                        } else {
                                            val parsed = CanonicalMessageIdCodec.parse(pinned.messageId)
                                            val resolvedFingerprint =
                                                when (parsed?.protocol) {
                                                    CanonicalMessageIdCodec.PROTOCOL_MMS -> mmsFingerprintsByProviderId[parsed.providerId]
                                                    CanonicalMessageIdCodec.PROTOCOL_SMS ->
                                                        smsFingerprintsByProviderId[parsed.providerId]
                                                            ?: mmsFingerprintsByProviderId[parsed.providerId]
                                                    else -> null
                                                }
                                            val resolvedProtocol =
                                                when {
                                                    parsed?.protocol == CanonicalMessageIdCodec.PROTOCOL_MMS ->
                                                        CanonicalMessageIdCodec.PROTOCOL_MMS
                                                    parsed != null && smsFingerprintsByProviderId.containsKey(parsed.providerId) ->
                                                        CanonicalMessageIdCodec.PROTOCOL_SMS
                                                    parsed != null && mmsFingerprintsByProviderId.containsKey(parsed.providerId) ->
                                                        CanonicalMessageIdCodec.PROTOCOL_MMS
                                                    else -> pinned.protocol ?: parsed?.protocol
                                                }
                                            pinned.copy(
                                                messageFingerprint = resolvedFingerprint,
                                                protocol = resolvedProtocol,
                                            )
                                        }
                                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.PinnedMessage(enriched))
                                }
                                for (overrideRecord in singleMessageOverrides) {
                                    val enriched =
                                        if (!overrideRecord.messageFingerprint.isNullOrBlank()) {
                                            overrideRecord
                                        } else {
                                            val parsed = CanonicalMessageIdCodec.parse(overrideRecord.messageId)
                                            val resolvedFingerprint =
                                                when (parsed?.protocol) {
                                                    CanonicalMessageIdCodec.PROTOCOL_MMS -> mmsFingerprintsByProviderId[parsed.providerId]
                                                    CanonicalMessageIdCodec.PROTOCOL_SMS ->
                                                        smsFingerprintsByProviderId[parsed.providerId]
                                                            ?: mmsFingerprintsByProviderId[parsed.providerId]
                                                    else -> null
                                                }
                                            val resolvedProtocol =
                                                when {
                                                    parsed?.protocol == CanonicalMessageIdCodec.PROTOCOL_MMS ->
                                                        CanonicalMessageIdCodec.PROTOCOL_MMS
                                                    parsed != null && smsFingerprintsByProviderId.containsKey(parsed.providerId) ->
                                                        CanonicalMessageIdCodec.PROTOCOL_SMS
                                                    parsed != null && mmsFingerprintsByProviderId.containsKey(parsed.providerId) ->
                                                        CanonicalMessageIdCodec.PROTOCOL_MMS
                                                    else -> overrideRecord.protocol ?: parsed?.protocol
                                                }
                                            overrideRecord.copy(
                                                messageFingerprint = resolvedFingerprint,
                                                protocol = resolvedProtocol,
                                            )
                                        }
                                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.SingleMessageOverride(enriched))
                                }
                                dataSource.threadTriageStates().collect { triageState ->
                                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.ThreadTriageState(triageState))
                                }
                                dataSource.conversationNotificationPreferences().collect { notificationPref ->
                                    ndjsonWriter.writeRecord(
                                        NdjsonArchiveRecord.ConversationNotificationPreference(notificationPref),
                                    )
                                }
                                dataSource.threadCustomizations().collect { customization ->
                                    ndjsonWriter.writeRecord(
                                        NdjsonArchiveRecord.ThreadCustomization(customization),
                                    )
                                }
                                dataSource.threadAutoDeleteTimers().collect { timer ->
                                    ndjsonWriter.writeRecord(
                                        NdjsonArchiveRecord.ThreadAutoDeleteTimer(timer),
                                    )
                                }
                                val scheduledMmsOpener = dataSource as? ScheduledMmsAttachmentStreamProvider
                                dataSource.pendingScheduledSms().collect { scheduledSms ->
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
                                    val enriched =
                                        if (!savedOffer.sourceMessageFingerprint.isNullOrBlank()) {
                                            savedOffer
                                        } else {
                                            val (resolvedFp, resolvedProtocol) =
                                                resolveFingerprintAndProtocol(
                                                    parsed = CanonicalMessageIdCodec.parse(savedOffer.sourceSmsId),
                                                    existingProtocol = savedOffer.protocol,
                                                    smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                    mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                )
                                            savedOffer.copy(
                                                sourceMessageFingerprint = resolvedFp,
                                                protocol = resolvedProtocol,
                                            )
                                        }
                                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.SavedOfferBookmark(enriched))
                                }
                                if (contentSelection.includeReminders) {
                                    for (reminder in reminders) {
                                        val srcId = reminderSourceMessageIds[reminder.id]
                                        val (resolvedFp, resolvedProtocol) =
                                            if (srcId != null) {
                                                val smsFp = smsFingerprintsByProviderId[srcId]
                                                val mmsFp = mmsFingerprintsByProviderId[srcId]
                                                when {
                                                    smsFp != null -> smsFp to CanonicalMessageIdCodec.PROTOCOL_SMS
                                                    mmsFp != null -> mmsFp to CanonicalMessageIdCodec.PROTOCOL_MMS
                                                    else -> null to null
                                                }
                                            } else {
                                                null to null
                                            }
                                        val lifecycle = reminderLifecycleById[reminder.id]
                                        ndjsonWriter.writeRecord(
                                            NdjsonArchiveRecord.Reminder(
                                                record = reminder,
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
                                    dataSource.financeTransactions().collect { finance ->
                                        val enrichedRecord =
                                            enrichFinanceRecord(
                                                finance = finance,
                                                smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                            )
                                        ndjsonWriter.writeRecord(enrichedRecord)
                                        financeRecordCount++
                                    }
                                    for (txOverride in passbookTransactionOverrides) {
                                        val enriched =
                                            if (!txOverride.sourceMessageFingerprint.isNullOrBlank()) {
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
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookTransactionOverride(enriched))
                                    }
                                    for (categoryOverride in passbookCategoryOverrides) {
                                        val enriched =
                                            if (!categoryOverride.sourceMessageFingerprint.isNullOrBlank()) {
                                                categoryOverride
                                            } else {
                                                val (resolvedFp, resolvedProtocol) =
                                                    resolveFingerprintAndProtocol(
                                                        parsed = CanonicalMessageIdCodec.parseTransactionId(categoryOverride.transactionId),
                                                        existingProtocol = categoryOverride.protocol,
                                                        smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                        mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                                    )
                                                categoryOverride.copy(
                                                    sourceMessageFingerprint = resolvedFp,
                                                    protocol = resolvedProtocol,
                                                )
                                            }
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookCategoryOverride(enriched))
                                    }
                                    dataSource.passbookMonthlyBudgets().collect { monthlyBudget ->
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookMonthlyBudget(monthlyBudget))
                                    }
                                    dataSource.passbookManualCashExpenses().collect { manualCashExpense ->
                                        ndjsonWriter.writeRecord(
                                            NdjsonArchiveRecord.PassbookManualCashExpense(manualCashExpense),
                                        )
                                    }
                                    for (annotation in passbookTransactionAnnotations) {
                                        val enriched =
                                            if (!annotation.sourceMessageFingerprint.isNullOrBlank()) {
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
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookTransactionAnnotation(enriched))
                                    }
                                    dataSource.passbookHiddenAccounts().collect { hiddenAccount ->
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookHiddenAccount(hiddenAccount))
                                    }
                                    dataSource.passbookAccountNicknames().collect { accountNickname ->
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookAccountNickname(accountNickname))
                                    }
                                    for (refundLink in passbookRefundLinks) {
                                        val enriched =
                                            enrichRefundLinkRecord(
                                                refundLink = refundLink,
                                                smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                            )
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookRefundLink(enriched))
                                    }
                                    dataSource.passbookRecurringCommitments().collect { commitment ->
                                        ndjsonWriter.writeRecord(
                                            NdjsonArchiveRecord.PassbookRecurringCommitment(commitment),
                                        )
                                    }
                                    for (smartReminder in passbookSmartReminders) {
                                        val enriched =
                                            enrichSmartReminderRecord(
                                                reminder = smartReminder,
                                                smsFingerprintsByProviderId = smsFingerprintsByProviderId,
                                                mmsFingerprintsByProviderId = mmsFingerprintsByProviderId,
                                            )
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
    val (sha256Hex, byteSize) =
        if (knownSha != null && knownSize != null) {
            knownSha to knownSize
        } else {
            val digest = streamOpener().use { input -> PartPayloadHasher.hashStream(input) }
            digest.sha256Hex to digest.byteSize
        }
    val delta =
        ensureSidecarBlobEncrypted(
            sha256Hex = sha256Hex,
            contentType = att.contentType,
            openPlaintextStream = streamOpener,
            blobIndex = blobIndex,
            existingBlobRefs = existingBlobRefs,
            referencedBlobTable = referencedBlobTable,
            backupId = backupId,
        )
    return att.copy(blobSha256 = sha256Hex, plaintextByteSize = byteSize) to delta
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
