@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.CalendarGridMath
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveViewModeOption
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveViewModeToggle
import com.mysmsapp.privatesms.core.designsystem.component.CalendarCardShell
import com.mysmsapp.privatesms.core.designsystem.component.CalendarDayCellShell
import com.mysmsapp.privatesms.core.designsystem.component.CalendarMonthGrid
import com.mysmsapp.privatesms.core.designsystem.component.CalendarMonthHeader
import com.mysmsapp.privatesms.core.designsystem.component.CalendarWeekdayHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.withTabularNumbers
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale

object PassbookActivityCalendarTestTags {
    const val MODE_TOGGLE = "passbook_activity_mode_toggle"
    const val LIST_MODE_BUTTON = "passbook_activity_mode_list"
    const val CALENDAR_MODE_BUTTON = "passbook_activity_mode_calendar"
    const val CALENDAR_CARD = "passbook_activity_calendar_card"
    const val CALENDAR_MONTH_LABEL = "passbook_calendar_month_label"
    const val CALENDAR_PREV_MONTH_BUTTON = "passbook_calendar_prev_month"
    const val CALENDAR_NEXT_MONTH_BUTTON = "passbook_calendar_next_month"
    const val CALENDAR_RETURN_MONTH_BUTTON = "passbook_calendar_return_month_scope"
    const val CALENDAR_SELECTED_DAY_STRIP = "passbook_calendar_selected_day_strip"
    const val CALENDAR_CLEAR_DAY_BUTTON = "passbook_calendar_clear_day_button"

    fun dayCellTag(date: LocalDate): String = "passbook_calendar_day_$date"

    fun billRowTag(billId: String): String = "passbook_calendar_bill_$billId"

    fun weekdayHeaderTag(dayOfWeek: DayOfWeek): String = "passbook_calendar_weekday_${dayOfWeek.name.lowercase(Locale.ROOT)}"
}

private val ACTIVITY_HEADER_HORIZONTAL_PADDING = 16.dp
private val VIEW_MODE_TOGGLE_MIN_INLINE_WIDTH =
    AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH - (ACTIVITY_HEADER_HORIZONTAL_PADDING * 2)

