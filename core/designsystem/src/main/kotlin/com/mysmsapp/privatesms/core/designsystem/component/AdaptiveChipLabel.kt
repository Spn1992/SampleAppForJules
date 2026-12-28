package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Returns `true` when chip labels should wrap across multiple lines instead of ellipsizing on a
 * single line (WCAG 2.2 SC 1.4.4 Resize Text & SC 1.4.10 Reflow).
 */
fun shouldWrapChipLabel(
    availableWidth: Dp,
    fontScale: Float,
    minWidthForSingleLine: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    maxFontScaleForSingleLine: Float = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
): Boolean =
    shouldReflowAdaptiveLayout(
        maxWidth = availableWidth,
        fontScale = fontScale,
        minWidthForInline = minWidthForSingleLine,
        maxFontScaleForInline = maxFontScaleForSingleLine,
    )

/**
 * Resolves the current container window width in [Dp], falling back to
 * [AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH] if window dimensions are not yet populated.
 */
@Composable
fun currentChipAvailableWidth(): Dp {
    val containerWidthPx = LocalWindowInfo.current.containerSize.width
    return if (containerWidthPx > 0) {
        with(LocalDensity.current) { containerWidthPx.toDp() }
    } else {
        AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH
    }
}

/**
 * Composable overload of [shouldWrapChipLabel] that reads [LocalDensity.current.fontScale] and
 * [currentChipAvailableWidth] by default.
 */
@Composable
fun shouldWrapChipLabel(
    availableWidth: Dp = currentChipAvailableWidth(),
    minWidthForSingleLine: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    maxFontScaleForSingleLine: Float = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
): Boolean =
    shouldWrapChipLabel(
        availableWidth = availableWidth,
        fontScale = LocalDensity.current.fontScale,
        minWidthForSingleLine = minWidthForSingleLine,
        maxFontScaleForSingleLine = maxFontScaleForSingleLine,
    )

/**
 * Shared adaptive chip label that stays compact (`maxLines = 1`, [TextOverflow.Ellipsis]) at
 * standard scale (`fontScale < 1.5f` and width >= `360.dp`), and switches to multi-line wrapping
 * (`maxLines = Int.MAX_VALUE`, [TextOverflow.Clip] with vertical padding) when
 * [LocalDensity.current.fontScale] >= [maxFontScaleForSingleLine] or
 * [availableWidth] < [minWidthForSingleLine] (WCAG 2.2 SC 1.4.4 & SC 1.4.10).
 */
@Composable
fun AdaptiveChipLabel(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    availableWidth: Dp = currentChipAvailableWidth(),
    minWidthForSingleLine: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    maxFontScaleForSingleLine: Float = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
    wrappedVerticalPadding: Dp = 6.dp,
) {
    val shouldWrap =
        shouldWrapChipLabel(
            availableWidth = availableWidth,
            minWidthForSingleLine = minWidthForSingleLine,
            maxFontScaleForSingleLine = maxFontScaleForSingleLine,
        )
    Text(
        text = text,
        style = style,
        color = color,
        maxLines = if (shouldWrap) Int.MAX_VALUE else 1,
        overflow = if (shouldWrap) TextOverflow.Clip else TextOverflow.Ellipsis,
        modifier =
            if (shouldWrap) {
                modifier.padding(vertical = wrappedVerticalPadding)
            } else {
                modifier
            },
    )
}
