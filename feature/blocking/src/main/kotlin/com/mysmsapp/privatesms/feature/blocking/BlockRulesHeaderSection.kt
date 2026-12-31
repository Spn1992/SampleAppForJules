package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleListEmptyState
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsBulkSelectionBar
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode

@Suppress("LongParameterList")
@Composable
internal fun BlockRulesHeaderSection(
    state: BlockingUiState,
    effectiveSpamStats: SpamProtectionStats = state.effectiveSpamStats,
    onSelectRuleKindFilter: (BlockingRuleKind?) -> Unit,
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit,
    onRequestContactsPermission: () -> Unit = {},
    onSelectUnknownSenderQuarantineMode: ((UnknownSenderQuarantineMode) -> Unit)? = null,
    onSearchQueryChange: (String) -> Unit = {},
    isSelectionMode: Boolean = false,
    showSelectAction: Boolean = false,
    onToggleSelectionMode: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val selectedKind = state.effectiveFilterKind
    Column(modifier = Modifier.fillMaxWidth()) {
        // Carrier-level delivery honesty notice
        Surface(
            color = colors.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, controlBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .testTag("blocking_carrier_honesty_card"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.blocking_carrier_honesty_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        if (state.contentState !is BlockingContentState.Error) {
            SpamProtectionSummaryCard(
                stats = effectiveSpamStats,
            )
            UnknownSenderQuarantineCard(
                mode = state.unknownSenderQuarantineMode,
                onSelectMode = { mode ->
                    if (onSelectUnknownSenderQuarantineMode != null) {
                        onSelectUnknownSenderQuarantineMode(mode)
                    } else {
                        onToggleQuarantineUnknownSenders(mode.isEnabled)
                    }
                },
                isContactsPermissionGranted = state.isContactsPermissionGranted,
                isContactsPermissionPermanentlyDenied = state.isContactsPermissionPermanentlyDenied,
                onRequestContactsPermission = onRequestContactsPermission,
            )
        }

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

        // Rule type filter row
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalSpacing = 8.dp,
            groupModifier = Modifier.testTag("blocking_rule_kind_filter_row"),
        ) {
            val isAllSelected = selectedKind == null
            RadioChip(
                selected = isAllSelected,
                onClick = { onSelectRuleKindFilter(null) },
                label = {
                    Text(
                        text = stringResource(R.string.blocking_filter_all),
                        fontWeight = if (isAllSelected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                },
                modifier = Modifier.testTag("blocking_filter_ALL"),
            )
            for (ruleKind in BlockingRuleKind.entries) {
                val isSelected = selectedKind == ruleKind
                RadioChip(
                    selected = isSelected,
                    onClick = { onSelectRuleKindFilter(ruleKind) },
                    label = {
                        Text(
                            text = stringResource(ruleKind.labelRes),
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                    modifier = Modifier.testTag("blocking_filter_${ruleKind.name}"),
                )
            }
        }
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
    onSelectRuleKindFilter: (BlockingRuleKind?) -> Unit,
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit,
    onRequestContactsPermission: () -> Unit = {},
    onSelectUnknownSenderQuarantineMode: ((UnknownSenderQuarantineMode) -> Unit)? = null,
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
            onSelectRuleKindFilter = onSelectRuleKindFilter,
            onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
            onSelectUnknownSenderQuarantineMode = onSelectUnknownSenderQuarantineMode,
            onRequestContactsPermission = onRequestContactsPermission,
            onSearchQueryChange = onSearchQueryChange,
        )
        content()
    }
}

@Suppress("LongParameterList")
@Composable
internal fun BlockRulesEmptyStateWithAllowlist(
    state: BlockingUiState,
    title: String,
    message: String,
    emptyStateTestTag: String,
    resolvedTrustedSenderError: String?,
    onTrustedSenderInputChanged: (String) -> Unit,
    onAddTrustedSender: () -> Unit,
    onRemoveTrustedSender: (String) -> Unit,
    onPickTrustedSenderContactClick: () -> Unit = {},
    onToggleSystemBlocklistSync: (Boolean) -> Unit = {},
    onSyncSystemBlocklistNow: () -> Unit = {},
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
    TrustedSendersAllowlistCard(
        trustedSenders = state.trustedSenders,
        inputValue = state.trustedSenderInput,
        inputError = resolvedTrustedSenderError,
        onInputChanged = onTrustedSenderInputChanged,
        onAddClick = onAddTrustedSender,
        onRemoveClick = onRemoveTrustedSender,
        onPickContactClick = onPickTrustedSenderContactClick,
    )
    SystemBlocklistSyncCard(
        isSyncEnabled = state.isSystemBlocklistSyncEnabled,
        isAvailable = state.isSystemBlocklistAvailable,
        unavailableReason = state.systemBlocklistUnavailableReason,
        isSyncing = state.isSystemBlocklistSyncing,
        onToggleSync = onToggleSystemBlocklistSync,
        onSyncNow = onSyncSystemBlocklistNow,
    )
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
