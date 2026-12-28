package com.mysmsapp.privatesms.feature.finance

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup

@Composable
internal fun CashflowForecastContent(
    forecast: PassbookForwardCashflowSummary,
    selectedHorizon: PassbookForecastHorizon,
    onSelectHorizon: (PassbookForecastHorizon) -> Unit,
    includeRecurringIncome: Boolean,
    onToggleIncludeRecurringIncome: () -> Unit,
    hideBalances: Boolean,
) {
    val activeForecast =
        forecast.forecastFor(
            horizon = selectedHorizon,
            includeRecurringIncome = includeRecurringIncome,
        )

    CashflowForecastControls(
        selectedHorizon = selectedHorizon,
        onSelectHorizon = onSelectHorizon,
        includeRecurringIncome = includeRecurringIncome,
        onToggleIncludeRecurringIncome = onToggleIncludeRecurringIncome,
        forecast = forecast,
        hideBalances = hideBalances,
    )

    if (activeForecast.isEmpty) {
        AccessibleInlineStatusText(
            text = stringResource(R.string.passbook_cashflow_forecast_empty, selectedHorizon.days),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_EMPTY),
        )
        return
    }

    CashflowForecastSummaryStrip(
        forecast = activeForecast,
        hideBalances = hideBalances,
    )

    if (activeForecast.overdueBillsPaise > 0L) {
        CashflowForecastOverdueRow(
            overdueBillsPaise = activeForecast.overdueBillsPaise,
            overdueBillCount = activeForecast.overdueBillCount,
            endingLiquidBalanceAfterOverduePaise =
                activeForecast.startingLiquidBalancePaise?.let { it - activeForecast.overdueBillsPaise },
            hideBalances = hideBalances,
        )
    }

    val maxFlow = activeForecast.maxMonthlyFlowPaise.coerceAtLeast(1L)
    activeForecast.monthlyPoints.forEach { point ->
        CashflowForecastMonthRow(
            point = point,
            includeRecurringIncome = includeRecurringIncome,
            maxFlowPaise = maxFlow,
            hideBalances = hideBalances,
        )
    }

    if (activeForecast.bills.isNotEmpty()) {
        CashflowForecastUpcomingBillsSection(
            bills = activeForecast.bills,
            selectedHorizon = selectedHorizon,
            includeRecurringIncome = includeRecurringIncome,
            hasShortfall = activeForecast.hasShortfall,
            hideBalances = hideBalances,
        )
    }
}

@Composable
private fun CashflowForecastControls(
    selectedHorizon: PassbookForecastHorizon,
    onSelectHorizon: (PassbookForecastHorizon) -> Unit,
    includeRecurringIncome: Boolean,
    onToggleIncludeRecurringIncome: () -> Unit,
    forecast: PassbookForwardCashflowSummary,
    hideBalances: Boolean,
) {
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        groupModifier = Modifier.testTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_GROUP),
    ) {
        PassbookForecastHorizon.entries.forEach { horizon ->
            val horizonTag =
                when (horizon) {
                    PassbookForecastHorizon.DAYS_30 -> PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_30D
                    PassbookForecastHorizon.DAYS_60 -> PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_60D
                    PassbookForecastHorizon.DAYS_90 -> PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_90D
                }
            val horizonLabel = stringResource(horizon.labelResId)
            val horizonCd = stringResource(R.string.passbook_cashflow_forecast_horizon_cd, horizon.days)
            RadioChip(
                selected = selectedHorizon == horizon,
                onClick = { onSelectHorizon(horizon) },
                label = { Text(text = horizonLabel) },
                modifier =
                    Modifier
                        .testTag(horizonTag)
                        .accessibleLabelWithContext(
                            visibleLabel = horizonLabel,
                            supplementalContext = horizonCd,
                        ),
            )
        }
    }

    val incomeDisplay =
        if (includeRecurringIncome && forecast.hasInferredIncomeBaseline) {
            passbookMaskedAmountDisplay(forecast.inferredMonthlyIncomePaise, hideBalances)
        } else {
            null
        }
    val baselineNote =
        when {
            !includeRecurringIncome -> stringResource(R.string.passbook_cashflow_forecast_bills_only_note)
            incomeDisplay != null ->
                stringResource(R.string.passbook_cashflow_forecast_income_baseline_note, incomeDisplay.visualText)
            else -> stringResource(R.string.passbook_cashflow_forecast_income_unavailable_note)
        }
    val baselineNoteSpoken =
        if (hideBalances && incomeDisplay != null) {
            stringResource(R.string.passbook_cashflow_forecast_income_baseline_note, incomeDisplay.spokenText)
        } else {
            null
        }
    PrivateSmsToggleRow(
        title = stringResource(R.string.passbook_cashflow_forecast_include_income),
        subtitle = baselineNote,
        subtitleContentDescription = baselineNoteSpoken,
        checked = includeRecurringIncome,
        onCheckedChange = { onToggleIncludeRecurringIncome() },
        modifier = Modifier.testTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_INCLUDE_INCOME_TOGGLE),
    )
}

