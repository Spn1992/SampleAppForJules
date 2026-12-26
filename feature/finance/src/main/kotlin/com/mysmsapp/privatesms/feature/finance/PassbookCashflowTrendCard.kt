package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlin.math.abs

@Composable
internal fun formatSignedCashflowDisplay(
    netCashflowPaise: Long,
    hideBalances: Boolean,
): String {
    if (hideBalances) return passbookMaskedAmountDisplay(netCashflowPaise, hideBalances = true).visualText
    return when {
        netCashflowPaise > 0L -> "+${InrCurrencyFormatter.formatRupeesFromPaise(netCashflowPaise)}"
        netCashflowPaise < 0L -> InrCurrencyFormatter.formatRupeesFromPaise(netCashflowPaise)
        else -> InrCurrencyFormatter.formatRupeesFromPaise(0L)
    }
}

@Composable
internal fun formatSignedCashflowContentDescription(
    netCashflowPaise: Long,
    hideBalances: Boolean,
): String {
    if (hideBalances) return passbookHiddenAmountLabel()
    val absFormatted = InrCurrencyFormatter.formatRupeesFromPaise(abs(netCashflowPaise))
    return when {
        netCashflowPaise > 0L -> stringResource(R.string.passbook_cashflow_net_positive_cd, absFormatted)
        netCashflowPaise < 0L -> stringResource(R.string.passbook_cashflow_net_negative_cd, absFormatted)
        else -> absFormatted
    }
}

@Composable
internal fun PassbookCashflowTrendCard(
    trend: PassbookCashflowTrendSummary,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    forecast: PassbookForwardCashflowSummary = PassbookForwardCashflowSummary.EMPTY,
    initialMode: PassbookCashflowDisplayMode = PassbookCashflowDisplayMode.HISTORY,
    initialHorizon: PassbookForecastHorizon = PassbookForecastHorizon.DAYS_30,
    initialIncludeRecurringIncome: Boolean = false,
) {
    var mode by rememberSaveable(initialMode) { mutableStateOf(initialMode) }
    var selectedHorizon by rememberSaveable(initialHorizon) { mutableStateOf(initialHorizon) }
    var includeRecurringIncome by rememberSaveable(initialIncludeRecurringIncome) {
        mutableStateOf(initialIncludeRecurringIncome)
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.CASHFLOW_TREND_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_insights_cashflow_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            CashflowModeToggleRow(
                mode = mode,
                onSelectMode = { mode = it },
            )
            when (mode) {
                PassbookCashflowDisplayMode.HISTORY -> {
                    CashflowHistoryContent(
                        trend = trend,
                        hideBalances = hideBalances,
                    )
                }
                PassbookCashflowDisplayMode.FORECAST -> {
                    CashflowForecastContent(
                        forecast = forecast,
                        selectedHorizon = selectedHorizon,
                        onSelectHorizon = { selectedHorizon = it },
                        includeRecurringIncome = includeRecurringIncome,
                        onToggleIncludeRecurringIncome = { includeRecurringIncome = !includeRecurringIncome },
                        hideBalances = hideBalances,
                    )
                }
            }
        }
    }
}

@Composable
private fun CashflowModeToggleRow(
    mode: PassbookCashflowDisplayMode,
    onSelectMode: (PassbookCashflowDisplayMode) -> Unit,
) {
    val historyCd = stringResource(R.string.passbook_cashflow_mode_history_cd)
    val forecastCd = stringResource(R.string.passbook_cashflow_mode_forecast_cd)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PrivateSmsFilterChip(
            selected = mode == PassbookCashflowDisplayMode.HISTORY,
            onClick = { onSelectMode(PassbookCashflowDisplayMode.HISTORY) },
            role = Role.Tab,
            label = { Text(text = stringResource(R.string.passbook_cashflow_mode_history)) },
            modifier =
                Modifier
                    .testTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_HISTORY)
                    .semantics { contentDescription = historyCd },
        )
        PrivateSmsFilterChip(
            selected = mode == PassbookCashflowDisplayMode.FORECAST,
            onClick = { onSelectMode(PassbookCashflowDisplayMode.FORECAST) },
            role = Role.Tab,
            label = { Text(text = stringResource(R.string.passbook_cashflow_mode_forecast)) },
            modifier =
                Modifier
                    .testTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_FORECAST)
                    .semantics { contentDescription = forecastCd },
        )
    }
}

@Composable
private fun CashflowHistoryContent(
    trend: PassbookCashflowTrendSummary,
    hideBalances: Boolean,
) {
    if (trend.isEmpty) {
        Text(
            text = stringResource(R.string.passbook_insights_cashflow_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(PassbookAnalyticsTestTags.CASHFLOW_TREND_EMPTY),
        )
    } else {
        val maxFlow = trend.maxMonthlyFlowPaise.coerceAtLeast(1L)
        trend.points.forEach { point ->
            CashflowTrendMonthRow(
                point = point,
                maxFlowPaise = maxFlow,
                hideBalances = hideBalances,
            )
        }
    }
}

@Composable
private fun CashflowTrendMonthRow(
    point: PassbookMonthlyCashflowPoint,
    maxFlowPaise: Long,
    hideBalances: Boolean,
) {
    val incomeDisplay = passbookMaskedAmountDisplay(point.incomePaise, hideBalances)
    val spendDisplay = passbookMaskedAmountDisplay(point.spendPaise, hideBalances)
    val netText = formatSignedCashflowDisplay(point.netCashflowPaise, hideBalances)
    val netCd = formatSignedCashflowContentDescription(point.netCashflowPaise, hideBalances)
    val rowCd =
        stringResource(
            R.string.passbook_insights_cashflow_row_cd,
            point.monthLabel,
            incomeDisplay.spokenText,
            spendDisplay.spokenText,
            netCd,
        )
    val incomeFraction = (point.incomePaise.toDouble() / maxFlowPaise.toDouble()).toFloat().coerceIn(0f, 1f)
    val spendFraction = (point.spendPaise.toDouble() / maxFlowPaise.toDouble()).toFloat().coerceIn(0f, 1f)
    val netColor =
        when {
            hideBalances -> MaterialTheme.colorScheme.onSurface
            point.netCashflowPaise > 0L -> MaterialTheme.colorScheme.primary
            point.netCashflowPaise < 0L -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurface
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .testTag(PassbookAnalyticsTestTags.cashflowMonthRow(point.yearMonth.toString()))
                .semantics(mergeDescendants = true) {
                    contentDescription = rowCd
                },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = point.monthLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (point.isSelectedMonth) FontWeight.SemiBold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = netText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = netColor,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_insights_cashflow_in_short, incomeDisplay.visualText),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.passbook_insights_cashflow_out_short, spendDisplay.visualText),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!hideBalances) {
            AccessibleProgressIndicator(
                contentDescription = rowCd,
                variant = AccessibleProgressIndicatorVariant.Linear,
                progress = { incomeFraction },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                color = MaterialTheme.colorScheme.primary,
            )
            AccessibleProgressIndicator(
                contentDescription = rowCd,
                variant = AccessibleProgressIndicatorVariant.Linear,
                progress = { spendFraction },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                color = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}
