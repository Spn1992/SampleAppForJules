package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.viewer.EphemeralArchiveViewerStore
import java.util.Locale

internal fun shouldShowArchiveViewerThreadHeader(state: BackupArchiveViewerUiState): Boolean =
    state.canRestoreConversation ||
        state.canExportThread ||
        state.isExportingThread ||
        !state.threadExportStatusMessage.isNullOrBlank()

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("LongParameterList")
internal fun ArchiveViewerThreadHeader(
    state: BackupArchiveViewerUiState,
    conversationKey: String,
    onRestoreConversation: (String) -> Unit,
    onOpenThreadExportDialog: () -> Unit,
    onCancelThreadExport: () -> Unit,
    onDismissThreadExportStatus: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(BackupArchiveViewerTestTags.THREAD_HEADER),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.canRestoreConversation || state.canExportThread) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.canRestoreConversation) {
                    Button(
                        onClick = { onRestoreConversation(conversationKey) },
                        enabled = !state.isExportingThread,
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = extendedColors.primaryAction.container,
                                contentColor = extendedColors.primaryAction.content,
                            ),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(BackupArchiveViewerTestTags.RESTORE_CONVERSATION_BTN),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Restore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.backup_viewer_restore_conversation_btn),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                if (state.canExportThread) {
                    OutlinedButton(
                        onClick = onOpenThreadExportDialog,
                        enabled = !state.isExportingThread,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(BackupArchiveViewerTestTags.EXPORT_THREAD_BTN),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.backup_viewer_export_thread_btn),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
        if (state.isExportingThread) {
            ArchiveViewerThreadExportProgressRow(
                format = state.threadExportFormat,
                exportedCount = state.threadExportProgressCount,
                isCancelling = state.isThreadExportCancelling,
                onCancel = onCancelThreadExport,
            )
        }
        val statusMessage = state.threadExportStatusMessage
        if (!state.isExportingThread && !statusMessage.isNullOrBlank()) {
            ArchiveViewerThreadExportStatusRow(
                message = statusMessage,
                isError = state.isThreadExportStatusError,
                onDismiss = onDismissThreadExportStatus,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArchiveViewerThreadExportProgressRow(
    format: PlaintextExportFormat?,
    exportedCount: Int,
    isCancelling: Boolean,
    onCancel: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val formatUpper = format?.extension?.uppercase(Locale.ROOT).orEmpty()
    val progressLabel =
        when {
            isCancelling -> stringResource(R.string.backup_viewer_export_thread_cancelling)
            exportedCount > 0 && formatUpper.isNotEmpty() ->
                pluralStringResource(
                    R.plurals.backup_plaintext_export_progress,
                    exportedCount,
                    exportedCount,
                    formatUpper,
                )
            else -> {
                val formatLabel = format?.let { stringResource(it.displayNameRes) }.orEmpty()
                stringResource(R.string.backup_viewer_export_thread_starting, formatLabel)
            }
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(BackupArchiveViewerTestTags.EXPORT_THREAD_PROGRESS),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.backup_viewer_export_thread_progress_cd),
            variant = AccessibleProgressIndicatorVariant.Linear,
            modifier = Modifier.fillMaxWidth(),
            color = extendedColors.accentForeground,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = progressLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(
                onClick = onCancel,
                enabled = !isCancelling,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(BackupArchiveViewerTestTags.EXPORT_THREAD_CANCEL_BTN),
            ) {
                Text(stringResource(R.string.backup_cancel))
            }
        }
    }
}

@Composable
internal fun ArchiveViewerThreadExportStatusRow(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    val containerColor =
        if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        }
    val contentColor =
        if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.medium,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(BackupArchiveViewerTestTags.EXPORT_THREAD_STATUS),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag(BackupArchiveViewerTestTags.EXPORT_THREAD_STATUS_DISMISS_BTN),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.backup_viewer_export_thread_status_dismiss_cd),
                )
            }
        }
    }
}

@Composable
internal fun ArchiveViewerThreadExportConfirmationDialog(
    onDismiss: () -> Unit,
    onConfirm: (PlaintextExportFormat) -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    var selectedFormat by remember { mutableStateOf(PlaintextExportFormat.HTML) }
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.backup_viewer_export_thread_dialog_title),
        impactSummary = stringResource(R.string.backup_viewer_export_thread_dialog_warning),
        confirmLabel = stringResource(R.string.backup_viewer_export_thread_confirm_btn),
        cancelLabel = stringResource(R.string.backup_cancel),
        onConfirm = { onConfirm(selectedFormat) },
        onDismiss = onDismiss,
        dialogTestTag = BackupArchiveViewerTestTags.EXPORT_THREAD_DIALOG,
        confirmTestTag = BackupArchiveViewerTestTags.EXPORT_THREAD_CONFIRM_BTN,
        extraContent = {
            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ARCHIVE_VIEWER_THREAD_EXPORT_FORMATS.forEach { format ->
                    val selected = selectedFormat == format
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(MaterialTheme.shapes.small)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = { selectedFormat = format },
                                ).testTag("archive_viewer_export_format_${format.name.lowercase(Locale.ROOT)}"),
                        verticalAlignment = Alignment.CenterVertically,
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
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(format.displayNameRes),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
    )
}

internal fun extractArchiveViewerHighlightTerms(query: String): List<String> =
    if (query.isNotBlank()) {
        EphemeralArchiveViewerStore.extractSearchTerms(query)
    } else {
        emptyList()
    }

@Composable
internal fun ArchiveViewerPaginationFooter(
    contentDescription: String,
    testTag: String,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        AccessibleProgressIndicator(
            contentDescription = contentDescription,
            variant = AccessibleProgressIndicatorVariant.Circular,
            modifier = Modifier.size(28.dp),
            strokeWidth = 3.dp,
            color = LocalPrivateSmsExtendedColors.current.accentForeground,
        )
    }
}
