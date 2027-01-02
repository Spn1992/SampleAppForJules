package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout

@Suppress("LongParameterList")
@Composable
internal fun BlocklistTransferOverflowMenu(
    transferInProgress: Boolean,
    onOpenReport1909History: () -> Unit = {},
    onExportBlocklist: () -> Unit,
    onImportBlocklist: () -> Unit,
    isSystemBlocklistAvailable: Boolean = true,
    onImportSystemBlocklist: () -> Unit = {},
    onOpenStarterSpamPacks: () -> Unit = {},
    onOpenRuleSimulator: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    var showTransferMenu by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { showTransferMenu = true },
            modifier =
                Modifier
                    .size(48.dp)
                    .testTag("blocking_more_options_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = stringResource(R.string.blocking_more_options_cd),
                tint = colors.onSurface,
            )
        }
        DropdownMenu(
            expanded = showTransferMenu,
            onDismissRequest = { showTransferMenu = false },
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.blocking_rule_simulator_menu_item)) },
                onClick = {
                    showTransferMenu = false
                    onOpenRuleSimulator()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_rule_simulator_menu_item"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.blocking_starter_packs_menu_item)) },
                enabled = !transferInProgress,
                onClick = {
                    showTransferMenu = false
                    onOpenStarterSpamPacks()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_starter_packs_menu_item"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.blocking_report_1909_history_title)) },
                onClick = {
                    showTransferMenu = false
                    onOpenReport1909History()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_open_report_1909_history_menu_item"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.blocking_export_blocklist)) },
                enabled = !transferInProgress,
                onClick = {
                    showTransferMenu = false
                    onExportBlocklist()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_export_blocklist_menu_item"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.blocking_import_blocklist)) },
                enabled = !transferInProgress,
                onClick = {
                    showTransferMenu = false
                    onImportBlocklist()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_import_blocklist_menu_item"),
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text =
                            if (isSystemBlocklistAvailable) {
                                stringResource(R.string.blocking_import_system_blocklist)
                            } else {
                                stringResource(R.string.blocking_import_system_blocklist_unavailable_suffix)
                            },
                    )
                },
                enabled = !transferInProgress && isSystemBlocklistAvailable,
                onClick = {
                    showTransferMenu = false
                    onImportSystemBlocklist()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_import_system_blocklist_menu_item"),
            )
        }
    }
}

@Composable
internal fun resolveStatusBannerMessage(state: BlockingUiState): String? =
    state.statusBannerRes?.resolve()
        ?: state.statusBannerTransfer?.takeIf { state.statusBannerMessage != null }?.resolve()
        ?: state.statusBannerMessage

@Composable
internal fun BlocklistTransferBanner.resolve(): String =
    when (this) {
        is BlocklistTransferBanner.ExportSuccess -> {
            val rulesText = pluralStringResource(R.plurals.blocking_count_block_rules, rulesCount, rulesCount)
            val trustedText =
                pluralStringResource(
                    R.plurals.blocking_count_trusted_senders,
                    trustedSendersCount,
                    trustedSendersCount,
                )
            stringResource(R.string.blocking_status_export_success_format, rulesText, trustedText)
        }

        is BlocklistTransferBanner.ImportSuccess -> resolveImportSuccessBanner()
        is BlocklistTransferBanner.Error -> stringResource(reason.errorStringRes())
    }

@Composable
private fun BlocklistTransferBanner.ImportSuccess.resolveImportSuccessBanner(): String {
    val rulesText =
        pluralStringResource(R.plurals.blocking_count_block_rules, appliedRulesCount, appliedRulesCount)
    val trustedText =
        pluralStringResource(
            R.plurals.blocking_count_trusted_senders,
            appliedTrustedSendersCount,
            appliedTrustedSendersCount,
        )
    val skippedParts =
        buildList {
            if (duplicateCount > 0) {
                add(pluralStringResource(R.plurals.blocking_count_duplicates, duplicateCount, duplicateCount))
            }
            if (skippedInvalidCount > 0) {
                add(pluralStringResource(R.plurals.blocking_count_invalid, skippedInvalidCount, skippedInvalidCount))
            }
        }
    return when {
        mode == BlocklistImportMode.REPLACE && skippedParts.isNotEmpty() ->
            stringResource(
                R.string.blocking_status_import_replace_with_skipped_format,
                rulesText,
                trustedText,
                skippedParts.joinToString(", "),
            )

        mode == BlocklistImportMode.REPLACE ->
            stringResource(R.string.blocking_status_import_replace_success_format, rulesText, trustedText)

        skippedParts.isNotEmpty() ->
            stringResource(
                R.string.blocking_status_import_merge_with_skipped_format,
                rulesText,
                trustedText,
                skippedParts.joinToString(", "),
            )

        else ->
            stringResource(R.string.blocking_status_import_merge_success_format, rulesText, trustedText)
    }
}

