package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangeSelector
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import java.util.Locale

object BackupWaveU2TestTags {
    const val SCHEDULE_CHARGING_ONLY_SWITCH = "schedule_charging_only_switch"
    const val CONTENT_SELECTION_CARD = "backup_content_selection_card"
    const val CONTENT_MMS_ATTACHMENTS_SWITCH = "backup_content_mms_attachments_switch"
    const val CONTENT_RULES_SWITCH = "backup_content_rules_switch"
    const val CONTENT_REMINDERS_SWITCH = "backup_content_reminders_switch"
    const val CONTENT_FINANCE_SWITCH = "backup_content_finance_switch"
    const val CONTENT_SETTINGS_SWITCH = "backup_content_settings_switch"
    const val DELETE_ALL_CLOUD_BACKUPS_BTN = "backup_delete_all_cloud_btn"
    const val DELETE_ALL_CLOUD_CONFIRM_DIALOG = "backup_delete_all_cloud_dialog"
    const val DELETE_ALL_CLOUD_CONFIRM_BTN = "backup_delete_all_cloud_confirm_btn"
    const val IMPORT_EXPORT_CARD = "backup_import_export_card"
    const val IMPORT_XML_BTN = "backup_import_xml_btn"
    const val IMPORT_XML_PROGRESS_INDICATOR = "backup_import_xml_progress_indicator"
    const val EXPORT_PLAINTEXT_BTN = "backup_export_plaintext_btn"
    const val EXPORT_PLAINTEXT_PROGRESS_INDICATOR = "backup_export_plaintext_progress_indicator"
    const val EXPORT_PLAINTEXT_CANCEL_BTN = "backup_export_plaintext_cancel_btn"
    const val EXPORT_PLAINTEXT_DIALOG = "backup_export_plaintext_dialog"
    const val EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX = "backup_export_plaintext_include_vault_checkbox"
    const val EXPORT_PLAINTEXT_VAULT_LOCKED_HINT = "backup_export_plaintext_vault_locked_hint"
    const val EXPORT_PLAINTEXT_CONFIRM_BTN = "backup_export_plaintext_confirm_btn"
    const val EXPORT_PLAINTEXT_MATCH_COUNT_LOADING = "backup_export_plaintext_match_count_loading"
    const val EXPORT_PLAINTEXT_MATCH_COUNT = "backup_export_plaintext_match_count"
    const val EXPORT_PLAINTEXT_ZERO_MATCH_NOTICE = "backup_export_plaintext_zero_match_notice"
}