@Composable
private fun CashflowForecastSummaryStrip(
    forecast: PassbookHorizonForecast,
    hideBalances: Boolean,
) {
    val containerColor =
        if (!hideBalances && forecast.hasShortfall) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_SUMMARY_STRIP),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CashflowForecastSummaryMetrics(forecast = forecast, hideBalances = hideBalances)
            if (!hideBalances && forecast.hasShortfall) {
                val shortfallWarning =
                    when {
                        forecast.overdueBillsPaise > 0L &&
                            forecast.overdueBillsPaise >= forecast.totalProjectedBillsPaise ->
                            stringResource(R.string.passbook_cashflow_forecast_shortfall_warning_overdue_only)
                        forecast.overdueBillsPaise > 0L ->
                            stringResource(R.string.passbook_cashflow_forecast_shortfall_warning_with_overdue)
                        else ->
                            stringResource(R.string.passbook_cashflow_forecast_shortfall_warning)
                    }
                AccessibleInlineStatusText(
                    text = shortfallWarning,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_SHORTFALL_INDICATOR),
                )
            }
        }
    }
}

@Composable
private fun CashflowForecastSummaryMetrics(
    forecast: PassbookHorizonForecast,
    hideBalances: Boolean,
) {
    val billsDisplay = passbookMaskedAmountDisplay(forecast.totalProjectedBillsPaise, hideBalances)
    val unavailableText = stringResource(R.string.passbook_account_balance_unavailable)
    val endingDisplay = forecast.endingLiquidBalancePaise?.let { passbookMaskedAmountDisplay(it, hideBalances) }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ForecastSummaryMetric(
            label = stringResource(R.string.passbook_cashflow_forecast_projected_bills_label),
            valueText = billsDisplay.visualText,
            valueCd = billsDisplay.spokenText,
            valueColor =
                if (!hideBalances && forecast.totalProjectedBillsPaise > 0L) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            testTag = PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILLS_TOTAL,
            supportingText =
                pluralStringResource(
                    R.plurals.passbook_cashflow_forecast_bill_count,
                    forecast.billCount,
                    forecast.billCount,
                ),
            supportingTestTag = PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILL_COUNT,
        )
        if (forecast.includeRecurringIncome) {
            val incomeDisplay = passbookMaskedAmountDisplay(forecast.totalProjectedIncomePaise, hideBalances)
            ForecastSummaryMetric(
                label = stringResource(R.string.passbook_cashflow_forecast_projected_income_label),
                valueText = incomeDisplay.visualText,
                valueCd = incomeDisplay.spokenText,
                valueColor = if (hideBalances) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                testTag = PassbookAnalyticsTestTags.CASHFLOW_FORECAST_INCOME_TOTAL,
            )
        }
        ForecastSummaryMetric(
            label = stringResource(R.string.passbook_cashflow_forecast_net_label),
            valueText = formatSignedCashflowDisplay(forecast.netCashflowPaise, hideBalances),
            valueCd = formatSignedCashflowContentDescription(forecast.netCashflowPaise, hideBalances),
            valueColor = resolveSignedCashflowColor(forecast.netCashflowPaise, hideBalances),
            testTag = PassbookAnalyticsTestTags.CASHFLOW_FORECAST_NET_TOTAL,
        )
        ForecastSummaryMetric(
            label = stringResource(R.string.passbook_cashflow_forecast_ending_balance_label),
            valueText = endingDisplay?.visualText ?: unavailableText,
            valueCd = endingDisplay?.spokenText ?: unavailableText,
            valueColor = resolveEndingBalanceColor(forecast.endingLiquidBalancePaise, forecast.hasShortfall, hideBalances),
            testTag = PassbookAnalyticsTestTags.CASHFLOW_FORECAST_ENDING_BALANCE,
        )
    }
}