@Composable
internal fun PassbookActivityViewModeToggle(
    selectedMode: PassbookActivityViewMode,
    onSelectMode: (PassbookActivityViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options =
        listOf(
            AdaptiveViewModeOption(
                value = PassbookActivityViewMode.LIST,
                label = stringResource(R.string.passbook_activity_mode_list),
                icon = Icons.AutoMirrored.Outlined.ViewList,
                testTag = PassbookActivityCalendarTestTags.LIST_MODE_BUTTON,
            ),
            AdaptiveViewModeOption(
                value = PassbookActivityViewMode.CALENDAR,
                label = stringResource(R.string.passbook_activity_mode_calendar),
                icon = Icons.Outlined.CalendarMonth,
                testTag = PassbookActivityCalendarTestTags.CALENDAR_MODE_BUTTON,
            ),
        )
    AdaptiveViewModeToggle(
        options = options,
        selectedValue = selectedMode,
        onSelect = onSelectMode,
        contentDescription = stringResource(R.string.passbook_activity_view_mode_cd),
        modifier = modifier,
        toggleTestTag = PassbookActivityCalendarTestTags.MODE_TOGGLE,
        minWidthForInline = VIEW_MODE_TOGGLE_MIN_INLINE_WIDTH,
        maxFontScaleForInline = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
        segmentHorizontalPadding = 12.dp,
        segmentHorizontalArrangement = Arrangement.spacedBy(4.dp),
    )
}

@Composable
internal fun PassbookActivityCalendarCard(
    calendarMonth: PassbookActivityCalendarMonth,
    hideBalances: Boolean,
    onSelectDate: (LocalDate) -> Unit,
    onNavigateMonth: (Int) -> Unit,
    onReturnToMonthScope: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalLocale.current.platformLocale
    val weekdays = remember(locale) { CalendarGridMath.weekdaysFor(locale) }
    val leadingEmptyCellCount =
        remember(calendarMonth.displayedYearMonth, locale) {
            CalendarGridMath.leadingEmptyCellCount(calendarMonth.displayedYearMonth, locale)
        }
    val monthTitle =
        remember(calendarMonth.displayedYearMonth, locale) {
            val monthStartMillis = SmsDateFormatter.monthEpochBounds(calendarMonth.displayedYearMonth).first
            PassbookDateFormatters.formatMonthYear(monthStartMillis, locale = locale)
        }
    CalendarCardShell(
        modifier = modifier.testTag(PassbookActivityCalendarTestTags.CALENDAR_CARD),
        contentPadding = PaddingValues(12.dp),
        header = {
            CalendarMonthHeader(
                monthTitle = monthTitle,
                showNavigation = calendarMonth.navigableYearMonths.size > 1,
                canNavigatePrevious = calendarMonth.canNavigatePreviousMonth,
                canNavigateNext = calendarMonth.canNavigateNextMonth,
                onNavigatePrevious = { onNavigateMonth(-1) },
                onNavigateNext = { onNavigateMonth(1) },
                previousMonthContentDescription = stringResource(R.string.passbook_calendar_prev_month_cd),
                nextMonthContentDescription = stringResource(R.string.passbook_calendar_next_month_cd),
                monthLabelTestTag = PassbookActivityCalendarTestTags.CALENDAR_MONTH_LABEL,
                previousButtonTestTag = PassbookActivityCalendarTestTags.CALENDAR_PREV_MONTH_BUTTON,
                nextButtonTestTag = PassbookActivityCalendarTestTags.CALENDAR_NEXT_MONTH_BUTTON,
                trailingAction =
                    if (calendarMonth.isMultiMonthScope) {
                        {
                            TextButton(
                                onClick = onReturnToMonthScope,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(PassbookActivityCalendarTestTags.CALENDAR_RETURN_MONTH_BUTTON),
                            ) {
                                Text(
                                    text = stringResource(R.string.passbook_calendar_return_month_scope),
                                    style = MaterialTheme.typography.labelMedium,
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
                horizontalSpacing = 2.dp,
                weekdayTestTag = PassbookActivityCalendarTestTags::weekdayHeaderTag,
            )
        },
        grid = {
            CalendarMonthGrid(
                leadingEmptyCellCount = leadingEmptyCellCount,
                days = calendarMonth.days,
                horizontalSpacing = 2.dp,
                verticalSpacing = 4.dp,
            ) { day, cellModifier ->
                CalendarDayCell(
                    day = day,
                    hideBalances = hideBalances,
                    onClick = { onSelectDate(day.date) },
                    modifier = cellModifier,
                )
            }
        },
        footer = { CalendarLegendRow() },
    )
}

@Composable
private fun CalendarDayCell(
    day: PassbookCalendarDayAggregate,
    hideBalances: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hiddenLabel = passbookHiddenAmountLabel()
    val spendDisplay =
        remember(
            day.hasSpend,
            day.displaySpendMinorUnits,
            day.displaySpendCurrencyCode,
            hideBalances,
            hiddenLabel,
        ) {
            if (day.hasSpend) {
                PassbookActivityCalendarCalculator.formatCompactSpendDisplay(
                    amountMinorUnits = day.displaySpendMinorUnits,
                    hideBalances = hideBalances,
                    hiddenAmountLabel = hiddenLabel,
                    currencyCode = day.displaySpendCurrencyCode,
                )
            } else {
                null
            }
        }
    val cellCd = buildCalendarDayContentDescription(day = day, spendSpokenText = spendDisplay?.spokenText)

    CalendarDayCellShell(
        dayNumber = day.date.dayOfMonth,
        isSelected = day.isSelected,
        isToday = day.isToday,
        isInActivePeriod = day.isInActivePeriod,
        onClick = onClick,
        modifier = modifier,
        testTag = PassbookActivityCalendarTestTags.dayCellTag(day.date),
        semanticsModifier =
            Modifier.passbookMaskedContainerSemantics(
                contentDescription = cellCd,
                role = Role.Button,
                selected = day.isSelected,
            ),
    ) { palette ->
        if (spendDisplay != null) {
            PassbookMaskedText(
                visualText = spendDisplay.visualText,
                spokenText = spendDisplay.spokenText,
                isMasked = hideBalances,
                style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                color = palette.secondaryContentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (day.hasCredit || day.hasBills) {
            CalendarDayIndicatorRow(
                hasCredit = day.hasCredit,
                billCount = day.bills.size,
                isSelected = day.isSelected,
            )
        }
    }
}

@Composable
private fun CalendarDayIndicatorRow(
    hasCredit: Boolean,
    billCount: Int,
    isSelected: Boolean,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasCredit) {
            Box(
                modifier =
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) extendedColors.onPrimaryContainerSolid else extendedColors.accentForeground,
                        ),
            )
        }
        if (billCount > 0) {
            Surface(
                shape = CircleShape,
                color =
                    if (isSelected) {
                        extendedColors.onSolidBadge.container
                    } else {
                        extendedColors.autoPayBadgeContainer
                    },
            ) {
                Text(
                    text = if (billCount > 1) billCount.toString() else "!",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color =
                        if (isSelected) {
                            extendedColors.onSolidBadge.content
                        } else {
                            extendedColors.onAutoPayBadgeContainer
                        },
                    modifier = Modifier.padding(horizontal = 4.dp),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun buildCalendarDayContentDescription(
    day: PassbookCalendarDayAggregate,
    spendSpokenText: String?,
): String {
    val locale = LocalLocale.current.platformLocale
    val dateLabel =
        remember(day.date, locale) {
            PassbookDateFormatters.formatLocalDate(day.date, locale = locale)
        }
    val parts = ArrayList<String>(4)
    parts.add(dateLabel)
    if (spendSpokenText != null) {
        parts.add(stringResource(R.string.passbook_calendar_day_spend_cd, spendSpokenText))
    }
    if (day.hasCredit) {
        parts.add(stringResource(R.string.passbook_calendar_day_credit_cd))
    }
    if (day.bills.isNotEmpty()) {
        parts.add(
            pluralStringResource(
                R.plurals.passbook_calendar_day_bills_cd,
                day.bills.size,
                day.bills.size,
            ),
        )
    }
    if (day.isSelected) {
        parts.add(stringResource(R.string.passbook_calendar_day_selected_cd))
    }
    return parts.joinToString(", ")
}

@Composable
private fun CalendarLegendRow() {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.mergedSemanticGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(extendedColors.accentForeground),
            )
            Text(
                text = stringResource(R.string.passbook_calendar_legend_credit),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier.mergedSemanticGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = extendedColors.autoPayBadgeContainer,
                modifier = Modifier.decorativeSemantics(),
            ) {
                Text(
                    text = "!",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = extendedColors.onAutoPayBadgeContainer,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            Text(
                text = stringResource(R.string.passbook_calendar_legend_bill_due),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun PassbookCalendarSelectedDayBillsStrip(
    selectedDate: LocalDate,
    bills: List<PassbookCalendarBillItem>,
    hideBalances: Boolean,
    onClearDate: () -> Unit,
    onBillClick: (PassbookCalendarBillItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val formattedDate =
        remember(selectedDate, locale) {
            PassbookDateFormatters.formatLocalDate(selectedDate, locale = locale)
        }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extendedColors.cardBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookActivityCalendarTestTags.CALENDAR_SELECTED_DAY_STRIP),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.passbook_calendar_selected_date_header, formattedDate),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier
                            .weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                )
                TextButton(
                    onClick = onClearDate,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookActivityCalendarTestTags.CALENDAR_CLEAR_DAY_BUTTON),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_calendar_show_all_days),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            if (bills.isNotEmpty()) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.passbook_calendar_upcoming_bills_header,
                            bills.size,
                            bills.size,
                        ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                bills.forEachIndexed { index, bill ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    CalendarBillStripRow(
                        bill = bill,
                        hideBalances = hideBalances,
                        onClick = { onBillClick(bill) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CalendarBillStripRow(
    bill: PassbookCalendarBillItem,
    hideBalances: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = 6.dp, horizontal = 4.dp)
                .testTag(PassbookActivityCalendarTestTags.billRowTag(bill.id)),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CalendarBillSourceBadge(source = bill.source)
                CalendarBillAccountSuffixText(rawAccountLast4 = bill.accountLast4)
            }
            Text(
                text = bill.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        val amountPaise = bill.amountPaise
        if (amountPaise != null && amountPaise > 0L) {
            PassbookMaskedAmountText(
                paise = amountPaise,
                hideBalances = hideBalances,
                currencyCode = bill.currencyCode,
                style = MaterialTheme.typography.titleSmall.withTabularNumbers(),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
internal fun calendarBillSourceLabel(source: PassbookCalendarBillSource): String =
    when (source) {
        PassbookCalendarBillSource.UPCOMING_MANDATE ->
            stringResource(R.string.passbook_calendar_bill_source_autopay)
        PassbookCalendarBillSource.RECURRING_COMMITMENT ->
            stringResource(R.string.passbook_calendar_bill_source_recurring)
        PassbookCalendarBillSource.MANUAL_RECURRING ->
            stringResource(R.string.passbook_calendar_bill_source_manual_recurring)
        PassbookCalendarBillSource.CARD_BILL_DUE ->
            stringResource(R.string.passbook_calendar_bill_source_card_bill)
    }

@Composable
internal fun CalendarBillSourceBadge(
    source: PassbookCalendarBillSource,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = CircleShape,
        color = extendedColors.autoPayBadgeContainer,
        modifier = modifier,
    ) {
        Text(
            text = calendarBillSourceLabel(source),
            style = MaterialTheme.typography.labelSmall,
            color = extendedColors.onAutoPayBadgeContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
internal fun CalendarBillAccountSuffixText(
    rawAccountLast4: String,
    modifier: Modifier = Modifier,
) {
    val formattedAccountSuffix = formatCalendarBillAccountSuffix(rawAccountLast4) ?: return
    Text(
        text = formattedAccountSuffix,
        style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

internal fun formatCalendarBillAccountSuffix(rawAccountLast4: String): String? {
    val trimmed = rawAccountLast4.trim()
    if (trimmed.isEmpty() || trimmed == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
        return null
    }
    return if (trimmed.length == 4 && trimmed.all { it.isDigit() }) {
        "••$trimmed"
    } else {
        trimmed
    }
}
