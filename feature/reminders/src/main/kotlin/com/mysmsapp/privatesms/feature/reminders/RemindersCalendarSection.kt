@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.withTabularNumbers
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

object RemindersCalendarTestTags {
    const val MODE_TOGGLE = "reminders_view_mode_toggle"
    const val LIST_MODE_BUTTON = "reminders_view_mode_list"
    const val CALENDAR_MODE_BUTTON = "reminders_view_mode_calendar"
    const val CALENDAR_CARD = "reminders_calendar_card"
    const val CALENDAR_MONTH_LABEL = "reminders_calendar_month_label"
    const val CALENDAR_PREV_MONTH_BUTTON = "reminders_calendar_prev_month"
    const val CALENDAR_NEXT_MONTH_BUTTON = "reminders_calendar_next_month"
    const val CALENDAR_TODAY_BUTTON = "reminders_calendar_today_button"
    const val CALENDAR_LEGEND_ROW = "reminders_calendar_legend_row"
    const val CALENDAR_AGENDA_HEADER = "reminders_calendar_agenda_header"
    const val CALENDAR_CLEAR_DAY_BUTTON = "reminders_calendar_clear_day_button"
    const val CALENDAR_EMPTY_AGENDA = "reminders_calendar_empty_agenda"

    fun dayCellTag(date: LocalDate): String = "reminders_calendar_day_$date"

    fun weekdayHeaderTag(dayOfWeek: DayOfWeek): String = "reminders_calendar_weekday_${dayOfWeek.name.lowercase(Locale.ROOT)}"
}

internal enum class RemindersCalendarListContentType {
    CALENDAR_CARD,
    CALENDAR_AGENDA_HEADER,
    CALENDAR_AGENDA_EMPTY,
}

private val REMINDERS_CALENDAR_WEEKDAYS: List<DayOfWeek> =
    listOf(
        DayOfWeek.SUNDAY,
        DayOfWeek.MONDAY,
        DayOfWeek.TUESDAY,
        DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY,
        DayOfWeek.FRIDAY,
        DayOfWeek.SATURDAY,
    )

private val VIEW_MODE_TOGGLE_MIN_INLINE_WIDTH = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH - 32.dp
private const val CALENDAR_NARROW_WEEKDAY_FONT_SCALE_THRESHOLD = 1.3f
private val CALENDAR_NARROW_WEEKDAY_MAX_WIDTH_THRESHOLD = 300.dp

@Composable
internal fun RemindersSearchAndViewModeRow(
    selectedMode: RemindersViewMode,
    onSelectMode: (RemindersViewMode) -> Unit,
    searchBar: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val stackControls =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
                minWidthForInline = VIEW_MODE_TOGGLE_MIN_INLINE_WIDTH,
                maxFontScaleForInline = CALENDAR_NARROW_WEEKDAY_FONT_SCALE_THRESHOLD,
            )
        if (stackControls) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                searchBar(Modifier.fillMaxWidth())
                RemindersViewModeToggle(
                    selectedMode = selectedMode,
                    onSelectMode = onSelectMode,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                searchBar(Modifier.weight(1f))
                RemindersViewModeToggle(
                    selectedMode = selectedMode,
                    onSelectMode = onSelectMode,
                )
            }
        }
    }
}

