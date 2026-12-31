package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Refresh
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.common.ClipboardClearScheduler
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.topOnly
import com.mysmsapp.privatesms.feature.backup.R
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal data class BackupRestorePickerTags(
    val modalTag: String,
    val loadingTag: String,
    val errorBoxTag: String,
    val retryBtnTag: String,
    val emptyBoxTag: String,
    val refreshEmptyBtnTag: String,
    val archiveListTag: String,
    val continueBtnTag: String,
    val secondaryActionBtnTag: String,
    val archiveRowTagPrefix: String,
    val archiveDeleteBtnTagPrefix: String,
    val deleteConfirmDialogTag: String,
    val deleteConfirmBtnTag: String,
    val viewBackupBtnTag: String? = null,
)

internal data class BackupRestorePickerCopy(
    val title: String,
    val subtitle: String,
    val loadingContentDescription: String,
    val loadingLabel: String,
    val emptyMessage: String,
    val emptyIcon: ImageVector,
    val continueLabel: String,
    val refreshLabel: String,
    val secondaryActionLabel: String,
    @StringRes val deleteButtonContentDescriptionRes: Int,
    val deleteDialogTitle: String,
    @StringRes val deleteDialogBodyRes: Int,
    val viewBackupLabel: String? = null,
)

internal const val RECOVERY_KEY_CLIPBOARD_AUTO_CLEAR_SECONDS = 60

internal fun copySensitiveTextToClipboard(
    context: Context,
    label: String,
    text: String,
    autoClearDelaySeconds: Int = RECOVERY_KEY_CLIPBOARD_AUTO_CLEAR_SECONDS,
    clearScheduler: ClipboardClearScheduler? = null,
): Boolean =
    if (clearScheduler != null) {
        SensitiveClipboardCopier.copyText(
            context = context,
            label = label,
            text = text,
            isSensitive = true,
            autoClearDelaySeconds = autoClearDelaySeconds,
            clearScheduler = clearScheduler,
        )
    } else {
        SensitiveClipboardCopier.copyText(
            context = context,
            label = label,
            text = text,
            isSensitive = true,
            autoClearDelaySeconds = autoClearDelaySeconds,
        )
    }

