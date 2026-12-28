package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import java.time.ZoneId
import java.util.Locale

private val SAF_RESTORE_PICKER_TAGS =
    BackupRestorePickerTags(
        modalTag = "saf_restore_picker_modal",
        loadingTag = "saf_restore_loading",
        errorBoxTag = "saf_restore_error_box",
        retryBtnTag = "saf_restore_retry_btn",
        emptyBoxTag = "saf_restore_empty_box",
        refreshEmptyBtnTag = "saf_restore_refresh_empty_btn",
        archiveListTag = "saf_restore_archive_list",
        continueBtnTag = "saf_restore_continue_btn",
        secondaryActionBtnTag = "saf_restore_choose_other_folder_btn",
        viewBackupBtnTag = "saf_restore_view_backup_btn",
    )

@Composable
@Suppress("LongParameterList")
internal fun SafRestorePickerBottomSheet(
    archives: List<SafArchiveEntry>,
    isLoading: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onContinueWithArchive: (SafArchiveEntry) -> Unit,
    onRetry: () -> Unit,
    onChooseAnotherFolder: () -> Unit,
    onDeleteArchive: ((SafArchiveEntry) -> Unit)? = null,
    onViewArchive: ((SafArchiveEntry) -> Unit)? = null,
) {
    var selectedUriString by remember(archives) {
        mutableStateOf(archives.firstOrNull()?.uriString)
    }
    var pendingDeleteArchive by remember { mutableStateOf<SafArchiveEntry?>(null) }
    val selectedArchive = archives.firstOrNull { it.uriString == selectedUriString } ?: archives.firstOrNull()
    val locale = LocalLocale.current.platformLocale

    BackupRestorePickerSheetShell(
        tags = SAF_RESTORE_PICKER_TAGS,
        copy =
            BackupRestorePickerCopy(
                title = stringResource(R.string.backup_saf_restore_picker_title),
                subtitle = stringResource(R.string.backup_saf_restore_picker_subtitle),
                loadingContentDescription = stringResource(R.string.backup_saf_restore_picker_loading_cd),
                loadingLabel = stringResource(R.string.backup_saf_restore_picker_loading),
                emptyMessage = stringResource(R.string.backup_saf_restore_picker_empty),
                emptyIcon = Icons.Outlined.FolderOff,
                continueLabel = stringResource(R.string.backup_restore_picker_continue),
                refreshLabel = stringResource(R.string.backup_restore_picker_refresh),
                secondaryActionLabel = stringResource(R.string.backup_saf_restore_choose_other_folder_btn),
                viewBackupLabel = stringResource(R.string.backup_view_backup_btn),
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
        onSecondaryAction = onChooseAnotherFolder,
        onViewBackup =
            onViewArchive?.let { callback ->
                {
                    if (selectedArchive != null) {
                        callback(selectedArchive)
                    }
                }
            },
    ) {
        archives.forEachIndexed { index, archive ->
            BackupRestoreArchiveRow(
                archiveName = archive.name,
                metadata = formatSafArchiveMetadata(archive, locale = locale),
                isLatest = index == 0,
                selected = archive.uriString == selectedArchive?.uriString,
                rowTestTag = "saf_archive_row_${archive.name}",
                onClick = { selectedUriString = archive.uriString },
                trailingContent =
                    if (onDeleteArchive != null) {
                        {
                            IconButton(
                                onClick = { pendingDeleteArchive = archive },
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("saf_archive_delete_btn_${archive.name}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = stringResource(R.string.backup_saf_delete_single_cd, archive.name),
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
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.backup_saf_delete_single_title),
            impactSummary = stringResource(R.string.backup_saf_delete_single_body, archiveToDelete.name),
            confirmLabel = stringResource(R.string.backup_delete),
            cancelLabel = stringResource(R.string.backup_cancel),
            onConfirm = {
                pendingDeleteArchive = null
                onDeleteArchive(archiveToDelete)
            },
            onDismiss = { pendingDeleteArchive = null },
            dialogTestTag = "saf_delete_single_confirm_dialog",
            confirmTestTag = "saf_delete_single_confirm_btn",
        )
    }
}

internal fun formatSafArchiveMetadata(
    archive: SafArchiveEntry,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val parts = mutableListOf<String>()
    if (archive.lastModifiedEpochMs > 0L) {
        parts.add(formatBackupArchiveTimestamp(archive.lastModifiedEpochMs, zoneId = zoneId, locale = locale))
    }
    if (archive.sizeBytes >= 0L) {
        parts.add(formatBackupArchiveSize(archive.sizeBytes, locale = locale))
    }
    return parts.joinToString(" · ")
}
