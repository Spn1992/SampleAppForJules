package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val DRIVE_ARCHIVE_TIMESTAMP_PATTERN = "MMM d, hh:mm a"

@OptIn(ExperimentalMaterial3Api::class)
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

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "drive_restore_picker_modal",
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DriveRestorePickerHeader()

            when {
                isLoading -> DriveRestorePickerLoadingState()
                !errorMessage.isNullOrBlank() ->
                    DriveRestorePickerErrorState(
                        errorMessage = errorMessage,
                        onRetry = onRetry,
                    )
                archives.isEmpty() -> DriveRestorePickerEmptyState(onRetry = onRetry)
                else ->
                    DriveRestorePickerArchiveList(
                        archives = archives,
                        selectedFileId = selectedArchive?.fileId,
                        onSelectFileId = { selectedFileId = it },
                        onRequestDelete =
                            if (onDeleteArchive != null) {
                                { archive -> pendingDeleteArchive = archive }
                            } else {
                                null
                            },
                    )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Button(
                    onClick = {
                        if (selectedArchive != null) {
                            onContinueWithArchive(selectedArchive)
                        }
                    },
                    enabled = !isLoading && selectedArchive != null,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = LocalPrivateSmsExtendedColors.current.primaryAction.container,
                            contentColor = LocalPrivateSmsExtendedColors.current.primaryAction.content,
                        ),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("drive_restore_continue_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.backup_drive_restore_continue),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                TextButton(
                    onClick = onRestoreLocalInstead,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("drive_restore_local_instead_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.backup_drive_restore_local_instead),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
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

@Composable
private fun DriveRestorePickerHeader() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(
            title = stringResource(R.string.backup_restore_from_drive),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.backup_drive_restore_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DriveRestorePickerLoadingState() {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .testTag("drive_restore_loading"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.backup_drive_restore_loading_cd),
            variant = AccessibleProgressIndicatorVariant.Linear,
            modifier = Modifier.fillMaxWidth(),
            color = LocalPrivateSmsExtendedColors.current.accentForeground,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
        Text(
            text = stringResource(R.string.backup_drive_restore_loading),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DriveRestorePickerErrorState(
    errorMessage: String,
    onRetry: () -> Unit,
) {
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Error,
        leadingIcon = Icons.Filled.Warning,
        modifier = Modifier.testTag("drive_restore_error_box"),
        actionsContent = {
            OutlinedButton(
                onClick = onRetry,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                colors =
                    ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("drive_restore_retry_btn"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = stringResource(R.string.backup_status_retry), style = MaterialTheme.typography.labelLarge)
            }
        },
    )
}

@Composable
private fun DriveRestorePickerEmptyState(onRetry: () -> Unit) {
    AccessibleStatusBanner(
        message = stringResource(R.string.backup_drive_restore_empty),
        severity = AccessibleStatusBannerSeverity.Info,
        leadingIcon = Icons.Outlined.CloudOff,
        modifier = Modifier.testTag("drive_restore_empty_box"),
        actionsContent = {
            TextButton(
                onClick = onRetry,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("drive_restore_refresh_empty_btn"),
            ) {
                Text(stringResource(R.string.backup_drive_restore_refresh))
            }
        },
    )
}

@Composable
private fun DriveRestorePickerArchiveList(
    archives: List<DriveRemoteArchive>,
    selectedFileId: String?,
    onSelectFileId: (String) -> Unit,
    onRequestDelete: ((DriveRemoteArchive) -> Unit)? = null,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .selectableGroup()
                .testTag("drive_restore_archive_list"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        archives.forEachIndexed { index, archive ->
            val selected = archive.fileId == selectedFileId
            DriveRemoteArchiveRow(
                archive = archive,
                isLatest = index == 0,
                selected = selected,
                onClick = { onSelectFileId(archive.fileId) },
                onRequestDelete = onRequestDelete?.let { callback -> { callback(archive) } },
            )
        }
    }
}

@Composable
private fun DriveRemoteArchiveRow(
    archive: DriveRemoteArchive,
    isLatest: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onRequestDelete: (() -> Unit)? = null,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val visibleScopeLabel = stringResource(R.string.backup_drive_scope_visible_short)
    val hiddenScopeLabel = stringResource(R.string.backup_drive_scope_hidden_short)
    val containerColor =
        if (selected) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    val borderColor =
        if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            extendedColors.controlBorder
        }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).testTag("drive_archive_row_${archive.fileId}"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                colors =
                    RadioButtonDefaults.colors(
                        selectedColor = MaterialTheme.colorScheme.primary,
                        unselectedColor = extendedColors.controlBorder,
                    ),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = archive.name,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isLatest) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = CircleShape,
                        ) {
                            Text(
                                text = stringResource(R.string.backup_drive_restore_latest),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text =
                        formatDriveArchiveMetadata(
                            archive = archive,
                            locale = locale,
                            visibleScopeLabel = visibleScopeLabel,
                            hiddenScopeLabel = hiddenScopeLabel,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onRequestDelete != null) {
                IconButton(
                    onClick = onRequestDelete,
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
        }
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
        val formatter = DateTimeFormatter.ofPattern(DRIVE_ARCHIVE_TIMESTAMP_PATTERN, locale)
        parts.add(
            Instant
                .ofEpochMilli(epochMs)
                .atZone(zoneId)
                .format(formatter),
        )
    }
    archive.sizeBytes?.let { bytes ->
        parts.add(formatDriveArchiveSize(bytes, locale))
    }
    val scopeLabel =
        when (archive.scopeMode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> visibleScopeLabel
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> hiddenScopeLabel
        }
    parts.add(scopeLabel)
    return parts.joinToString(" · ")
}

private fun formatDriveArchiveSize(
    sizeBytes: Long,
    locale: Locale = Locale.getDefault(),
): String {
    val sizeMb = sizeBytes.toDouble() / (1024.0 * 1024.0)
    return if (sizeMb >= 0.1) {
        String.format(locale, "%.1f MB", sizeMb)
    } else {
        String.format(locale, "%.1f KB", sizeBytes.toDouble() / 1024.0)
    }
}
