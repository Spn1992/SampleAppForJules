package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupExecutionReport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

internal suspend fun persistDriveOAuthOutcome(
    result: DriveOAuthResult,
    configRepository: BackupConfigRepository,
    clockEpochMs: () -> Long,
    ioDispatcher: CoroutineDispatcher,
): String =
    when (result) {
        is DriveOAuthResult.Authorized -> {
            val now = clockEpochMs()
            withContext(ioDispatcher) {
                val existingRefreshToken = configRepository.getDriveRefreshToken()
                configRepository.updateDriveOAuthTokens(
                    accessToken = result.token.accessToken,
                    refreshToken = result.token.refreshToken ?: existingRefreshToken,
                    expiresAtEpochMs = result.token.expiresAtEpochMs,
                )
            }
            val current = configRepository.getDriveSyncStatus()
            configRepository.updateDriveSyncStatus(
                current.copy(
                    enabled = true,
                    tokenIssuedAtEpochMs = now,
                    lastErrorType = DriveOAuthErrorType.NONE,
                ),
            )
            "Google Drive connected"
        }
        is DriveOAuthResult.Cancelled -> result.reason
        is DriveOAuthResult.Failed -> {
            recordDriveOAuthErrorIfEnabled(configRepository, result.errorType)
            result.message
        }
    }

internal fun recordDriveOAuthErrorIfEnabled(
    configRepository: BackupConfigRepository,
    errorType: DriveOAuthErrorType,
) {
    val current = configRepository.getDriveSyncStatus()
    if (current.enabled) {
        configRepository.updateDriveSyncStatus(current.copy(lastErrorType = errorType))
    }
}

data class BackupSettingsViewModelOptions(
    val onScheduleUpdated: (BackupScheduleConfig) -> Unit = {},
    val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    val isDriveSupportedOverride: Boolean? = null,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
)

internal fun zeroizeBackupCredential(credential: BackupUnlockCredential?) {
    if (credential is BackupUnlockCredential.Passphrase) {
        SecretMemory.zeroize(credential.value)
    }
}

internal fun buildArchiveStreamOpener(
    archiveBytes: ByteArray?,
    archiveUriString: String?,
    streamOpener: BackupArchiveStreamOpener,
): () -> InputStream =
    when {
        archiveBytes != null -> {
            { ByteArrayInputStream(archiveBytes) }
        }
        archiveUriString != null -> {
            { streamOpener.openInputStream(archiveUriString) }
        }
        else -> throw IOException("No archive source available")
    }

internal fun hasUsableDriveToken(
    configRepository: BackupConfigRepository,
    nowEpochMs: Long,
    expirySkewMs: Long,
): Boolean {
    val accessToken = configRepository.getDriveAccessToken()
    val refreshToken = configRepository.getDriveRefreshToken()
    val expiresAt = configRepository.getDriveAccessTokenExpiresAtEpochMs()
    val accessValid =
        !accessToken.isNullOrBlank() &&
            (expiresAt == null || expiresAt > nowEpochMs + expirySkewMs)
    return accessValid || !refreshToken.isNullOrBlank()
}

internal fun formatBackupExecutionStatus(report: BackupExecutionReport): String {
    val msgLabel = if (report.messageCount == 1) "1 message" else "${report.messageCount} messages"
    val baseMessage = "Encrypted .psmsbak backup verified ($msgLabel)"
    return when {
        report.driveMirrored -> "$baseMessage · Mirrored to Google Drive"
        report.driveError == DriveOAuthErrorType.INVALID_GRANT ->
            "$baseMessage · Google Drive needs reconnection (token expired or revoked)"
        report.driveError == DriveOAuthErrorType.CLIENT_USER_MISMATCH ->
            "$baseMessage · Google Drive OAuth client mismatch — reconnect required"
        report.driveError == DriveOAuthErrorType.NETWORK_UNAVAILABLE ->
            "$baseMessage · Google Drive mirror deferred (network unavailable)"
        else -> baseMessage
    }
}

internal fun formatSafMetadata(saf: SafFolderConfig?): String {
    if (saf == null) {
        return "Select a folder via SAF (Local, Syncthing, Nextcloud, or Drive)"
    }
    if (!saf.hasPersistedReadWritePermission) {
        return "Folder access expired · Tap Change folder to re-authorize"
    }
    val sizeBytes = saf.lastArchiveSizeBytes
    if (saf.lastVerifiedEpochMs == null || sizeBytes == null) {
        return "Ready · Encrypted .psmsbak archives rotate automatically"
    }
    val sizeMb = sizeBytes.toDouble() / (1024.0 * 1024.0)
    val formattedSize =
        if (sizeMb >= 0.1) {
            String.format(Locale.US, "%.1f MB", sizeMb)
        } else {
            String.format(Locale.US, "%.1f KB", sizeBytes.toDouble() / 1024.0)
        }
    return "Last verified · $formattedSize (.psmsbak)"
}

internal fun applyRestoreOutcomeState(
    current: BackupSettingsUiState,
    archiveUriString: String?,
    archiveBytes: ByteArray?,
    credential: BackupUnlockCredential,
    outcome: RestoreOutcome,
): Pair<BackupSettingsUiState, Boolean> =
    when (outcome) {
        is RestoreOutcome.Completed ->
            current.copy(
                isRestoring = false,
                pendingRestoreUnlock = null,
                pendingRestoreConfirmation = null,
                lastRestoreSummary = outcome.summary,
                statusMessage =
                    "Restored ${outcome.summary.messagesInserted} messages " +
                        "(${outcome.summary.duplicatesSkipped} duplicates skipped)",
            ) to false

        is RestoreOutcome.ConfirmationRequired ->
            current.copy(
                isRestoring = false,
                pendingRestoreUnlock = null,
                pendingRestoreConfirmation =
                    PendingRestoreConfirmation(
                        archiveUriString = archiveUriString,
                        archiveBytes = archiveBytes,
                        conflictingMessageCount = outcome.conflictingMessageCount,
                        totalArchiveMessages = outcome.totalArchiveMessages,
                        credential = credential,
                    ),
            ) to true

        is RestoreOutcome.RoleRequired ->
            current.copy(
                isRestoring = false,
                pendingRestoreUnlock = null,
                pendingRestoreConfirmation = null,
                statusMessage = outcome.reason,
            ) to false
    }
