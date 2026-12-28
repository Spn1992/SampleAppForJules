@file:Suppress("TooManyFunctions", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsChipFlowRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
import com.mysmsapp.privatesms.core.model.TransactionDirection

private const val READY_PREVIEW_PAGE_SIZE = 10
private const val DUPLICATES_PREVIEW_PAGE_SIZE = 20
private const val ERRORS_PREVIEW_PAGE_SIZE = 25
private val ERROR_NUMERIC_AMOUNT_REGEX =
    Regex("(?:rs\\.?|inr|usd|eur|gbp|₹|\\$|€|£|¥|₩|₫)?\\s*[+-]?\\d[\\d,]*(?:\\.\\d+)?", RegexOption.IGNORE_CASE)

internal object PassbookCsvImportTestTags {
    const val SHEET = "passbook_csv_import_sheet"
    const val CLOSE_BUTTON = "passbook_csv_import_close_btn"
    const val PICK_FILE_BUTTON = "passbook_csv_import_pick_file_btn"
    const val SUPPORTED_FORMATS_LABEL = "passbook_csv_import_supported_formats_label"
    const val CHOOSE_ANOTHER_FILE_BUTTON = "passbook_csv_import_choose_another_file_btn"
    const val TEMPLATE_BUTTON = "passbook_csv_import_template_btn"
    const val FEEDBACK_BANNER = "passbook_csv_import_feedback_banner"
    const val PREVIEW_BUTTON = "passbook_csv_import_preview_btn"
    const val EDIT_MAPPING_BUTTON = "passbook_csv_import_edit_mapping_btn"
    const val READY_SHOW_MORE_BUTTON = "passbook_csv_import_ready_show_more_btn"
    const val DUPLICATES_SHOW_MORE_BUTTON = "passbook_csv_import_duplicates_show_more_btn"
    const val ERRORS_SHOW_MORE_BUTTON = "passbook_csv_import_errors_show_more_btn"
    const val COMMIT_BUTTON = "passbook_csv_import_commit_btn"
    const val EXPORT_ERRORS_BUTTON = "passbook_csv_import_export_errors_btn"
    const val RESULT_SUMMARY = "passbook_csv_import_result_summary"
    const val DONE_BUTTON = "passbook_csv_import_done_btn"
    const val INVERT_SIGN_SWITCH = "passbook_csv_import_invert_sign_switch"

    fun undoBatchButton(batchId: String): String = "passbook_csv_import_undo_$batchId"

    fun readyRow(lineNumber: Int): String = "passbook_csv_import_ready_row_$lineNumber"

    fun duplicateCheckbox(lineNumber: Int): String = "passbook_csv_import_dup_checkbox_$lineNumber"

    fun errorRow(lineNumber: Int): String = "passbook_csv_import_error_row_$lineNumber"

    fun dateOrderChip(order: CsvDateOrder): String = "passbook_csv_import_date_order_${order.name.lowercase()}"

    fun columnPickerChip(
        fieldKey: String,
        index: Int?,
    ): String = "passbook_csv_import_picker_${fieldKey}_${index ?: "none"}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassbookCsvImportSheet(
    uiState: CsvImportUiState,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onPickCsvFile: () -> Unit,
    onDownloadTemplate: () -> Unit,
    onUpdateMapping: (CsvColumnMapping) -> Unit,
    onProceedToPreview: () -> Unit,
    onReturnToMapping: () -> Unit,
    onToggleDuplicateInclusion: (Int, Boolean) -> Unit,
    onConfirmCommit: () -> Unit,
    onUndoBatch: (String) -> Unit,
    onExportErrorReport: () -> Unit,
    onDismissFeedback: () -> Unit,
) {
    var pendingUndoBatch by remember { mutableStateOf<CsvImportBatchSummary?>(null) }
    var showDiscardConfirm by remember { mutableStateOf(false) }

    val hasUnsavedImportState =
        uiState.step == CsvImportWizardStep.COLUMN_MAPPING ||
            uiState.step == CsvImportWizardStep.PREVIEW
    val requestDismiss: () -> Unit = {
        when {
            uiState.isBusy -> Unit
            hasUnsavedImportState -> showDiscardConfirm = true
            else -> onDismiss()
        }
    }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        allowScrimDismiss = !uiState.isBusy,
        testTag = PassbookCsvImportTestTags.SHEET,
        securePolicy = SecureFlagPolicy.SecureOn,
        scrollable = true,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.passbook_csv_import_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                IconButton(
                    onClick = requestDismiss,
                    enabled = !uiState.isBusy,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag(PassbookCsvImportTestTags.CLOSE_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.passbook_csv_import_close_cd),
                    )
                }
            }

            Text(
                text = stringResource(R.string.passbook_csv_import_offline_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                text = stringResource(R.string.passbook_csv_import_supported_formats),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(PassbookCsvImportTestTags.SUPPORTED_FORMATS_LABEL),
            )

            uiState.feedback?.let { feedback ->
                CsvImportFeedbackBanner(
                    feedback = feedback,
                    onDismiss = onDismissFeedback,
                )
            }

            if (uiState.isBusy) {
                val busyText = stringResource(R.string.passbook_csv_import_busy)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp)
                            .semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            },
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AccessibleProgressIndicator(
                        contentDescription = busyText,
                        variant = AccessibleProgressIndicatorVariant.Circular,
                        modifier =
                            Modifier
                                .size(20.dp)
                                .decorativeSemantics(),
                        strokeWidth = 2.dp,
                    )
                    Text(
                        text = busyText,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            when (uiState.step) {
                CsvImportWizardStep.HOME ->
                    CsvImportHomeStep(
                        recentBatches = uiState.recentBatches,
                        isBusy = uiState.isBusy,
                        onPickCsvFile = onPickCsvFile,
                        onDownloadTemplate = onDownloadTemplate,
                        onRequestUndoBatch = { pendingUndoBatch = it },
                    )

                CsvImportWizardStep.COLUMN_MAPPING ->
                    uiState.preview?.let { preview ->
                        CsvImportColumnMappingStep(
                            preview = preview,
                            hideBalances = hideBalances,
                            isBusy = uiState.isBusy,
                            onUpdateMapping = onUpdateMapping,
                            onChooseAnotherFile = onPickCsvFile,
                            onProceedToPreview = onProceedToPreview,
                        )
                    }

                CsvImportWizardStep.PREVIEW ->
                    uiState.preview?.let { preview ->
                        CsvImportPreviewStep(
                            preview = preview,
                            hideBalances = hideBalances,
                            isBusy = uiState.isBusy,
                            onUpdateMapping = onUpdateMapping,
                            onReturnToMapping = onReturnToMapping,
                            onChooseAnotherFile = onPickCsvFile,
                            onToggleDuplicateInclusion = onToggleDuplicateInclusion,
                            onExportErrorReport = onExportErrorReport,
                            onConfirmCommit = onConfirmCommit,
                        )
                    }

                CsvImportWizardStep.RESULT ->
                    uiState.lastCommitResult?.let { result ->
                        CsvImportResultStep(
                            result = result,
                            errorCount = uiState.lastCommitErrors.size,
                            isBusy = uiState.isBusy,
                            onExportErrorReport = onExportErrorReport,
                            onRequestUndoBatch = { pendingUndoBatch = result.batch },
                            onDone = onDismiss,
                        )
                    }
            }
        }
    }

    if (showDiscardConfirm && !uiState.isBusy) {
        PassbookDiscardChangesDialog(
            onKeepEditing = { showDiscardConfirm = false },
            onDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
        )
    }

    pendingUndoBatch?.let { batch ->
        PrivateSmsAlertDialog(
            onDismissRequest = { pendingUndoBatch = null },
            title = stringResource(R.string.passbook_csv_import_undo_confirm_title),
            text = {
                Text(
                    stringResource(
                        R.string.passbook_csv_import_undo_confirm_body,
                        batch.importedCount,
                        batch.fileName,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingUndoBatch = null
                        onUndoBatch(batch.batchId)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.passbook_csv_import_undo_confirm_action))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingUndoBatch = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.passbook_cancel))
                }
            },
        )
    }
}

