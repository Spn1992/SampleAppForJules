package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposeSendSimPickerSheet(
    availableSims: List<ActiveSimSlot>,
    simHighlightColors: Map<Int, Int>,
    onSelectSim: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = ComposeTestTags.SEND_SIM_PICKER_SHEET,
        scrollable = true,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.compose_send_sim_picker_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.compose_send_sim_picker_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                availableSims.forEach { sim ->
                    ComposeSendSimPickerOptionRow(
                        sim = sim,
                        overrideTintArgb = simHighlightColors[sim.subscriptionId],
                        onClick = { onSelectSim(sim.subscriptionId) },
                    )
                }
            }

            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.SEND_SIM_PICKER_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.compose_send_sim_picker_cancel))
            }
        }
    }
}

internal fun resolveComposeSendSimPickerColors(
    iconTint: Int?,
    slotIndex: Int,
    surfaceColor: Color,
    isDarkTheme: Boolean,
    fallbackColors: SimChipColors = SimColorResolver.defaultFallbackColors(isDarkTheme),
): SimChipColors =
    SimColorResolver.resolveColors(
        iconTint = iconTint,
        slotIndex = slotIndex,
        surfaceColor = surfaceColor,
        isDarkTheme = isDarkTheme,
        fallbackColors = fallbackColors,
    )

@Composable
private fun ComposeSendSimPickerOptionRow(
    sim: ActiveSimSlot,
    overrideTintArgb: Int?,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val isDarkTheme = colorScheme.surface.luminance() < 0.5f
    val iconTint = overrideTintArgb?.takeIf { it != 0 } ?: sim.iconTintArgb?.takeIf { it != 0 }
    val simColors =
        resolveComposeSendSimPickerColors(
            iconTint = iconTint,
            slotIndex = sim.simSlotIndex,
            surfaceColor = colorScheme.surfaceContainerLow,
            isDarkTheme = isDarkTheme,
            fallbackColors =
                SimChipColors(
                    containerColor = colorScheme.secondaryContainer,
                    contentColor = colorScheme.onSecondaryContainer,
                    borderColor = extendedColors.controlBorder,
                    iconTintColor = colorScheme.onSecondaryContainer,
                ),
        )
    val slotBadge = stringResource(R.string.compose_send_sim_picker_slot_badge, sim.slotNumber)
    val carrierText = sim.carrierName.ifBlank { sim.displayName }.trim()
    val optionActionLabel = stringResource(R.string.compose_send_sim_picker_option_cd, sim.chipLabel)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, simColors.borderColor),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(MaterialTheme.shapes.medium)
                .clickable(
                    role = Role.Button,
                    onClickLabel = optionActionLabel,
                    onClick = onClick,
                ).testTag(ComposeTestTags.sendSimPickerOption(sim.subscriptionId)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = simColors.containerColor,
            ) {
                Text(
                    text = slotBadge,
                    style = MaterialTheme.typography.labelMedium,
                    color = simColors.contentColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = carrierText.ifEmpty { slotBadge },
                    style = MaterialTheme.typography.bodyLarge,
                    color = colorScheme.onSurface,
                )
            }
        }
    }
}
