package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Decoupled UI option for dual-SIM selection so `:core:designsystem` keeps zero dependency on `:core:telephony`.
 */
data class SimSelectorOption(
    val subscriptionId: Int,
    val chipLabel: String,
    val iconTint: Int? = null,
    val slotIndex: Int? = null,
)

/**
 * Returns true when the dual-SIM selector chip has an actionable click behavior: either phone-state
 * permission still needs to be requested, or more than one active SIM is available to choose from.
 */
fun shouldShowDualSimSelectorChip(
    availableSimCount: Int,
    hasReadPhoneStatePermission: Boolean,
): Boolean = !hasReadPhoneStatePermission || availableSimCount > 1

private fun shouldRenderDualSimSelectorChip(
    hideWhenSingleSim: Boolean,
    availableSimCount: Int,
    hasReadPhoneStatePermission: Boolean,
): Boolean =
    !hideWhenSingleSim ||
        shouldShowDualSimSelectorChip(
            availableSimCount = availableSimCount,
            hasReadPhoneStatePermission = hasReadPhoneStatePermission,
        )

private fun resolveSelectedSimOption(
    availableSims: List<SimSelectorOption>,
    selectedSimSubscriptionId: Int?,
    selectedSimLabel: String,
): SimSelectorOption? =
    if (selectedSimSubscriptionId != null) {
        availableSims.firstOrNull { it.subscriptionId == selectedSimSubscriptionId }
    } else {
        availableSims.firstOrNull { it.chipLabel == selectedSimLabel }
    }

/**
 * Shared dual-SIM selector chip with integrated dropdown menu, optional accessible per-SIM color
 * tinting, and `READ_PHONE_STATE` click branching.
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
    borderColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    labelStyle: TextStyle = MaterialTheme.typography.labelMedium,
    containerColor: Color = Color.Unspecified,
    selectedSimSubscriptionId: Int? = null,
    hideWhenSingleSim: Boolean = false,
) {
    if (!shouldRenderDualSimSelectorChip(hideWhenSingleSim, availableSims.size, hasReadPhoneStatePermission)) {
        return
    }
    var simMenuExpanded by remember { mutableStateOf(false) }
    val colorScheme = MaterialTheme.colorScheme
    val isDarkTheme = colorScheme.surface.luminance() < 0.5f
    val defaultColors = SimColorResolver.defaultFallbackColors(colorScheme)
    val resolvedOptionColors =
        remember(availableSims, colorScheme.surface, isDarkTheme, defaultColors) {
            SimColorResolver.resolveColorsForOptions(
                options = availableSims,
                surfaceColor = colorScheme.surface,
                isDarkTheme = isDarkTheme,
                fallbackColors = defaultColors,
            )
        }
    val selectedOption = resolveSelectedSimOption(availableSims, selectedSimSubscriptionId, selectedSimLabel)
    val selectedResolvedColors = selectedOption?.let { resolvedOptionColors[it.subscriptionId] }
    val effectiveContainerColor =
        containerColor.takeOrElse {
            selectedResolvedColors?.containerColor ?: defaultColors.containerColor
        }
    val effectiveContentColor =
        contentColor.takeOrElse {
            selectedResolvedColors?.contentColor ?: defaultColors.contentColor
        }
    val effectiveBorderColor =
        borderColor.takeOrElse {
            selectedResolvedColors?.borderColor ?: defaultColors.borderColor
        }
    val effectiveIconTintColor =
        if (contentColor != Color.Unspecified) {
            contentColor
        } else {
            selectedResolvedColors?.iconTintColor ?: effectiveContentColor
        }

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
            borderColor = effectiveBorderColor,
            contentColor = effectiveContentColor,
            containerColor = effectiveContainerColor,
            iconTintColor = effectiveIconTintColor,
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
                val itemColors = resolvedOptionColors[sim.subscriptionId]
                val itemIconTint =
                    itemColors?.let { colors ->
                        SimColorResolver.ensureContrast(
                            foreground = colors.iconTintColor,
                            background = colorScheme.surfaceContainer,
                            minContrastRatio = SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
                            fallback = colorScheme.onSurfaceVariant,
                        )
                    }
                DropdownMenuItem(
                    text = { Text(sim.chipLabel) },
                    leadingIcon =
                        itemIconTint?.let { tint ->
                            {
                                Icon(
                                    imageVector = Icons.Outlined.SimCard,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(AssistChipDefaults.IconSize),
                                )
                            }
                        },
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