@Composable
internal fun BackupContentSelectionCard(
    selection: BackupContentSelection,
    onUpdateSelection: (BackupContentSelection) -> Unit,
    modifier: Modifier = Modifier,
    preBackupEstimate: BackupPreEstimate? = null,
    isCalculatingEstimate: Boolean = false,
    preBackupEstimateError: Boolean = false,
    onSelectDateRangePreset: (BackupDateRangePreset) -> Unit = { preset ->
        onUpdateSelection(selection.copy(dateRangePreset = preset))
    },
    onOpenConversationPicker: () -> Unit = {},
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(BackupWaveU2TestTags.CONTENT_SELECTION_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_content_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.backup_content_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (isCalculatingEstimate || preBackupEstimate != null || preBackupEstimateError) {
                PreBackupEstimateSection(
                    estimate = preBackupEstimate,
                    isCalculating = isCalculatingEstimate,
                    hasError = preBackupEstimateError,
                )
            }

            BackupScopeFilterSection(
                selection = selection,
                onSelectDateRangePreset = onSelectDateRangePreset,
                onOpenConversationPicker = onOpenConversationPicker,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

            PrivateSmsToggleRow(
                title = stringResource(R.string.backup_content_mms_title),
                subtitle = stringResource(R.string.backup_content_mms_subtitle),
                checked = selection.includeMmsAttachments,
                onCheckedChange = { onUpdateSelection(selection.copy(includeMmsAttachments = it)) },
                modifier =
                    Modifier
                        .clip(MaterialTheme.shapes.small)
                        .testTag(BackupWaveU2TestTags.CONTENT_MMS_ATTACHMENTS_SWITCH),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
            PrivateSmsToggleRow(
                title = stringResource(R.string.backup_content_rules_title),
                subtitle = stringResource(R.string.backup_content_rules_subtitle),
                checked = selection.includeRules,
                onCheckedChange = { onUpdateSelection(selection.copy(includeRules = it)) },
                modifier =
                    Modifier
                        .clip(MaterialTheme.shapes.small)
                        .testTag(BackupWaveU2TestTags.CONTENT_RULES_SWITCH),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
            PrivateSmsToggleRow(
                title = stringResource(R.string.backup_content_reminders_title),
                subtitle = stringResource(R.string.backup_content_reminders_subtitle),
                checked = selection.includeReminders,
                onCheckedChange = { onUpdateSelection(selection.copy(includeReminders = it)) },
                modifier =
                    Modifier
                        .clip(MaterialTheme.shapes.small)
                        .testTag(BackupWaveU2TestTags.CONTENT_REMINDERS_SWITCH),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
            PrivateSmsToggleRow(
                title = stringResource(R.string.backup_content_finance_title),
                subtitle = stringResource(R.string.backup_content_finance_subtitle),
                checked = selection.includeFinance,
                onCheckedChange = { onUpdateSelection(selection.copy(includeFinance = it)) },
                modifier =
                    Modifier
                        .clip(MaterialTheme.shapes.small)
                        .testTag(BackupWaveU2TestTags.CONTENT_FINANCE_SWITCH),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
            PrivateSmsToggleRow(
                title = stringResource(R.string.backup_content_settings_title),
                subtitle = stringResource(R.string.backup_content_settings_subtitle),
                checked = selection.includeSettings,
                onCheckedChange = { onUpdateSelection(selection.copy(includeSettings = it)) },
                modifier =
                    Modifier
                        .clip(MaterialTheme.shapes.small)
                        .testTag(BackupWaveU2TestTags.CONTENT_SETTINGS_SWITCH),
            )
        }
    }
}

@Composable
internal fun BackupImportAndPlaintextExportCard(
    isImportingXml: Boolean,
    xmlImportProgressLabel: String?,
    isExportingPlaintext: Boolean,
    plaintextExportProgressLabel: String?,
    onClickImportXml: () -> Unit,
    onClickExportPlaintext: () -> Unit,
    onCancelPlaintextExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(BackupWaveU2TestTags.IMPORT_EXPORT_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_import_export_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.backup_import_export_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedButton(
                onClick = onClickImportXml,
                enabled = !isImportingXml && !isExportingPlaintext,
                border = BorderStroke(1.dp, extendedColors.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(BackupWaveU2TestTags.IMPORT_XML_BTN),
                shape = CircleShape,
            ) {
                Text(
                    text =
                        if (isImportingXml) {
                            stringResource(R.string.backup_importing_xml_btn)
                        } else {
                            stringResource(R.string.backup_import_xml_btn)
                        },
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (isImportingXml) {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.backup_importing_xml_progress_cd),
                    variant = AccessibleProgressIndicatorVariant.Linear,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(BackupWaveU2TestTags.IMPORT_XML_PROGRESS_INDICATOR),
                    color = extendedColors.accentForeground,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }

            if (!xmlImportProgressLabel.isNullOrBlank()) {
                Text(
                    text = xmlImportProgressLabel,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OutlinedButton(
                onClick = onClickExportPlaintext,
                enabled = !isExportingPlaintext && !isImportingXml,
                border = BorderStroke(1.dp, extendedColors.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_BTN),
                shape = CircleShape,
            ) {
                Text(
                    text =
                        if (isExportingPlaintext) {
                            stringResource(R.string.backup_exporting_plaintext_btn)
                        } else {
                            stringResource(R.string.backup_export_plaintext_btn)
                        },
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (isExportingPlaintext) {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.backup_exporting_plaintext_progress_cd),
                    variant = AccessibleProgressIndicatorVariant.Linear,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_PROGRESS_INDICATOR),
                    color = extendedColors.accentForeground,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }

            if (!plaintextExportProgressLabel.isNullOrBlank()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = plaintextExportProgressLabel,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isExportingPlaintext) {
                        TextButton(
                            onClick = onCancelPlaintextExport,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CANCEL_BTN),
                        ) {
                            Text(stringResource(R.string.backup_cancel))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlaintextExportConfirmationDialog(
    onDismiss: () -> Unit,
    onConfirm: (
        format: PlaintextExportFormat,
        includeVaultAndTrash: Boolean,
        dateRange: ExportDateRangeFilter,
    ) -> Unit,
    canExportRealVault: Boolean = false,
    showVaultExportControls: Boolean = true,
    matchedMessageCount: Int? = null,
    isCountingMatches: Boolean = false,
    onPreviewCriteriaChanged: ((PlaintextExportFormat, Boolean, ExportDateRangeFilter) -> Unit)? = null,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    var selectedFormat by remember { mutableStateOf(PlaintextExportFormat.TXT) }
    var includeVaultAndTrash by remember { mutableStateOf(false) }
    var selectedDateRange by remember { mutableStateOf(ExportDateRangeFilter.allMessages()) }

    LaunchedEffect(canExportRealVault, showVaultExportControls) {
        if (!canExportRealVault || !showVaultExportControls) {
            includeVaultAndTrash = false
        }
    }
    val effectiveIncludeVaultAndTrash =
        includeVaultAndTrash && canExportRealVault && showVaultExportControls
    val canConfirmExport = !isCountingMatches && (matchedMessageCount == null || matchedMessageCount > 0)

    LaunchedEffect(selectedFormat, effectiveIncludeVaultAndTrash, selectedDateRange) {
        onPreviewCriteriaChanged?.invoke(selectedFormat, effectiveIncludeVaultAndTrash, selectedDateRange)
    }

    DestructiveActionConfirmDialog(
        title = stringResource(R.string.backup_export_plaintext_dialog_title),
        impactSummary = stringResource(R.string.backup_export_plaintext_dialog_warning),
        confirmLabel = stringResource(R.string.backup_export_plaintext_confirm_btn),
        cancelLabel = stringResource(R.string.backup_cancel),
        onConfirm = { onConfirm(selectedFormat, effectiveIncludeVaultAndTrash, selectedDateRange) },
        onDismiss = onDismiss,
        confirmEnabled = canConfirmExport,
        dialogTestTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_DIALOG,
        confirmTestTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN,
        extraContent = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    PlaintextExportFormat.entries.forEach { format ->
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
                                    ).testTag("export_format_${format.name.lowercase(Locale.ROOT)}"),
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

                if (showVaultExportControls) {
                    HorizontalDivider()

                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(MaterialTheme.shapes.small)
                                .toggleable(
                                    value = effectiveIncludeVaultAndTrash,
                                    enabled = canExportRealVault,
                                    role = Role.Checkbox,
                                    onValueChange = { checked ->
                                        if (canExportRealVault) {
                                            includeVaultAndTrash = checked
                                        }
                                    },
                                ).testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = effectiveIncludeVaultAndTrash,
                            onCheckedChange = null,
                            enabled = canExportRealVault,
                            colors =
                                CheckboxDefaults.colors(
                                    checkedColor = extendedColors.primaryAction.container,
                                    checkmarkColor = extendedColors.primaryAction.content,
                                    uncheckedColor = extendedColors.controlBorder,
                                ),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.backup_export_plaintext_include_vault),
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                if (canExportRealVault) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }

                    if (!canExportRealVault) {
                        Text(
                            text = stringResource(R.string.backup_export_plaintext_unlock_vault_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_VAULT_LOCKED_HINT),
                        )
                    }
                }

                HorizontalDivider()

                ExportDateRangeSelector(
                    selectedFilter = selectedDateRange,
                    onFilterChange = { selectedDateRange = it },
                )

                if (isCountingMatches || matchedMessageCount != null) {
                    PlaintextExportMatchCountBanner(
                        matchedMessageCount = matchedMessageCount,
                        isCountingMatches = isCountingMatches,
                    )
                }
            }
        },
    )
}

@Composable
private fun PlaintextExportMatchCountBanner(
    matchedMessageCount: Int?,
    isCountingMatches: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    when {
        isCountingMatches -> {
            val countingText = stringResource(R.string.backup_export_plaintext_counting_matches)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MATCH_COUNT_LOADING),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AccessibleProgressIndicator(
                    contentDescription = countingText,
                    variant = AccessibleProgressIndicatorVariant.Circular,
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = countingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        matchedMessageCount == 0 -> {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = colors.errorContainer,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_ZERO_MATCH_NOTICE),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = colors.onErrorContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.backup_export_plaintext_zero_match_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onErrorContainer,
                    )
                }
            }
        }

        matchedMessageCount != null -> {
            Text(
                text =
                    pluralStringResource(
                        R.plurals.backup_export_plaintext_match_count,
                        matchedMessageCount,
                        matchedMessageCount,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MATCH_COUNT),
            )
        }
    }
}

@Composable
internal fun DeleteAllCloudBackupsDialog(
    scopeMode: DriveSyncScopeMode,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val scopeLabel =
        when (scopeMode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> stringResource(R.string.backup_drive_scope_visible_title)
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> stringResource(R.string.backup_drive_scope_hidden_title)
        }
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.backup_delete_all_cloud_title),
        impactSummary = stringResource(R.string.backup_delete_all_cloud_body, scopeLabel),
        confirmLabel = stringResource(R.string.backup_delete_all_cloud_confirm),
        cancelLabel = stringResource(R.string.backup_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        dialogTestTag = BackupWaveU2TestTags.DELETE_ALL_CLOUD_CONFIRM_DIALOG,
        confirmTestTag = BackupWaveU2TestTags.DELETE_ALL_CLOUD_CONFIRM_BTN,
    )
}
