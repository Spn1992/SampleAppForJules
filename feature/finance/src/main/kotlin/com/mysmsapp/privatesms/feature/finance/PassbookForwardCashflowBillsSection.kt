package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.withTabularNumbers

private const val FORECAST_BILLS_PREVIEW_LIMIT = 3

@Composable
internal fun CashflowForecastUpcomingBillsSection(
    bills: List<PassbookForecastBillItem>,
    selectedHorizon: PassbookForecastHorizon,
    includeRecurringIncome: Boolean,
    hasShortfall: Boolean,
    hideBalances: Boolean,
) {
    var expanded by rememberSaveable(selectedHorizon, includeRecurringIncome, hasShortfall) {
        mutableStateOf(hasShortfall)
    }
    val hasOverflow = bills.size > FORECAST_BILLS_PREVIEW_LIMIT
    val visibleBills =
        if (hasOverflow && !expanded) {
            bills.take(FORECAST_BILLS_PREVIEW_LIMIT)
        } else {
            bills
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILLS_SECTION),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            text =
                pluralStringResource(
                    R.plurals.passbook_cashflow_forecast_upcoming_bills_header,
                    bills.size,
                    bills.size,
                ),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        visibleBills.forEach { bill ->
            CashflowForecastBillRow(
                bill = bill,
                hideBalances = hideBalances,
            )
        }
        if (hasOverflow) {
            val hiddenCount = bills.size - FORECAST_BILLS_PREVIEW_LIMIT
            val toggleText =
                if (expanded) {
                    stringResource(R.string.passbook_cashflow_forecast_show_fewer_bills)
                } else {
                    pluralStringResource(
                        R.plurals.passbook_cashflow_forecast_show_more_bills,
                        hiddenCount,
                        hiddenCount,
                    )
                }
            TextButton(
                onClick = { expanded = !expanded },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .disclosureState(expanded)
                        .testTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILLS_EXPAND_TOGGLE),
            ) {
                Text(
                    text = toggleText,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun CashflowForecastBillRow(
    bill: PassbookForecastBillItem,
    hideBalances: Boolean,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val dueDateText =
        remember(bill.dueDate, locale) {
            PassbookDateFormatters.formatLocalDate(bill.dueDate, locale = locale)
        }
    val sourceLabel =
        when (bill.source) {
            PassbookCalendarBillSource.UPCOMING_MANDATE ->
                stringResource(R.string.passbook_calendar_bill_source_autopay)
            PassbookCalendarBillSource.RECURRING_COMMITMENT ->
                stringResource(R.string.passbook_calendar_bill_source_recurring)
            PassbookCalendarBillSource.MANUAL_RECURRING ->
                stringResource(R.string.passbook_calendar_bill_source_manual_recurring)
            PassbookCalendarBillSource.CARD_BILL_DUE ->
                stringResource(R.string.passbook_calendar_bill_source_card_bill)
        }
    val formattedAccountSuffix = formatCalendarBillAccountSuffix(bill.accountLast4)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .mergedSemanticGroup()
                .padding(vertical = 4.dp)
                .testTag(PassbookAnalyticsTestTags.cashflowForecastBillRow(bill.id)),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = extendedColors.autoPayBadgeContainer,
                ) {
                    Text(
                        text = sourceLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = extendedColors.onAutoPayBadgeContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = dueDateText,
                    style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (formattedAccountSuffix != null) {
                    Text(
                        text = formattedAccountSuffix,
                        style = MaterialTheme.typography.labelSmall.withTabularNumbers(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = bill.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PassbookMaskedAmountText(
            paise = bill.amountPaise,
            hideBalances = hideBalances,
            style = MaterialTheme.typography.titleSmall.withTabularNumbers(),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
