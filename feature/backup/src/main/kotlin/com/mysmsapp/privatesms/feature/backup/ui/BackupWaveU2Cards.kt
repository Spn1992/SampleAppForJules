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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangeSelector
import com.mysmsapp.privatesms.core.designsystem.component.ExportMatchCountBanner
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
    const val SCHEDULE_BATTERY_NOT_LOW_SWITCH = "schedule_battery_not_low_switch"
    const val SCHEDULE_DEVICE_IDLE_SWITCH = "schedule_device_idle_switch"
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
    const val EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX = "backup_export_plaintext_include_mms_media_checkbox"
    const val EXPORT_PLAINTEXT_MMS_MEDIA_SIZE_NOTE = "backup_export_plaintext_mms_media_size_note"
    const val EXPORT_PLAINTEXT_MMS_MEDIA_OMISSION_WARNING = "backup_export_plaintext_mms_media_omission_warning"
    const val EXPORT_PLAINTEXT_CONFIRM_BTN = "backup_export_plaintext_confirm_btn"
    const val EXPORT_PLAINTEXT_MATCH_COUNT_LOADING = "backup_export_plaintext_match_count_loading"
    const val EXPORT_PLAINTEXT_MATCH_COUNT = "backup_export_plaintext_match_count"
    const val EXPORT_PLAINTEXT_ZERO_MATCH_NOTICE = "backup_export_plaintext_zero_match_notice"
    const val EXPORT_PLAINTEXT_CONVERSATIONS_ROW = "backup_export_plaintext_conversations_row"
    const val EXPORT_PLAINTEXT_CONVERSATIONS_CHOOSE_BTN = "backup_export_plaintext_conversations_choose_btn"
    const val EXPORT_PLAINTEXT_CONVERSATION_PICKER_SHEET = "backup_export_plaintext_conversation_picker_sheet"
    const val EXPORT_PLAINTEXT_CONVERSATION_SEARCH_INPUT = "backup_export_plaintext_conversation_search_input"
    const val EXPORT_PLAINTEXT_CONVERSATION_ALL_BTN = "backup_export_plaintext_conversation_all_btn"
    const val EXPORT_PLAINTEXT_CONVERSATION_APPLY_BTN = "backup_export_plaintext_conversation_apply_btn"
    const val EXPORT_PLAINTEXT_CONVERSATION_ERROR_BOX = "backup_export_plaintext_conversation_error_box"
    const val EXPORT_PLAINTEXT_CONVERSATION_RETRY_BTN = "backup_export_plaintext_conversation_retry_btn"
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
    showTitle: Boolean = true,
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
            if (showTitle) {
                Text(
                    text = stringResource(R.string.backup_content_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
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
                onUpdateSelection = onUpdateSelection,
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
    showTitle: Boolean = true,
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
            if (showTitle) {
                Text(
                    text = stringResource(R.string.backup_import_export_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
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
        includeMmsMedia: Boolean,
    ) -> Unit,
    canExportRealVault: Boolean = false,
    showVaultExportControls: Boolean = true,
    matchedMessageCount: Int? = null,
    isCountingMatches: Boolean = false,
    onPreviewCriteriaChanged: ((PlaintextExportFormat, Boolean, ExportDateRangeFilter) -> Unit)? = null,
    selectedThreadIds: Set<Long> = emptySet(),
    onOpenConversationPicker: ((Boolean) -> Unit)? = null,
    onPreviewCriteriaWithConversationsChanged: (
        (PlaintextExportFormat, Boolean, ExportDateRangeFilter, Set<Long>) -> Unit
    )? = null,
    onConfirmWithConversations: (
        (
            format: PlaintextExportFormat,
            includeVaultAndTrash: Boolean,
            dateRange: ExportDateRangeFilter,
            includeMmsMedia: Boolean,
            includedThreadIds: Set<Long>,
        ) -> Unit
    )? = null,
) {
    var selectedFormat by rememberSaveable { mutableStateOf(PlaintextExportFormat.TXT) }
    var includeVaultAndTrash by rememberSaveable { mutableStateOf(false) }
    var includeMmsMedia by rememberSaveable { mutableStateOf(true) }
    var selectedDateRange by rememberSaveable(stateSaver = ExportDateRangeFilterSaver) {
        mutableStateOf(ExportDateRangeFilter.allMessages())
    }

    LaunchedEffect(canExportRealVault, showVaultExportControls) {
        if (!canExportRealVault || !showVaultExportControls) {
            includeVaultAndTrash = false
        }
    }
    val effectiveIncludeVaultAndTrash =
        includeVaultAndTrash && canExportRealVault && showVaultExportControls
    val effectiveIncludeMmsMedia = selectedFormat == PlaintextExportFormat.XML && includeMmsMedia
    val canConfirmExport = !isCountingMatches && (matchedMessageCount == null || matchedMessageCount > 0)

    LaunchedEffect(selectedFormat, effectiveIncludeVaultAndTrash, selectedDateRange, selectedThreadIds) {
        if (onPreviewCriteriaWithConversationsChanged != null) {
            onPreviewCriteriaWithConversationsChanged(
                selectedFormat,
                effectiveIncludeVaultAndTrash,
                selectedDateRange,
                selectedThreadIds,
            )
        } else {
            onPreviewCriteriaChanged?.invoke(selectedFormat, effectiveIncludeVaultAndTrash, selectedDateRange)
        }
    }

    DestructiveActionConfirmDialog(
        title = stringResource(R.string.backup_export_plaintext_dialog_title),
        impactSummary = stringResource(R.string.backup_export_plaintext_dialog_warning),
        confirmLabel = stringResource(R.string.backup_export_plaintext_confirm_btn),
        cancelLabel = stringResource(R.string.backup_cancel),
        onConfirm = {
            if (onConfirmWithConversations != null) {
                onConfirmWithConversations(
                    selectedFormat,
                    effectiveIncludeVaultAndTrash,
                    selectedDateRange,
                    effectiveIncludeMmsMedia,
                    selectedThreadIds,
                )
            } else {
                onConfirm(
                    selectedFormat,
                    effectiveIncludeVaultAndTrash,
                    selectedDateRange,
                    effectiveIncludeMmsMedia,
                )
            }
        },
        onDismiss = onDismiss,
        confirmEnabled = canConfirmExport,
        dialogTestTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_DIALOG,
        confirmTestTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN,
        extraContent = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ExportFormatRadioGroup(
                    formats = PlaintextExportFormat.entries,
                    selectedFormat = selectedFormat,
                    onSelectFormat = { selectedFormat = it },
                    testTagPrefix = "export_format_",
                )

                if (selectedFormat == PlaintextExportFormat.XML) {
                    XmlMmsMediaOptionSection(
                        includeMmsMedia = includeMmsMedia,
                        onIncludeMmsMediaChange = { includeMmsMedia = it },
                    )
                }

                if (showVaultExportControls) {
                    PlaintextExportVaultToggleSection(
                        effectiveIncludeVaultAndTrash = effectiveIncludeVaultAndTrash,
                        canExportRealVault = canExportRealVault,
                        onIncludeVaultChange = { includeVaultAndTrash = it },
                    )
                }

                HorizontalDivider()

                BackupConversationFilterSummaryRow(
                    selectedThreadIds = selectedThreadIds,
                    buttonTestTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATIONS_CHOOSE_BTN,
                    rowTestTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATIONS_ROW,
                    onOpenConversationPicker = { onOpenConversationPicker?.invoke(effectiveIncludeVaultAndTrash) },
                )

                HorizontalDivider()

                ExportDateRangeSelector(
                    selectedFilter = selectedDateRange,
                    onFilterChange = { selectedDateRange = it },
                )

                PlaintextMatchCountSection(
                    matchedMessageCount = matchedMessageCount,
                    isCountingMatches = isCountingMatches,
                    hasConversationFilter = selectedThreadIds.isNotEmpty(),
                    hasDateFilter = !selectedDateRange.isUnfiltered,
                )
            }
        },
    )
}

@Composable
private fun PlaintextExportVaultToggleSection(
    effectiveIncludeVaultAndTrash: Boolean,
    canExportRealVault: Boolean,
    onIncludeVaultChange: (Boolean) -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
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
                            onIncludeVaultChange(checked)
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

internal val PlaintextExportConversationPickerTags =
    ConversationSelectionPickerTags(
        sheetTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_PICKER_SHEET,
        searchInputTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_SEARCH_INPUT,
        itemTagPrefix = "plaintext_export_conversation_item_",
        allButtonTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_ALL_BTN,
        applyButtonTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_APPLY_BTN,
        errorBoxTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_ERROR_BOX,
        retryButtonTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_RETRY_BTN,
    )

private const val EXPORT_DATE_RANGE_PRESET_INDEX = 0
private const val EXPORT_DATE_RANGE_START_INDEX = 1
private const val EXPORT_DATE_RANGE_END_INDEX = 2

internal val ExportDateRangeFilterSaver: Saver<ExportDateRangeFilter, Any> =
    listSaver(
        save = { filter ->
            listOf(
                filter.preset.name,
                filter.startEpochMs,
                filter.endEpochMs,
            )
        },
        restore = { restored ->
            val presetName = restored.getOrNull(EXPORT_DATE_RANGE_PRESET_INDEX) as? String
            val preset =
                presetName?.let { name -> ExportDateRangePreset.entries.firstOrNull { it.name == name } }
                    ?: ExportDateRangePreset.ALL_MESSAGES
            ExportDateRangeFilter(
                preset = preset,
                startEpochMs = restored.getOrNull(EXPORT_DATE_RANGE_START_INDEX) as? Long,
                endEpochMs = restored.getOrNull(EXPORT_DATE_RANGE_END_INDEX) as? Long,
            )
        },
    )

@Composable
internal fun ExportFormatRadioGroup(
    formats: List<PlaintextExportFormat>,
    selectedFormat: PlaintextExportFormat,
    onSelectFormat: (PlaintextExportFormat) -> Unit,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Column(
        modifier = modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        formats.forEach { format ->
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
                            onClick = { onSelectFormat(format) },
                        ).testTag("$testTagPrefix${format.name.lowercase(Locale.ROOT)}"),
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
}

@Composable
private fun PlaintextMatchCountSection(
    matchedMessageCount: Int?,
    isCountingMatches: Boolean,
    hasConversationFilter: Boolean,
    hasDateFilter: Boolean,
) {
    val zeroMatchNotice =
        when {
            hasConversationFilter && hasDateFilter ->
                stringResource(R.string.backup_export_plaintext_zero_match_conversations_and_date)
            hasConversationFilter ->
                stringResource(R.string.backup_export_plaintext_zero_match_conversations)
            else ->
                stringResource(
                    com.mysmsapp.privatesms.core.designsystem.R.string.export_match_count_zero_notice,
                )
        }
    ExportMatchCountBanner(
        matchedMessageCount = matchedMessageCount,
        isCountingMatches = isCountingMatches,
        zeroMatchText = zeroMatchNotice,
        loadingTestTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_MATCH_COUNT_LOADING,
        zeroMatchTestTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_ZERO_MATCH_NOTICE,
        matchCountTestTag = BackupWaveU2TestTags.EXPORT_PLAINTEXT_MATCH_COUNT,
    )
}

@Composable
private fun XmlMmsMediaOptionSection(
    includeMmsMedia: Boolean,
    onIncludeMmsMediaChange: (Boolean) -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    HorizontalDivider()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .toggleable(
                    value = includeMmsMedia,
                    role = Role.Checkbox,
                    onValueChange = onIncludeMmsMediaChange,
                ).testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = includeMmsMedia,
            onCheckedChange = null,
            colors =
                CheckboxDefaults.colors(
                    checkedColor = extendedColors.primaryAction.container,
                    checkmarkColor = extendedColors.primaryAction.content,
                    uncheckedColor = extendedColors.controlBorder,
                ),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.backup_export_plaintext_include_mms_media),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
    if (includeMmsMedia) {
        AccessibleInlineStatusText(
            text = stringResource(R.string.backup_export_plaintext_include_mms_media_size_note),
            style = MaterialTheme.typography.labelSmall,
            tone = AccessibleInlineStatusTone.Neutral,
            liveRegionMode = LiveRegionMode.Polite,
            modifier = Modifier.testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_SIZE_NOTE),
        )
    } else {
        AccessibleInlineStatusText(
            text = stringResource(R.string.backup_export_plaintext_exclude_mms_media_warning),
            style = MaterialTheme.typography.labelSmall,
            tone = AccessibleInlineStatusTone.Error,
            liveRegionMode = LiveRegionMode.Polite,
            modifier = Modifier.testTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_OMISSION_WARNING),
        )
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
