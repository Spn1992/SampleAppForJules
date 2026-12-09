package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.SecretMemory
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
    fun getPassphraseChars(): CharArray
    fun getPrintableRecoveryKey(): String
    fun getDriveAccessToken(): String?
    fun isUnmeteredWifiConnected(): Boolean
    fun isNetworkAvailable(): Boolean
    fun collectCurrentPayload(nowEpochMs: Long): BackupPayload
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
    private val kdfSpec: KdfSpec = KdfSpec(),
) {
    /**
     * Executes an end-to-end encrypted backup:
     * 1. Encrypts `.psmsbak` locally with Argon2id (or PBKDF2 >= 600k) + Tink AES-256-GCM.
     * 2. Writes, decrypt-verifies, and rotates `.psmsbak` archives in the primary SAF folder.
     * 3. Optionally mirrors the identical encrypted `.psmsbak` bytes to Google Drive (`drive.file`
     *    by default) without ever failing the primary SAF backup if OAuth or connectivity fails.
     */
    suspend fun runBackupNow(nowEpochMs: Long): BackupExecutionReport {
        val safConfig = configRepository.getSafFolderConfig()
            ?: throw IllegalStateException("Primary SAF backup folder is not configured")

        val payload = configRepository.collectCurrentPayload(nowEpochMs)
        val messageCount = payload.messages.size
        val senderRuleCount = payload.senderRules.size
        val financeRecordCount = payload.financeTransactions.size

        val passphrase = configRepository.getPassphraseChars()
        val encryptPassphraseCopy = passphrase.copyOf()
        val verifyPassphraseCopy = passphrase.copyOf()
        val recoveryKey = configRepository.getPrintableRecoveryKey()
        val schedule = configRepository.getScheduleConfig()

        val (archiveBytes, safResult) = try {
            val encryptedBytes = PsmsbakArchiveCodec.encryptArchive(
                payload = payload,
                passphrase = encryptPassphraseCopy,
                printableRecoveryKey = recoveryKey,
                kdfSpec = kdfSpec,
            )

            val writtenAndVerified = safStorage.writeVerifyAndRotate(
                treeUri = safConfig.treeUri,
                archiveBytes = encryptedBytes,
                verificationCredential = BackupUnlockCredential.Passphrase(verifyPassphraseCopy),
                keepLastN = schedule.keepLastN,
                nowEpochMs = nowEpochMs,
            )
            encryptedBytes to writtenAndVerified
        } finally {
            SecretMemory.zeroize(encryptPassphraseCopy)
            SecretMemory.zeroize(verifyPassphraseCopy)
            SecretMemory.zeroize(passphrase)
        }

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
                encryptedPsmsbakBytes = archiveBytes,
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