private fun BlocklistTransferErrorReason.errorStringRes(): Int =
    when (this) {
        BlocklistTransferErrorReason.EMPTY_FILE -> R.string.blocking_error_import_empty
        BlocklistTransferErrorReason.FILE_TOO_LARGE -> R.string.blocking_error_import_too_large
        BlocklistTransferErrorReason.TOO_MANY_ROWS -> R.string.blocking_error_import_too_many_rows
        BlocklistTransferErrorReason.UNSUPPORTED_SCHEMA_VERSION -> R.string.blocking_error_import_unsupported_version
        BlocklistTransferErrorReason.MALFORMED_JSON -> R.string.blocking_error_import_malformed_json
        BlocklistTransferErrorReason.UNREADABLE_STREAM -> R.string.blocking_error_import_unreadable
        BlocklistTransferErrorReason.EXPORT_WRITE_FAILED -> R.string.blocking_error_export_failed
        BlocklistTransferErrorReason.APPLY_FAILED -> R.string.blocking_error_import_apply_failed
    }

@Suppress("LongMethod")
@Composable
internal fun BlocklistImportPreviewOverlay(
    preview: BlocklistImportPreviewData,
    selectedMode: BlocklistImportMode,
    isApplying: Boolean,
    onSelectMode: (BlocklistImportMode) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isSystemImport = preview.parsed.format == BlocklistImportFormat.SYSTEM_BLOCKLIST
    val effectiveMode = if (isSystemImport) BlocklistImportMode.MERGE else selectedMode
    val counts = preview.countsFor(effectiveMode)
    val formatLabelRes =
        when (preview.parsed.format) {
            BlocklistImportFormat.JSON -> R.string.blocking_import_preview_format_json
            BlocklistImportFormat.TXT -> R.string.blocking_import_preview_format_txt
            BlocklistImportFormat.CSV -> R.string.blocking_import_preview_format_csv
            BlocklistImportFormat.SYSTEM_BLOCKLIST -> R.string.blocking_import_preview_format_system
        }
    val hasValidEntries = preview.parsed.rules.isNotEmpty() || preview.parsed.trustedSenders.isNotEmpty()
    val canConfirm = !isApplying && hasValidEntries

    MySmsModalBottomSheet(
        onDismissRequest = { if (!isApplying) onDismiss() },
        allowScrimDismiss = !isApplying,
        containerColor = colors.surfaceContainerLowest,
        testTag = "blocklist_import_preview_overlay",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding()
                    .testTag("blocklist_import_preview_card"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.blocking_import_preview_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(formatLabelRes),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.testTag("blocklist_import_preview_format"),
            )
            ImportPreviewCountsCard(counts = counts, selectedMode = effectiveMode)
            if (!hasValidEntries) {
                AccessibleInlineStatusText(
                    text = stringResource(R.string.blocking_import_preview_empty_notice),
                    style = MaterialTheme.typography.bodySmall,
                    tone = AccessibleInlineStatusTone.Error,
                    liveRegionMode = LiveRegionMode.Polite,
                    modifier = Modifier.testTag("blocklist_import_preview_empty_notice"),
                )
            }
            if (!isSystemImport) {
                ImportModeSelectorSection(
                    selectedMode = effectiveMode,
                    enabled = !isApplying,
                    onSelectMode = onSelectMode,
                )
            }
            ImportPreviewActionRow(
                selectedMode = effectiveMode,
                isApplying = isApplying,
                canConfirm = canConfirm,
                onConfirm = onConfirm,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun ImportPreviewCountsCard(
    counts: BlocklistImportModeCounts,
    selectedMode: BlocklistImportMode,
) {
    val colors = MaterialTheme.colorScheme
    val rulesLabel =
        if (selectedMode == BlocklistImportMode.MERGE) {
            stringResource(R.string.blocking_import_preview_new_rules_label)
        } else {
            stringResource(R.string.blocking_import_preview_replace_rules_label)
        }
    val trustedLabel =
        if (selectedMode == BlocklistImportMode.MERGE) {
            stringResource(R.string.blocking_import_preview_new_trusted_label)
        } else {
            stringResource(R.string.blocking_import_preview_replace_trusted_label)
        }
    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ImportPreviewCountRow(
                label = rulesLabel,
                count = counts.newRulesCount,
                valueTestTag = "blocklist_import_count_rules",
            )
            ImportPreviewCountRow(
                label = trustedLabel,
                count = counts.newTrustedSendersCount,
                valueTestTag = "blocklist_import_count_trusted",
            )
            ImportPreviewCountRow(
                label = stringResource(R.string.blocking_import_preview_duplicates_label),
                count = counts.duplicateCount,
                valueTestTag = "blocklist_import_count_duplicates",
            )
            ImportPreviewCountRow(
                label = stringResource(R.string.blocking_import_preview_invalid_label),
                count = counts.skippedInvalidCount,
                valueTestTag = "blocklist_import_count_invalid",
            )
        }
    }
}

@Composable
private fun ImportPreviewCountRow(
    label: String,
    count: Int,
    valueTestTag: String,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
            modifier = Modifier.testTag(valueTestTag),
        )
    }
}

