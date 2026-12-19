package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupExecutionReport
import kotlinx.coroutines.CoroutineDispatcher
import java.text.ChoiceFormat
import java.util.Locale

data class BackupSettingsViewModelOptions(
    val onScheduleUpdated: (BackupScheduleConfig) -> Unit = {},
    val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    val isDriveSupportedOverride: Boolean? = null,
    val ioDispatcher: CoroutineDispatcher? = null,
    val requireRestorePreview: Boolean = false,
)

internal fun buildInitialBackupSettingsUiState(
    configRepository: BackupConfigRepository,
    nowEpochMs: Long,
    driveSupported: Boolean,
    resources: Resources? = null,
): BackupSettingsUiState {
    val saf = configRepository.getSafFolderConfig()
    val drive = configRepository.getDriveSyncStatus()
    return BackupSettingsUiState(
        safFolder = saf,
        lastVerifiedLabel = formatSafMetadata(saf),
        isDriveSupportedInFlavor = driveSupported,
        driveStatus = if (driveSupported) drive else drive.copy(enabled = false),
        driveBannerAlert = if (driveSupported) DriveOAuthTokenTracker.evaluateAlert(drive, nowEpochMs, resources) else null,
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
    val statusKind: BackupStatusKind = BackupStatusKind.SUCCESS,
    val failedOperation: BackupRetryOperation? = null,
)

private val BACKUP_VERIFIED_COUNT_FALLBACK_FORMAT =
    ChoiceFormat(
        "0#Encrypted backup verified (%d messages)|" +
            "1#Encrypted backup verified (%d message)|" +
            "1<Encrypted backup verified (%d messages)",
    )

internal fun formatBackupExecutionOutcome(
    report: BackupExecutionReport,
    resources: Resources? = null,
): BackupExecutionOutcomeStatus {
    val baseMessage =
        resources?.getQuantityString(
            R.plurals.backup_verified_message_count,
            report.messageCount,
            report.messageCount,
        ) ?: String.format(
            Locale.ROOT,
            BACKUP_VERIFIED_COUNT_FALLBACK_FORMAT.format(report.messageCount.toDouble()),
            report.messageCount,
        )
    return when {
        report.driveMirrored ->
            BackupExecutionOutcomeStatus(
                message = "$baseMessage · Synced to Google Drive",
                statusKind = BackupStatusKind.SUCCESS,
            )
        report.driveError == DriveOAuthErrorType.INVALID_GRANT ->
            BackupExecutionOutcomeStatus(
                message = "$baseMessage · Google Drive needs reconnection (sign-in expired or revoked)",
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.DriveSync,
            )
        report.driveError == DriveOAuthErrorType.CLIENT_USER_MISMATCH ->
            BackupExecutionOutcomeStatus(
                message = "$baseMessage · Google Drive connection mismatch — reconnect required",
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.DriveSync,
            )
        report.driveError == DriveOAuthErrorType.INSUFFICIENT_SCOPE ->
            BackupExecutionOutcomeStatus(
                message = "$baseMessage · Google Drive needs reconnection (missing folder permissions)",
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.DriveSync,
            )
        report.driveError == DriveOAuthErrorType.NETWORK_UNAVAILABLE ->
            BackupExecutionOutcomeStatus(
                message = "$baseMessage · Google Drive sync deferred (network unavailable)",
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.LocalBackup,
            )
        report.driveError == DriveOAuthErrorType.NONE && report.driveErrorDiagnosticCode != null ->
            BackupExecutionOutcomeStatus(
                message = "$baseMessage · ${DriveOAuthTokenTracker.formatNonAuthDriveRejectionMessage(report.driveErrorDiagnosticCode)}",
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.LocalBackup,
            )
        else ->
            BackupExecutionOutcomeStatus(
                message = baseMessage,
                statusKind = BackupStatusKind.SUCCESS,
            )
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
        "documentsprovider",
        "documentscontract",
        "documentfile",
        "contentresolver",
        "tree root",
        "tree uri",
        "treeuri",
        "inputstream",
        "outputstream",
        "input stream",
        "output stream",
        "stream",
        "sidecar blob",
        "blobs/",
    )

private val TECHNICAL_ERROR_PATTERNS =
    listOf(
        Regex("\\bsaf\\b"),
    )

internal fun sanitizeBackupErrorMessage(
    raw: String?,
    fallback: String,
): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return fallback
    val lower = trimmed.lowercase(Locale.ROOT)
    val containsTechnicalJargon =
        TECHNICAL_ERROR_TOKENS.any { token -> lower.contains(token) } ||
            TECHNICAL_ERROR_PATTERNS.any { pattern -> pattern.containsMatchIn(lower) }
    return if (containsTechnicalJargon) fallback else trimmed
}
