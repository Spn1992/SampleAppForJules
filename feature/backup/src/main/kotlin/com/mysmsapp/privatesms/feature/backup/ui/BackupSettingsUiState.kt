package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.RestoreSimRemappingReport
import com.mysmsapp.privatesms.feature.backup.RestoredOrganizationCounts
import com.mysmsapp.privatesms.feature.backup.drive.DriveBannerAlert
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.restore.PendingStreamingRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunHistoryEntry

enum class RestoreUnlockMode {
    PASSPHRASE,
    RECOVERY_KEY,
}

enum class BackupStatusKind {
    INFO,
    SUCCESS,
    CONTENT_UPDATED,
    ERROR,
}

sealed interface RestoreArchiveSource {
    data class DocumentUri(
        val uriString: String,
    ) : RestoreArchiveSource

    data class InMemoryBytes(
        val bytes: ByteArray,
    ) : RestoreArchiveSource

    data class DriveFile(
        val fileId: String,
        val scopeMode: DriveSyncScopeMode,
        val displayName: String,
        val sizeBytes: Long? = null,
    ) : RestoreArchiveSource
}

data class PendingRestoreUnlock(
    val archiveUriString: String? = null,
    val archiveBytes: ByteArray? = null,
    val driveFileId: String? = null,
    val driveScopeMode: DriveSyncScopeMode? = null,
    val displayName: String = "archive.psmsbak",
    val archiveSizeBytes: Long? = null,
    val errorMessage: String? = null,
    val blobTreeUri: String? = null,
)

data class PendingRestoreConfirmation(
    val archiveSource: RestoreArchiveSource,
    val verifiedPayloadSha256: String,
    val conflictingMessageCount: Int,
    val totalArchiveMessages: Int,
    val credential: BackupUnlockCredential,
    val restoreSession: PendingStreamingRestoreSession? = null,
    val blobTreeUri: String? = null,
) {
    val archiveUriString: String?
        get() = (archiveSource as? RestoreArchiveSource.DocumentUri)?.uriString

    val archiveBytes: ByteArray?
        get() = (archiveSource as? RestoreArchiveSource.InMemoryBytes)?.bytes
}

data class PendingRestorePreview(
    val archiveSource: RestoreArchiveSource,
    val displayName: String,
    val verifiedPayloadSha256: String,
    val preview: RestoreArchivePreview,
    val selection: RestoreContentSelection = preview.defaultSelection(),
    val overwriteExistingConflicts: Boolean = false,
    val credential: BackupUnlockCredential,
    val restoreSession: PendingStreamingRestoreSession? = null,
    val blobTreeUri: String? = null,
)

sealed interface BackupRetryOperation {
    data object LocalBackup : BackupRetryOperation

    data object DriveSync : BackupRetryOperation

    data object DriveRestorePicker : BackupRetryOperation

    data object Restore : BackupRetryOperation

    data class SafRestore(
        val treeUri: String? = null,
    ) : BackupRetryOperation

    data object DriveRestore : BackupRetryOperation

    data object PlaintextExport : BackupRetryOperation

    data class DriveDeleteArchive(
        val archive: DriveRemoteArchive,
    ) : BackupRetryOperation

    data object DriveDeleteAll : BackupRetryOperation

    data object XmlImport : BackupRetryOperation

    data object VerifyLatestBackup : BackupRetryOperation
}

enum class StaleBackupAlertAction {
    REAUTHORIZE_FOLDER,
    BACKUP_NOW,
}

data class StaleBackupAlert(
    val title: String,
    val message: String,
    val action: StaleBackupAlertAction,
    val isCritical: Boolean = false,
)

