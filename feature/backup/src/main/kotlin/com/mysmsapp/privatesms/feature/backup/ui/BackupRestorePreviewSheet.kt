package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RestorePreviewBottomSheet(
    pending: PendingRestorePreview,
    isRestoring: Boolean,
    onSelectionChange: (RestoreContentSelection) -> Unit,
    onConflictPolicyChange: (Boolean) -> Unit,
    onConfirmRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val preview = pending.preview
    val selection = pending.selection

    MySmsModalBottomSheet(
        onDismissRequest = { if (!isRestoring) onDismiss() },
        allowScrimDismiss = !isRestoring,
        testTag = "restore_preview_sheet",
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_restore_preview_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.backup_restore_preview_subtitle, pending.displayName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(4.dp))

            RestorePreviewDatasetToggleRow(
                title = stringResource(R.string.backup_restore_preview_sms_title),
                count = preview.totalMessageCount,
                checked = selection.includeSms,
                enabled = !isRestoring && preview.totalMessageCount > 0,
                testTag = "restore_preview_toggle_sms",
                onCheckedChange = { checked ->
                    onSelectionChange(
                        selection.copy(
                            includeSms = checked,
                            includeMmsAttachments = if (checked) selection.includeMmsAttachments else false,
                        ),
                    )
                },
            )
            RestorePreviewDatasetToggleRow(
                title = stringResource(R.string.backup_restore_preview_attachments_title),
                count = preview.attachmentCount,
                checked = selection.includeMmsAttachments,
                enabled = !isRestoring && preview.attachmentCount > 0 && selection.includeSms,
                testTag = "restore_preview_toggle_mms_attachments",
                onCheckedChange = { checked ->
                    onSelectionChange(selection.copy(includeMmsAttachments = checked))
                },
            )
            RestorePreviewDatasetToggleRow(
                title = stringResource(R.string.backup_restore_preview_rules_title),
                count = preview.rulesCount,
                checked = selection.includeRules,
                enabled = !isRestoring && preview.rulesCount > 0,
                testTag = "restore_preview_toggle_rules",
                onCheckedChange = { checked ->
                    onSelectionChange(selection.copy(includeRules = checked))
                },
            )
            RestorePreviewDatasetToggleRow(
                title = stringResource(R.string.backup_restore_preview_reminders_title),
                count = preview.remindersCount,
                checked = selection.includeReminders,
                enabled = !isRestoring && preview.remindersCount > 0,
                testTag = "restore_preview_toggle_reminders",
                onCheckedChange = { checked ->
                    onSelectionChange(selection.copy(includeReminders = checked))
                },
            )
            RestorePreviewDatasetToggleRow(
                title = stringResource(R.string.backup_restore_preview_finance_title),
                count = preview.financeCount,
                checked = selection.includeFinance,
                enabled = !isRestoring && preview.financeCount > 0,
                testTag = "restore_preview_toggle_finance",
                onCheckedChange = { checked ->
                    onSelectionChange(selection.copy(includeFinance = checked))
                },
            )
            RestorePreviewDatasetToggleRow(
                title = stringResource(R.string.backup_restore_preview_settings_title),
                count = preview.settingsCount,
                checked = selection.includeSettings,
                enabled = !isRestoring && preview.settingsCount > 0,
                testTag = "restore_preview_toggle_settings",
                onCheckedChange = { checked ->
                    onSelectionChange(selection.copy(includeSettings = checked))
                },
            )

            if (preview.conflictingMessageCount > 0 && selection.includeSms) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.backup_restore_preview_conflicts_header_plural,
                            preview.conflictingMessageCount,
                            preview.conflictingMessageCount,
                        ),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold,
                    modifier =
                        Modifier
                            .semantics {
                                heading()
                                liveRegion = LiveRegionMode.Polite
                            }.testTag("restore_preview_conflicts_banner"),
                )
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    RestoreConflictRadioRow(
                        label = stringResource(R.string.backup_restore_preview_conflict_keep),
                        selected = !pending.overwriteExistingConflicts,
                        enabled = !isRestoring,
                        testTag = "restore_preview_conflict_keep",
                        onClick = { onConflictPolicyChange(false) },
                    )
                    RestoreConflictRadioRow(
                        label = stringResource(R.string.backup_restore_preview_conflict_overwrite),
                        selected = pending.overwriteExistingConflicts,
                        enabled = !isRestoring,
                        testTag = "restore_preview_conflict_overwrite",
                        onClick = { onConflictPolicyChange(true) },
                    )
                }
            }

            if (!selection.hasAnySelection) {
                Text(
                    text = stringResource(R.string.backup_restore_preview_no_selection_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("restore_preview_no_selection_hint"),
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            RestorePreviewActionButtons(
                isRestoring = isRestoring,
                hasAnySelection = selection.hasAnySelection,
                onDismiss = onDismiss,
                onConfirmRestore = onConfirmRestore,
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun RestorePreviewActionButtons(
    isRestoring: Boolean,
    hasAnySelection: Boolean,
    onDismiss: () -> Unit,
    onConfirmRestore: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stackVertically = maxWidth < 360.dp || fontScale >= 1.3f
        if (stackVertically) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onConfirmRestore,
                    enabled = !isRestoring && hasAnySelection,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("restore_preview_confirm_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_preview_confirm_btn))
                }
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isRestoring,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("restore_preview_cancel_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_preview_cancel_btn))
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isRestoring,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("restore_preview_cancel_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_preview_cancel_btn))
                }
                Button(
                    onClick = onConfirmRestore,
                    enabled = !isRestoring && hasAnySelection,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("restore_preview_confirm_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_preview_confirm_btn))
                }
            }
        }
    }
}

@Composable
private fun RestorePreviewDatasetToggleRow(
    title: String,
    count: Int,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .semantics(mergeDescendants = true) {}
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ).padding(vertical = 4.dp)
                .testTag(testTag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color =
                    if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
            Text(
                text =
                    if (count > 0) {
                        stringResource(R.string.backup_restore_preview_item_count, count)
                    } else {
                        stringResource(R.string.backup_restore_preview_empty_count)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
        )
    }
}

@Composable
private fun RestoreConflictRadioRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).padding(horizontal = 4.dp)
                .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
