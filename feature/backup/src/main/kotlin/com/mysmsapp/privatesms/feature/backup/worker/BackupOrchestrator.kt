package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.security.BackupStreamSource
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.StreamingEncryptionResult
import com.mysmsapp.privatesms.core.security.WrappedHybridPrivateKeyBundle
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult

interface BackupConfigRepository {
    fun getSafFolderConfig(): SafFolderConfig?
    fun updateSafFolderConfig(config: SafFolderConfig?)
    fun getDriveSyncStatus(): DriveSyncStatus
    fun updateDriveSyncStatus(status: DriveSyncStatus)
    fun getScheduleConfig(): BackupScheduleConfig
    fun updateScheduleConfig(config: BackupScheduleConfig)
    fun isHybridEncryptionConfigured(): Boolean
    fun getHybridPublicKeysetBytes(): ByteArray?
    fun getWrappedPrivateKeyBundle(): WrappedHybridPrivateKeyBundle?
    fun saveHybridBackupKeys(
        publicKeysetBytes: ByteArray,
        wrappedBundle: WrappedHybridPrivateKeyBundle,
    )
    fun getDriveAccessToken(): String?
    fun saveDriveAccessToken(token: String?)
    fun isUnmeteredWifiConnected(): Boolean
    fun isNetworkAvailable(): Boolean
    fun collectCurrentPayload(nowEpochMs: Long): BackupPayload

    /**
     * Provides a lazy, stream-oriented source of SMS, MMS, binary MMS attachment parts,
     * rules, reminders, and finance transactions so multi-hundred-MB backups never buffer
     * the full mailbox in RAM.
     */
    fun collectBackupStreamSource(nowEpochMs: Long): BackupStreamSource =
        BackupStreamSource.fromPayload(collectCurrentPayload(nowEpochMs))
}

data class BackupExecutionReport(
    val safResult: SafWriteAndVerifyResult,
    val driveMirrored: Boolean,
    val driveError: DriveOAuthErrorType = DriveOAuthErrorType.NONE,
    val messageCount: Int = 0,
    val senderRuleCount: Int = 0,
    val financeRecordCount: Int = 0,
)

class BackupOrchestrator(
    private val configRepository: BackupConfigRepository,
    private val safStorage: SafBackupStorage,
    private val driveSyncClient: DriveSyncClient,
    private val logger: PrivacySafeLogger,
    @Suppress("unused")
    private val kdfSpec: KdfSpec = KdfSpec(),
) {
    /**
     * Executes an unattended end-to-end encrypted streaming v2 backup:
     * 1. Streams `.psmsbak` (`formatVersion = 2`) directly to the primary SAF folder using Tink
     *    `AES256_GCM_HKDF_1MB`, HMAC header commitment, and only the stored Tink hybrid public
     *    keyset (`HybridEncrypt` DEK wrapping + embedded passphrase/recovery-wrapped private key
     *    bundle), requiring zero decryption material on disk and bounded heap memory.
     * 2. Re-reads the SAF stream to verify archive header structure, ciphertext bounds, and full-file
     *    SHA-256 digest without needing decryption keys on disk, then rotates older archives.
     * 3. Optionally streams the identical encrypted `.psmsbak` file from SAF to Google Drive
     *    (`drive.file` by default) without buffering the full archive in RAM or failing SAF backups.
     */
    suspend fun runBackupNow(nowEpochMs: Long): BackupExecutionReport {
        val safConfig = configRepository.getSafFolderConfig()
            ?: throw IllegalStateException("Primary SAF backup folder is not configured")

        val publicKeysetBytes = configRepository.getHybridPublicKeysetBytes()
            ?: throw IllegalStateException("Backup encryption passphrase is not configured")
        val wrappedBundle = configRepository.getWrappedPrivateKeyBundle()
            ?: throw IllegalStateException("Backup encryption key bundle is not configured")

        val streamSource = configRepository.collectBackupStreamSource(nowEpochMs)
        val schedule = configRepository.getScheduleConfig()

        var encryptionResult: StreamingEncryptionResult? = null
        val safResult = safStorage.writeStreamVerifyStructureAndRotate(
            treeUri = safConfig.treeUri,
            keepLastN = schedule.keepLastN,
            nowEpochMs = nowEpochMs,
        ) { safOutputStream ->
            PsmsbakArchiveCodec.encryptArchiveStreamHybrid(
                source = streamSource,
                outputStream = safOutputStream,
                publicKeysetBytes = publicKeysetBytes,
                wrappedPrivateKeyBundle = wrappedBundle,
            ).also { encryptionResult = it }
        }
        val messageCount = encryptionResult?.smsCount ?: 0
        val senderRuleCount = encryptionResult?.senderRuleCount ?: 0
        val financeRecordCount = encryptionResult?.financeRecordCount ?: 0

        configRepository.updateSafFolderConfig(
            safConfig.copy(
                hasPersistedReadWritePermission = true,
                lastVerifiedEpochMs = nowEpochMs,
                lastArchiveSizeBytes = safResult.writtenEntry.sizeBytes,
                lastArchiveFileName = safResult.writtenEntry.name,
            ),
        )

        val driveStatus = configRepository.getDriveSyncStatus()
        if (!driveStatus.enabled || !driveSyncClient.isSupportedInFlavor) {
            return BackupExecutionReport(
                safResult = safResult,
                driveMirrored = false,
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
                messageCount = messageCount,
                senderRuleCount = senderRuleCount,
                financeRecordCount = financeRecordCount,
            )
        }

        return when (
            val upload = driveSyncClient.uploadEncryptedArchive(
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
                    messageCount = messageCount,
                    senderRuleCount = senderRuleCount,
                    financeRecordCount = financeRecordCount,
                )
            }
        }
    }
}
