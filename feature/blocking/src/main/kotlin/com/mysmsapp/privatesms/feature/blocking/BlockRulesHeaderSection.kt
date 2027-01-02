package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleListEmptyState
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsActionChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsBulkSelectionBar
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode

@Suppress("LongParameterList")
@Composable
internal fun BlockRulesHeaderSection(
    state: BlockingUiState,
    effectiveSpamStats: SpamProtectionStats = state.effectiveSpamStats,
    onOpenProtectionSheet: () -> Unit = {},
    onOpenRuleKindPicker: () -> Unit = {},
    onOpenRuleSimulator: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    isSelectionMode: Boolean = false,
    showSelectAction: Boolean = false,
    onToggleSelectionMode: () -> Unit = {},
) {
    val selectedKind = state.effectiveFilterKind
    val showSearchAndFilterControls =
        state.contentState is BlockingContentState.Populated ||
            state.contentState is BlockingContentState.FilteredEmpty

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ProtectionSummaryBar(
            stats = effectiveSpamStats,
            unknownSenderMode = state.unknownSenderQuarantineMode,
            isContactsPermissionGranted = state.isContactsPermissionGranted,
            onClick = onOpenProtectionSheet,
        )

        if (showSearchAndFilterControls) {
            AdaptiveActionRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .testTag("blocking_rules_action_row"),
                minWidthForInline = 328.dp,
                primaryAction = { searchModifier ->
                    PrivateSmsSearchField(
                        value = state.ruleSearchQuery,
                        onValueChange = onSearchQueryChange,
                        label = stringResource(R.string.blocking_rules_search_label),
                        placeholder = stringResource(R.string.blocking_rules_search_placeholder),
                        clearButtonContentDescription = stringResource(R.string.blocking_rules_search_clear_cd),
                        clearButtonTestTag = "blocking_rules_search_clear_btn",
                        shape = MaterialTheme.shapes.large,
                        colors = OutlinedTextFieldDefaults.colors(),
                        leadingIcon = Icons.Filled.Search,
                        clearIcon = Icons.Filled.Close,
                        singleLineLabelAndPlaceholder = true,
                        modifier =
                            searchModifier
                                .testTag("blocking_rules_search_input"),
                    )
                },
                secondaryAction = { buttonModifier ->
                    if (showSelectAction) {
                        TextButton(
                            onClick = onToggleSelectionMode,
                            modifier =
                                buttonModifier
                                    .heightIn(min = 48.dp)
                                    .testTag("blocking_rules_select_btn"),
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        if (isSelectionMode) {
                                            R.string.blocking_cancel
                                        } else {
                                            R.string.blocking_rules_select_cta
                                        },
                                    ),
                            )
                        }
                    }
                },
            )

            RuleKindFilterTriggerRow(
                selectedKind = selectedKind,
                onOpenRuleKindPicker = onOpenRuleKindPicker,
                onOpenRuleSimulator = onOpenRuleSimulator,
            )
        } else {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PrivateSmsActionChip(
                    onClick = onOpenRuleSimulator,
                    label = { Text(stringResource(R.string.blocking_rule_simulator_header_cta)) },
                    modifier = Modifier.testTag("blocking_header_test_message_button"),
                )
            }
        }
    }
}