@Composable
private fun CsvImportFeedbackBanner(
    feedback: CsvImportFeedback,
    onDismiss: () -> Unit,
) {
    val message =
        when (feedback) {
            CsvImportFeedback.TemplateSaved -> stringResource(R.string.passbook_csv_import_feedback_template_saved)
            CsvImportFeedback.TemplateSaveFailed ->
                stringResource(R.string.passbook_csv_import_feedback_template_failed)
            is CsvImportFeedback.ErrorReportSaved ->
                stringResource(R.string.passbook_csv_import_feedback_error_report_saved, feedback.errorCount)
            CsvImportFeedback.ErrorReportSaveFailed ->
                stringResource(R.string.passbook_csv_import_feedback_error_report_failed)
            is CsvImportFeedback.BatchUndone ->
                stringResource(R.string.passbook_csv_import_feedback_batch_undone, feedback.deletedCount)
            CsvImportFeedback.ReadFileFailed -> stringResource(R.string.passbook_csv_import_feedback_read_failed)
            CsvImportFeedback.FileTooLarge -> stringResource(R.string.passbook_csv_import_feedback_file_too_large)
            CsvImportFeedback.EmptyFile -> stringResource(R.string.passbook_csv_import_feedback_empty_file)
            CsvImportFeedback.CommitFailed -> stringResource(R.string.passbook_csv_import_feedback_commit_failed)
        }
    val isError =
        feedback is CsvImportFeedback.TemplateSaveFailed ||
            feedback is CsvImportFeedback.ErrorReportSaveFailed ||
            feedback is CsvImportFeedback.ReadFileFailed ||
            feedback is CsvImportFeedback.FileTooLarge ||
            feedback is CsvImportFeedback.EmptyFile ||
            feedback is CsvImportFeedback.CommitFailed
    val severity =
        if (isError) {
            AccessibleStatusBannerSeverity.Error
        } else {
            AccessibleStatusBannerSeverity.Info
        }
    val dismissTextColor =
        if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }
    AccessibleStatusBanner(
        message = message,
        severity = severity,
        modifier = Modifier.testTag(PassbookCsvImportTestTags.FEEDBACK_BANNER),
        trailingContent = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(R.string.passbook_dismiss),
                    color = dismissTextColor,
                )
            }
        },
    )
}

