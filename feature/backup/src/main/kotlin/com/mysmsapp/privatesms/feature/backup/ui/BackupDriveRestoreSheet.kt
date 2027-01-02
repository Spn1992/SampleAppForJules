package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import java.time.ZoneId
import java.util.Locale

private val DRIVE_RESTORE_PICKER_TAGS =
    BackupRestorePickerTags(
        modalTag = "drive_restore_picker_modal",
        loadingTag = "drive_restore_loading",
        errorBoxTag = "drive_restore_error_box",
        retryBtnTag = "drive_restore_retry_btn",
        emptyBoxTag = "drive_restore_empty_box",
        refreshEmptyBtnTag = "drive_restore_refresh_empty_btn",
        archiveListTag = "drive_restore_archive_list",
        continueBtnTag = "drive_restore_continue_btn",
        secondaryActionBtnTag = "drive_restore_local_instead_btn",
        archiveRowTagPrefix = "drive_archive_row_",
        archiveOverflowBtnTagPrefix = "drive_archive_overflow_btn_",
        archiveDeleteBtnTagPrefix = "drive_archive_delete_btn_",
        archiveViewMenuItemTagPrefix = "drive_archive_view_btn_",
        deleteConfirmDialogTag = "drive_delete_single_confirm_dialog",
        deleteConfirmBtnTag = "drive_delete_single_confirm_btn",
        viewBackupBtnTag = "drive_restore_view_backup_btn",
    )

@Composable
@Suppress("LongParameterList")
internal fun DriveRestorePickerBottomSheet(
    archives: List<DriveRemoteArchive>,
    isLoading: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onContinueWithArchive: (DriveRemoteArchive) -> Unit,
    onRetry: () -> Unit,
    onRestoreLocalInstead: () -> Unit,
    onDeleteArchive: ((DriveRemoteArchive) -> Unit)? = null,
    onViewArchive: ((DriveRemoteArchive) -> Unit)? = null,
) {
    val locale = LocalLocale.current.platformLocale
    val visibleScopeLabel = stringResource(R.string.backup_drive_scope_visible_short)
    val hiddenScopeLabel = stringResource(R.string.backup_drive_scope_hidden_short)

    BackupRestorePickerBottomSheet(
        tags = DRIVE_RESTORE_PICKER_TAGS,
        copy =
            BackupRestorePickerCopy(
                title = stringResource(R.string.backup_restore_from_drive),
                subtitle = stringResource(R.string.backup_drive_restore_subtitle),
                loadingContentDescription = stringResource(R.string.backup_drive_restore_loading_cd),
                loadingLabel = stringResource(R.string.backup_drive_restore_loading),
                emptyMessage = stringResource(R.string.backup_drive_restore_empty),
                emptyIcon = Icons.Outlined.CloudOff,
                continueLabel = stringResource(R.string.backup_restore_picker_continue),
                refreshLabel = stringResource(R.string.backup_restore_picker_refresh),
                secondaryActionLabel = stringResource(R.string.backup_drive_restore_local_instead),
                deleteButtonContentDescriptionRes = R.string.backup_drive_delete_single_cd,
                deleteDialogTitle = stringResource(R.string.backup_drive_delete_single_title),
                deleteDialogBodyRes = R.string.backup_drive_delete_single_body,
                viewBackupLabel = stringResource(R.string.backup_view_backup_btn),
            ),
        archives = archives,
        archiveKey = { it.fileId },
        archiveName = { it.name },
        formatMetadata = { archive ->
            formatDriveArchiveMetadata(
                archive = archive,
                locale = locale,
                visibleScopeLabel = visibleScopeLabel,
                hiddenScopeLabel = hiddenScopeLabel,
            )
        },
        isLoading = isLoading,
        errorMessage = errorMessage,
        onDismiss = onDismiss,
        onContinueWithArchive = onContinueWithArchive,
        onRetry = onRetry,
        onSecondaryAction = onRestoreLocalInstead,
        onDeleteArchive = onDeleteArchive,
        onViewArchive = onViewArchive,
    )
}

internal fun formatDriveArchiveMetadata(
    archive: DriveRemoteArchive,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    visibleScopeLabel: String = "Visible folder",
    hiddenScopeLabel: String = "Hidden app storage",
): String {
    val parts = mutableListOf<String>()
    archive.createdTimeEpochMs?.let { epochMs ->
        parts.add(formatBackupArchiveTimestamp(epochMs, zoneId = zoneId, locale = locale))
    }
    archive.sizeBytes?.let { bytes ->
        parts.add(formatBackupArchiveSize(bytes, locale = locale))
    }
    val scopeLabel =
        when (archive.scopeMode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> visibleScopeLabel
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> hiddenScopeLabel
        }
    parts.add(scopeLabel)
    return parts.joinToString(" · ")
}
