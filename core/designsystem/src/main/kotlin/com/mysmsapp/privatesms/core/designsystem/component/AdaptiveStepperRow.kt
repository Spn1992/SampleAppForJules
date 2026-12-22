package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private const val STACKED_FONT_SCALE_THRESHOLD = 1.5f
private val STACKED_WIDTH_THRESHOLD = 300.dp

/**
 * Shared adaptive stepper control that keeps its [label] and `- / [value] / +` cluster inline at
 * standard widths and default font scale, and stacks the control cluster below the full-width
 * [label] in a wrapping [FlowRow] when `fontScale >= 1.5f` or `maxWidth < 300.dp` (matching
 * [AccessibleStatusBanner] for WCAG 2.2 SC 1.4.4 & SC 1.4.10 reflow compliance).
 */
@Composable
fun AdaptiveStepperRow(
    label: String,
    value: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    decrementContentDescription: String,
    incrementContentDescription: String,
    modifier: Modifier = Modifier,
    testTagPrefix: String? = null,
    decrementEnabled: Boolean = true,
    incrementEnabled: Boolean = true,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val stackControls = fontScale >= STACKED_FONT_SCALE_THRESHOLD || maxWidth < STACKED_WIDTH_THRESHOLD
        if (stackControls) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    AdaptiveStepperControls(
                        value = value,
                        onDecrement = onDecrement,
                        onIncrement = onIncrement,
                        decrementContentDescription = decrementContentDescription,
                        incrementContentDescription = incrementContentDescription,
                        testTagPrefix = testTagPrefix,
                        decrementEnabled = decrementEnabled,
                        incrementEnabled = incrementEnabled,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                AdaptiveStepperControls(
                    value = value,
                    onDecrement = onDecrement,
                    onIncrement = onIncrement,
                    decrementContentDescription = decrementContentDescription,
                    incrementContentDescription = incrementContentDescription,
                    testTagPrefix = testTagPrefix,
                    decrementEnabled = decrementEnabled,
                    incrementEnabled = incrementEnabled,
                )
            }
        }
    }
}

@Composable
private fun AdaptiveStepperControls(
    value: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    decrementContentDescription: String,
    incrementContentDescription: String,
    testTagPrefix: String?,
    decrementEnabled: Boolean,
    incrementEnabled: Boolean,
) {
    OutlinedButton(
        onClick = onDecrement,
        enabled = decrementEnabled,
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = decrementContentDescription }
                .let { base -> if (testTagPrefix != null) base.testTag("${testTagPrefix}_dec") else base },
    ) {
        Text(text = "-")
    }
    Text(
        text = value,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        modifier =
            Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .let { base -> if (testTagPrefix != null) base.testTag("${testTagPrefix}_value") else base },
    )
    OutlinedButton(
        onClick = onIncrement,
        enabled = incrementEnabled,
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = incrementContentDescription }
                .let { base -> if (testTagPrefix != null) base.testTag("${testTagPrefix}_inc") else base },
    ) {
        Text(text = "+")
    }
}
