package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared wrapping header row for sheets, cards, and top bars targeting WCAG 2.2 SC 1.4.4
 * (Resize Text) and SC 1.4.10 (Reflow).
 *
 * On standard viewports (`maxWidth >= minWidthForInline` and `fontScale < maxFontScaleForInline`),
 * renders [titleContent] with `Modifier.weight(1f)` beside [trailingContent] in a horizontal [Row]
 * so trailing actions, badges, or close buttons are never pushed off-screen. When constrained
 * (`fontScale >= 1.5f` or `maxWidth < 360.dp`), switches to a wrapping [FlowRow] so both slots
 * reflow cleanly onto additional lines.
 */
@Composable
fun AdaptiveHeaderRow(
    titleContent: @Composable (Modifier) -> Unit,
    trailingContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 6.dp,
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                verticalArrangement = Arrangement.spacedBy(verticalSpacing),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                titleContent(Modifier)
                trailingContent()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                titleContent(Modifier.weight(1f))
                trailingContent()
            }
        }
    }
}

/**
 * Shared wrapping key-value / label-trailing row targeting WCAG 2.2 SC 1.4.4 (Resize Text) and
 * SC 1.4.10 (Reflow).
 *
 * On standard viewports, renders optional [leadingContent], weighted [labelContent]
 * (`Modifier.weight(1f)`), and [valueContent] in a horizontal [Row] so trailing values, badges,
 * or controls never clip off-screen. When constrained (`fontScale >= 1.5f` or `maxWidth < 360.dp`),
 * switches to a wrapping [FlowRow], keeping [leadingContent] paired with [labelContent] so icons
 * are never stranded on a separate line.
 */
@Suppress("LongParameterList")
@Composable
fun AdaptiveKeyValueRow(
    labelContent: @Composable (Modifier) -> Unit,
    valueContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    leadingContent: (@Composable () -> Unit)? = null,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 4.dp,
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                verticalArrangement = Arrangement.spacedBy(verticalSpacing),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (leadingContent != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        leadingContent()
                        labelContent(Modifier.weight(1f, fill = false))
                    }
                } else {
                    labelContent(Modifier)
                }
                valueContent()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leadingContent?.invoke()
                labelContent(Modifier.weight(1f))
                valueContent()
            }
        }
    }
}
