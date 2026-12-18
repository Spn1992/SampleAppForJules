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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val SAF_ARCHIVE_TIMESTAMP_PATTERN = "MMM d, hh:mm a"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SafRestorePickerBottomSheet(
    archives: List<SafArchiveEntry>,
    isLoading: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onContinueWithArchive: (SafArchiveEntry) -> Unit,
    onRetry: () -> Unit,
    onChooseAnotherFolder: () -> Unit,
) {
    var selectedUriString by remember(archives) {
        mutableStateOf(archives.firstOrNull()?.uriString)
    }
    val selectedArchive = archives.firstOrNull { it.uriString == selectedUriString } ?: archives.firstOrNull()

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "saf_restore_picker_modal",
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
            SafRestorePickerHeader()

            when {
                isLoading -> SafRestorePickerLoadingState()
                !errorMessage.isNullOrBlank() ->
                    SafRestorePickerErrorState(
                        errorMessage = errorMessage,
                        onRetry = onRetry,
                    )
                archives.isEmpty() -> SafRestorePickerEmptyState(onRetry = onRetry)
                else ->
                    SafRestorePickerArchiveList(
                        archives = archives,
                        selectedUriString = selectedArchive?.uriString,
                        onSelectUriString = { selectedUriString = it },
                    )
            }

            SafRestorePickerActions(
                canContinue = !isLoading && selectedArchive != null,
                onContinue = {
                    if (selectedArchive != null) {
                        onContinueWithArchive(selectedArchive)
                    }
                },
                onChooseAnotherFolder = onChooseAnotherFolder,
            )
        }
    }
}

@Composable
private fun SafRestorePickerHeader() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(
            title = stringResource(R.string.backup_saf_restore_picker_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.backup_saf_restore_picker_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SafRestorePickerActions(
    canContinue: Boolean,
    onContinue: () -> Unit,
    onChooseAnotherFolder: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Button(
            onClick = onContinue,
            enabled = canContinue,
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
                    .testTag("saf_restore_continue_btn"),
        ) {
            Text(
                text = stringResource(R.string.backup_drive_restore_continue),
                style = MaterialTheme.typography.labelLarge,
            )
        }

        TextButton(
            onClick = onChooseAnotherFolder,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("saf_restore_choose_other_folder_btn"),
        ) {
            Text(
                text = stringResource(R.string.backup_saf_restore_choose_other_folder_btn),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun SafRestorePickerLoadingState() {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .testTag("saf_restore_loading"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.backup_saf_restore_picker_loading_cd),
            variant = AccessibleProgressIndicatorVariant.Linear,
            modifier = Modifier.fillMaxWidth(),
            color = LocalPrivateSmsExtendedColors.current.accentForeground,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
        Text(
            text = stringResource(R.string.backup_saf_restore_picker_loading),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SafRestorePickerErrorState(
    errorMessage: String,
    onRetry: () -> Unit,
) {
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Error,
        leadingIcon = Icons.Filled.Warning,
        modifier = Modifier.testTag("saf_restore_error_box"),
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
                        .testTag("saf_restore_retry_btn"),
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
private fun SafRestorePickerEmptyState(onRetry: () -> Unit) {
    AccessibleStatusBanner(
        message = stringResource(R.string.backup_saf_restore_picker_empty),
        severity = AccessibleStatusBannerSeverity.Info,
        leadingIcon = Icons.Outlined.FolderOff,
        modifier = Modifier.testTag("saf_restore_empty_box"),
        actionsContent = {
            TextButton(
                onClick = onRetry,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("saf_restore_refresh_empty_btn"),
            ) {
                Text(stringResource(R.string.backup_drive_restore_refresh))
            }
        },
    )
}

@Composable
private fun SafRestorePickerArchiveList(
    archives: List<SafArchiveEntry>,
    selectedUriString: String?,
    onSelectUriString: (String) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .selectableGroup()
                .testTag("saf_restore_archive_list"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        archives.forEachIndexed { index, archive ->
            SafLocalArchiveRow(
                archive = archive,
                isLatest = index == 0,
                selected = archive.uriString == selectedUriString,
                onClick = { onSelectUriString(archive.uriString) },
            )
        }
    }
}

@Composable
private fun SafLocalArchiveRow(
    archive: SafArchiveEntry,
    isLatest: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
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
                ).testTag("saf_archive_row_${archive.name}"),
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
                    text = formatSafArchiveMetadata(archive, locale = locale),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun formatSafArchiveMetadata(
    archive: SafArchiveEntry,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val parts = mutableListOf<String>()
    if (archive.lastModifiedEpochMs > 0L) {
        val formatter = DateTimeFormatter.ofPattern(SAF_ARCHIVE_TIMESTAMP_PATTERN, locale)
        parts.add(
            Instant
                .ofEpochMilli(archive.lastModifiedEpochMs)
                .atZone(zoneId)
                .format(formatter),
        )
    }
    if (archive.sizeBytes >= 0L) {
        parts.add(formatSafArchiveSize(archive.sizeBytes, locale))
    }
    return parts.joinToString(" · ")
}

private fun formatSafArchiveSize(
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
