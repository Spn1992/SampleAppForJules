package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.CalendarGridMath
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.DayOfWeek
import java.time.format.TextStyle

object CalendarDefaults {
    const val NARROW_WEEKDAY_FONT_SCALE_THRESHOLD: Float = 1.3f
    val NARROW_WEEKDAY_MAX_WIDTH_THRESHOLD: Dp = 300.dp
    val MIN_DAY_CELL_HEIGHT: Dp = 52.dp
}

/**
 * Shared bordered card container for interactive month calendars with explicit slots for
 * header, weekday labels, day grid, and optional bottom legend/footer.
 */
@Composable
fun CalendarCardShell(
    header: @Composable () -> Unit,
    weekdayHeader: @Composable () -> Unit,
    grid: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    contentSpacing: Dp = 8.dp,
    footer: (@Composable () -> Unit)? = null,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, extendedColors.cardBorder),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(contentSpacing),
        ) {
            header()
            weekdayHeader()
            grid()
            footer?.invoke()
        }
    }
}

/**
 * Shared calendar month header featuring a polite live-region month title, optional previous/next
 * month navigation buttons (48dp touch targets) with independent enabled states, and an optional
 * trailing action slot that wraps cleanly via [FlowRow].
 */
@Composable
fun CalendarMonthHeader(
    monthTitle: String,
    modifier: Modifier = Modifier,
    showNavigation: Boolean = true,
    canNavigatePrevious: Boolean = true,
    canNavigateNext: Boolean = true,
    onNavigatePrevious: (() -> Unit)? = null,
    onNavigateNext: (() -> Unit)? = null,
    previousMonthContentDescription: String = "",
    nextMonthContentDescription: String = "",
    monthLabelTestTag: String? = null,
    previousButtonTestTag: String? = null,
    nextButtonTestTag: String? = null,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (showNavigation && onNavigatePrevious != null) {
                IconButton(
                    onClick = onNavigatePrevious,
                    enabled = canNavigatePrevious,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .then(if (previousButtonTestTag != null) Modifier.testTag(previousButtonTestTag) else Modifier),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                        contentDescription = previousMonthContentDescription,
                    )
                }
            }
            AccessibleInlineStatusText(
                text = monthTitle,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = if (monthLabelTestTag != null) Modifier.testTag(monthLabelTestTag) else Modifier,
            )
            if (showNavigation && onNavigateNext != null) {
                IconButton(
                    onClick = onNavigateNext,
                    enabled = canNavigateNext,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .then(if (nextButtonTestTag != null) Modifier.testTag(nextButtonTestTag) else Modifier),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = nextMonthContentDescription,
                    )
                }
            }
        }
        trailingAction?.invoke()
    }
}

private data class CalendarWeekdayHeaderLabel(
    val dayOfWeek: DayOfWeek,
    val visualLabel: String,
    val fullLabel: String,
)

/**
 * Shared 7-column weekday header row that derives its default week-start ordering from
 * [LocalLocale.current] via [CalendarGridMath.weekdaysFor], automatically switches from
 * [TextStyle.SHORT_STANDALONE] to [TextStyle.NARROW_STANDALONE] on tight widths (< 300dp) or
 * large font scales (>= 1.3f), and always announces [TextStyle.FULL_STANDALONE] to TalkBack.
 */
@Composable
fun CalendarWeekdayHeaderRow(
    modifier: Modifier = Modifier,
    weekdays: List<DayOfWeek> = CalendarGridMath.weekdaysFor(LocalLocale.current.platformLocale),
    horizontalSpacing: Dp = 2.dp,
    narrowWeekdayFontScaleThreshold: Float = CalendarDefaults.NARROW_WEEKDAY_FONT_SCALE_THRESHOLD,
    narrowWeekdayMaxWidthThreshold: Dp = CalendarDefaults.NARROW_WEEKDAY_MAX_WIDTH_THRESHOLD,
    weekdayTestTag: ((DayOfWeek) -> String)? = null,
) {
    val locale = LocalLocale.current.platformLocale
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val useNarrowLabels =
            fontScale >= narrowWeekdayFontScaleThreshold ||
                maxWidth < narrowWeekdayMaxWidthThreshold
        val visualTextStyle = if (useNarrowLabels) TextStyle.NARROW_STANDALONE else TextStyle.SHORT_STANDALONE
        val weekdayHeaders =
            remember(locale, visualTextStyle, weekdays) {
                weekdays.map { dayOfWeek ->
                    CalendarWeekdayHeaderLabel(
                        dayOfWeek = dayOfWeek,
                        visualLabel = dayOfWeek.getDisplayName(visualTextStyle, locale),
                        fullLabel = dayOfWeek.getDisplayName(TextStyle.FULL_STANDALONE, locale),
                    )
                }
            }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
        ) {
            weekdayHeaders.forEach { header ->
                val tag = weekdayTestTag?.invoke(header.dayOfWeek)
                Text(
                    text = header.visualLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .semantics { contentDescription = header.fullLabel }
                            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
                )
            }
        }
    }
}

/**
 * Shared 7-column month grid that renders [leadingEmptyCellCount] leading spacer slots followed by
 * [days] arranged into weekly rows using [CalendarGridMath].
 */
@Composable
fun <T> CalendarMonthGrid(
    leadingEmptyCellCount: Int,
    days: List<T>,
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 2.dp,
    verticalSpacing: Dp = 4.dp,
    dayCell: @Composable (day: T, modifier: Modifier) -> Unit,
) {
    val weekCount = CalendarGridMath.weekRowCount(leadingEmptyCellCount, days.size)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
    ) {
        for (weekIndex in 0 until weekCount) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
            ) {
                for (dayCol in 0 until CalendarGridMath.DAYS_PER_WEEK) {
                    val slotIndex = (weekIndex * CalendarGridMath.DAYS_PER_WEEK) + dayCol
                    val dayIndex = slotIndex - leadingEmptyCellCount
                    val day = days.getOrNull(dayIndex)
                    if (day == null) {
                        Spacer(modifier = Modifier.weight(1f))
                    } else {
                        dayCell(day, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
