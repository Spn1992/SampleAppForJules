package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared responsive reflow breakpoints for adaptive action bars and top bars
 * targeting WCAG 2.2 SC 1.4.4 (Resize Text) and SC 1.4.10 (Reflow).
 */
object AdaptiveLayoutDefaults {
    val REFLOW_MIN_WIDTH: Dp = 360.dp
    const val REFLOW_FONT_SCALE: Float = 1.5f
}

/**
 * Returns `true` when the available container width or active font scale is constrained enough
 * that inline horizontal controls should wrap or stack vertically.
 */
fun shouldReflowAdaptiveLayout(
    maxWidth: Dp,
    fontScale: Float,
    minWidthForInline: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    maxFontScaleForInline: Float = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
): Boolean = fontScale >= maxFontScaleForInline || maxWidth < minWidthForInline

/**
 * Shared adaptive footer action row backed by [FlowRow] with end-aligned horizontal spacing,
 * vertical wrap spacing, and a 48dp minimum target height so dialog and sheet footer buttons
 * reflow cleanly on narrow 320dp screens and at 200% font scale (WCAG 2.2 SC 1.4.4 & SC 1.4.10).
 */
@Composable
fun AdaptiveActionRow(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        itemVerticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * Split dialog/sheet action bar that places [leadingContent] and [trailingContent] at opposite
 * ends with [Arrangement.SpaceBetween] on wide viewports, and switches to a wrapping [FlowRow]
 * when [fontScale][LocalDensity] >= [maxFontScaleForInline] or available width < [minWidthForInline].
 */
@Composable
fun AdaptiveActionRow(
    leadingContent: @Composable () -> Unit,
    trailingContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    minWidthForInline: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    maxFontScaleForInline: Float = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val reflow =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
                minWidthForInline = minWidthForInline,
                maxFontScaleForInline = maxFontScaleForInline,
            )
        if (reflow) {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                verticalArrangement = Arrangement.spacedBy(verticalSpacing),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                leadingContent()
                trailingContent()
            }
        } else {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leadingContent()
                Row(
                    horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    trailingContent()
                }
            }
        }
    }
}

/**
 * Primary/secondary action pair that places a weighted [primaryAction] beside [secondaryAction]
 * in a horizontal [Row] on wide viewports, and stacks both controls at full width in a [Column]
 * when [fontScale][LocalDensity] >= [maxFontScaleForInline] or available width < [minWidthForInline].
 */
@Composable
fun AdaptiveActionRow(
    primaryAction: @Composable (Modifier) -> Unit,
    secondaryAction: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    minWidthForInline: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    maxFontScaleForInline: Float = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val reflow =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
                minWidthForInline = minWidthForInline,
                maxFontScaleForInline = maxFontScaleForInline,
            )
        if (reflow) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(verticalSpacing),
            ) {
                primaryAction(Modifier.fillMaxWidth())
                secondaryAction(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                primaryAction(Modifier.weight(1f))
                secondaryAction(Modifier)
            }
        }
    }
}
