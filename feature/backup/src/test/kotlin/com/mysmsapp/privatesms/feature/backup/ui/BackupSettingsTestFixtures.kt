package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.DriveTokenHealthState
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.feature.backup.drive.DriveBannerAlert

internal object BackupSettingsTestFixtures {
    fun previewMockupState(
        driveBannerAlert: DriveBannerAlert? =
            DriveBannerAlert(
                healthState = DriveTokenHealthState.EXPIRING_SOON,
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
            printableRecoveryKey = "K7M9-P4Q2-W8X3-R5T6-N2J8-H4V7-C9B3-L6D4", // gitleaks:allow
            pendingRestoreUnlock = pendingRestoreUnlock,
        )
}
