package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.SafFolderConfig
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
import java.io.InputStream

enum class RestoreUnlockMode {
    PASSPHRASE,
    RECOVERY_KEY,
}

enum class CredentialVerificationStatus {
    IDLE,
    MATCHED,
    MISMATCHED,
}

enum class ActiveRestoreSource {
    FILE,
    SAF_FOLDER,
    GOOGLE_DRIVE,
}

enum class BackupStatusKind {
    INFO,
    SUCCESS,
    WARNING,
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

    data class XmlStream(
        val openInputStream: () -> InputStream?,
        val displayName: String = "sms-backup.xml",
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
    val openInViewerAfterUnlock: Boolean = false,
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
    val credential: BackupUnlockCredential? = null,
    val restoreSession: PendingStreamingRestoreSession? = null,
    val blobTreeUri: String? = null,
    val viewerErrorMessage: String? = null,
)

sealed interface BackupRetryOperation {
    data object LocalBackup : BackupRetryOperation

    data object DriveSync : BackupRetryOperation

    data object DriveRestorePicker : BackupRetryOperation

    data object Restore : BackupRetryOperation

    data class SafRestore(
        val treeUri: String? = null,
    ) : BackupRetryOperation

    data class SafDeleteArchive(
        val archive: SafArchiveEntry,
        val treeUri: String? = null,
    ) : BackupRetryOperation

    data object DriveRestore : BackupRetryOperation

    data object PlaintextExport : BackupRetryOperation

    data class DriveDeleteArchive(
        val archive: DriveRemoteArchive,
    ) : BackupRetryOperation

    data object DriveDeleteAll : BackupRetryOperation

    data object XmlImport : BackupRetryOperation

    data object RequestDefaultSmsRole : BackupRetryOperation

    data object VerifyLatestBackup : BackupRetryOperation
}

enum class StaleBackupAlertAction {
    CHOOSE_FOLDER,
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
    val backupProgressLabel: String? = null,
    val isRestoring: Boolean = false,
    val restoreProgressLabel: String? = null,
    val activeRestoreSource: ActiveRestoreSource? = null,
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
    val showCredentialVerifyDialog: Boolean = false,
    val credentialVerifyInitialMode: RestoreUnlockMode = RestoreUnlockMode.PASSPHRASE,
    val isVerifyingCredential: Boolean = false,
    val credentialVerifyError: String? = null,
    val credentialVerifyStatus: CredentialVerificationStatus = CredentialVerificationStatus.IDLE,
    val scheduleConfig: BackupScheduleConfig = BackupScheduleConfig(),
    val contentSelection: BackupContentSelection = BackupContentSelection(),
    val preBackupEstimate: BackupPreEstimate? = null,
    val isCalculatingEstimate: Boolean = false,
    val preBackupEstimateError: Boolean = false,
    val showConversationPickerSheet: Boolean = false,
    val isLoadingConversations: Boolean = false,
    val availableConversations: List<BackupConversationSummary> = emptyList(),
    val conversationLoadError: String? = null,
    val conversationSearchQuery: String = "",
    val showCustomDateRangeDialog: Boolean = false,
    val isDeletingDriveBackups: Boolean = false,
    val isDeletingSafBackups: Boolean = false,
    val showDeleteAllDriveDialog: Boolean = false,
    val isImportingXml: Boolean = false,
    val pendingXmlImportPickerLaunch: Boolean = false,
    val xmlImportProgressLabel: String? = null,
    val isExportingPlaintext: Boolean = false,
    val plaintextExportProgressLabel: String? = null,
    val showPlaintextExportDialog: Boolean = false,
    val plaintextExportPreviewCount: Int? = null,
    val isCountingPlaintextExportMatches: Boolean = false,
    val plaintextExportIncludedThreadIds: Set<Long> = emptySet(),
    val showPlaintextConversationPickerSheet: Boolean = false,
    val isLoadingPlaintextConversations: Boolean = false,
    val plaintextAvailableConversations: List<BackupConversationSummary> = emptyList(),
    val plaintextConversationLoadError: String? = null,
    val plaintextConversationSearchQuery: String = "",
    val pendingRestoreUnlock: PendingRestoreUnlock? = null,
    val pendingRestoreConfirmation: PendingRestoreConfirmation? = null,
    val pendingRestorePreview: PendingRestorePreview? = null,
    val archiveViewer: BackupArchiveViewerUiState? = null,
    val lastRestoreSummary: RestoreSummary? = null,
    val lastRestoreOrganizationCounts: RestoredOrganizationCounts? = null,
    val lastRestoreSimRemappingReport: RestoreSimRemappingReport? = null,
    val statusMessage: String? = null,
    val statusKind: BackupStatusKind = BackupStatusKind.INFO,
    val failedOperation: BackupRetryOperation? = null,
)
