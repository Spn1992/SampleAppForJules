package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode

@Suppress("LongParameterList")
@Composable
internal fun BlockRulesProtectionSheet(
    state: BlockingUiState,
    effectiveSpamStats: SpamProtectionStats,
    resolvedTrustedSenderError: String?,
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit,
    onSelectUnknownSenderQuarantineMode: ((UnknownSenderQuarantineMode) -> Unit)?,
    onRequestContactsPermission: () -> Unit,
    onTrustedSenderInputChanged: (String) -> Unit,
    onAddTrustedSender: () -> Unit,
    onRemoveTrustedSender: (String) -> Unit,
    onPickTrustedSenderContactClick: () -> Unit,
    onToggleSystemBlocklistSync: (Boolean) -> Unit,
    onSyncSystemBlocklistNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        includeImeInsets = true,
        containerColor = colors.surfaceContainerLowest,
        testTag = "blocking_protection_sheet",
        scrollable = true,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SheetHeaderRow(
                title = stringResource(R.string.blocking_protection_sheet_title),
                closeButtonTestTag = "blocking_protection_sheet_close_btn",
                onDismiss = onDismiss,
            )
            CarrierHonestyNoticeCard()
            if (state.contentState !is BlockingContentState.Error) {
                SpamProtectionSummaryCard(
                    stats = effectiveSpamStats,
                )
            }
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
    }
}

@Composable
internal fun BlockRuleKindPickerSheet(
    selectedKind: BlockingRuleKind?,
    onSelectRuleKindFilter: (BlockingRuleKind?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceContainerLowest,
        testTag = "blocking_rule_kind_picker_sheet",
        scrollable = true,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SheetHeaderRow(
                title = stringResource(R.string.blocking_rule_type_picker_title),
                closeButtonTestTag = "blocking_rule_kind_picker_close_btn",
                onDismiss = onDismiss,
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .selectableGroup()
                        .testTag("blocking_rule_kind_picker_list"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RuleKindRadioOptionRow(
                    label = stringResource(R.string.blocking_filter_all),
                    selected = selectedKind == null,
                    testTag = "blocking_filter_ALL",
                    onSelect = {
                        onSelectRuleKindFilter(null)
                        onDismiss()
                    },
                )
                for (ruleKind in BlockingRuleKind.entries) {
                    RuleKindRadioOptionRow(
                        label = stringResource(ruleKind.labelRes),
                        selected = selectedKind == ruleKind,
                        testTag = "blocking_filter_${ruleKind.name}",
                        onSelect = {
                            onSelectRuleKindFilter(ruleKind)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetHeaderRow(
    title: String,
    closeButtonTestTag: String,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
            modifier =
                Modifier
                    .weight(1f)
                    .semantics { heading() },
        )
        TextButton(
            onClick = onDismiss,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(closeButtonTestTag),
        ) {
            Text(stringResource(R.string.blocking_close))
        }
    }
}

@Composable
private fun CarrierHonestyNoticeCard() {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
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
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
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
}

@Composable
private fun RuleKindRadioOptionRow(
    label: String,
    selected: Boolean,
    testTag: String,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Surface(
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, if (selected) colors.primary else controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onSelect,
                ).testTag(testTag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