@Composable
private fun ProtectionSummaryBar(
    stats: SpamProtectionStats,
    unknownSenderMode: UnknownSenderQuarantineMode,
    isContactsPermissionGranted: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val effectiveMode = if (isContactsPermissionGranted) unknownSenderMode else UnknownSenderQuarantineMode.OFF
    val unknownModeLabel =
        stringResource(
            when (effectiveMode) {
                UnknownSenderQuarantineMode.OFF -> R.string.blocking_quarantine_unknown_mode_off
                UnknownSenderQuarantineMode.LINKS_ONLY -> R.string.blocking_quarantine_unknown_mode_links_only
                UnknownSenderQuarantineMode.ALL -> R.string.blocking_quarantine_unknown_mode_all
            },
        )
    val activeRulesText =
        pluralStringResource(
            R.plurals.blocking_protection_bar_active_rules,
            stats.activeRulesCount,
            stats.activeRulesCount,
        )
    val blockedTotal = stats.ruleBlockedCount + stats.spamDetectedCount
    val blockedText =
        pluralStringResource(
            R.plurals.blocking_protection_bar_blocked_count,
            blockedTotal,
            blockedTotal,
        )
    val unknownStatusText =
        stringResource(
            R.string.blocking_protection_bar_unknown_status_format,
            unknownModeLabel,
        )
    val summaryText =
        stringResource(
            R.string.blocking_protection_bar_summary_format,
            activeRulesText,
            blockedText,
            unknownStatusText,
        )
    val openLabel = stringResource(R.string.blocking_protection_bar_open_cd)

    PrivateSmsInteractiveRowSurface(
        onClick = onClick,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .semantics { onClick(label = openLabel, action = null) }
                .testTag("blocking_protection_summary_bar"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Shield,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.blocking_protection_bar_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                )
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.testTag("blocking_protection_summary_bar_subtitle"),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun RuleKindFilterTriggerRow(
    selectedKind: BlockingRuleKind?,
    onOpenRuleKindPicker: () -> Unit,
    onOpenRuleSimulator: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isFiltered = selectedKind != null
    val activeKindLabel =
        if (selectedKind != null) {
            stringResource(selectedKind.labelRes)
        } else {
            stringResource(R.string.blocking_filter_all)
        }
    val openPickerLabel = stringResource(R.string.blocking_rule_type_picker_open_cd)
    val chipColors =
        if (isFiltered) {
            AssistChipDefaults.assistChipColors(
                containerColor = colors.secondaryContainer,
                labelColor = colors.onSecondaryContainer,
                leadingIconContentColor = colors.onSecondaryContainer,
                trailingIconContentColor = colors.onSecondaryContainer,
            )
        } else {
            AssistChipDefaults.assistChipColors()
        }
    val chipBorder =
        if (isFiltered) {
            AssistChipDefaults.assistChipBorder(
                enabled = true,
                borderColor = colors.primary,
                borderWidth = 1.5.dp,
            )
        } else {
            AssistChipDefaults.assistChipBorder(
                enabled = true,
                borderColor = LocalPrivateSmsExtendedColors.current.controlBorder,
                borderWidth = 1.dp,
            )
        }
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag("blocking_rule_kind_filter_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PrivateSmsActionChip(
            onClick = onOpenRuleKindPicker,
            label = {
                Text(
                    text = stringResource(R.string.blocking_rule_type_picker_chip_format, activeKindLabel),
                    fontWeight = if (isFiltered) FontWeight.SemiBold else FontWeight.Normal,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.FilterList,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            colors = chipColors,
            border = chipBorder,
            modifier =
                Modifier
                    .semantics { onClick(label = openPickerLabel, action = null) }
                    .testTag("blocking_rule_kind_filter_chip"),
        )
        PrivateSmsActionChip(
            onClick = onOpenRuleSimulator,
            label = { Text(stringResource(R.string.blocking_rule_simulator_header_cta)) },
            modifier = Modifier.testTag("blocking_header_test_message_button"),
        )
    }
}

@Suppress("LongParameterList")
@Composable
internal fun BlockRulesSelectionBar(
    selectedCount: Int,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onPauseSelected: () -> Unit,
    onResumeSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PrivateSmsBulkSelectionBar(
        selectedCountText =
            pluralStringResource(
                R.plurals.blocking_rules_selected_count,
                selectedCount,
                selectedCount,
            ),
        selectAllLabel = stringResource(R.string.blocking_rules_select_all_cta),
        clearSelectionLabel = stringResource(R.string.blocking_rules_clear_selection_cta),
        onSelectAll = onSelectAllVisible,
        onClearSelection = onClearSelection,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        barTestTag = "blocking_rules_selection_bar",
        selectedCountTestTag = "blocking_rules_selected_count",
        selectAllTestTag = "blocking_rules_select_all_btn",
        clearSelectionTestTag = "blocking_rules_clear_selection_btn",
    ) {
        PrivateSmsOutlinedButton(
            onClick = onPauseSelected,
            enabled = selectedCount > 0,
            modifier = Modifier.testTag("blocking_rules_bulk_pause_btn"),
        ) {
            Text(text = stringResource(R.string.blocking_rules_pause_selected_cta))
        }
        PrivateSmsOutlinedButton(
            onClick = onResumeSelected,
            enabled = selectedCount > 0,
            modifier = Modifier.testTag("blocking_rules_bulk_resume_btn"),
        ) {
            Text(text = stringResource(R.string.blocking_rules_resume_selected_cta))
        }
        PrivateSmsOutlinedButton(
            onClick = onDeleteSelected,
            enabled = selectedCount > 0,
            isError = true,
            modifier = Modifier.testTag("blocking_rules_bulk_delete_btn"),
        ) {
            Text(text = stringResource(R.string.blocking_rules_delete_selected_cta))
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun BlockRulesScrollableStateContainer(
    state: BlockingUiState,
    effectiveSpamStats: SpamProtectionStats = state.effectiveSpamStats,
    onOpenProtectionSheet: () -> Unit = {},
    onOpenRuleKindPicker: () -> Unit = {},
    onOpenRuleSimulator: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    bottomPadding: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = bottomPadding),
    ) {
        BlockRulesHeaderSection(
            state = state,
            effectiveSpamStats = effectiveSpamStats,
            onOpenProtectionSheet = onOpenProtectionSheet,
            onOpenRuleKindPicker = onOpenRuleKindPicker,
            onOpenRuleSimulator = onOpenRuleSimulator,
            onSearchQueryChange = onSearchQueryChange,
        )
        content()
    }
}

@Suppress("LongParameterList")
@Composable
internal fun BlockRulesEmptyStateContent(
    state: BlockingUiState,
    title: String,
    message: String,
    emptyStateTestTag: String,
    showStarterPacks: Boolean = false,
    onApplyStarterPack: (StarterSpamPackId) -> Unit = {},
    actions: @Composable ColumnScope.() -> Unit,
) {
    AccessibleListEmptyState(
        icon = Icons.Outlined.Block,
        title = title,
        message = message,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(emptyStateTestTag),
        actionContent = actions,
    )
    if (showStarterPacks) {
        StarterSpamPacksSection(
            applyingPackId = state.applyingStarterPackId,
            onApplyStarterPack = onApplyStarterPack,
            starterPackStatuses = state.starterPackStatuses,
        )
    }
}

@Composable
internal fun ConfirmBulkDeleteRulesDialog(
    ruleCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.blocking_confirm_bulk_delete_rules_title),
        impactSummary =
            pluralStringResource(
                R.plurals.blocking_confirm_bulk_delete_rules_body,
                ruleCount,
                ruleCount,
            ),
        confirmLabel =
            pluralStringResource(
                R.plurals.blocking_confirm_bulk_delete_rules_cta,
                ruleCount,
                ruleCount,
            ),
        cancelLabel = stringResource(R.string.blocking_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        dialogTestTag = "blocking_confirm_bulk_delete_rules_dialog",
        confirmTestTag = "blocking_confirm_bulk_delete_rules_confirm",
        dismissTestTag = "blocking_confirm_bulk_delete_rules_cancel",
    )
}
