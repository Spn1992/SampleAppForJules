package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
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
                    .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsFilterChip(
                selected = selectedKind == null,
                onClick = { onSelectRuleKindFilter(null) },
                label = { Text(stringResource(R.string.blocking_filter_all)) },
                modifier = Modifier.testTag("blocking_filter_ALL"),
            )
            for (ruleKind in BlockingRuleKind.entries) {
                val isSelected = selectedKind == ruleKind
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onSelectRuleKindFilter(ruleKind) },
                    label = { Text(stringResource(ruleKind.labelRes)) },
                    modifier = Modifier.testTag("blocking_filter_${ruleKind.name}"),
                )
            }
        }
    }
}
