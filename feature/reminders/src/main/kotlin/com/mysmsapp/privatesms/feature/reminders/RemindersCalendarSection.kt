@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.CalendarGridMath
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveViewModeOption
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveViewModeToggle
import com.mysmsapp.privatesms.core.designsystem.component.CalendarCardShell
import com.mysmsapp.privatesms.core.designsystem.component.CalendarDayCellShell
import com.mysmsapp.privatesms.core.designsystem.component.CalendarDefaults
import com.mysmsapp.privatesms.core.designsystem.component.CalendarMonthGrid
import com.mysmsapp.privatesms.core.designsystem.component.CalendarMonthHeader
import com.mysmsapp.privatesms.core.designsystem.component.CalendarWeekdayHeaderRow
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
    const val CALENDAR_EMPTY_AGENDA_SHOW_MONTH_BUTTON = "reminders_calendar_empty_agenda_show_month_button"
    const val CALENDAR_EMPTY_AGENDA_NEW_REMINDER_BUTTON = "reminders_calendar_empty_agenda_new_reminder_button"

    fun dayCellTag(date: LocalDate): String = "reminders_calendar_day_$date"

    fun weekdayHeaderTag(dayOfWeek: DayOfWeek): String = "reminders_calendar_weekday_${dayOfWeek.name.lowercase(Locale.ROOT)}"
}

internal enum class RemindersCalendarListContentType {
    CALENDAR_CARD,
    CALENDAR_AGENDA_HEADER,
    CALENDAR_AGENDA_EMPTY,
}

private val VIEW_MODE_TOGGLE_MIN_INLINE_WIDTH = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH - 32.dp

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
                maxFontScaleForInline = CalendarDefaults.NARROW_WEEKDAY_FONT_SCALE_THRESHOLD,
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
    val options =
        listOf(
            AdaptiveViewModeOption(
                value = RemindersViewMode.LIST,
                label = stringResource(R.string.reminders_view_mode_list),
                icon = Icons.AutoMirrored.Outlined.ViewList,
                testTag = RemindersCalendarTestTags.LIST_MODE_BUTTON,
            ),
            AdaptiveViewModeOption(
                value = RemindersViewMode.CALENDAR,
                label = stringResource(R.string.reminders_view_mode_calendar),
                icon = Icons.Outlined.CalendarMonth,
                testTag = RemindersCalendarTestTags.CALENDAR_MODE_BUTTON,
            ),
        )
    AdaptiveViewModeToggle(
        options = options,
        selectedValue = selectedMode,
        onSelect = onSelectMode,
        contentDescription = stringResource(R.string.reminders_view_mode_cd),
        modifier = modifier,
        toggleTestTag = RemindersCalendarTestTags.MODE_TOGGLE,
        minWidthForInline = 140.dp,
        maxFontScaleForInline = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
        segmentHorizontalPadding = 10.dp,
        segmentHorizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    )
}

@Composable
internal fun RemindersCalendarCard(
    calendarMonth: RemindersCalendarMonth,
    onSelectDate: (LocalDate) -> Unit,
    onNavigateMonth: (Int) -> Unit,
    onJumpToToday: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalLocale.current.platformLocale
    val weekdays = remember(locale) { CalendarGridMath.weekdaysFor(locale) }
    val monthTitle =
        remember(calendarMonth.displayedYearMonth, locale) {
            formatCalendarMonthYear(calendarMonth.displayedYearMonth, locale)
        }
    CalendarCardShell(
        modifier = modifier.testTag(RemindersCalendarTestTags.CALENDAR_CARD),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 12.dp),
        header = {
            CalendarMonthHeader(
                monthTitle = monthTitle,
                modifier = Modifier.padding(horizontal = 4.dp),
                showNavigation = true,
                onNavigatePrevious = { onNavigateMonth(-1) },
                onNavigateNext = { onNavigateMonth(1) },
                previousMonthContentDescription = stringResource(R.string.reminders_calendar_prev_month_cd),
                nextMonthContentDescription = stringResource(R.string.reminders_calendar_next_month_cd),
                monthLabelTestTag = RemindersCalendarTestTags.CALENDAR_MONTH_LABEL,
                previousButtonTestTag = RemindersCalendarTestTags.CALENDAR_PREV_MONTH_BUTTON,
                nextButtonTestTag = RemindersCalendarTestTags.CALENDAR_NEXT_MONTH_BUTTON,
                trailingAction =
                    if (calendarMonth.showTodayButton) {
                        {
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
                    } else {
                        null
                    },
            )
        },
        weekdayHeader = {
            CalendarWeekdayHeaderRow(
                weekdays = weekdays,
                horizontalSpacing = 1.dp,
                weekdayTestTag = RemindersCalendarTestTags::weekdayHeaderTag,
            )
        },
        grid = {
            CalendarMonthGrid(
                leadingEmptyCellCount = calendarMonth.leadingEmptyCellCount,
                days = calendarMonth.days,
                horizontalSpacing = 1.dp,
                verticalSpacing = 4.dp,
            ) { day, cellModifier ->
                RemindersCalendarDayCell(
                    day = day,
                    onClick = { onSelectDate(day.date) },
                    modifier = cellModifier,
                )
            }
        },
        footer = {
            RemindersCalendarLegendRow(
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        },
    )
}

@Composable
private fun RemindersCalendarDayCell(
    day: RemindersCalendarDaySummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cellCd = buildRemindersCalendarDayCd(day)
    CalendarDayCellShell(
        dayNumber = day.date.dayOfMonth,
        isSelected = day.isSelected,
        isToday = day.isToday,
        onClick = onClick,
        modifier = modifier,
        testTag = RemindersCalendarTestTags.dayCellTag(day.date),
        semanticsModifier =
            Modifier.semantics(mergeDescendants = true) {
                contentDescription = cellCd
                selected = day.isSelected
            },
    ) {
        if (day.hasReminders) {
            RemindersCalendarDayIndicator(
                day = day,
                isSelected = day.isSelected,
            )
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
        shape = MaterialTheme.shapes.small,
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
            textAlign = TextAlign.Center,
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
        AccessibleInlineStatusText(
            text = headerText,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier =
                Modifier
                    .semantics { heading() }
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
    onClearSelectedDate: () -> Unit = {},
    onCreateReminder: () -> Unit = {},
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (selectedDate != null) {
                    OutlinedButton(
                        onClick = onClearSelectedDate,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA_SHOW_MONTH_BUTTON),
                    ) {
                        Text(
                            text = stringResource(R.string.reminders_calendar_empty_show_full_month_action),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                Button(
                    onClick = onCreateReminder,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA_NEW_REMINDER_BUTTON),
                ) {
                    Text(
                        text = stringResource(R.string.reminders_new_reminder_fab),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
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
