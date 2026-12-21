package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Composable
internal fun BlockRulesHeaderSection(
    state: BlockingUiState,
    onSelectRuleKindFilter: (BlockingRuleKind?) -> Unit,
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit,
    onRequestContactsPermission: () -> Unit = {},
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
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("blocking_carrier_honesty_card"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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
                stats = state.effectiveSpamStats,
            )
            UnknownSenderQuarantineCard(
                enabled = state.quarantineUnknownSenders,
                onToggle = onToggleQuarantineUnknownSenders,
                isContactsPermissionGranted = state.isContactsPermissionGranted,
                isContactsPermissionPermanentlyDenied = state.isContactsPermissionPermanentlyDenied,
                onRequestContactsPermission = onRequestContactsPermission,
            )
        }

        // Rule type filter row
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .selectableGroup()
                    .testTag("blocking_rule_kind_filter_row"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val isAllSelected = selectedKind == null
            PrivateSmsFilterChip(
                selected = isAllSelected,
                onClick = { onSelectRuleKindFilter(null) },
                role = Role.RadioButton,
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
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onSelectRuleKindFilter(ruleKind) },
                    role = Role.RadioButton,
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
internal fun BlockRulesFilteredEmptyContent(
    state: BlockingUiState,
    activeFilter: BlockingRuleKind,
    resolvedTrustedSenderError: String?,
    onSelectRuleKindFilter: (BlockingRuleKind?) -> Unit,
    onOpenAddRule: () -> Unit,
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit,
    onRequestContactsPermission: () -> Unit,
    onTrustedSenderInputChanged: (String) -> Unit,
    onAddTrustedSender: () -> Unit,
    onRemoveTrustedSender: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    val filterLabel = stringResource(activeFilter.labelRes).lowercase(locale)
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
    ) {
        BlockRulesHeaderSection(
            state = state,
            onSelectRuleKindFilter = onSelectRuleKindFilter,
            onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
            onRequestContactsPermission = onRequestContactsPermission,
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
                    .testTag("blocking_filtered_empty_state"),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier =
                        Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Block,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(42.dp),
                    )
                    Text(
                        text = stringResource(R.string.blocking_filtered_empty_rules_title, filterLabel),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.blocking_filtered_empty_rules_body, filterLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onSelectRuleKindFilter(null) },
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("blocking_clear_filter_button"),
                    ) {
                        Text(stringResource(R.string.blocking_clear_filter_cta))
                    }
                    PrivateSmsOutlinedButton(
                        onClick = onOpenAddRule,
                        modifier = Modifier.testTag("blocking_filtered_empty_add_button"),
                    ) {
                        Text(stringResource(R.string.blocking_add_rule_cta))
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                TrustedSendersAllowlistCard(
                    trustedSenders = state.trustedSenders,
                    inputValue = state.trustedSenderInput,
                    inputError = resolvedTrustedSenderError,
                    onInputChanged = onTrustedSenderInputChanged,
                    onAddClick = onAddTrustedSender,
                    onRemoveClick = onRemoveTrustedSender,
                )
            }
        }
    }
}
