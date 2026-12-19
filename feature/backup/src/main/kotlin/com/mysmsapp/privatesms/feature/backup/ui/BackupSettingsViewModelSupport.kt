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

internal fun mergeHydratedBackupSettingsUiState(
    current: BackupSettingsUiState,
    hydrated: BackupSettingsUiState,
): BackupSettingsUiState =
    current.copy(
        safFolder = hydrated.safFolder,
        lastVerifiedLabel = hydrated.lastVerifiedLabel,
        isDriveSupportedInFlavor = hydrated.isDriveSupportedInFlavor,
        driveStatus = hydrated.driveStatus,
        driveBannerAlert = hydrated.driveBannerAlert,
        scheduleConfig = hydrated.scheduleConfig,
        contentSelection = hydrated.contentSelection,
    )

internal data class BackupExecutionOutcomeStatus(
    val message: String,
    val failedOperation: BackupRetryOperation? = null,
)

internal fun formatBackupExecutionOutcome(report: BackupExecutionReport): BackupExecutionOutcomeStatus {
    val msgLabel = if (report.messageCount == 1) "1 message" else "${report.messageCount} messages"
    val baseMessage = "Encrypted backup verified ($msgLabel)"
    return when {
        report.driveMirrored ->
            BackupExecutionOutcomeStatus("$baseMessage · Synced to Google Drive")
        report.driveError == DriveOAuthErrorType.INVALID_GRANT ->
            BackupExecutionOutcomeStatus(
                "$baseMessage · Google Drive needs reconnection (sign-in expired or revoked)",
                BackupRetryOperation.DriveSync,
            )
        report.driveError == DriveOAuthErrorType.CLIENT_USER_MISMATCH ->
            BackupExecutionOutcomeStatus(
                "$baseMessage · Google Drive connection mismatch — reconnect required",
                BackupRetryOperation.DriveSync,
            )
        report.driveError == DriveOAuthErrorType.INSUFFICIENT_SCOPE ->
            BackupExecutionOutcomeStatus(
                "$baseMessage · Google Drive needs reconnection (missing folder permissions)",
                BackupRetryOperation.DriveSync,
            )
        report.driveError == DriveOAuthErrorType.NETWORK_UNAVAILABLE ->
            BackupExecutionOutcomeStatus(
                "$baseMessage · Google Drive sync deferred (network unavailable)",
                BackupRetryOperation.LocalBackup,
            )
        report.driveError == DriveOAuthErrorType.NONE && report.driveErrorDiagnosticCode != null ->
            BackupExecutionOutcomeStatus(
                "$baseMessage · ${DriveOAuthTokenTracker.formatNonAuthDriveRejectionMessage(report.driveErrorDiagnosticCode)}",
                BackupRetryOperation.LocalBackup,
            )
        else -> BackupExecutionOutcomeStatus(baseMessage)
    }
}

internal fun formatSafMetadata(
    saf: SafFolderConfig?,
    locale: Locale = Locale.getDefault(),
): String {
    if (saf == null) {
        return "Choose a backup folder on this device or synced storage (Syncthing, Nextcloud, or Drive)"
    }
    if (!saf.hasPersistedReadWritePermission) {
        return "Folder access expired · Tap Change folder to re-authorize"
    }
    val sizeBytes = saf.lastArchiveSizeBytes
    if (saf.lastVerifiedEpochMs == null || sizeBytes == null) {
        return "Ready · Encrypted backups rotate automatically"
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

private val TECHNICAL_ERROR_TOKENS =
    listOf(
        "exception",
        "java.",
        "kotlin.",
        "android.",
        "javax.",
        "okhttp",
        "sqlite",
        "keystore",
        "aead",
        "cipher",
        "stacktrace",
        "http 4",
        "http 5",
        "invalid_grant",
        "invalid_client",
        "oauth",
        "pkce",
    )

internal fun sanitizeBackupErrorMessage(
    raw: String?,
    fallback: String,
): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return fallback
    val lower = trimmed.lowercase(Locale.ROOT)
    val containsTechnicalJargon = TECHNICAL_ERROR_TOKENS.any { token -> lower.contains(token) }
    return if (containsTechnicalJargon) fallback else trimmed
}
