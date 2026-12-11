package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.WrappedHybridPrivateKeyBundle
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult
import java.nio.charset.StandardCharsets
import java.util.UUID

interface BackupConfigRepository {
    fun getSafFolderConfig(): SafFolderConfig?
    fun updateSafFolderConfig(config: SafFolderConfig?)
    fun getDriveSyncStatus(): DriveSyncStatus
    fun updateDriveSyncStatus(status: DriveSyncStatus)
    fun getScheduleConfig(): BackupScheduleConfig
    fun updateScheduleConfig(config: BackupScheduleConfig)
    fun isHybridEncryptionConfigured(): Boolean = false
    fun getHybridPublicKeysetBytes(): ByteArray? = null
    fun getWrappedPrivateKeyBundle(): WrappedHybridPrivateKeyBundle? = null
    fun saveHybridBackupKeys(
        publicKeysetBytes: ByteArray,
        wrappedBundle: WrappedHybridPrivateKeyBundle,
    ) {}
    fun getPassphraseChars(): CharArray? = null
    fun getPrintableRecoveryKey(): String? = null
    fun getDriveAccessToken(): String?
    fun saveDriveAccessToken(token: String?) {}
    fun isUnmeteredWifiConnected(): Boolean
    fun isNetworkAvailable(): Boolean
    fun collectCurrentPayload(nowEpochMs: Long): BackupPayload

    fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource =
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

class BackupOrchestrator(
    private val configRepository: BackupConfigRepository,
    private val safStorage: SafBackupStorage,
    private val driveSyncClient: DriveSyncClient,
    private val logger: PrivacySafeLogger,
    private val argon2Config: Argon2idConfig = Argon2idConfig(),
    @Suppress("unused")
    private val kdfSpec: KdfSpec = KdfSpec(),
) {
    /**
     * Executes an end-to-end encrypted backup to the primary SAF folder and optional Drive mirror:
     * - When hybrid public-key encryption is configured (production unattended default), streams
     *   a `.psmsbak` v2 archive encrypted with only the Tink hybrid public keyset + embedded
     *   passphrase/recovery-wrapped private key bundle, requiring zero decryption material on disk,
     *   verifies header structure and file SHA-256, and rotates older archives.
     * - When in-memory passphrase + recovery credentials are supplied without hybrid keys, runs
     *   the `PSMSBK01` NDJSON streaming backup with encrypted sidecar MMS blobs (`blobs/<sha256>.psmsblob`).
     */
    suspend fun runBackupNow(nowEpochMs: Long): BackupExecutionReport {
        val safConfig = configRepository.getSafFolderConfig()
            ?: throw IllegalStateException("Primary SAF backup folder is not configured")

        val publicKeysetBytes = configRepository.getHybridPublicKeysetBytes()
        val wrappedBundle = configRepository.getWrappedPrivateKeyBundle()
        if (publicKeysetBytes != null && wrappedBundle != null) {
            return runHybridUnattendedBackup(
                safConfig = safConfig,
                publicKeysetBytes = publicKeysetBytes,
                wrappedBundle = wrappedBundle,
                nowEpochMs = nowEpochMs,
            )
        }

        val passphrase = configRepository.getPassphraseChars()
            ?: throw IllegalStateException("Backup encryption passphrase is not configured")
        val recoveryKeyRaw = configRepository.getPrintableRecoveryKey()
            ?: throw IllegalStateException("Backup encryption key bundle is not configured")
        val recoveryKey = RecoveryKey.parse(recoveryKeyRaw)

        return runPsmsbk01StreamingBackup(
            safConfig = safConfig,
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            nowEpochMs = nowEpochMs,
        )
    }

    private suspend fun runHybridUnattendedBackup(
        safConfig: SafFolderConfig,
        publicKeysetBytes: ByteArray,
        wrappedBundle: WrappedHybridPrivateKeyBundle,
        nowEpochMs: Long,
    ): BackupExecutionReport {
        val schedule = configRepository.getScheduleConfig()
        val payload = configRepository.collectCurrentPayload(nowEpochMs)
        val safResult = safStorage.writeStreamVerifyStructureAndRotate(
            treeUri = safConfig.treeUri,
            keepLastN = schedule.keepLastN,
            nowEpochMs = nowEpochMs,
        ) { safOutputStream ->
            PsmsbakArchiveCodec.encryptArchiveV2Stream(
                payload = payload,
                outputStream = safOutputStream,
                publicKeysetBytes = publicKeysetBytes,
                wrappedPrivateKeyBundle = wrappedBundle,
            )
        }

        val messageCount = payload.messages.size + payload.mmsMessages.size
        val senderRuleCount = payload.senderRules.size
        val financeRecordCount = payload.financeTransactions.size

        configRepository.updateSafFolderConfig(
            safConfig.copy(
                hasPersistedReadWritePermission = true,
                lastVerifiedEpochMs = nowEpochMs,
                lastArchiveSizeBytes = safResult.writtenEntry.sizeBytes,
                lastArchiveFileName = safResult.writtenEntry.name,
            ),
        )

        return mirrorToDriveIfEnabled(
            safConfig = safConfig,
            schedule = schedule,
            safResult = safResult,
            nowEpochMs = nowEpochMs,
            referencedBlobTable = emptyMap(),
            newBlobsEncrypted = 0,
            existingBlobsSkipped = 0,
            messageCount = messageCount,
            senderRuleCount = senderRuleCount,
            financeRecordCount = financeRecordCount,
        )
    }

    private suspend fun runPsmsbk01StreamingBackup(
        safConfig: SafFolderConfig,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        nowEpochMs: Long,
    ): BackupExecutionReport {
        val schedule = configRepository.getScheduleConfig()
        val backupId = UUID.randomUUID()
        var newBlobsEncrypted = 0
        var existingBlobsSkipped = 0
        var smsCount = 0
        var mmsCount = 0
        var senderRuleCount = 0
        var financeRecordCount = 0
        val referencedBlobTable = LinkedHashMap<String, SidecarBlobReference>()

        try {
            val existingBlobRefs = safStorage.loadExistingBlobReferences(
                treeUri = safConfig.treeUri,
                credential = StreamingUnlockCredential.Passphrase(passphrase),
            )
            val dataSource = configRepository.openStreamingBackupSource(nowEpochMs)

            val safResult = safStorage.writeStreamVerifyAndRotate(
                treeUri = safConfig.treeUri,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = argon2Config,
                backupId = backupId,
                keepLastN = schedule.keepLastN,
                nowEpochMs = nowEpochMs,
            ) { plaintextOut ->
                val ndjsonWriter = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
                ndjsonWriter.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = dataSource.schemaVersion,
                        backupId = backupId.toString(),
                        createdAtEpochMs = dataSource.createdAtEpochMs,
                        appVersion = dataSource.appVersion,
                        settings = dataSource.settings,
                    ),
                )

                for (sms in dataSource.smsMessages()) {
                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.Sms(sms))
                    smsCount++
                }

                for (mmsSource in dataSource.mmsMessages()) {
                    val resolvedParts = ArrayList<MmsPartRecord>(mmsSource.parts.size)
                    for (part in mmsSource.parts) {
                        val streamOpener = part.openBinaryStream
                        if (streamOpener != null) {
                            val digest = streamOpener().use { input ->
                                PartPayloadHasher.hashStream(input)
                            }
                            val sha256Hex = digest.sha256Hex
                            val existingInThisBackup = referencedBlobTable[sha256Hex]
                            if (existingInThisBackup == null) {
                                val reusableRef = existingBlobRefs[sha256Hex]
                                if (reusableRef != null && safStorage.blobExists(safConfig.treeUri, sha256Hex)) {
                                    referencedBlobTable[sha256Hex] = reusableRef
                                    existingBlobsSkipped++
                                } else {
                                    var encryptedResult: com.mysmsapp.privatesms.core.security.EncryptedBlobResult? = null
                                    safStorage.writeBlobStream(safConfig.treeUri, sha256Hex) { blobOut ->
                                        streamOpener().use { plaintextStream ->
                                            encryptedResult = SidecarBlobCipher.encryptBlob(
                                                plaintextInput = plaintextStream,
                                                ciphertextOutput = blobOut,
                                                expectedSha256Hex = sha256Hex,
                                                backupId = backupId,
                                            )
                                        }
                                    }
                                    val result = checkNotNull(encryptedResult) {
                                        "Sidecar blob encryption produced no result"
                                    }
                                    referencedBlobTable[sha256Hex] = SidecarBlobReference(
                                        sha256Hex = result.sha256Hex,
                                        keyBase64 = result.keyBase64,
                                        originBackupId = result.originBackupId.toString(),
                                        plaintextSizeBytes = result.plaintextSizeBytes,
                                        encryptedSizeBytes = result.encryptedSizeBytes,
                                        contentType = part.contentType,
                                    )
                                    newBlobsEncrypted++
                                }
                            }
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
                        } else {
                            val textBytes = part.inlineText?.toByteArray(StandardCharsets.UTF_8)?.size?.toLong() ?: 0L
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

                    ndjsonWriter.writeRecord(
                        NdjsonArchiveRecord.Mms(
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
                            ),
                        ),
                    )
                    mmsCount++
                }

                for (rule in dataSource.senderRules()) {
                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.Rule(rule))
                    senderRuleCount++
                }
                for (reminder in dataSource.reminders()) {
                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.Reminder(reminder))
                }
                for (finance in dataSource.financeTransactions()) {
                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.Finance(finance))
                    financeRecordCount++
                }
                for (blobRef in referencedBlobTable.values) {
                    ndjsonWriter.writeRecord(NdjsonArchiveRecord.BlobRef(blobRef))
                }
                ndjsonWriter.flush()
            }

            configRepository.updateSafFolderConfig(
                safConfig.copy(
                    hasPersistedReadWritePermission = true,
                    lastVerifiedEpochMs = nowEpochMs,
                    lastArchiveSizeBytes = safResult.writtenEntry.sizeBytes,
                    lastArchiveFileName = safResult.writtenEntry.name,
                ),
            )

            return mirrorToDriveIfEnabled(
                safConfig = safConfig,
                schedule = schedule,
                safResult = safResult,
                nowEpochMs = nowEpochMs,
                referencedBlobTable = referencedBlobTable,
                newBlobsEncrypted = newBlobsEncrypted,
                existingBlobsSkipped = existingBlobsSkipped,
                messageCount = smsCount + mmsCount,
                senderRuleCount = senderRuleCount,
                financeRecordCount = financeRecordCount,
            )
        } finally {
            SecretMemory.zeroize(passphrase)
        }
    }

    private suspend fun mirrorToDriveIfEnabled(
        safConfig: SafFolderConfig,
        schedule: BackupScheduleConfig,
        safResult: SafWriteAndVerifyResult,
        nowEpochMs: Long,
        referencedBlobTable: Map<String, SidecarBlobReference>,
        newBlobsEncrypted: Int,
        existingBlobsSkipped: Int,
        messageCount: Int,
        senderRuleCount: Int,
        financeRecordCount: Int,
    ): BackupExecutionReport {
        val driveStatus = configRepository.getDriveSyncStatus()
        if (!driveStatus.enabled || !driveSyncClient.isSupportedInFlavor) {
            return BackupExecutionReport(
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
        val networkReady = if (schedule.wifiOnlyForDriveMirror) {
            configRepository.isUnmeteredWifiConnected()
        } else {
            configRepository.isNetworkAvailable()
        }

        if (!networkReady) {
            logger.info("drive_mirror_deferred_offline")
            configRepository.updateDriveSyncStatus(
                driveStatus.copy(lastErrorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE),
            )
            return BackupExecutionReport(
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

        val token = configRepository.getDriveAccessToken()
        if (token.isNullOrBlank()) {
            configRepository.updateDriveSyncStatus(
                driveStatus.copy(lastErrorType = DriveOAuthErrorType.INVALID_GRANT),
            )
            return BackupExecutionReport(
                safResult = safResult,
                driveMirrored = false,
                driveError = DriveOAuthErrorType.INVALID_GRANT,
                newBlobsEncrypted = newBlobsEncrypted,
                existingBlobsSkipped = existingBlobsSkipped,
                messageCount = messageCount,
                senderRuleCount = senderRuleCount,
                financeRecordCount = financeRecordCount,
            )
        }

        // Mirror only missing encrypted sidecar blobs to Drive blobs/ subfolder before uploading archive.
        var driveBlobsUploaded = 0
        var driveBlobsSkipped = 0
        if (referencedBlobTable.isNotEmpty()) {
            val remoteBlobs = driveSyncClient.listRemoteBlobs(token, driveStatus.scopeMode)
            for ((sha256, ref) in referencedBlobTable) {
                if (sha256 in remoteBlobs) {
                    driveBlobsSkipped++
                    continue
                }
                val blobUpload = driveSyncClient.uploadEncryptedBlobStream(
                    accessToken = token,
                    scopeMode = driveStatus.scopeMode,
                    sha256Hex = sha256,
                    encryptedSizeBytes = ref.encryptedSizeBytes.takeIf { it > 0L } ?: -1L,
                    openBlobStream = { safStorage.openBlobStream(safConfig.treeUri, sha256) },
                )
                when (blobUpload) {
                    is DriveUploadOutcome.Success -> driveBlobsUploaded++
                    is DriveUploadOutcome.Failure -> {
                        configRepository.updateDriveSyncStatus(
                            driveStatus.copy(lastErrorType = blobUpload.errorType),
                        )
                        return BackupExecutionReport(
                            safResult = safResult,
                            driveMirrored = false,
                            driveError = blobUpload.errorType,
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
            }
        }

        return when (
            val upload = driveSyncClient.uploadEncryptedArchiveStream(
                accessToken = token,
                scopeMode = driveStatus.scopeMode,
                fileName = safResult.writtenEntry.name,
                archiveSizeBytes = safResult.writtenEntry.sizeBytes,
                openArchiveStream = {
                    safStorage.openBackupStream(safConfig.treeUri, safResult.writtenEntry.uriString)
                },
                keepLastN = schedule.keepLastN,
            )
        ) {
            is DriveUploadOutcome.Success -> {
                val drivePruned = if (safResult.confirmedReferencedBlobShas != null) {
                    driveSyncClient.pruneUnreferencedBlobs(
                        accessToken = token,
                        scopeMode = driveStatus.scopeMode,
                        referencedBlobShas = safResult.confirmedReferencedBlobShas,
                    )
                } else {
                    0
                }
                configRepository.updateDriveSyncStatus(
                    driveStatus.copy(
                        lastSyncedEpochMs = nowEpochMs,
                        lastErrorType = DriveOAuthErrorType.NONE,
                        remoteFolderId = upload.folderId ?: driveStatus.remoteFolderId,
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
                    driveStatus.copy(lastErrorType = upload.errorType),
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
    }
}