data class BackupSettingsUiState(
    val safFolder: SafFolderConfig? = null,
    val lastVerifiedLabel: String = "No verified backup yet · Choose a backup folder",
    val isBackingUp: Boolean = false,
    val isVerifyingBackup: Boolean = false,
    val isRestoring: Boolean = false,
    val recentBackupRuns: List<BackupRunHistoryEntry> = emptyList(),
    val staleBackupAlert: StaleBackupAlert? = null,
    val isAuthorizingDrive: Boolean = false,
    val isDriveSupportedInFlavor: Boolean = true,
    val driveStatus: DriveSyncStatus = DriveSyncStatus(),
    val driveBannerAlert: DriveBannerAlert? = null,
    val pendingDriveOAuthUrl: String? = null,
    val credentialRecoveryNotice: String? = null,
    val showAppDataKeystoreWarningDialog: Boolean = false,
    val showDriveRestorePickerSheet: Boolean = false,
    val isLoadingDriveArchives: Boolean = false,
    val driveRemoteArchives: List<DriveRemoteArchive> = emptyList(),
    val driveArchivePickerError: String? = null,
    val showSafRestorePickerSheet: Boolean = false,
    val isLoadingSafArchives: Boolean = false,
    val safRestorePickerTreeUri: String? = null,
    val safLocalArchives: List<SafArchiveEntry> = emptyList(),
    val safArchivePickerError: String? = null,
    val showScheduleDialog: Boolean = false,
    val showRetentionDialog: Boolean = false,
    val showRecoveryKeyDialog: Boolean = false,
    val showPassphraseDialog: Boolean = false,
    val passphraseError: String? = null,
    val printableRecoveryKey: String = "",
    val scheduleConfig: BackupScheduleConfig = BackupScheduleConfig(),
    val contentSelection: BackupContentSelection = BackupContentSelection(),
    val preBackupEstimate: BackupPreEstimate? = null,
    val isCalculatingEstimate: Boolean = false,
    val preBackupEstimateError: Boolean = false,
    val showConversationPickerSheet: Boolean = false,
    val isLoadingConversations: Boolean = false,
    val availableConversations: List<BackupConversationSummary> = emptyList(),
    val conversationSearchQuery: String = "",
    val showCustomDateRangeDialog: Boolean = false,
    val isDeletingDriveBackups: Boolean = false,
    val showDeleteAllDriveDialog: Boolean = false,
    val isImportingXml: Boolean = false,
    val xmlImportProgressLabel: String? = null,
    val isExportingPlaintext: Boolean = false,
    val plaintextExportProgressLabel: String? = null,
    val showPlaintextExportDialog: Boolean = false,
    val pendingRestoreUnlock: PendingRestoreUnlock? = null,
    val pendingRestoreConfirmation: PendingRestoreConfirmation? = null,
    val pendingRestorePreview: PendingRestorePreview? = null,
    val lastRestoreSummary: RestoreSummary? = null,
    val lastRestoreOrganizationCounts: RestoredOrganizationCounts? = null,
    val lastRestoreSimRemappingReport: RestoreSimRemappingReport? = null,
    val statusMessage: String? = null,
    val statusKind: BackupStatusKind = BackupStatusKind.INFO,
    val failedOperation: BackupRetryOperation? = null,
) {
    companion object {
        fun previewMockupState(
            driveBannerAlert: DriveBannerAlert? =
                DriveBannerAlert(
                    healthState = com.mysmsapp.privatesms.core.model.DriveTokenHealthState.EXPIRING_SOON,
                    message = "Google Drive sign-in expires in 2 days. Reconnect soon to keep cloud sync active.",
                    remainingDays = 2,
                ),
            showAppDataKeystoreWarningDialog: Boolean = false,
            pendingRestoreUnlock: PendingRestoreUnlock? = null,
            credentialRecoveryNotice: String? = null,
        ): BackupSettingsUiState =
            BackupSettingsUiState(
                safFolder =
                    SafFolderConfig(
                        treeUri = "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups",
                        displayPath = "Documents/SMSBackups",
                        providerType = SafProviderType.SYNCTHING,
                        hasPersistedReadWritePermission = true,
                        lastVerifiedEpochMs = 1_764_928_800_000L,
                        lastArchiveSizeBytes = 15_518_924L,
                        lastArchiveFileName = "sms-backup-20261205-020000.psmsbak",
                    ),
                lastVerifiedLabel = "Last verified today, 02:00 AM · 14.8 MB (.psmsbak)",
                isDriveSupportedInFlavor = true,
                driveStatus =
                    DriveSyncStatus(
                        enabled = true,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    ),
                driveBannerAlert = driveBannerAlert,
                credentialRecoveryNotice = credentialRecoveryNotice,
                showAppDataKeystoreWarningDialog = showAppDataKeystoreWarningDialog,
                scheduleConfig = BackupScheduleConfig(keepLastN = 10),
                printableRecoveryKey = "K7M9-P4Q2-W8X3-R5T6-N2J8-H4V7-C9B3-L6D4",
                pendingRestoreUnlock = pendingRestoreUnlock,
            )
    }
}
