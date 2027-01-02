package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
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
        archiveRowTagPrefix = "saf_archive_row_",
        archiveOverflowBtnTagPrefix = "saf_archive_overflow_btn_",
        archiveDeleteBtnTagPrefix = "saf_archive_delete_btn_",
        archiveViewMenuItemTagPrefix = "saf_archive_view_btn_",
        deleteConfirmDialogTag = "saf_delete_single_confirm_dialog",
        deleteConfirmBtnTag = "saf_delete_single_confirm_btn",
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
    val locale = LocalLocale.current.platformLocale

    BackupRestorePickerBottomSheet(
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
                deleteButtonContentDescriptionRes = R.string.backup_saf_delete_single_cd,
                deleteDialogTitle = stringResource(R.string.backup_saf_delete_single_title),
                deleteDialogBodyRes = R.string.backup_saf_delete_single_body,
                viewBackupLabel = stringResource(R.string.backup_view_backup_btn),
            ),
        archives = archives,
        archiveKey = { it.uriString },
        archiveName = { it.name },
        formatMetadata = { archive -> formatSafArchiveMetadata(archive, locale = locale) },
        isLoading = isLoading,
        errorMessage = errorMessage,
        onDismiss = onDismiss,
        onContinueWithArchive = onContinueWithArchive,
        onRetry = onRetry,
        onSecondaryAction = onChooseAnotherFolder,
        archiveTestTagKey = { it.name },
        onDeleteArchive = onDeleteArchive,
        onViewArchive = onViewArchive,
    )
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
