package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

data class AdaptiveViewModeOption<T>(
    val value: T,
    val label: String,
    val icon: ImageVector,
    val testTag: String? = null,
)

/**
 * Adaptive segmented view-mode toggle that renders segments inline in a pill on standard widths
 * and reflows vertically into full-width rounded rows when constrained by narrow widths or large
 * font scales (WCAG 2.2 SC 1.4.4 & SC 1.4.10), maintaining 48dp minimum touch targets.
 */
@Composable
fun <T> AdaptiveViewModeToggle(
    options: List<AdaptiveViewModeOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    toggleTestTag: String? = null,
    minWidthForInline: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    maxFontScaleForInline: Float = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
    segmentHorizontalPadding: Dp = 12.dp,
    segmentHorizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(4.dp),
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier) {
        val stackSegments =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
                minWidthForInline = minWidthForInline,
                maxFontScaleForInline = maxFontScaleForInline,
            )
        val containerShape = if (stackSegments) RoundedCornerShape(20.dp) else CircleShape
        val segmentShape = if (stackSegments) RoundedCornerShape(16.dp) else CircleShape
        val surfaceModifier =
            (if (stackSegments) Modifier.fillMaxWidth() else Modifier)
                .semantics { this.contentDescription = contentDescription }
                .selectableGroup()
                .then(if (toggleTestTag != null) Modifier.testTag(toggleTestTag) else Modifier)
        Surface(
            shape = containerShape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, extendedColors.controlBorder),
            modifier = surfaceModifier,
        ) {
            if (stackSegments) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    options.forEach { option ->
                        AdaptiveViewModeSegmentItem(
                            option = option,
                            isSelected = option.value == selectedValue,
                            shape = segmentShape,
                            allowWrap = true,
                            horizontalPadding = segmentHorizontalPadding,
                            horizontalArrangement = segmentHorizontalArrangement,
                            onClick = { onSelect(option.value) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    options.forEach { option ->
                        AdaptiveViewModeSegmentItem(
                            option = option,
                            isSelected = option.value == selectedValue,
                            shape = segmentShape,
                            allowWrap = false,
                            horizontalPadding = segmentHorizontalPadding,
                            horizontalArrangement = segmentHorizontalArrangement,
                            onClick = { onSelect(option.value) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> AdaptiveViewModeSegmentItem(
    option: AdaptiveViewModeOption<T>,
    isSelected: Boolean,
    shape: Shape,
    allowWrap: Boolean,
    horizontalPadding: Dp,
    horizontalArrangement: Arrangement.Horizontal,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val containerColor = if (isSelected) extendedColors.primaryContainerSolid else Color.Transparent
    val contentColor = if (isSelected) extendedColors.onPrimaryContainerSolid else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = horizontalArrangement,
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clip(shape)
                .background(containerColor)
                .selectable(
                    selected = isSelected,
                    onClick = onClick,
                    role = Role.Tab,
                ).padding(horizontal = horizontalPadding, vertical = 8.dp)
                .then(if (option.testTag != null) Modifier.testTag(option.testTag) else Modifier),
    ) {
        Icon(
            imageVector = option.icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = option.label,
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                ),
            color = contentColor,
            maxLines = if (allowWrap) Int.MAX_VALUE else 1,
            softWrap = true,
        )
    }
}
