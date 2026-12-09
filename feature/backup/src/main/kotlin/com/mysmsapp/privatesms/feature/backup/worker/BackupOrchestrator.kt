package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.archive.BackupContentSource
import com.mysmsapp.privatesms.feature.backup.archive.StreamingBackupArchiveWriter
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

    /**
     * Returns a streaming [BackupContentSource] for the current mailbox and MMS parts.
     * Defaults to wrapping [collectCurrentPayload] for backward compatibility.
     */
    fun openBackupContentSource(nowEpochMs: Long): BackupContentSource =
        BackupContentSource.fromPayload(collectCurrentPayload(nowEpochMs))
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
    private val streamingEngine: StreamingBackupEngine = StreamingBackupEngine(DualSlotEnvelopeManager()),
    private val argon2Config: Argon2idConfig = Argon2idConfig(),
) {
    /**
     * Executes an end-to-end encrypted `PSMSBK01` streaming backup:
     * 1. Streams ZIP + NDJSON + MMS binary parts directly into Tink `AES256_GCM_HKDF_1MB`
     *    wrapped by `DualSlotEnvelopeManager` (native Argon2id Slot 1 + HKDF-SHA256 Slot 2).
     * 2. Writes, decrypt-verifies, and rotates `.psmsbak` archives in the primary SAF folder.
     * 3. Optionally mirrors the verified `.psmsbak` stream from SAF to Google Drive (`drive.file`
     *    by default) without loading the archive into RAM or failing the primary SAF backup.
     */
    suspend fun runBackupNow(nowEpochMs: Long): BackupExecutionReport {
        val safConfig = configRepository.getSafFolderConfig()
            ?: throw IllegalStateException("Primary SAF backup folder is not configured")

        val contentSource = configRepository.openBackupContentSource(nowEpochMs)
        val passphrase = configRepository.getPassphraseChars()
        val recoveryKey = RecoveryKey.parse(configRepository.getPrintableRecoveryKey())
        val schedule = configRepository.getScheduleConfig()

        var writtenStats = com.mysmsapp.privatesms.feature.backup.archive.WrittenArchiveStats()
        val safResult = try {
            safStorage.writeVerifyAndRotate(
                treeUri = safConfig.treeUri,
                keepLastN = schedule.keepLastN,
                nowEpochMs = nowEpochMs,
            ) { destinationStore ->
                streamingEngine.createAndVerifyBackup(
                    destinationStore = destinationStore,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = argon2Config,
                    createdAtEpochMillis = nowEpochMs,
                ) { plaintextOut ->
                    writtenStats = StreamingBackupArchiveWriter.writeTo(plaintextOut, contentSource)
                }
            }
        } finally {
            SecretMemory.zeroize(passphrase)
        }
        val messageCount = writtenStats.smsCount
        val senderRuleCount = writtenStats.senderRuleCount
        val financeRecordCount = writtenStats.financeRecordCount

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

        val safArchiveStore = safStorage.openBackupStore(safConfig.treeUri, safResult.writtenEntry.uriString)
        return when (
            val upload = driveSyncClient.uploadEncryptedArchive(
                accessToken = token,
                scopeMode = driveStatus.scopeMode,
                fileName = safResult.writtenEntry.name,
                archiveStore = safArchiveStore,
                archiveSizeBytes = safResult.writtenEntry.sizeBytes,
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