@Composable
internal fun RemindersViewModeToggle(
    selectedMode: RemindersViewMode,
    onSelectMode: (RemindersViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val toggleCd = stringResource(R.string.reminders_view_mode_cd)
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier) {
        val stackSegments =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
                minWidthForInline = 140.dp,
                maxFontScaleForInline = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
            )
        val containerShape = if (stackSegments) RoundedCornerShape(20.dp) else CircleShape
        val segmentShape = if (stackSegments) RoundedCornerShape(16.dp) else CircleShape
        val surfaceModifier = if (stackSegments) Modifier.fillMaxWidth() else Modifier
        Surface(
            shape = containerShape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, extendedColors.controlBorder),
            modifier =
                surfaceModifier
                    .semantics { contentDescription = toggleCd }
                    .selectableGroup()
                    .testTag(RemindersCalendarTestTags.MODE_TOGGLE),
        ) {
            if (stackSegments) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RemindersViewModeSegment(
                        label = stringResource(R.string.reminders_view_mode_list),
                        icon = Icons.AutoMirrored.Outlined.ViewList,
                        isSelected = selectedMode == RemindersViewMode.LIST,
                        testTag = RemindersCalendarTestTags.LIST_MODE_BUTTON,
                        shape = segmentShape,
                        allowWrap = true,
                        onClick = { onSelectMode(RemindersViewMode.LIST) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    RemindersViewModeSegment(
                        label = stringResource(R.string.reminders_view_mode_calendar),
                        icon = Icons.Outlined.CalendarMonth,
                        isSelected = selectedMode == RemindersViewMode.CALENDAR,
                        testTag = RemindersCalendarTestTags.CALENDAR_MODE_BUTTON,
                        shape = segmentShape,
                        allowWrap = true,
                        onClick = { onSelectMode(RemindersViewMode.CALENDAR) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RemindersViewModeSegment(
                        label = stringResource(R.string.reminders_view_mode_list),
                        icon = Icons.AutoMirrored.Outlined.ViewList,
                        isSelected = selectedMode == RemindersViewMode.LIST,
                        testTag = RemindersCalendarTestTags.LIST_MODE_BUTTON,
                        shape = segmentShape,
                        allowWrap = false,
                        onClick = { onSelectMode(RemindersViewMode.LIST) },
                    )
                    RemindersViewModeSegment(
                        label = stringResource(R.string.reminders_view_mode_calendar),
                        icon = Icons.Outlined.CalendarMonth,
                        isSelected = selectedMode == RemindersViewMode.CALENDAR,
                        testTag = RemindersCalendarTestTags.CALENDAR_MODE_BUTTON,
                        shape = segmentShape,
                        allowWrap = false,
                        onClick = { onSelectMode(RemindersViewMode.CALENDAR) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RemindersViewModeSegment(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    allowWrap: Boolean = false,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val containerColor = if (isSelected) extendedColors.primaryContainerSolid else Color.Transparent
    val contentColor = if (isSelected) extendedColors.onPrimaryContainerSolid else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clip(shape)
                .background(containerColor)
                .selectable(
                    selected = isSelected,
                    onClick = onClick,
                    role = Role.Tab,
                ).padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag(testTag),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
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

@Composable
internal fun RemindersCalendarCard(
    calendarMonth: RemindersCalendarMonth,
    onSelectDate: (LocalDate) -> Unit,
    onNavigateMonth: (Int) -> Unit,
    onJumpToToday: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val monthTitle =
        remember(calendarMonth.displayedYearMonth, locale) {
            formatCalendarMonthYear(calendarMonth.displayedYearMonth, locale)
        }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, extendedColors.cardBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(RemindersCalendarTestTags.CALENDAR_CARD),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RemindersCalendarHeader(
                monthTitle = monthTitle,
                showTodayButton = calendarMonth.showTodayButton,
                onNavigateMonth = onNavigateMonth,
                onJumpToToday = onJumpToToday,
            )
            RemindersCalendarWeekdayHeaderRow()
            RemindersCalendarDaysGrid(
                calendarMonth = calendarMonth,
                onSelectDate = onSelectDate,
            )
            RemindersCalendarLegendRow(
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
    }
}

@Composable
private fun RemindersCalendarHeader(
    monthTitle: String,
    showTodayButton: Boolean,
    onNavigateMonth: (Int) -> Unit,
    onJumpToToday: () -> Unit,
) {
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = { onNavigateMonth(-1) },
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(RemindersCalendarTestTags.CALENDAR_PREV_MONTH_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.reminders_calendar_prev_month_cd),
                )
            }
            AccessibleInlineStatusText(
                text = monthTitle,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag(RemindersCalendarTestTags.CALENDAR_MONTH_LABEL),
            )
            IconButton(
                onClick = { onNavigateMonth(1) },
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(RemindersCalendarTestTags.CALENDAR_NEXT_MONTH_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.reminders_calendar_next_month_cd),
                )
            }
        }
        if (showTodayButton) {
            TextButton(
                onClick = onJumpToToday,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(RemindersCalendarTestTags.CALENDAR_TODAY_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.reminders_calendar_today_action),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

private data class RemindersCalendarWeekdayHeaderLabel(
    val dayOfWeek: DayOfWeek,
    val visualLabel: String,
    val fullLabel: String,
)

@Composable
private fun RemindersCalendarWeekdayHeaderRow() {
    val locale = LocalLocale.current.platformLocale
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val useNarrowLabels =
            fontScale >= CALENDAR_NARROW_WEEKDAY_FONT_SCALE_THRESHOLD ||
                maxWidth < CALENDAR_NARROW_WEEKDAY_MAX_WIDTH_THRESHOLD
        val visualTextStyle = if (useNarrowLabels) TextStyle.NARROW_STANDALONE else TextStyle.SHORT_STANDALONE
        val weekdayHeaders =
            remember(locale, visualTextStyle) {
                REMINDERS_CALENDAR_WEEKDAYS.map { dayOfWeek ->
                    RemindersCalendarWeekdayHeaderLabel(
                        dayOfWeek = dayOfWeek,
                        visualLabel = dayOfWeek.getDisplayName(visualTextStyle, locale),
                        fullLabel = dayOfWeek.getDisplayName(TextStyle.FULL_STANDALONE, locale),
                    )
                }
            }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            weekdayHeaders.forEach { header ->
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
                            .testTag(RemindersCalendarTestTags.weekdayHeaderTag(header.dayOfWeek)),
                )
            }
        }
    }
}

@Composable
private fun RemindersCalendarDaysGrid(
    calendarMonth: RemindersCalendarMonth,
    onSelectDate: (LocalDate) -> Unit,
) {
    val totalSlots = calendarMonth.leadingEmptyCellCount + calendarMonth.days.size
    val weekCount = (totalSlots + 6) / 7
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (weekIndex in 0 until weekCount) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                for (dayCol in 0 until 7) {
                    val slotIndex = (weekIndex * 7) + dayCol
                    val dayIndex = slotIndex - calendarMonth.leadingEmptyCellCount
                    val day = calendarMonth.days.getOrNull(dayIndex)
                    if (day == null) {
                        Spacer(modifier = Modifier.weight(1f))
                    } else {
                        RemindersCalendarDayCell(
                            day = day,
                            onClick = { onSelectDate(day.date) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

private data class RemindersCalendarDayCellPalette(
    val containerColor: Color,
    val dayNumberColor: Color,
    val borderStroke: BorderStroke?,
)

@Composable
private fun rememberRemindersCalendarDayCellPalette(day: RemindersCalendarDaySummary): RemindersCalendarDayCellPalette {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val containerColor =
        when {
            day.isSelected -> extendedColors.primaryContainerSolid
            day.isToday -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            else -> Color.Transparent
        }
    val dayNumberColor =
        when {
            day.isSelected -> extendedColors.onPrimaryContainerSolid
            day.isToday -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurface
        }
    val borderStroke =
        if (day.isToday && !day.isSelected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        }
    return RemindersCalendarDayCellPalette(
        containerColor = containerColor,
        dayNumberColor = dayNumberColor,
        borderStroke = borderStroke,
    )
}

@Composable
private fun RemindersCalendarDayCell(
    day: RemindersCalendarDaySummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cellCd = buildRemindersCalendarDayCd(day)
    val palette = rememberRemindersCalendarDayCellPalette(day)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = palette.containerColor,
        border = palette.borderStroke,
        modifier =
            modifier
                .heightIn(min = 52.dp)
                .clip(RoundedCornerShape(10.dp))
                .testTag(RemindersCalendarTestTags.dayCellTag(day.date))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics(mergeDescendants = true) {
                    contentDescription = cellCd
                    selected = day.isSelected
                },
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
                text = day.date.dayOfMonth.toString(),
                style =
                    MaterialTheme.typography.labelMedium
                        .withTabularNumbers()
                        .copy(fontWeight = if (day.isSelected || day.isToday) FontWeight.Bold else FontWeight.Medium),
                color = palette.dayNumberColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (day.hasReminders) {
                RemindersCalendarDayIndicator(
                    day = day,
                    isSelected = day.isSelected,
                )
            }
        }
    }
}

private data class DayIndicatorStyle(
    val badgeText: String,
    val containerColor: Color,
    val contentColor: Color,
)

private fun formatDayIndicatorBadgeText(day: RemindersCalendarDaySummary): String {
    val count = day.totalCount
    return when {
        day.hasOverdue -> if (count > 1) "!$count" else "!"
        day.hasDueToday -> "•$count"
        day.hasUpcoming -> count.toString()
        else -> if (count > 1) "✓$count" else "✓"
    }
}

@Composable
private fun resolveDayIndicatorStyle(
    day: RemindersCalendarDaySummary,
    isSelected: Boolean,
): DayIndicatorStyle {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val badgeText = formatDayIndicatorBadgeText(day)
    if (isSelected) {
        return DayIndicatorStyle(
            badgeText = badgeText,
            containerColor = extendedColors.onSolidBadge.container,
            contentColor = extendedColors.onSolidBadge.content,
        )
    }
    val (container, content) =
        when {
            day.hasOverdue -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
            day.hasDueToday -> extendedColors.autoPayBadgeContainer to extendedColors.onAutoPayBadgeContainer
            day.hasUpcoming ->
                MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
        }
    return DayIndicatorStyle(
        badgeText = badgeText,
        containerColor = container,
        contentColor = content,
    )
}

@Composable
private fun RemindersCalendarDayIndicator(
    day: RemindersCalendarDaySummary,
    isSelected: Boolean,
) {
    val style = resolveDayIndicatorStyle(day = day, isSelected = isSelected)
    Surface(
        shape = CircleShape,
        color = style.containerColor,
        modifier = Modifier.decorativeSemantics(),
    ) {
        Text(
            text = style.badgeText,
            style =
                MaterialTheme.typography.labelSmall
                    .withTabularNumbers()
                    .copy(fontWeight = FontWeight.Bold),
            color = style.contentColor,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun buildRemindersCalendarDayCd(day: RemindersCalendarDaySummary): String {
    val locale = LocalLocale.current.platformLocale
    val dateLabel = remember(day.date, locale) { formatCalendarLocalDate(day.date, locale) }
    val parts = ArrayList<String>(5)
    parts.add(dateLabel)
    if (day.isToday) {
        parts.add(stringResource(R.string.reminders_calendar_day_today_cd))
    }
    if (day.totalCount == 0) {
        parts.add(stringResource(R.string.reminders_calendar_day_none_cd))
    } else {
        parts.add(
            pluralStringResource(
                R.plurals.reminders_calendar_day_count_cd,
                day.totalCount,
                day.totalCount,
            ),
        )
    }
    if (day.overdueCount > 0) {
        parts.add(stringResource(R.string.reminders_calendar_day_overdue_cd, day.overdueCount))
    }
    if (day.isSelected) {
        parts.add(stringResource(R.string.reminders_calendar_day_selected_cd))
    }
    return parts.joinToString(", ")
}

@Composable
private fun RemindersCalendarLegendRow(modifier: Modifier = Modifier) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    FlowRow(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(RemindersCalendarTestTags.CALENDAR_LEGEND_ROW),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        CalendarLegendBadgeItem(
            marker = "!",
            label = stringResource(R.string.reminders_calendar_legend_overdue),
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
        CalendarLegendBadgeItem(
            marker = "•",
            label = stringResource(R.string.reminders_calendar_legend_due_today),
            containerColor = extendedColors.autoPayBadgeContainer,
            contentColor = extendedColors.onAutoPayBadgeContainer,
        )
        CalendarLegendBadgeItem(
            marker = "1",
            label = stringResource(R.string.reminders_calendar_legend_upcoming),
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        CalendarLegendBadgeItem(
            marker = "✓",
            label = stringResource(R.string.reminders_calendar_legend_completed),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CalendarLegendBadgeItem(
    marker: String,
    label: String,
    containerColor: Color,
    contentColor: Color,
) {
    Row(
        modifier = Modifier.mergedSemanticGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color = containerColor,
            modifier = Modifier.decorativeSemantics(),
        ) {
            Text(
                text = marker,
                style =
                    MaterialTheme.typography.labelSmall
                        .withTabularNumbers()
                        .copy(fontWeight = FontWeight.Bold),
                color = contentColor,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun RemindersCalendarAgendaHeader(
    calendarMonth: RemindersCalendarMonth,
    onClearSelectedDate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalLocale.current.platformLocale
    val selectedDate = calendarMonth.selectedDate
    val headerText =
        if (selectedDate != null) {
            val formattedDate = remember(selectedDate, locale) { formatCalendarLocalDate(selectedDate, locale) }
            stringResource(
                R.string.reminders_calendar_selected_day_header,
                formattedDate,
                calendarMonth.agendaReminders.size,
            )
        } else {
            val formattedMonth =
                remember(calendarMonth.displayedYearMonth, locale) {
                    formatCalendarMonthYear(calendarMonth.displayedYearMonth, locale)
                }
            stringResource(
                R.string.reminders_calendar_month_agenda_header,
                formattedMonth,
                calendarMonth.agendaReminders.size,
            )
        }
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = headerText,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(RemindersCalendarTestTags.CALENDAR_AGENDA_HEADER),
        )
        if (selectedDate != null) {
            TextButton(
                onClick = onClearSelectedDate,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(RemindersCalendarTestTags.CALENDAR_CLEAR_DAY_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.reminders_calendar_clear_day_action),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
internal fun RemindersCalendarEmptyAgendaCard(
    calendarMonth: RemindersCalendarMonth,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val selectedDate = calendarMonth.selectedDate
    val title =
        if (selectedDate != null) {
            val formattedDate = remember(selectedDate, locale) { formatCalendarLocalDate(selectedDate, locale) }
            stringResource(R.string.reminders_calendar_empty_day_title, formattedDate)
        } else {
            val formattedMonth =
                remember(calendarMonth.displayedYearMonth, locale) {
                    formatCalendarMonthYear(calendarMonth.displayedYearMonth, locale)
                }
            stringResource(R.string.reminders_calendar_empty_month_title, formattedMonth)
        }
    val body =
        if (selectedDate != null) {
            stringResource(R.string.reminders_calendar_empty_day_body)
        } else {
            stringResource(R.string.reminders_calendar_empty_month_body)
        }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extendedColors.cardBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatCalendarMonthYear(
    yearMonth: YearMonth,
    locale: Locale,
): String = DateTimeFormatter.ofPattern("MMMM yyyy", locale).format(yearMonth)

private fun formatCalendarLocalDate(
    date: LocalDate,
    locale: Locale,
): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)