@Composable
@Suppress("LongParameterList")
internal fun <T> BackupRestorePickerBottomSheet(
    tags: BackupRestorePickerTags,
    copy: BackupRestorePickerCopy,
    archives: List<T>,
    archiveKey: (T) -> String,
    archiveName: (T) -> String,
    formatMetadata: (T) -> String,
    isLoading: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onContinueWithArchive: (T) -> Unit,
    onRetry: () -> Unit,
    onSecondaryAction: () -> Unit,
    archiveTestTagKey: (T) -> String = archiveKey,
    onDeleteArchive: ((T) -> Unit)? = null,
    onViewArchive: ((T) -> Unit)? = null,
) {
    var selectedKey by rememberSaveable {
        mutableStateOf(archives.firstOrNull()?.let(archiveKey))
    }
    var pendingDeleteArchiveKey by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedArchive = archives.firstOrNull { archiveKey(it) == selectedKey } ?: archives.firstOrNull()

    BackupRestorePickerSheetShell(
        tags = tags,
        copy = copy,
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
        onSecondaryAction = onSecondaryAction,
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
            val key = archiveKey(archive)
            val name = archiveName(archive)
            val tagKey = archiveTestTagKey(archive)
            BackupRestoreArchiveRow(
                archiveName = name,
                metadata = formatMetadata(archive),
                isLatest = index == 0,
                selected = key == selectedArchive?.let(archiveKey),
                rowTestTag = "${tags.archiveRowTagPrefix}$tagKey",
                onClick = { selectedKey = key },
                trailingContent =
                    if (onDeleteArchive != null) {
                        {
                            IconButton(
                                onClick = { pendingDeleteArchiveKey = key },
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("${tags.archiveDeleteBtnTagPrefix}$tagKey"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = stringResource(copy.deleteButtonContentDescriptionRes, name),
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

    val archiveToDelete =
        pendingDeleteArchiveKey?.let { key ->
            archives.firstOrNull { archiveKey(it) == key }
        }
    if (archiveToDelete != null && onDeleteArchive != null) {
        DestructiveActionConfirmDialog(
            title = copy.deleteDialogTitle,
            impactSummary = stringResource(copy.deleteDialogBodyRes, archiveName(archiveToDelete)),
            confirmLabel = stringResource(R.string.backup_delete),
            cancelLabel = stringResource(R.string.backup_cancel),
            onConfirm = {
                pendingDeleteArchiveKey = null
                onDeleteArchive(archiveToDelete)
            },
            onDismiss = { pendingDeleteArchiveKey = null },
            dialogTestTag = tags.deleteConfirmDialogTag,
            confirmTestTag = tags.deleteConfirmBtnTag,
        )
    }
}

@Composable
private fun BackupRestorePickerSheetShell(
    tags: BackupRestorePickerTags,
    copy: BackupRestorePickerCopy,
    isLoading: Boolean,
    errorMessage: String?,
    isEmpty: Boolean,
    canContinue: Boolean,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onSecondaryAction: () -> Unit,
    onViewBackup: (() -> Unit)? = null,
    archiveListContent: @Composable () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = tags.modalTag,
        shape = MaterialTheme.shapes.extraLarge.topOnly(),
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionHeader(
                    title = copy.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = copy.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when {
                isLoading ->
                    BackupRestorePickerLoadingState(
                        loadingTag = tags.loadingTag,
                        contentDescription = copy.loadingContentDescription,
                        label = copy.loadingLabel,
                    )
                !errorMessage.isNullOrBlank() ->
                    BackupRestorePickerErrorState(
                        errorMessage = errorMessage,
                        errorBoxTag = tags.errorBoxTag,
                        retryBtnTag = tags.retryBtnTag,
                        onRetry = onRetry,
                    )
                isEmpty ->
                    BackupRestorePickerEmptyState(
                        emptyMessage = copy.emptyMessage,
                        emptyIcon = copy.emptyIcon,
                        emptyBoxTag = tags.emptyBoxTag,
                        refreshBtnTag = tags.refreshEmptyBtnTag,
                        refreshLabel = copy.refreshLabel,
                        onRetry = onRetry,
                    )
                else ->
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .selectableGroup()
                                .testTag(tags.archiveListTag),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        archiveListContent()
                    }
            }

            BackupRestorePickerActions(
                canContinue = canContinue,
                continueLabel = copy.continueLabel,
                continueBtnTag = tags.continueBtnTag,
                viewBackupLabel = copy.viewBackupLabel,
                viewBackupBtnTag = tags.viewBackupBtnTag,
                secondaryActionLabel = copy.secondaryActionLabel,
                secondaryActionBtnTag = tags.secondaryActionBtnTag,
                onContinue = onContinue,
                onViewBackup = onViewBackup,
                onSecondaryAction = onSecondaryAction,
            )
        }
    }
}

@Composable
private fun BackupRestorePickerLoadingState(
    loadingTag: String,
    contentDescription: String,
    label: String,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .testTag(loadingTag),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AccessibleProgressIndicator(
            contentDescription = contentDescription,
            variant = AccessibleProgressIndicatorVariant.Linear,
            modifier = Modifier.fillMaxWidth(),
            color = LocalPrivateSmsExtendedColors.current.accentForeground,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
        Text(
            text = label,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BackupRestorePickerErrorState(
    errorMessage: String,
    errorBoxTag: String,
    retryBtnTag: String,
    onRetry: () -> Unit,
) {
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Error,
        leadingIcon = Icons.Filled.Warning,
        modifier = Modifier.testTag(errorBoxTag),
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
                        .testTag(retryBtnTag),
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
private fun BackupRestorePickerEmptyState(
    emptyMessage: String,
    emptyIcon: ImageVector,
    emptyBoxTag: String,
    refreshBtnTag: String,
    refreshLabel: String,
    onRetry: () -> Unit,
) {
    AccessibleStatusBanner(
        message = emptyMessage,
        severity = AccessibleStatusBannerSeverity.Info,
        leadingIcon = emptyIcon,
        modifier = Modifier.testTag(emptyBoxTag),
        actionsContent = {
            TextButton(
                onClick = onRetry,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(refreshBtnTag),
            ) {
                Text(refreshLabel)
            }
        },
    )
}

@Composable
@Suppress("LongParameterList")
private fun BackupRestorePickerActions(
    canContinue: Boolean,
    continueLabel: String,
    continueBtnTag: String,
    viewBackupLabel: String?,
    viewBackupBtnTag: String?,
    secondaryActionLabel: String,
    secondaryActionBtnTag: String,
    onContinue: () -> Unit,
    onViewBackup: (() -> Unit)?,
    onSecondaryAction: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = onContinue,
            enabled = canContinue,
            shape = CircleShape,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = extendedColors.primaryAction.container,
                    contentColor = extendedColors.primaryAction.content,
                ),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(continueBtnTag),
        ) {
            Text(
                text = continueLabel,
                style = MaterialTheme.typography.labelLarge,
            )
        }

        if (onViewBackup != null && !viewBackupLabel.isNullOrBlank()) {
            OutlinedButton(
                onClick = onViewBackup,
                enabled = canContinue,
                shape = CircleShape,
                border = BorderStroke(1.dp, extendedColors.controlBorder),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .let { mod -> if (viewBackupBtnTag != null) mod.testTag(viewBackupBtnTag) else mod },
            ) {
                Text(
                    text = viewBackupLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        TextButton(
            onClick = onSecondaryAction,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(secondaryActionBtnTag),
        ) {
            Text(
                text = secondaryActionLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
internal fun BackupRestoreArchiveRow(
    archiveName: String,
    metadata: String,
    isLatest: Boolean,
    selected: Boolean,
    rowTestTag: String,
    onClick: () -> Unit,
    latestBadgeLabel: String = stringResource(R.string.backup_restore_picker_latest),
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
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
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(end = if (trailingContent != null) 4.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = onClick,
                        ).padding(
                            start = 12.dp,
                            top = 12.dp,
                            bottom = 12.dp,
                            end = if (trailingContent != null) 4.dp else 12.dp,
                        ).testTag(rowTestTag),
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
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = archiveName,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (isLatest) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = CircleShape,
                            ) {
                                Text(
                                    text = latestBadgeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = metadata,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            trailingContent?.invoke()
        }
    }
}

internal fun formatBackupArchiveTimestamp(
    epochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String =
    Instant
        .ofEpochMilli(epochMs)
        .atZone(zoneId)
        .format(BackupTimestampFormatters.archiveTimestampFormatter(locale))

internal fun formatBackupArchiveSize(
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
