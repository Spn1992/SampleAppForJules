package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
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
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult
import com.mysmsapp.privatesms.feature.backup.ui.DriveTokenResolution
import com.mysmsapp.privatesms.feature.backup.ui.resolveValidDriveAccessToken
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

interface BackupConfigRepository {
    fun getSafFolderConfig(): SafFolderConfig?

    fun updateSafFolderConfig(config: SafFolderConfig?)

    fun getDriveSyncStatus(): DriveSyncStatus

    fun updateDriveSyncStatus(status: DriveSyncStatus)

    fun getScheduleConfig(): BackupScheduleConfig

    fun updateScheduleConfig(config: BackupScheduleConfig)

    fun getContentSelection(): BackupContentSelection = BackupContentSelection()

    fun updateContentSelection(selection: BackupContentSelection) {}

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
    val newBlobsEncrypted: Int = 0,
    val existingBlobsSkipped: Int = 0,
    val driveBlobsUploaded: Int = 0,
    val driveBlobsSkipped: Int = 0,
    val driveBlobsPruned: Int = 0,
    val messageCount: Int = 0,
    val senderRuleCount: Int = 0,
    val financeRecordCount: Int = 0,
)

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
        suspend fun runBackupNow(nowEpochMs: Long): BackupExecutionReport =
            withContext(dispatcherProvider.io) {
                val safConfig =
                    configRepository.getSafFolderConfig()
                        ?: throw IllegalStateException("Primary SAF backup folder is not configured")

                val passphrase = configRepository.getPassphraseChars()
                val recoveryKey = RecoveryKey.parse(configRepository.getPrintableRecoveryKey())
                val schedule = configRepository.getScheduleConfig()
                val contentSelection = configRepository.getContentSelection()
                val backupId = UUID.randomUUID()

                var newBlobsEncrypted = 0
                var existingBlobsSkipped = 0
                var smsCount = 0
                var mmsCount = 0
                var senderRuleCount = 0
                var financeRecordCount = 0
                val referencedBlobTable = LinkedHashMap<String, SidecarBlobReference>()

                try {
                    val driveStatus = configRepository.getDriveSyncStatus()
                    val driveNeedsConfirmedRefs = driveStatus.enabled && driveSyncClient.isSupportedInFlavor
                    val blobIndex = safStorage.openBlobIndex(safConfig.treeUri)
                    val preScannedArchiveBlobs =
                        safStorage.scanRetainedArchiveBlobs(
                            treeUri = safConfig.treeUri,
                            passphrase = passphrase,
                            recoveryKey = recoveryKey,
                            blobIndex = blobIndex,
                            retainedOlderArchiveLimit = (schedule.keepLastN - 1).coerceAtLeast(0),
                            requireConfirmedReferencedBlobs = driveNeedsConfirmedRefs,
                        )
                    val existingBlobRefs = preScannedArchiveBlobs.existingBlobRefs
                    val safResult =
                        configRepository.openStreamingBackupSource(nowEpochMs).use { dataSource ->
                            safStorage.writeStreamVerifyAndRotate(
                                treeUri = safConfig.treeUri,
                                passphrase = passphrase,
                                recoveryKey = recoveryKey,
                                argon2Config = argon2Config,
                                backupId = backupId,
                                keepLastN = schedule.keepLastN,
                                nowEpochMs = nowEpochMs,
                                blobIndex = blobIndex,
                                preScannedArchiveBlobs = preScannedArchiveBlobs,
                                newArchiveReferencedBlobShasProvider = { referencedBlobTable.keys.toSet() },
                                requireConfirmedReferencedBlobs = driveNeedsConfirmedRefs,
                            ) { plaintextOut ->
                                val ndjsonWriter = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
                                val allowedSettings =
                                    if (contentSelection.includeSettings) {
                                        BackupSettingsAllowlist.filterAllowed(dataSource.settings)
                                    } else {
                                        emptyMap()
                                    }
                                ndjsonWriter.writeRecord(
                                    NdjsonArchiveRecord.Header(
                                        schemaVersion = dataSource.schemaVersion,
                                        backupId = backupId.toString(),
                                        createdAtEpochMs = dataSource.createdAtEpochMs,
                                        appVersion = dataSource.appVersion,
                                        settings = allowedSettings,
                                    ),
                                )

                                val starredMessages = dataSource.starredMessages().toList()
                                val singleMessageOverrides = dataSource.singleMessageOverrides().toList()
                                val referencedSmsProviderIds = HashSet<Long>()
                                val referencedMmsProviderIds = HashSet<Long>()
                                for (starred in starredMessages) {
                                    if (starred.messageFingerprint.isNullOrBlank()) {
                                        val parsed = CanonicalMessageIdCodec.parse(starred.messageId) ?: continue
                                        if (parsed.protocol == CanonicalMessageIdCodec.PROTOCOL_MMS) {
                                            referencedMmsProviderIds.add(parsed.providerId)
                                        } else {
                                            referencedSmsProviderIds.add(parsed.providerId)
                                            if (parsed.prefix.isEmpty()) {
                                                referencedMmsProviderIds.add(parsed.providerId)
                                            }
                                        }
                                    }
                                }
                                for (overrideRecord in singleMessageOverrides) {
                                    if (overrideRecord.messageFingerprint.isNullOrBlank()) {
                                        val parsed = CanonicalMessageIdCodec.parse(overrideRecord.messageId) ?: continue
                                        if (parsed.protocol == CanonicalMessageIdCodec.PROTOCOL_MMS) {
                                            referencedMmsProviderIds.add(parsed.providerId)
                                        } else {
                                            referencedSmsProviderIds.add(parsed.providerId)
                                            if (parsed.prefix.isEmpty()) {
                                                referencedMmsProviderIds.add(parsed.providerId)
                                            }
                                        }
                                    }
                                }
                                val smsFingerprintsByProviderId = HashMap<Long, String>(referencedSmsProviderIds.size)
                                val mmsFingerprintsByProviderId = HashMap<Long, String>(referencedMmsProviderIds.size)

                                for (sms in dataSource.smsMessages()) {
                                    val providerId = sms.providerMessageId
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

                                for (mmsSource in dataSource.mmsMessages()) {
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
                                                    ?.toByteArray(StandardCharsets.UTF_8)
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
                                    for (scopedRule in dataSource.scopedSenderRules()) {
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
                                        for (rule in dataSource.senderRules()) {
                                            ndjsonWriter.writeRecord(NdjsonArchiveRecord.Rule(rule))
                                            senderRuleCount++
                                        }
                                    }
                                    for (blockRule in dataSource.blockRules()) {
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.BlockRule(blockRule))
                                    }
                                    for (keywordRule in dataSource.keywordSortingRules()) {
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.KeywordSortingRule(keywordRule))
                                    }
                                    for (customFolder in dataSource.customFolders()) {
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.CustomFolder(customFolder))
                                    }
                                    for (trustedSender in dataSource.trustedSenders()) {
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
                                for (triageState in dataSource.threadTriageStates()) {
                                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.ThreadTriageState(triageState))
                                }
                                for (notificationPref in dataSource.conversationNotificationPreferences()) {
                                    ndjsonWriter.writeRecord(
                                        NdjsonArchiveRecord.ConversationNotificationPreference(notificationPref),
                                    )
                                }
                                for (scheduledSms in dataSource.pendingScheduledSms()) {
                                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.PendingScheduledSms(scheduledSms))
                                }
                                for (savedOffer in dataSource.savedOfferBookmarks()) {
                                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.SavedOfferBookmark(savedOffer))
                                }
                                if (contentSelection.includeReminders) {
                                    for (reminder in dataSource.reminders()) {
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.Reminder(reminder))
                                    }
                                }
                                if (contentSelection.includeFinance) {
                                    for (finance in dataSource.financeTransactions()) {
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.Finance(finance))
                                        financeRecordCount++
                                    }
                                    for (txOverride in dataSource.passbookTransactionOverrides()) {
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookTransactionOverride(txOverride))
                                    }
                                    for (categoryOverride in dataSource.passbookCategoryOverrides()) {
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookCategoryOverride(categoryOverride))
                                    }
                                    for (monthlyBudget in dataSource.passbookMonthlyBudgets()) {
                                        ndjsonWriter.writeRecord(NdjsonArchiveRecord.PassbookMonthlyBudget(monthlyBudget))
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

                    if (!driveNeedsConfirmedRefs) {
                        return@withContext BackupExecutionReport(
                            safResult = safResult,
                            driveMirrored = false,
                            newBlobsEncrypted = newBlobsEncrypted,
                            existingBlobsSkipped = existingBlobsSkipped,
                            messageCount = messageCount,
                            senderRuleCount = senderRuleCount,
                            financeRecordCount = financeRecordCount,
                        )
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
                        return@withContext BackupExecutionReport(
                            safResult = safResult,
                            driveMirrored = false,
                            driveError = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                            newBlobsEncrypted = newBlobsEncrypted,
                            existingBlobsSkipped = existingBlobsSkipped,
                            messageCount = messageCount,
                            senderRuleCount = senderRuleCount,
                            financeRecordCount = financeRecordCount,
                        )
                    }

                    var activeDriveStatus = driveStatus
                    val resolvedTokenResult =
                        resolveValidDriveAccessToken(
                            configRepository = configRepository,
                            driveOAuthClient = driveOAuthClient,
                            driveStatus = activeDriveStatus,
                            nowEpochMs = nowEpochMs,
                        )
                    val token =
                        when (resolvedTokenResult) {
                            is DriveTokenResolution.Valid -> {
                                activeDriveStatus = resolvedTokenResult.updatedStatus
                                resolvedTokenResult.accessToken
                            }
                            is DriveTokenResolution.Failure -> {
                                configRepository.updateDriveSyncStatus(
                                    activeDriveStatus.copy(lastErrorType = resolvedTokenResult.errorType),
                                )
                                return@withContext BackupExecutionReport(
                                    safResult = safResult,
                                    driveMirrored = false,
                                    driveError = resolvedTokenResult.errorType,
                                    newBlobsEncrypted = newBlobsEncrypted,
                                    existingBlobsSkipped = existingBlobsSkipped,
                                    messageCount = messageCount,
                                    senderRuleCount = senderRuleCount,
                                    financeRecordCount = financeRecordCount,
                                )
                            }
                        }

                    // Mirror only missing encrypted sidecar blobs to Drive blobs/ subfolder before uploading archive.
                    var driveBlobsUploaded = 0
                    var driveBlobsSkipped = 0
                    var knownRemoteBlobs: MutableSet<String>? = null
                    if (referencedBlobTable.isNotEmpty()) {
                        val remoteBlobs =
                            driveSyncClient
                                .listRemoteBlobs(token, activeDriveStatus.scopeMode)
                                .mapTo(HashSet()) { it.lowercase() }
                        knownRemoteBlobs = remoteBlobs
                        val uploadSummary =
                            uploadMissingDriveBlobs(
                                token = token,
                                scopeMode = activeDriveStatus.scopeMode,
                                referencedBlobTable = referencedBlobTable,
                                remoteBlobs = remoteBlobs,
                                blobIndex = blobIndex,
                            )
                        driveBlobsUploaded = uploadSummary.uploadedCount
                        driveBlobsSkipped = uploadSummary.skippedCount
                        val failure = uploadSummary.failure
                        if (failure != null) {
                            configRepository.updateDriveSyncStatus(
                                activeDriveStatus.copy(lastErrorType = failure.errorType),
                            )
                            return@withContext BackupExecutionReport(
                                safResult = safResult,
                                driveMirrored = false,
                                driveError = failure.errorType,
                                newBlobsEncrypted = newBlobsEncrypted,
                                existingBlobsSkipped = existingBlobsSkipped,
                                driveBlobsUploaded = driveBlobsUploaded,
                                driveBlobsSkipped = driveBlobsSkipped,
                                messageCount = messageCount,
                                senderRuleCount = senderRuleCount,
                                financeRecordCount = financeRecordCount,
                            )
                        }
                    }

                    when (
                        val upload =
                            driveSyncClient.uploadEncryptedArchiveStream(
                                accessToken = token,
                                scopeMode = activeDriveStatus.scopeMode,
                                fileName = safResult.writtenEntry.name,
                                archiveSizeBytes = safResult.writtenEntry.sizeBytes,
                                openArchiveStream = {
                                    safStorage.openBackupStream(safConfig.treeUri, safResult.writtenEntry.uriString)
                                },
                                keepLastN = schedule.keepLastN,
                            )
                    ) {
                        is DriveUploadOutcome.Success -> {
                            val confirmedRefs = safResult.confirmedReferencedBlobShas
                            val needsRemotePrune =
                                confirmedRefs != null &&
                                    (
                                        knownRemoteBlobs == null ||
                                            confirmedRefs
                                                .mapTo(HashSet()) { it.lowercase() }
                                                .let { normalizedConfirmed -> knownRemoteBlobs.any { it !in normalizedConfirmed } }
                                    )
                            val drivePruned =
                                if (needsRemotePrune) {
                                    driveSyncClient.pruneUnreferencedBlobs(
                                        accessToken = token,
                                        scopeMode = activeDriveStatus.scopeMode,
                                        referencedBlobShas = requireNotNull(confirmedRefs),
                                    )
                                } else {
                                    0
                                }
                            configRepository.updateDriveSyncStatus(
                                activeDriveStatus.copy(
                                    lastSyncedEpochMs = nowEpochMs,
                                    lastErrorType = DriveOAuthErrorType.NONE,
                                    remoteFolderId = upload.folderId ?: activeDriveStatus.remoteFolderId,
                                ),
                            )
                            BackupExecutionReport(
                                safResult = safResult,
                                driveMirrored = true,
                                driveError = DriveOAuthErrorType.NONE,
                                newBlobsEncrypted = newBlobsEncrypted,
                                existingBlobsSkipped = existingBlobsSkipped,
                                driveBlobsUploaded = driveBlobsUploaded,
                                driveBlobsSkipped = driveBlobsSkipped,
                                driveBlobsPruned = drivePruned,
                                messageCount = messageCount,
                                senderRuleCount = senderRuleCount,
                                financeRecordCount = financeRecordCount,
                            )
                        }
                        is DriveUploadOutcome.Failure -> {
                            configRepository.updateDriveSyncStatus(
                                activeDriveStatus.copy(lastErrorType = upload.errorType),
                            )
                            BackupExecutionReport(
                                safResult = safResult,
                                driveMirrored = false,
                                driveError = upload.errorType,
                                newBlobsEncrypted = newBlobsEncrypted,
                                existingBlobsSkipped = existingBlobsSkipped,
                                driveBlobsUploaded = driveBlobsUploaded,
                                driveBlobsSkipped = driveBlobsSkipped,
                                messageCount = messageCount,
                                senderRuleCount = senderRuleCount,
                                financeRecordCount = financeRecordCount,
                            )
                        }
                    }
                } finally {
                    SecretMemory.zeroize(passphrase)
                }
            }

        private suspend fun uploadMissingDriveBlobs(
            token: String,
            scopeMode: DriveSyncScopeMode,
            referencedBlobTable: Map<String, SidecarBlobReference>,
            remoteBlobs: MutableSet<String>,
            blobIndex: SafBlobIndex,
        ): BlobUploadBatchResult {
            val (alreadyRemote, pendingUploads) =
                referencedBlobTable.entries.partition { (sha256, _) -> sha256.lowercase() in remoteBlobs }
            val skippedCount = alreadyRemote.size
            if (pendingUploads.isEmpty()) {
                return BlobUploadBatchResult(uploadedCount = 0, skippedCount = skippedCount, failure = null)
            }

            val semaphore = Semaphore(maxConcurrentDriveBlobUploads)
            val uploadedCount = AtomicInteger(0)
            val uploadedShas = ConcurrentHashMap.newKeySet<String>()
            val firstFailure = AtomicReference<DriveUploadOutcome.Failure?>(null)

            val failure =
                try {
                    coroutineScope {
                        for ((sha256, ref) in pendingUploads) {
                            launch {
                                semaphore.withPermit {
                                    ensureActive()
                                    val outcome =
                                        driveSyncClient.uploadEncryptedBlobStream(
                                            accessToken = token,
                                            scopeMode = scopeMode,
                                            sha256Hex = sha256,
                                            encryptedSizeBytes = ref.encryptedSizeBytes.takeIf { it > 0L } ?: -1L,
                                            openBlobStream = { blobIndex.openInputStream(sha256) },
                                        )
                                    when (outcome) {
                                        is DriveUploadOutcome.Success -> {
                                            uploadedCount.incrementAndGet()
                                            uploadedShas.add(sha256.lowercase())
                                        }
                                        is DriveUploadOutcome.Failure -> {
                                            firstFailure.compareAndSet(null, outcome)
                                            throw BlobUploadFailureException(outcome)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    null
                } catch (abort: BlobUploadFailureException) {
                    firstFailure.get() ?: abort.failure
                }

            remoteBlobs.addAll(uploadedShas)
            return BlobUploadBatchResult(
                uploadedCount = uploadedCount.get(),
                skippedCount = skippedCount,
                failure = failure,
            )
        }

        private data class BlobUploadBatchResult(
            val uploadedCount: Int,
            val skippedCount: Int,
            val failure: DriveUploadOutcome.Failure?,
        )

        private class BlobUploadFailureException(
            val failure: DriveUploadOutcome.Failure,
        ) : RuntimeException("Drive blob upload failed: ${failure.diagnosticCode}")

        companion object {
            const val DEFAULT_MAX_CONCURRENT_DRIVE_UPLOADS = 4
        }
    }
