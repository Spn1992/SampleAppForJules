package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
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

@Composable
private fun ComposeSendSimPickerOptionRow(
    sim: ActiveSimSlot,
    overrideTintArgb: Int?,
    onClick: () -> Unit,
) {
    val rawTintArgb = overrideTintArgb?.takeIf { it != 0 } ?: sim.highlightColorArgb
    val accentColor =
        SimColorResolver.ensureContrast(
            foreground = Color(rawTintArgb or 0xFF000000.toInt()),
            background = MaterialTheme.colorScheme.surfaceContainerLow,
            minContrastRatio = SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
            fallback = MaterialTheme.colorScheme.primary,
        )
    val slotBadge = stringResource(R.string.compose_send_sim_picker_slot_badge, sim.slotNumber)
    val carrierText = sim.carrierName.ifBlank { sim.displayName }.trim()
    val optionCd = stringResource(R.string.compose_send_sim_picker_option_cd, sim.chipLabel)
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .testTag(ComposeTestTags.sendSimPickerOption(sim.subscriptionId))
                .semantics { contentDescription = optionCd },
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
                color = accentColor.copy(alpha = 0.14f),
            ) {
                Text(
                    text = slotBadge,
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor,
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
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