@Composable
private fun resolveSignedCashflowColor(
    netPaise: Long,
    hideBalances: Boolean,
): Color =
    when {
        hideBalances -> MaterialTheme.colorScheme.onSurface
        netPaise > 0L -> MaterialTheme.colorScheme.primary
        netPaise < 0L -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }

@Composable
private fun resolveEndingBalanceColor(
    endingPaise: Long?,
    hasShortfall: Boolean,
    hideBalances: Boolean,
): Color =
    when {
        hideBalances || endingPaise == null -> MaterialTheme.colorScheme.onSurface
        hasShortfall -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }

@Composable
private fun ForecastSummaryMetric(
    label: String,
    valueText: String,
    valueCd: String,
    valueColor: Color,
    testTag: String,
    supportingText: String? = null,
    supportingTestTag: String? = null,
) {
    Column(
        modifier = Modifier.mergedSemanticGroup(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            modifier =
                Modifier
                    .testTag(testTag)
                    .semantics { contentDescription = valueCd },
        )
        if (!supportingText.isNullOrBlank()) {
            Text(
                text = supportingText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    if (supportingTestTag != null) {
                        Modifier.testTag(supportingTestTag)
                    } else {
                        Modifier
                    },
            )
        }
    }
}

@Composable
private fun CashflowForecastOverdueRow(
    overdueBillsPaise: Long,
    overdueBillCount: Int,
    endingLiquidBalanceAfterOverduePaise: Long?,
    hideBalances: Boolean,
) {
    val displayCount = overdueBillCount.coerceAtLeast(1)
    val overdueDisplay = passbookMaskedAmountDisplay(overdueBillsPaise, hideBalances)
    val netText = formatSignedCashflowDisplay(-overdueBillsPaise, hideBalances)
    val endingDisplay = endingLiquidBalanceAfterOverduePaise?.let { passbookMaskedAmountDisplay(it, hideBalances) }
    val unavailableText = stringResource(R.string.passbook_account_balance_unavailable)
    val overdueBillsSpoken =
        pluralStringResource(
            id = R.plurals.passbook_cashflow_forecast_overdue_bills_cd,
            count = displayCount,
            displayCount,
            overdueDisplay.spokenText,
        )
    val rowCd =
        stringResource(
            R.string.passbook_cashflow_forecast_overdue_row_cd,
            overdueBillsSpoken,
            endingDisplay?.spokenText ?: unavailableText,
        )
    val containerColor =
        if (hideBalances) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.28f)
        }
    val labelColor =
        if (hideBalances) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.error
        }
    val balanceColor =
        if (!hideBalances && endingLiquidBalanceAfterOverduePaise != null && endingLiquidBalanceAfterOverduePaise < 0L) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_OVERDUE_ROW)
                .clearAndSetSemantics {
                    contentDescription = rowCd
                },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.passbook_cashflow_forecast_overdue_label),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = labelColor,
                )
                Text(
                    text = netText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = resolveSignedCashflowColor(-overdueBillsPaise, hideBalances),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text =
                        pluralStringResource(
                            id = R.plurals.passbook_cashflow_forecast_overdue_bills_short,
                            count = displayCount,
                            displayCount,
                            overdueDisplay.visualText,
                        ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (endingDisplay != null) {
                    Text(
                        text = stringResource(R.string.passbook_cashflow_forecast_balance_short, endingDisplay.visualText),
                        style = MaterialTheme.typography.labelSmall,
                        color = balanceColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun CashflowForecastMonthRow(
    point: PassbookForecastMonthPoint,
    includeRecurringIncome: Boolean,
    maxFlowPaise: Long,
    hideBalances: Boolean,
) {
    val billsDisplay = passbookMaskedAmountDisplay(point.projectedBillsPaise, hideBalances)
    val billCountText =
        pluralStringResource(
            R.plurals.passbook_cashflow_forecast_bill_count,
            point.billCount,
            point.billCount,
        )
    val incomeDisplay = passbookMaskedAmountDisplay(point.projectedIncomePaise, hideBalances)
    val netText = formatSignedCashflowDisplay(point.netCashflowPaise, hideBalances)
    val netCd = formatSignedCashflowContentDescription(point.netCashflowPaise, hideBalances)
    val endingDisplay = point.endingLiquidBalancePaise?.let { passbookMaskedAmountDisplay(it, hideBalances) }
    val unavailableText = stringResource(R.string.passbook_account_balance_unavailable)
    val rowCd =
        if (includeRecurringIncome) {
            stringResource(
                R.string.passbook_cashflow_forecast_row_cd,
                point.monthLabel,
                billsDisplay.spokenText,
                billCountText,
                incomeDisplay.spokenText,
                netCd,
                endingDisplay?.spokenText ?: unavailableText,
            )
        } else {
            stringResource(
                R.string.passbook_cashflow_forecast_row_bills_only_cd,
                point.monthLabel,
                billsDisplay.spokenText,
                billCountText,
                netCd,
                endingDisplay?.spokenText ?: unavailableText,
            )
        }
    val balanceColor =
        if (!hideBalances && point.hasShortfall) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .testTag(PassbookAnalyticsTestTags.cashflowForecastMonthRow(point.yearMonth.toString()))
                .clearAndSetSemantics {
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
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = netText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = resolveSignedCashflowColor(point.netCashflowPaise, hideBalances),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_cashflow_forecast_bills_short, billsDisplay.visualText),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = billCountText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(PassbookAnalyticsTestTags.cashflowForecastMonthBillCount(point.yearMonth.toString())),
            )
            if (includeRecurringIncome) {
                Text(
                    text = stringResource(R.string.passbook_cashflow_forecast_income_short, incomeDisplay.visualText),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (endingDisplay != null) {
                Text(
                    text = stringResource(R.string.passbook_cashflow_forecast_balance_short, endingDisplay.visualText),
                    style = MaterialTheme.typography.labelSmall,
                    color = balanceColor,
                )
            }
        }
        if (!hideBalances) {
            CashflowForecastProgressBars(
                point = point,
                includeRecurringIncome = includeRecurringIncome,
                maxFlowPaise = maxFlowPaise,
            )
        }
    }
}

@Composable
private fun CashflowForecastProgressBars(
    point: PassbookForecastMonthPoint,
    includeRecurringIncome: Boolean,
    maxFlowPaise: Long,
) {
    val billsFraction = (point.projectedBillsPaise.toDouble() / maxFlowPaise.toDouble()).toFloat().coerceIn(0f, 1f)
    val incomeFraction = (point.projectedIncomePaise.toDouble() / maxFlowPaise.toDouble()).toFloat().coerceIn(0f, 1f)
    if (includeRecurringIncome) {
        CashflowDecorativeProgressBar(
            progress = incomeFraction,
            color = MaterialTheme.colorScheme.primary,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(6.dp),
        )
    }
    CashflowDecorativeProgressBar(
        progress = billsFraction,
        color = MaterialTheme.colorScheme.secondary,
        modifier =
            Modifier
                .fillMaxWidth()
                .height(6.dp),
    )
}
