package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DRIVE_ARCHIVE_TIMESTAMP_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, hh:mm a", Locale.US)

@Composable
internal fun DriveRestorePickerBottomSheet(
    archives: List<DriveRemoteArchive>,
    isLoading: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onContinueWithArchive: (DriveRemoteArchive) -> Unit,
    onRetry: () -> Unit,
    onRestoreLocalInstead: () -> Unit,
) {
    var selectedFileId by remember(archives) {
        mutableStateOf(archives.firstOrNull()?.fileId)
    }
    val selectedArchive = archives.firstOrNull { it.fileId == selectedFileId } ?: archives.firstOrNull()

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.42f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ).testTag("drive_restore_picker_modal"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 16.dp),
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
                            text = "Continue to unlock",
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
                            text = "Restore from local file instead",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DriveRestorePickerHeader() {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(
            title = "Restore from Google Drive",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "Select an encrypted backup to unlock and restore SMS and MMS media",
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
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = LocalPrivateSmsExtendedColors.current.accentForeground,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
        Text(
            text = "Loading encrypted backups from Google Drive...",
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
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("drive_restore_error_box"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            OutlinedButton(
                onClick = onRetry,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.6f)),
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
                Text(text = "Retry", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun DriveRestorePickerEmptyState(onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("drive_restore_empty_box"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = "No encrypted .psmsbak backups found in Google Drive.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier.testTag("drive_restore_refresh_empty_btn"),
            ) {
                Text("Refresh")
            }
        }
    }
}

@Composable
private fun DriveRestorePickerArchiveList(
    archives: List<DriveRemoteArchive>,
    selectedFileId: String?,
    onSelectFileId: (String) -> Unit,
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
) {
    val containerColor =
        if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    val borderColor =
        if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier =
            Modifier
                .fillMaxWidth()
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
                        unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isLatest) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = CircleShape,
                        ) {
                            Text(
                                text = "Latest",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = formatDriveArchiveMetadata(archive),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun formatDriveArchiveMetadata(
    archive: DriveRemoteArchive,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val parts = mutableListOf<String>()
    archive.createdTimeEpochMs?.let { epochMs ->
        parts.add(
            Instant
                .ofEpochMilli(epochMs)
                .atZone(zoneId)
                .format(DRIVE_ARCHIVE_TIMESTAMP_FORMATTER),
        )
    }
    archive.sizeBytes?.let { bytes ->
        parts.add(formatDriveArchiveSize(bytes))
    }
    val scopeLabel =
        when (archive.scopeMode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> "Visible folder"
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> "Hidden appDataFolder"
        }
    parts.add(scopeLabel)
    return parts.joinToString(" · ")
}

private fun formatDriveArchiveSize(sizeBytes: Long): String {
    val sizeMb = sizeBytes.toDouble() / (1024.0 * 1024.0)
    return if (sizeMb >= 0.1) {
        String.format(Locale.US, "%.1f MB", sizeMb)
    } else {
        String.format(Locale.US, "%.1f KB", sizeBytes.toDouble() / 1024.0)
    }
}
