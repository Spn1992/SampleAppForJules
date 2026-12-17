package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupExecutionReport
import kotlinx.coroutines.CoroutineDispatcher
import java.util.Locale

data class BackupSettingsViewModelOptions(
    val onScheduleUpdated: (BackupScheduleConfig) -> Unit = {},
    val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    val isDriveSupportedOverride: Boolean? = null,
    val ioDispatcher: CoroutineDispatcher? = null,
)

internal fun buildInitialBackupSettingsUiState(
    configRepository: BackupConfigRepository,
    nowEpochMs: Long,
    driveSupported: Boolean,
): BackupSettingsUiState {
    val saf = configRepository.getSafFolderConfig()
    val drive = configRepository.getDriveSyncStatus()
    return BackupSettingsUiState(
        safFolder = saf,
        lastVerifiedLabel = formatSafMetadata(saf),
        isDriveSupportedInFlavor = driveSupported,
        driveStatus = if (driveSupported) drive else drive.copy(enabled = false),
        driveBannerAlert = if (driveSupported) DriveOAuthTokenTracker.evaluateAlert(drive, nowEpochMs) else null,
        printableRecoveryKey = "",
        scheduleConfig = configRepository.getScheduleConfig(),
        contentSelection = configRepository.getContentSelection(),
    )
}

internal fun refreshBackupSettingsUiState(
    current: BackupSettingsUiState,
    configRepository: BackupConfigRepository,
    nowEpochMs: Long,
): BackupSettingsUiState {
    val saf = configRepository.getSafFolderConfig()
    val drive = configRepository.getDriveSyncStatus()
    return current.copy(
        safFolder = saf,
        lastVerifiedLabel = formatSafMetadata(saf),
        driveStatus = if (current.isDriveSupportedInFlavor) drive else drive.copy(enabled = false),
        driveBannerAlert =
            if (current.isDriveSupportedInFlavor) {
                DriveOAuthTokenTracker.evaluateAlert(drive, nowEpochMs)
            } else {
                null
            },
        scheduleConfig = configRepository.getScheduleConfig(),
        contentSelection = configRepository.getContentSelection(),
    )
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
        report.driveError == DriveOAuthErrorType.INSUFFICIENT_SCOPE ->
            "$baseMessage · Google Drive needs reconnection (missing scope permissions)"
        report.driveError == DriveOAuthErrorType.NETWORK_UNAVAILABLE ->
            "$baseMessage · Google Drive mirror deferred (network unavailable)"
        else -> baseMessage
    }
}

internal fun formatSafMetadata(
    saf: SafFolderConfig?,
    locale: Locale = Locale.getDefault(),
): String {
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
            String.format(locale, "%.1f MB", sizeMb)
        } else {
            String.format(locale, "%.1f KB", sizeBytes.toDouble() / 1024.0)
        }
    return "Last verified · $formattedSize (.psmsbak)"
}