@Composable
private fun ImportModeSelectorSection(
    selectedMode: BlocklistImportMode,
    enabled: Boolean,
    onSelectMode: (BlocklistImportMode) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.blocking_import_mode_label),
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurface,
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            RadioChip(
                selected = selectedMode == BlocklistImportMode.MERGE,
                onClick = { onSelectMode(BlocklistImportMode.MERGE) },
                label = { Text(stringResource(R.string.blocking_import_mode_merge)) },
                enabled = enabled,
                modifier = Modifier.testTag("blocklist_import_mode_merge"),
            )
            RadioChip(
                selected = selectedMode == BlocklistImportMode.REPLACE,
                onClick = { onSelectMode(BlocklistImportMode.REPLACE) },
                label = { Text(stringResource(R.string.blocking_import_mode_replace)) },
                enabled = enabled,
                modifier = Modifier.testTag("blocklist_import_mode_replace"),
            )
        }
        val modeHintRes =
            if (selectedMode == BlocklistImportMode.MERGE) {
                R.string.blocking_import_mode_merge_hint
            } else {
                R.string.blocking_import_mode_replace_hint
            }
        Text(
            text = stringResource(modeHintRes),
            style = MaterialTheme.typography.bodySmall,
            color = if (selectedMode == BlocklistImportMode.REPLACE) colors.error else colors.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("blocklist_import_mode_hint"),
        )
    }
}

@Composable
private fun ImportPreviewActionRow(
    selectedMode: BlocklistImportMode,
    isApplying: Boolean,
    canConfirm: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isReplace = selectedMode == BlocklistImportMode.REPLACE
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(
            onClick = onDismiss,
            enabled = !isApplying,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("blocklist_import_cancel_button"),
        ) {
            Text(stringResource(R.string.blocking_cancel))
        }
        Button(
            onClick = onConfirm,
            enabled = canConfirm,
            shape = CircleShape,
            colors =
                if (isReplace) {
                    ButtonDefaults.buttonColors(
                        containerColor = colors.error,
                        contentColor = colors.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("blocklist_import_confirm_button"),
        ) {
            Text(
                text =
                    when {
                        isApplying -> stringResource(R.string.blocking_import_applying)
                        isReplace -> stringResource(R.string.blocking_import_confirm_replace_cta)
                        else -> stringResource(R.string.blocking_import_confirm_merge_cta)
                    },
            )
        }
    }
}
