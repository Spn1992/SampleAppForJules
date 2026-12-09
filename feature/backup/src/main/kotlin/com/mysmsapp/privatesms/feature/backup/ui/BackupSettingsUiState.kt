package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.feature.backup.drive.DriveBannerAlert

data class PendingRestoreConfirmation(
    val archiveBytes: ByteArray,
    val conflictingMessageCount: Int,
    val totalArchiveMessages: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PendingRestoreConfirmation) return false
        return archiveBytes.contentEquals(other.archiveBytes) &&
            conflictingMessageCount == other.conflictingMessageCount &&
            totalArchiveMessages == other.totalArchiveMessages
    }

    override fun hashCode(): Int {
        var result = archiveBytes.contentHashCode()
        result = 31 * result + conflictingMessageCount
        result = 31 * result + totalArchiveMessages
        return result
    }
}

sealed interface PendingUnlockAction {
    val archiveBytes: ByteArray

    data class Restore(override val archiveBytes: ByteArray) : PendingUnlockAction {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Restore && archiveBytes.contentEquals(other.archiveBytes))
        override fun hashCode(): Int = archiveBytes.contentHashCode()
    }

    data class VerifyArchive(override val archiveBytes: ByteArray) : PendingUnlockAction {
        override fun equals(other: Any?): Boolean =
            this === other || (other is VerifyArchive && archiveBytes.contentEquals(other.archiveBytes))
        override fun hashCode(): Int = archiveBytes.contentHashCode()
    }
}

data class BackupSettingsUiState(
    val safFolder: SafFolderConfig? = null,
    val isEncryptionConfigured: Boolean = false,
    val lastVerifiedLabel: String = "No verified backup yet · Select a SAF folder",
    val isBackingUp: Boolean = false,
    val isDriveSupportedInFlavor: Boolean = true,
    val driveStatus: DriveSyncStatus = DriveSyncStatus(),
    val driveBannerAlert: DriveBannerAlert? = null,
    val showAppDataKeystoreWarningDialog: Boolean = false,
    val showScheduleDialog: Boolean = false,
    val showRetentionDialog: Boolean = false,
    val showRecoveryKeyDialog: Boolean = false,
    val showPassphraseSetupDialog: Boolean = false,
    val printableRecoveryKey: String = "",
    val scheduleConfig: BackupScheduleConfig = BackupScheduleConfig(),
    val pendingUnlockAction: PendingUnlockAction? = null,
    val pendingRestoreConfirmation: PendingRestoreConfirmation? = null,
    val lastRestoreSummary: RestoreSummary? = null,
    val statusMessage: String? = null,
) {
    companion object {
        fun previewMockupState(
            driveBannerAlert: DriveBannerAlert? = DriveBannerAlert(
                healthState = com.mysmsapp.privatesms.core.model.DriveTokenHealthState.EXPIRING_SOON,
                message = "Drive OAuth token expires in 2 days (Testing mode)",
            ),
            showAppDataKeystoreWarningDialog: Boolean = false,
        ): BackupSettingsUiState {
            return BackupSettingsUiState(
                safFolder = SafFolderConfig(
                    treeUri = "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups",
                    displayPath = "Documents/SMSBackups",
                    providerType = SafProviderType.SYNCTHING,
                    hasPersistedReadWritePermission = true,
                    lastVerifiedEpochMs = 1_764_928_800_000L,
                    lastArchiveSizeBytes = 15_518_924L,
                    lastArchiveFileName = "sms-backup-20261205-020000.psmsbak",
                ),
                isEncryptionConfigured = true,
                lastVerifiedLabel = "Last verified today, 02:00 AM · 14.8 MB (.psmsbak)",
                isDriveSupportedInFlavor = true,
                driveStatus = DriveSyncStatus(
                    enabled = true,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                ),
                driveBannerAlert = driveBannerAlert,
                showAppDataKeystoreWarningDialog = showAppDataKeystoreWarningDialog,
                scheduleConfig = BackupScheduleConfig(keepLastN = 10),
                printableRecoveryKey = "",
            )
        }
    }
}
