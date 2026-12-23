package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveVerificationResult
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
    val estimateDebounceMs: Long = DEFAULT_ESTIMATE_DEBOUNCE_MS,
    val appName: String? = null,
) {
    companion object {
        const val DEFAULT_ESTIMATE_DEBOUNCE_MS: Long = 250L
    }
}

internal fun resolveConfiguredAppName(context: Context): String? =
    runCatching {
        context.applicationInfo.loadLabel(context.packageManager).toString()
    }.getOrNull()
        ?.trim()
        ?.takeIf { it.isNotBlank() && it != context.packageName }

internal fun resolveRoleRequiredMessage(
    @StringRes resId: Int,
    fallback: String,
    resources: Resources?,
    appName: String?,
): String {
    val cleanedAppName = appName?.trim()?.takeIf { it.isNotBlank() }
    if (resources != null) {
        val effectiveAppName =
            cleanedAppName
                ?: resources.getString(R.string.backup_default_app_fallback_name)
        return resources.getString(resId, effectiveAppName)
    }
    return if (cleanedAppName != null) {
        fallback.replace("this app", cleanedAppName)
    } else {
        fallback
    }
}

internal fun buildInitialBackupSettingsUiState(
    configRepository: BackupConfigRepository,
    nowEpochMs: Long,
    driveSupported: Boolean,
    resources: Resources? = null,
): BackupSettingsUiState {
    val saf = configRepository.getSafFolderConfig()
    val drive = configRepository.getDriveSyncStatus()
    val schedule = configRepository.getScheduleConfig()
    val recentRuns = configRepository.getBackupRunHistory()
    return BackupSettingsUiState(
        safFolder = saf,
        lastVerifiedLabel = formatSafMetadata(saf, resources = resources),
        isDriveSupportedInFlavor = driveSupported,
        driveStatus = if (driveSupported) drive else drive.copy(enabled = false),
        driveBannerAlert = if (driveSupported) DriveOAuthTokenTracker.evaluateAlert(drive, nowEpochMs, resources) else null,
        printableRecoveryKey = "",
        scheduleConfig = schedule,
        contentSelection = configRepository.getContentSelection(),
        recentBackupRuns = recentRuns,
        staleBackupAlert = evaluateStaleBackupAlert(saf, schedule, recentRuns, nowEpochMs, resources),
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
        recentBackupRuns = hydrated.recentBackupRuns,
        staleBackupAlert = hydrated.staleBackupAlert,
    )

internal fun formatVerifyLatestBackupSuccess(
    result: SafArchiveVerificationResult,
    locale: Locale = Locale.getDefault(),
    resources: Resources? = null,
): String {
    val sizeBytes = result.verifiedEntry.sizeBytes
    val sizeMb = sizeBytes.toDouble() / (1024.0 * 1024.0)
    val formattedSize =
        if (sizeMb >= 0.1) {
            String.format(locale, "%.1f MB", sizeMb)
        } else {
            String.format(locale, "%.1f KB", sizeBytes.toDouble() / 1024.0)
        }
    return resources?.getString(R.string.backup_verify_latest_success, formattedSize)
        ?: "Latest backup verified · $formattedSize (.psmsbak)"
}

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
    if (report.driveMirrored) {
        return BackupExecutionOutcomeStatus(
            message =
                resources?.getString(R.string.backup_outcome_synced_drive, baseMessage)
                    ?: "$baseMessage · Synced to Google Drive",
            statusKind = BackupStatusKind.SUCCESS,
        )
    }
    return formatDriveBackupErrorOutcome(report, baseMessage, resources)
        ?: BackupExecutionOutcomeStatus(message = baseMessage, statusKind = BackupStatusKind.SUCCESS)
}

private fun formatDriveBackupErrorOutcome(
    report: BackupExecutionReport,
    baseMessage: String,
    resources: Resources?,
): BackupExecutionOutcomeStatus? =
    when (report.driveError) {
        DriveOAuthErrorType.INVALID_GRANT ->
            BackupExecutionOutcomeStatus(
                message =
                    resources?.getString(R.string.backup_outcome_drive_invalid_grant, baseMessage)
                        ?: "$baseMessage · Google Drive needs reconnection (sign-in expired or revoked)",
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.DriveSync,
            )
        DriveOAuthErrorType.CLIENT_USER_MISMATCH ->
            BackupExecutionOutcomeStatus(
                message =
                    resources?.getString(R.string.backup_outcome_drive_mismatch, baseMessage)
                        ?: "$baseMessage · Google Drive connection mismatch — reconnect required",
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.DriveSync,
            )
        DriveOAuthErrorType.INSUFFICIENT_SCOPE ->
            BackupExecutionOutcomeStatus(
                message =
                    resources?.getString(R.string.backup_outcome_drive_insufficient_scope, baseMessage)
                        ?: "$baseMessage · Google Drive needs reconnection (missing folder permissions)",
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.DriveSync,
            )
        DriveOAuthErrorType.NETWORK_UNAVAILABLE ->
            BackupExecutionOutcomeStatus(
                message =
                    resources?.getString(R.string.backup_outcome_drive_network_deferred, baseMessage)
                        ?: "$baseMessage · Google Drive sync deferred (network unavailable)",
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.LocalBackup,
            )
        DriveOAuthErrorType.NONE ->
            report.driveErrorDiagnosticCode?.let { diagnosticCode ->
                val rejection = DriveOAuthTokenTracker.formatNonAuthDriveRejectionMessage(diagnosticCode, resources)
                BackupExecutionOutcomeStatus(
                    message =
                        resources?.getString(R.string.backup_outcome_drive_rejection, baseMessage, rejection)
                            ?: "$baseMessage · $rejection",
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.LocalBackup,
                )
            }
    }

internal fun formatSafMetadata(
    saf: SafFolderConfig?,
    locale: Locale = Locale.getDefault(),
    resources: Resources? = null,
): String {
    if (saf == null) {
        return resources?.getString(R.string.backup_saf_metadata_choose_folder)
            ?: "Choose a backup folder on this device or synced storage (Syncthing, Nextcloud, or Drive)"
    }
    if (!saf.hasPersistedReadWritePermission) {
        return resources?.getString(R.string.backup_saf_metadata_access_expired)
            ?: "Folder access expired · Tap Change folder to re-authorize"
    }
    val sizeBytes = saf.lastArchiveSizeBytes
    if (saf.lastVerifiedEpochMs == null || sizeBytes == null) {
        return resources?.getString(R.string.backup_saf_metadata_ready)
            ?: "Ready · Encrypted backups rotate automatically"
    }
    val sizeMb = sizeBytes.toDouble() / (1024.0 * 1024.0)
    val formattedSize =
        if (sizeMb >= 0.1) {
            String.format(locale, "%.1f MB", sizeMb)
        } else {
            String.format(locale, "%.1f KB", sizeBytes.toDouble() / 1024.0)
        }
    return resources?.getString(R.string.backup_saf_metadata_last_verified, formattedSize)
        ?: "Last verified · $formattedSize (.psmsbak)"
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
