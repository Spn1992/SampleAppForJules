package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Returns [standardMaxLines] at standard scale (`fontScale < 1.5f` and `availableWidth >= 360.dp`)
 * and relaxes to [reflowMaxLines] when adaptive reflow triggers (WCAG 2.2 SC 1.4.4 Resize Text,
 * SC 1.4.10 Reflow, Technique G179).
 */
fun adaptiveMaxLines(
    fontScale: Float,
    availableWidth: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    standardMaxLines: Int = 1,
    reflowMaxLines: Int = Int.MAX_VALUE,
): Int =
    if (shouldReflowAdaptiveLayout(maxWidth = availableWidth, fontScale = fontScale)) {
        reflowMaxLines
    } else {
        standardMaxLines
    }

/**
 * Composable overload of [adaptiveMaxLines] backed by [LocalDensity.current.fontScale] and
 * [currentChipAvailableWidth].
 */
@Composable
fun adaptiveMaxLines(
    standardMaxLines: Int = 1,
    reflowMaxLines: Int = Int.MAX_VALUE,
    availableWidth: Dp = currentChipAvailableWidth(),
): Int =
    adaptiveMaxLines(
        fontScale = LocalDensity.current.fontScale,
        availableWidth = availableWidth,
        standardMaxLines = standardMaxLines,
        reflowMaxLines = reflowMaxLines,
    )

/**
 * Returns [standardOverflow] ([TextOverflow.Ellipsis]) at standard scale and relaxes to
 * [reflowOverflow] ([TextOverflow.Clip]) when adaptive reflow triggers (WCAG 2.2 Technique G179).
 */
fun adaptiveTextOverflow(
    fontScale: Float,
    availableWidth: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    standardOverflow: TextOverflow = TextOverflow.Ellipsis,
    reflowOverflow: TextOverflow = TextOverflow.Clip,
): TextOverflow =
    if (shouldReflowAdaptiveLayout(maxWidth = availableWidth, fontScale = fontScale)) {
        reflowOverflow
    } else {
        standardOverflow
    }

/**
 * Composable overload of [adaptiveTextOverflow] backed by [LocalDensity.current.fontScale] and
 * [currentChipAvailableWidth].
 */
@Composable
fun adaptiveTextOverflow(
    standardOverflow: TextOverflow = TextOverflow.Ellipsis,
    reflowOverflow: TextOverflow = TextOverflow.Clip,
    availableWidth: Dp = currentChipAvailableWidth(),
): TextOverflow =
    adaptiveTextOverflow(
        fontScale = LocalDensity.current.fontScale,
        availableWidth = availableWidth,
        standardOverflow = standardOverflow,
        reflowOverflow = reflowOverflow,
    )

/**
 * Shared adaptive chip container targeting WCAG 2.2 SC 1.4.4 (Resize Text) and SC 1.4.10 (Reflow).
 *
 * Uses `heightIn(min = 48.dp)` (never a fixed height), vertical content padding so wrapped lines
 * never touch borders, and switches from [standardShape] ([CircleShape]) to [wrappedShape]
 * ([RoundedCornerShape]) with multi-line [AdaptiveChipLabel] when reflow triggers
 * (`fontScale >= 1.5f` or `availableWidth < 360.dp`).
 */
@Composable
fun AdaptiveReflowChip(
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    interactionModifier: Modifier = Modifier,
    border: BorderStroke? = null,
    labelStyle: TextStyle = MaterialTheme.typography.labelLarge,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    horizontalSpacing: Dp = 6.dp,
    standardShape: Shape = CircleShape,
    wrappedShape: Shape = RoundedCornerShape(16.dp),
    availableWidth: Dp = currentChipAvailableWidth(),
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val shouldWrap = shouldWrapChipLabel(availableWidth = availableWidth)
    val resolvedShape = if (shouldWrap) wrappedShape else standardShape
    val chipWidthModifier = if (shouldWrap) Modifier.widthIn(max = availableWidth) else Modifier
    Surface(
        modifier =
            modifier
                .then(chipWidthModifier)
                .heightIn(min = 48.dp)
                .clip(resolvedShape)
                .then(interactionModifier),
        shape = resolvedShape,
        color = containerColor,
        contentColor = contentColor,
        border = border,
    ) {
        Row(
            modifier = Modifier.padding(contentPadding),
            horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leadingContent?.invoke()
            AdaptiveChipLabel(
                text = label,
                style = labelStyle,
                color = contentColor,
                availableWidth = availableWidth,
                wrappedVerticalPadding = 0.dp,
                modifier = if (shouldWrap) Modifier.weight(1f, fill = false) else Modifier,
            )
            trailingContent?.invoke()
        }
    }
}
