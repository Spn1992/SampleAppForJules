package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

/**
 * Decoupled UI option for dual-SIM selection so `:core:designsystem` keeps zero dependency on `:core:telephony`.
 */
data class SimSelectorOption(
    val subscriptionId: Int,
    val chipLabel: String,
)

/**
 * Shared dual-SIM selector chip with integrated dropdown menu and `READ_PHONE_STATE` click branching.
 */
@Composable
fun DualSimSelectorChip(
    selectedSimLabel: String,
    availableSims: List<SimSelectorOption>,
    hasReadPhoneStatePermission: Boolean,
    onSelectSim: (Int) -> Unit,
    onRequestSimPermissionRationale: () -> Unit,
    chipTestTag: String,
    modifier: Modifier = Modifier,
    borderColor: Color = LocalPrivateSmsExtendedColors.current.controlBorder,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    labelStyle: TextStyle = MaterialTheme.typography.labelMedium,
) {
    var simMenuExpanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        SimSelectorChip(
            label = selectedSimLabel,
            onClickLabel =
                if (!hasReadPhoneStatePermission) {
                    stringResource(R.string.sim_selector_request_permission)
                } else {
                    stringResource(R.string.sim_selector_switch_sim)
                },
            onClick = {
                when {
                    !hasReadPhoneStatePermission -> onRequestSimPermissionRationale()
                    availableSims.size > 1 -> simMenuExpanded = true
                }
            },
            borderColor = borderColor,
            contentColor = contentColor,
            labelStyle = labelStyle,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(chipTestTag),
        )

        DropdownMenu(
            expanded = simMenuExpanded,
            onDismissRequest = { simMenuExpanded = false },
        ) {
            for (sim in availableSims) {
                DropdownMenuItem(
                    text = { Text(sim.chipLabel) },
                    onClick = {
                        simMenuExpanded = false
                        onSelectSim(sim.subscriptionId)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

/**
 * Shared Material 3 rationale dialog explaining why `READ_PHONE_STATE` is requested for dual-SIM selection.
 */
@Composable
fun SimPermissionRationaleDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dialogTestTag: String,
    modifier: Modifier = Modifier,
) {
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.sim_permission_dialog_title),
        modifier = modifier.testTag(dialogTestTag),
        text = {
            Text(stringResource(R.string.sim_permission_dialog_body))
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.sim_permission_dialog_allow))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.sim_permission_dialog_use_default))
            }
        },
    )
}
