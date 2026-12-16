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
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.util.UUID

interface BackupConfigRepository {
    fun getSafFolderConfig(): SafFolderConfig?

    fun updateSafFolderConfig(config: SafFolderConfig?)

    fun getDriveSyncStatus(): DriveSyncStatus

    fun updateDriveSyncStatus(status: DriveSyncStatus)

    fun getScheduleConfig(): BackupScheduleConfig

    fun updateScheduleConfig(config: BackupScheduleConfig)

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
    ) {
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
                    val dataSource = configRepository.openStreamingBackupSource(nowEpochMs)

                    val safResult =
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
                                        val digest =
                                            streamOpener().use { input ->
                                                PartPayloadHasher.hashStream(input)
                                            }
                                        val sha256Hex = digest.sha256Hex
                                        val existingInThisBackup = referencedBlobTable[sha256Hex]
                                        if (existingInThisBackup == null) {
                                            val reusableRef = existingBlobRefs[sha256Hex]
                                            if (reusableRef != null && blobIndex.contains(sha256Hex)) {
                                                referencedBlobTable[sha256Hex] = reusableRef
                                                existingBlobsSkipped++
                                            } else {
                                                var encryptedResult: com.mysmsapp.privatesms.core.security.EncryptedBlobResult? = null
                                                blobIndex.writeBlobStream(sha256Hex) { blobOut ->
                                                    streamOpener().use { plaintextStream ->
                                                        encryptedResult =
                                                            SidecarBlobCipher.encryptBlob(
                                                                plaintextInput = plaintextStream,
                                                                ciphertextOutput = blobOut,
                                                                expectedSha256Hex = sha256Hex,
                                                                backupId = backupId,
                                                            )
                                                    }
                                                }
                                                val result =
                                                    checkNotNull(encryptedResult) {
                                                        "Sidecar blob encryption produced no result"
                                                    }
                                                referencedBlobTable[sha256Hex] =
                                                    SidecarBlobReference(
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
                            driveStatus = activeDriveStatus,
                            nowEpochMs = nowEpochMs,
                        )
                    val token =
                        when (resolvedTokenResult) {
                            is TokenResolution.Valid -> {
                                activeDriveStatus = resolvedTokenResult.updatedStatus
                                resolvedTokenResult.accessToken
                            }
                            is TokenResolution.Failure -> {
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
                    if (referencedBlobTable.isNotEmpty()) {
                        val remoteBlobs = driveSyncClient.listRemoteBlobs(token, activeDriveStatus.scopeMode)
                        for ((sha256, ref) in referencedBlobTable) {
                            if (sha256 in remoteBlobs) {
                                driveBlobsSkipped++
                                continue
                            }
                            val blobUpload =
                                driveSyncClient.uploadEncryptedBlobStream(
                                    accessToken = token,
                                    scopeMode = activeDriveStatus.scopeMode,
                                    sha256Hex = sha256,
                                    encryptedSizeBytes = ref.encryptedSizeBytes.takeIf { it > 0L } ?: -1L,
                                    openBlobStream = { blobIndex.openInputStream(sha256) },
                                )
                            when (blobUpload) {
                                is DriveUploadOutcome.Success -> driveBlobsUploaded++
                                is DriveUploadOutcome.Failure -> {
                                    configRepository.updateDriveSyncStatus(
                                        activeDriveStatus.copy(lastErrorType = blobUpload.errorType),
                                    )
                                    return@withContext BackupExecutionReport(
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
                            val drivePruned =
                                if (safResult.confirmedReferencedBlobShas != null) {
                                    driveSyncClient.pruneUnreferencedBlobs(
                                        accessToken = token,
                                        scopeMode = activeDriveStatus.scopeMode,
                                        referencedBlobShas = safResult.confirmedReferencedBlobShas,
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

        private sealed interface TokenResolution {
            data class Valid(
                val accessToken: String,
                val updatedStatus: DriveSyncStatus,
            ) : TokenResolution

            data class Failure(
                val errorType: DriveOAuthErrorType,
            ) : TokenResolution
        }

        private suspend fun resolveValidDriveAccessToken(
            driveStatus: DriveSyncStatus,
            nowEpochMs: Long,
        ): TokenResolution {
            val grantedScopeMode = driveStatus.grantedScopeMode
            if (grantedScopeMode != null && grantedScopeMode != driveStatus.scopeMode) {
                return TokenResolution.Failure(DriveOAuthErrorType.INSUFFICIENT_SCOPE)
            }

            val currentToken = configRepository.getDriveAccessToken()
            val expiresAt = configRepository.getDriveAccessTokenExpiresAtEpochMs()
            val isExpired = expiresAt != null && nowEpochMs >= (expiresAt - TOKEN_REFRESH_SKEW_MS)

            if (!currentToken.isNullOrBlank() && !isExpired) {
                return TokenResolution.Valid(currentToken, driveStatus)
            }

            val refreshToken = configRepository.getDriveRefreshToken()
            if (!refreshToken.isNullOrBlank() && driveOAuthClient.isSupportedInFlavor) {
                return when (val refreshed = driveOAuthClient.refreshAccessToken(refreshToken, nowEpochMs)) {
                    is DriveOAuthResult.Authorized -> {
                        val token = refreshed.token
                        configRepository.updateDriveOAuthTokens(
                            accessToken = token.accessToken,
                            refreshToken = token.refreshToken ?: refreshToken,
                            expiresAtEpochMs = token.expiresAtEpochMs,
                        )
                        val updatedStatus =
                            driveStatus.copy(
                                grantedScopeMode = driveStatus.grantedScopeMode ?: driveStatus.scopeMode,
                                tokenIssuedAtEpochMs = nowEpochMs,
                                lastErrorType = DriveOAuthErrorType.NONE,
                            )
                        configRepository.updateDriveSyncStatus(updatedStatus)
                        TokenResolution.Valid(token.accessToken, updatedStatus)
                    }
                    is DriveOAuthResult.Failed -> TokenResolution.Failure(refreshed.errorType)
                    is DriveOAuthResult.Cancelled -> TokenResolution.Failure(DriveOAuthErrorType.INVALID_GRANT)
                }
            }

            val missingTokenError =
                if (driveStatus.lastErrorType == DriveOAuthErrorType.INSUFFICIENT_SCOPE) {
                    DriveOAuthErrorType.INSUFFICIENT_SCOPE
                } else {
                    DriveOAuthErrorType.INVALID_GRANT
                }
            return TokenResolution.Failure(missingTokenError)
        }

        companion object {
            private const val TOKEN_REFRESH_SKEW_MS: Long = 60_000L
        }
    }
