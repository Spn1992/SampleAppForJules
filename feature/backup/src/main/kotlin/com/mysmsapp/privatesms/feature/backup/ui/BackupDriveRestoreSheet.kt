package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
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
    )

@Composable
internal fun DriveRestorePickerBottomSheet(
    archives: List<DriveRemoteArchive>,
    isLoading: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onContinueWithArchive: (DriveRemoteArchive) -> Unit,
    onRetry: () -> Unit,
    onRestoreLocalInstead: () -> Unit,
    onDeleteArchive: ((DriveRemoteArchive) -> Unit)? = null,
) {
    var selectedFileId by remember(archives) {
        mutableStateOf(archives.firstOrNull()?.fileId)
    }
    var pendingDeleteArchive by remember { mutableStateOf<DriveRemoteArchive?>(null) }
    val selectedArchive = archives.firstOrNull { it.fileId == selectedFileId } ?: archives.firstOrNull()
    val locale = LocalLocale.current.platformLocale
    val visibleScopeLabel = stringResource(R.string.backup_drive_scope_visible_short)
    val hiddenScopeLabel = stringResource(R.string.backup_drive_scope_hidden_short)

    BackupRestorePickerSheetShell(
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
            ),
        isLoading = isLoading,
        errorMessage = errorMessage,
        isEmpty = archives.isEmpty(),
        canContinue = !isLoading && selectedArchive != null,
        onDismiss = onDismiss,
        onRetry = onRetry,
        onContinue = {
            if (selectedArchive != null) {
                onContinueWithArchive(selectedArchive)
            }
        },
        onSecondaryAction = onRestoreLocalInstead,
    ) {
        archives.forEachIndexed { index, archive ->
            BackupRestoreArchiveRow(
                archiveName = archive.name,
                metadata =
                    formatDriveArchiveMetadata(
                        archive = archive,
                        locale = locale,
                        visibleScopeLabel = visibleScopeLabel,
                        hiddenScopeLabel = hiddenScopeLabel,
                    ),
                isLatest = index == 0,
                selected = archive.fileId == selectedArchive?.fileId,
                rowTestTag = "drive_archive_row_${archive.fileId}",
                onClick = { selectedFileId = archive.fileId },
                trailingContent =
                    if (onDeleteArchive != null) {
                        {
                            IconButton(
                                onClick = { pendingDeleteArchive = archive },
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("drive_archive_delete_btn_${archive.fileId}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = stringResource(R.string.backup_drive_delete_single_cd, archive.name),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    } else {
                        null
                    },
            )
        }
    }

    val archiveToDelete = pendingDeleteArchive
    if (archiveToDelete != null && onDeleteArchive != null) {
        PrivateSmsAlertDialog(
            modifier = Modifier.testTag("drive_delete_single_confirm_dialog"),
            onDismissRequest = { pendingDeleteArchive = null },
            title = stringResource(R.string.backup_drive_delete_single_title),
            text = {
                Text(stringResource(R.string.backup_drive_delete_single_body, archiveToDelete.name))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteArchive = null
                        onDeleteArchive(archiveToDelete)
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("drive_delete_single_confirm_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.backup_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteArchive = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.backup_cancel))
                }
            },
        )
    }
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