@Composable
private fun CsvImportHomeStep(
    recentBatches: List<CsvImportBatchSummary>,
    isBusy: Boolean,
    onPickCsvFile: () -> Unit,
    onDownloadTemplate: () -> Unit,
    onRequestUndoBatch: (CsvImportBatchSummary) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = onPickCsvFile,
            enabled = !isBusy,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(PassbookCsvImportTestTags.PICK_FILE_BUTTON),
        ) {
            Icon(
                imageVector = Icons.Outlined.UploadFile,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.passbook_csv_import_pick_file_cta),
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        OutlinedButton(
            onClick = onDownloadTemplate,
            enabled = !isBusy,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(PassbookCsvImportTestTags.TEMPLATE_BUTTON),
        ) {
            Icon(
                imageVector = Icons.Outlined.Download,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.passbook_csv_import_template_cta),
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        Text(
            text = stringResource(R.string.passbook_csv_import_recent_batches_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )

        if (recentBatches.isEmpty()) {
            Text(
                text = stringResource(R.string.passbook_csv_import_recent_batches_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            recentBatches.forEach { batch ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = batch.fileName,
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text =
                                    stringResource(
                                        R.string.passbook_csv_import_batch_meta,
                                        stringResource(batch.sourcePreset.labelResId),
                                        batch.importedCount,
                                        batch.duplicateSkippedCount,
                                        batch.errorCount,
                                    ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val undoBatchCd =
                            stringResource(R.string.passbook_csv_import_undo_batch_cd, batch.fileName)
                        TextButton(
                            onClick = { onRequestUndoBatch(batch) },
                            enabled = !isBusy,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { contentDescription = undoBatchCd }
                                    .testTag(PassbookCsvImportTestTags.undoBatchButton(batch.batchId)),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Undo,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(R.string.passbook_csv_import_undo_batch_cta),
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CsvImportColumnMappingStep(
    preview: CsvImportDryRunPreview,
    hideBalances: Boolean,
    isBusy: Boolean,
    onUpdateMapping: (CsvColumnMapping) -> Unit,
    onChooseAnotherFile: () -> Unit,
    onProceedToPreview: () -> Unit,
) {
    val mapping = preview.mapping
    val hiddenAmountLabel = passbookHiddenAmountLabel()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.passbook_csv_import_mapping_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text =
                stringResource(
                    R.string.passbook_csv_import_mapping_subtitle,
                    preview.fileName,
                    stringResource(preview.detectedPreset.labelResId),
                ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (preview.sampleRows.isNotEmpty()) {
            val expandPreviewLines =
                LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
            val previewMaxLines = if (expandPreviewLines) Int.MAX_VALUE else 2
            val previewOverflow = if (expandPreviewLines) TextOverflow.Clip else TextOverflow.Ellipsis
            Text(
                text = stringResource(R.string.passbook_csv_import_mapping_sample_title),
                style = MaterialTheme.typography.labelMedium,
            )
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = preview.headers.joinToString(" | "),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = previewMaxLines,
                        overflow = previewOverflow,
                    )
                    preview.sampleRows.take(2).forEach { row ->
                        val displayedRow =
                            formatSampleRowForDisplay(
                                row = row,
                                mapping = mapping,
                                hideBalances = hideBalances,
                                hiddenAmountLabel = hiddenAmountLabel,
                            )
                        Text(
                            text = displayedRow.joinToString(" | "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = previewMaxLines,
                            overflow = previewOverflow,
                        )
                    }
                }
            }
        }

        CsvColumnPickerRow(
            label = stringResource(R.string.passbook_csv_import_mapping_date_label),
            headers = preview.headers,
            selectedIndex = mapping.dateColumnIndex,
            allowNone = false,
            fieldKey = "date",
            onSelect = { onUpdateMapping(mapping.copy(dateColumnIndex = it)) },
        )

        Text(
            text = stringResource(R.string.passbook_csv_import_mapping_date_order_label),
            style = MaterialTheme.typography.labelMedium,
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
        ) {
            CsvDateOrder.entries.forEach { order ->
                RadioChip(
                    selected = mapping.dateOrder == order,
                    onClick = { onUpdateMapping(mapping.copy(dateOrder = order)) },
                    label = { Text(stringResource(order.labelResId)) },
                    modifier = Modifier.testTag(PassbookCsvImportTestTags.dateOrderChip(order)),
                )
            }
        }

        CsvColumnPickerRow(
            label = stringResource(R.string.passbook_csv_import_mapping_merchant_label),
            headers = preview.headers,
            selectedIndex = mapping.merchantColumnIndex,
            allowNone = false,
            fieldKey = "merchant",
            onSelect = { onUpdateMapping(mapping.copy(merchantColumnIndex = it)) },
        )

        Text(
            text = stringResource(R.string.passbook_csv_import_mapping_amount_mode_label),
            style = MaterialTheme.typography.labelMedium,
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
        ) {
            RadioChip(
                selected = mapping.amountMode == CsvAmountMode.SINGLE_SIGNED,
                onClick = { onUpdateMapping(mapping.copy(amountMode = CsvAmountMode.SINGLE_SIGNED)) },
                label = { Text(stringResource(R.string.passbook_csv_import_mapping_amount_mode_single)) },
            )
            RadioChip(
                selected = mapping.amountMode == CsvAmountMode.SEPARATE_DEBIT_CREDIT,
                onClick = {
                    onUpdateMapping(
                        mapping.copy(
                            amountMode = CsvAmountMode.SEPARATE_DEBIT_CREDIT,
                            invertSign = false,
                        ),
                    )
                },
                label = { Text(stringResource(R.string.passbook_csv_import_mapping_amount_mode_split)) },
            )
        }

        if (mapping.amountMode == CsvAmountMode.SINGLE_SIGNED) {
            CsvColumnPickerRow(
                label = stringResource(R.string.passbook_csv_import_mapping_amount_label),
                headers = preview.headers,
                selectedIndex = mapping.amountColumnIndex,
                allowNone = false,
                fieldKey = "amount",
                onSelect = { onUpdateMapping(mapping.copy(amountColumnIndex = it)) },
            )
            CsvColumnPickerRow(
                label = stringResource(R.string.passbook_csv_import_mapping_direction_label),
                headers = preview.headers,
                selectedIndex = mapping.directionColumnIndex,
                allowNone = true,
                fieldKey = "direction",
                onSelect = { onUpdateMapping(mapping.copy(directionColumnIndex = it)) },
            )
            PrivateSmsToggleRow(
                title = stringResource(R.string.passbook_csv_import_mapping_invert_sign),
                checked = mapping.invertSign,
                onCheckedChange = { onUpdateMapping(mapping.copy(invertSign = it)) },
                modifier = Modifier.testTag(PassbookCsvImportTestTags.INVERT_SIGN_SWITCH),
            )
        } else {
            CsvColumnPickerRow(
                label = stringResource(R.string.passbook_csv_import_mapping_debit_label),
                headers = preview.headers,
                selectedIndex = mapping.debitColumnIndex,
                allowNone = true,
                fieldKey = "debit",
                onSelect = { onUpdateMapping(mapping.copy(debitColumnIndex = it)) },
            )
            CsvColumnPickerRow(
                label = stringResource(R.string.passbook_csv_import_mapping_credit_label),
                headers = preview.headers,
                selectedIndex = mapping.creditColumnIndex,
                allowNone = true,
                fieldKey = "credit",
                onSelect = { onUpdateMapping(mapping.copy(creditColumnIndex = it)) },
            )
        }

        CsvColumnPickerRow(
            label = stringResource(R.string.passbook_csv_import_mapping_currency_label),
            headers = preview.headers,
            selectedIndex = mapping.currencyColumnIndex,
            allowNone = true,
            fieldKey = "currency",
            onSelect = { onUpdateMapping(mapping.copy(currencyColumnIndex = it)) },
        )
        CsvColumnPickerRow(
            label = stringResource(R.string.passbook_csv_import_mapping_institution_label),
            headers = preview.headers,
            selectedIndex = mapping.institutionColumnIndex,
            allowNone = true,
            fieldKey = "institution",
            onSelect = { onUpdateMapping(mapping.copy(institutionColumnIndex = it)) },
        )
        CsvColumnPickerRow(
            label = stringResource(R.string.passbook_csv_import_mapping_account_kind_label),
            headers = preview.headers,
            selectedIndex = mapping.accountKindColumnIndex,
            allowNone = true,
            fieldKey = "account_kind",
            onSelect = { onUpdateMapping(mapping.copy(accountKindColumnIndex = it)) },
        )
        CsvColumnPickerRow(
            label = stringResource(R.string.passbook_csv_import_mapping_account_last4_label),
            headers = preview.headers,
            selectedIndex = mapping.accountLast4ColumnIndex,
            allowNone = true,
            fieldKey = "account_last4",
            onSelect = { onUpdateMapping(mapping.copy(accountLast4ColumnIndex = it)) },
        )
        CsvColumnPickerRow(
            label = stringResource(R.string.passbook_csv_import_mapping_category_label),
            headers = preview.headers,
            selectedIndex = mapping.categoryColumnIndex,
            allowNone = true,
            fieldKey = "category",
            onSelect = { onUpdateMapping(mapping.copy(categoryColumnIndex = it)) },
        )
        CsvColumnPickerRow(
            label = stringResource(R.string.passbook_csv_import_mapping_rrn_label),
            headers = preview.headers,
            selectedIndex = mapping.rrnColumnIndex,
            allowNone = true,
            fieldKey = "rrn",
            onSelect = { onUpdateMapping(mapping.copy(rrnColumnIndex = it)) },
        )
        CsvColumnPickerRow(
            label = stringResource(R.string.passbook_csv_import_mapping_note_label),
            headers = preview.headers,
            selectedIndex = mapping.noteColumnIndex,
            allowNone = true,
            fieldKey = "note",
            onSelect = { onUpdateMapping(mapping.copy(noteColumnIndex = it)) },
        )

        OutlinedButton(
            onClick = onChooseAnotherFile,
            enabled = !isBusy,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(PassbookCsvImportTestTags.CHOOSE_ANOTHER_FILE_BUTTON),
        ) {
            Text(stringResource(R.string.passbook_csv_import_choose_another_file_cta))
        }

        Button(
            onClick = onProceedToPreview,
            enabled = !isBusy && mapping.isReadyForPreview,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(PassbookCsvImportTestTags.PREVIEW_BUTTON),
        ) {
            Text(stringResource(R.string.passbook_csv_import_preview_cta))
        }
    }
}

@Composable
private fun CsvColumnPickerRow(
    label: String,
    headers: List<String>,
    selectedIndex: Int?,
    allowNone: Boolean,
    fieldKey: String,
    onSelect: (Int?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 6.dp,
            verticalSpacing = 6.dp,
        ) {
            if (allowNone) {
                val noneLabel = stringResource(R.string.passbook_csv_import_mapping_none)
                RadioChip(
                    selected = selectedIndex == null,
                    onClick = { onSelect(null) },
                    label = { Text(noneLabel) },
                    modifier =
                        Modifier
                            .accessibleLabelWithContext(
                                visibleLabel = noneLabel,
                                supplementalContext = label,
                            ).testTag(PassbookCsvImportTestTags.columnPickerChip(fieldKey, null)),
                )
            }
            headers.forEachIndexed { index, header ->
                val chipLabel =
                    header.ifBlank {
                        stringResource(R.string.passbook_csv_import_column_fallback, index + 1)
                    }
                RadioChip(
                    selected = selectedIndex == index,
                    onClick = { onSelect(index) },
                    label = { Text(chipLabel) },
                    modifier =
                        Modifier
                            .accessibleLabelWithContext(
                                visibleLabel = chipLabel,
                                supplementalContext = label,
                            ).testTag(PassbookCsvImportTestTags.columnPickerChip(fieldKey, index)),
                )
            }
        }
    }
}

@Composable
private fun CsvImportPreviewStep(
    preview: CsvImportDryRunPreview,
    hideBalances: Boolean,
    isBusy: Boolean,
    onUpdateMapping: (CsvColumnMapping) -> Unit,
    onReturnToMapping: () -> Unit,
    onChooseAnotherFile: () -> Unit,
    onToggleDuplicateInclusion: (Int, Boolean) -> Unit,
    onExportErrorReport: () -> Unit,
    onConfirmCommit: () -> Unit,
) {
    val readyCandidates = remember(preview.candidates) { preview.candidates.filter { !it.isProbableDuplicate } }
    val duplicates = remember(preview.candidates) { preview.candidates.filter { it.isProbableDuplicate } }
    var visibleReadyCount by remember(preview) { mutableIntStateOf(READY_PREVIEW_PAGE_SIZE) }
    var visibleDuplicatesCount by remember(preview) { mutableIntStateOf(DUPLICATES_PREVIEW_PAGE_SIZE) }
    var visibleErrorsCount by remember(preview) { mutableIntStateOf(ERRORS_PREVIEW_PAGE_SIZE) }
    val hiddenAmountLabel = passbookHiddenAmountLabel()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.passbook_csv_import_preview_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text =
                        stringResource(
                            R.string.passbook_csv_import_mapping_subtitle,
                            preview.fileName,
                            stringResource(preview.detectedPreset.labelResId),
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (preview.detectedPreset.supportsColumnMapping) {
                TextButton(
                    onClick = onReturnToMapping,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookCsvImportTestTags.EDIT_MAPPING_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_csv_import_edit_mapping_cta))
                }
            }
        }

        if (preview.detectedPreset == CsvImportSourcePreset.QIF && preview.hasAmbiguousDates) {
            Text(
                text = stringResource(R.string.passbook_csv_import_qif_date_order_label),
                style = MaterialTheme.typography.labelMedium,
            )
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp,
            ) {
                CsvDateOrder.entries.forEach { order ->
                    RadioChip(
                        selected = preview.mapping.dateOrder == order,
                        onClick = { onUpdateMapping(preview.mapping.copy(dateOrder = order)) },
                        label = { Text(stringResource(order.labelResId)) },
                        modifier = Modifier.testTag(PassbookCsvImportTestTags.dateOrderChip(order)),
                    )
                }
            }
        }

        PrivateSmsChipFlowRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            CsvPreviewKpiPill(
                label = stringResource(R.string.passbook_csv_import_kpi_total),
                value = preview.totalDataRows.toString(),
            )
            CsvPreviewKpiPill(
                label = stringResource(R.string.passbook_csv_import_kpi_ready),
                value = preview.selectedToImportCount.toString(),
            )
            CsvPreviewKpiPill(
                label = stringResource(R.string.passbook_csv_import_kpi_duplicates),
                value = preview.probableDuplicateCount.toString(),
            )
            CsvPreviewKpiPill(
                label = stringResource(R.string.passbook_csv_import_kpi_errors),
                value = preview.errors.size.toString(),
            )
        }

        if (readyCandidates.isNotEmpty()) {
            Text(
                text = stringResource(R.string.passbook_csv_import_ready_title, readyCandidates.size),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            readyCandidates.take(visibleReadyCount).forEach { candidate ->
                CsvPreviewReadyRow(
                    candidate = candidate,
                    hideBalances = hideBalances,
                )
            }
            if (readyCandidates.size > visibleReadyCount) {
                val remaining = readyCandidates.size - visibleReadyCount
                val showMoreLabel = stringResource(R.string.passbook_csv_import_show_more_rows, remaining)
                val readySectionLabel = stringResource(R.string.passbook_csv_import_kpi_ready)
                TextButton(
                    onClick = { visibleReadyCount += READY_PREVIEW_PAGE_SIZE },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .accessibleLabelWithContext(
                                visibleLabel = showMoreLabel,
                                supplementalContext = readySectionLabel,
                            ).testTag(PassbookCsvImportTestTags.READY_SHOW_MORE_BUTTON),
                ) {
                    Text(showMoreLabel)
                }
            }
        }

        if (duplicates.isNotEmpty()) {
            Text(
                text = stringResource(R.string.passbook_csv_import_duplicates_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            duplicates.take(visibleDuplicatesCount).forEach { candidate ->
                val amountDisplay =
                    passbookMaskedAmountDisplay(
                        paise = candidate.amountPaise,
                        hideBalances = hideBalances,
                        currencyCode = candidate.currencyCode,
                    )
                val reasonLabel =
                    when (candidate.duplicateReason) {
                        CsvDuplicateMatchReason.RRN_MATCH ->
                            stringResource(R.string.passbook_csv_import_duplicate_reason_rrn)
                        CsvDuplicateMatchReason.SMS_OVERLAP ->
                            stringResource(R.string.passbook_csv_import_duplicate_reason_sms)
                        CsvDuplicateMatchReason.PREVIOUS_IMPORT_OVERLAP ->
                            stringResource(R.string.passbook_csv_import_duplicate_reason_previous)
                        CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE ->
                            stringResource(R.string.passbook_csv_import_duplicate_reason_intra)
                        null -> ""
                    }
                val titleText =
                    stringResource(
                        R.string.passbook_csv_import_row_line_merchant,
                        candidate.lineNumber,
                        candidate.merchantDisplayName,
                    )
                val visualSubtitle =
                    if (reasonLabel.isNotBlank()) {
                        "${amountDisplay.visualText} · $reasonLabel"
                    } else {
                        amountDisplay.visualText
                    }
                val spokenSubtitle =
                    if (reasonLabel.isNotBlank()) {
                        "${amountDisplay.spokenText} · $reasonLabel"
                    } else {
                        amountDisplay.spokenText
                    }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .toggleable(
                                value = candidate.includeInImport,
                                role = Role.Checkbox,
                                onValueChange = { checked ->
                                    onToggleDuplicateInclusion(candidate.lineNumber, checked)
                                },
                            ).testTag(PassbookCsvImportTestTags.duplicateCheckbox(candidate.lineNumber)),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = candidate.includeInImport,
                            onCheckedChange = null,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = titleText,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier =
                                    if (hideBalances) {
                                        Modifier.semantics { contentDescription = titleText }
                                    } else {
                                        Modifier
                                    },
                            )
                            PassbookMaskedText(
                                visualText = visualSubtitle,
                                spokenText = spokenSubtitle,
                                isMasked = hideBalances,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (duplicates.size > visibleDuplicatesCount) {
                val remaining = duplicates.size - visibleDuplicatesCount
                val showMoreLabel = stringResource(R.string.passbook_csv_import_show_more_rows, remaining)
                val duplicatesSectionLabel = stringResource(R.string.passbook_csv_import_kpi_duplicates)
                TextButton(
                    onClick = { visibleDuplicatesCount += DUPLICATES_PREVIEW_PAGE_SIZE },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .accessibleLabelWithContext(
                                visibleLabel = showMoreLabel,
                                supplementalContext = duplicatesSectionLabel,
                            ).testTag(PassbookCsvImportTestTags.DUPLICATES_SHOW_MORE_BUTTON),
                ) {
                    Text(showMoreLabel)
                }
            }
        }

        if (preview.errors.isNotEmpty()) {
            Text(
                text = stringResource(R.string.passbook_csv_import_errors_title, preview.errors.size),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { heading() },
            )
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    preview.errors.take(visibleErrorsCount).forEach { error ->
                        val displayedReason =
                            if (hideBalances) {
                                sanitizeCsvErrorReasonForHiddenBalances(
                                    reason = error.reason,
                                    hiddenAmountLabel = hiddenAmountLabel,
                                )
                            } else {
                                error.reason
                            }
                        Text(
                            text =
                                stringResource(
                                    R.string.passbook_csv_import_error_line_format,
                                    error.lineNumber,
                                    displayedReason,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.testTag(PassbookCsvImportTestTags.errorRow(error.lineNumber)),
                        )
                    }
                }
            }
            if (preview.errors.size > visibleErrorsCount) {
                val remaining = preview.errors.size - visibleErrorsCount
                val showMoreLabel = stringResource(R.string.passbook_csv_import_show_more_rows, remaining)
                val errorsSectionLabel = stringResource(R.string.passbook_csv_import_kpi_errors)
                TextButton(
                    onClick = { visibleErrorsCount += ERRORS_PREVIEW_PAGE_SIZE },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .accessibleLabelWithContext(
                                visibleLabel = showMoreLabel,
                                supplementalContext = errorsSectionLabel,
                            ).testTag(PassbookCsvImportTestTags.ERRORS_SHOW_MORE_BUTTON),
                ) {
                    Text(showMoreLabel)
                }
            }
            OutlinedButton(
                onClick = onExportErrorReport,
                enabled = !isBusy,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookCsvImportTestTags.EXPORT_ERRORS_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_csv_import_export_errors_cta))
            }
        }

        OutlinedButton(
            onClick = onChooseAnotherFile,
            enabled = !isBusy,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(PassbookCsvImportTestTags.CHOOSE_ANOTHER_FILE_BUTTON),
        ) {
            Text(stringResource(R.string.passbook_csv_import_choose_another_file_cta))
        }

        Button(
            onClick = onConfirmCommit,
            enabled = !isBusy && preview.selectedToImportCount > 0,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(PassbookCsvImportTestTags.COMMIT_BUTTON),
        ) {
            Text(stringResource(R.string.passbook_csv_import_commit_cta, preview.selectedToImportCount))
        }
    }
}

@Composable
private fun CsvPreviewReadyRow(
    candidate: CsvParsedRowCandidate,
    hideBalances: Boolean,
) {
    val formattedDate = PassbookDateFormatters.formatCashDate(candidate.occurredAtEpochMillis)
    val directionLabel =
        when (candidate.direction) {
            TransactionDirection.DEBIT -> stringResource(R.string.passbook_csv_import_direction_debit)
            TransactionDirection.CREDIT -> stringResource(R.string.passbook_csv_import_direction_credit)
            TransactionDirection.NEUTRAL -> stringResource(R.string.passbook_csv_import_direction_neutral)
            TransactionDirection.NOTICE -> stringResource(R.string.passbook_csv_import_direction_notice)
        }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookCsvImportTestTags.readyRow(candidate.lineNumber)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = candidate.merchantDisplayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text =
                        stringResource(
                            R.string.passbook_csv_import_ready_row_meta,
                            formattedDate,
                            directionLabel,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            PassbookMaskedAmountText(
                paise = candidate.amountPaise,
                hideBalances = hideBalances,
                currencyCode = candidate.currencyCode,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

private fun formatSampleRowForDisplay(
    row: List<String>,
    mapping: CsvColumnMapping,
    hideBalances: Boolean,
    hiddenAmountLabel: String,
): List<String> {
    if (!hideBalances) return row
    val amountColumnIndices =
        setOfNotNull(
            mapping.amountColumnIndex,
            mapping.debitColumnIndex,
            mapping.creditColumnIndex,
        )
    val nonAmountMappedIndices =
        setOfNotNull(
            mapping.dateColumnIndex,
            mapping.merchantColumnIndex,
            mapping.directionColumnIndex,
            mapping.currencyColumnIndex,
            mapping.institutionColumnIndex,
            mapping.accountKindColumnIndex,
            mapping.accountLast4ColumnIndex,
            mapping.paymentRailColumnIndex,
            mapping.stateColumnIndex,
            mapping.categoryColumnIndex,
            mapping.rrnColumnIndex,
            mapping.tagsColumnIndex,
            mapping.noteColumnIndex,
        )
    return row.mapIndexed { index, cell ->
        when {
            cell.isBlank() -> cell
            index in amountColumnIndices -> hiddenAmountLabel
            index !in nonAmountMappedIndices && PassbookCsvImportEngine.parseSignedAmountPaise(cell) != null ->
                hiddenAmountLabel
            else -> cell
        }
    }
}

private fun sanitizeCsvErrorReasonForHiddenBalances(
    reason: String,
    hiddenAmountLabel: String,
): String {
    val withoutQuotedSnippet =
        if (reason.contains(": '")) {
            reason.substringBefore(": '").trimEnd()
        } else {
            reason
        }
    return ERROR_NUMERIC_AMOUNT_REGEX.replace(withoutQuotedSnippet, hiddenAmountLabel)
}

@Composable
private fun CsvPreviewKpiPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.mergedSemanticGroup(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CsvImportResultStep(
    result: CsvImportCommitResult,
    errorCount: Int,
    isBusy: Boolean,
    onExportErrorReport: () -> Unit,
    onRequestUndoBatch: () -> Unit,
    onDone: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.passbook_csv_import_result_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        AccessibleInlineStatusText(
            text =
                stringResource(
                    R.string.passbook_csv_import_result_summary,
                    result.batch.importedCount,
                    result.batch.totalRows,
                    result.batch.fileName,
                    result.batch.duplicateSkippedCount,
                    result.batch.errorCount,
                ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            liveRegionMode = LiveRegionMode.Polite,
            modifier = Modifier.testTag(PassbookCsvImportTestTags.RESULT_SUMMARY),
        )

        if (errorCount > 0) {
            OutlinedButton(
                onClick = onExportErrorReport,
                enabled = !isBusy,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookCsvImportTestTags.EXPORT_ERRORS_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_csv_import_export_errors_cta))
            }
        }

        val undoBatchCd =
            stringResource(R.string.passbook_csv_import_undo_batch_cd, result.batch.fileName)
        OutlinedButton(
            onClick = onRequestUndoBatch,
            enabled = !isBusy,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = undoBatchCd }
                    .testTag(PassbookCsvImportTestTags.undoBatchButton(result.batch.batchId)),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Undo,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.passbook_csv_import_undo_batch_cta),
                modifier = Modifier.padding(start = 6.dp),
            )
        }

        Button(
            onClick = onDone,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(PassbookCsvImportTestTags.DONE_BUTTON),
        ) {
            Text(stringResource(R.string.passbook_csv_import_done_cta))
        }
    }
}
