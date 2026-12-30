package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.withTabularNumbers

data class CalendarDayCellPalette(
    val containerColor: Color,
    val dayNumberColor: Color,
    val secondaryContentColor: Color,
    val borderStroke: BorderStroke?,
)

@Composable
fun rememberCalendarDayCellPalette(
    isSelected: Boolean,
    isToday: Boolean,
    isInActivePeriod: Boolean = true,
): CalendarDayCellPalette {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val containerColor =
        when {
            isSelected -> extendedColors.primaryContainerSolid
            isToday -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            !isInActivePeriod -> MaterialTheme.colorScheme.surfaceContainerLow
            else -> Color.Transparent
        }
    val dayNumberColor =
        when {
            isSelected -> extendedColors.onPrimaryContainerSolid
            !isInActivePeriod -> extendedColors.subtleText
            isToday -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurface
        }
    val secondaryContentColor =
        when {
            isSelected -> extendedColors.onPrimaryContainerSolid
            !isInActivePeriod -> extendedColors.subtleText
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val borderStroke =
        if (isToday && !isSelected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        }
    return CalendarDayCellPalette(
        containerColor = containerColor,
        dayNumberColor = dayNumberColor,
        secondaryContentColor = secondaryContentColor,
        borderStroke = borderStroke,
    )
}

/**
 * Shared rounded calendar day cell shell with a 52dp minimum height, tabular day number,
 * selection/today/out-of-period palette states, a custom [semanticsModifier] hook, and an
 * [indicatorContent] slot for feature-specific badges or summaries.
 */
@Composable
fun CalendarDayCellShell(
    dayNumber: Int,
    isSelected: Boolean,
    isToday: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isInActivePeriod: Boolean = true,
    testTag: String? = null,
    semanticsModifier: Modifier = Modifier,
    palette: CalendarDayCellPalette =
        rememberCalendarDayCellPalette(
            isSelected = isSelected,
            isToday = isToday,
            isInActivePeriod = isInActivePeriod,
        ),
    indicatorContent: @Composable ColumnScope.(CalendarDayCellPalette) -> Unit = {},
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = palette.containerColor,
        border = palette.borderStroke,
        modifier =
            modifier
                .heightIn(min = CalendarDefaults.MIN_DAY_CELL_HEIGHT)
                .clip(RoundedCornerShape(10.dp))
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .clickable(role = Role.Button, onClick = onClick)
                .then(semanticsModifier),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = dayNumber.toString(),
                style =
                    MaterialTheme.typography.labelMedium
                        .withTabularNumbers()
                        .copy(fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Medium),
                color = palette.dayNumberColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            indicatorContent(palette)
        }
    }
}
