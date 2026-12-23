package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import java.time.YearMonth

object PassbookActiveFiltersTestTags {
    const val ACTIVE_FILTERS_ROW = "passbook_active_filters_row"
    const val ACCOUNT_CHIP = "clear_account_filter_chip"
    const val CATEGORY_CHIP = "active_filter_chip_category"
    const val MERCHANT_CHIP = "active_filter_chip_merchant"
    const val TREND_MONTH_CHIP = "active_filter_chip_trend_month"
    const val RECURRING_BILL_CHIP = "active_filter_chip_recurring_bill"
    const val SEARCH_CHIP = "active_filter_chip_search"
    const val DIRECTION_CHIP = "active_filter_chip_direction"
    const val CURRENCY_CHIP = "active_filter_chip_currency"
    const val TAG_CHIP = "active_filter_chip_tag"
    const val AMOUNT_CHIP = "active_filter_chip_amount"
    const val DATE_RANGE_CHIP = "active_filter_chip_date_range"
    const val CLEAR_ALL_BUTTON = "passbook_active_clear_filters_button"
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun ActiveFiltersSummaryRow(
    selectedAccountLabel: String?,
    selectedCategoryKey: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory>,
    selectedMerchantKey: String?,
    selectedMerchantLabel: String?,
    selectedTrendYearMonth: YearMonth?,
    selectedRecurringMerchantKey: String?,
    selectedRecurringMerchantLabel: String?,
    searchQuery: String,
    directionFilter: PassbookDirectionFilter,
    selectedCurrencyCode: String? = null,
    selectedTag: String? = null,
    minAmountPaise: Long?,
    maxAmountPaise: Long?,
    periodScope: PassbookPeriodScope,
    hideBalances: Boolean,
    onClearAccountFilter: () -> Unit,
    onClearCategoryFilter: () -> Unit,
    onClearMerchantFilter: () -> Unit,
    onClearTrendMonthFilter: () -> Unit,
    onClearRecurringBillFilter: () -> Unit,
    onClearSearchQuery: () -> Unit,
    onClearDirectionFilter: () -> Unit,
    onClearCurrencyFilter: () -> Unit = {},
    onClearTagFilter: () -> Unit = {},
    onClearAmountFilter: () -> Unit,
    onClearDateRangeFilter: () -> Unit,
    onClearAllFilters: () -> Unit,
) {
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                .testTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectedAccountLabel != null) {
            ActiveFilterDismissChip(
                label = selectedAccountLabel,
                contentDescription = stringResource(R.string.passbook_clear_account_filter_cd, selectedAccountLabel),
                testTag = PassbookActiveFiltersTestTags.ACCOUNT_CHIP,
                onClick = onClearAccountFilter,
            )
        }
        if (selectedCategoryKey != null) {
            val resolved = resolvePassbookCategory(selectedCategoryKey, customCategories)
            val categoryLabel = resolved.builtIn?.let { stringResource(it.labelResId) } ?: resolved.label
            ActiveFilterDismissChip(
                label = categoryLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, categoryLabel),
                testTag = PassbookActiveFiltersTestTags.CATEGORY_CHIP,
                onClick = onClearCategoryFilter,
            )
        }
        if (selectedMerchantKey != null) {
            val merchantName =
                selectedMerchantLabel?.takeIf { it.isNotBlank() }
                    ?: selectedMerchantKey.ifBlank { stringResource(R.string.passbook_unknown_merchant) }
            val chipLabel = stringResource(R.string.passbook_active_filter_merchant, merchantName)
            ActiveFilterDismissChip(
                label = chipLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, chipLabel),
                testTag = PassbookActiveFiltersTestTags.MERCHANT_CHIP,
                onClick = onClearMerchantFilter,
            )
        }
        if (selectedTrendYearMonth != null) {
            val monthStart = SmsDateFormatter.monthEpochBounds(selectedTrendYearMonth).first
            val monthLabel = PassbookDateFormatters.formatMonthYear(monthStart)
            val chipLabel = stringResource(R.string.passbook_active_filter_trend_month, monthLabel)
            ActiveFilterDismissChip(
                label = chipLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, chipLabel),
                testTag = PassbookActiveFiltersTestTags.TREND_MONTH_CHIP,
                onClick = onClearTrendMonthFilter,
            )
        }
        if (selectedRecurringMerchantKey != null) {
            val recurringName =
                selectedRecurringMerchantLabel?.takeIf { it.isNotBlank() }
                    ?: selectedRecurringMerchantKey.ifBlank { stringResource(R.string.passbook_unknown_merchant) }
            val chipLabel = stringResource(R.string.passbook_active_filter_recurring, recurringName)
            ActiveFilterDismissChip(
                label = chipLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, chipLabel),
                testTag = PassbookActiveFiltersTestTags.RECURRING_BILL_CHIP,
                onClick = onClearRecurringBillFilter,
            )
        }
        if (searchQuery.isNotBlank()) {
            val chipLabel = stringResource(R.string.passbook_active_filter_search, searchQuery.trim())
            ActiveFilterDismissChip(
                label = chipLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, chipLabel),
                testTag = PassbookActiveFiltersTestTags.SEARCH_CHIP,
                onClick = onClearSearchQuery,
            )
        }
        if (directionFilter != PassbookDirectionFilter.ALL) {
            val dirLabel = stringResource(directionFilter.labelResId)
            ActiveFilterDismissChip(
                label = dirLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, dirLabel),
                testTag = PassbookActiveFiltersTestTags.DIRECTION_CHIP,
                onClick = onClearDirectionFilter,
            )
        }
        if (selectedCurrencyCode != null) {
            val chipLabel = stringResource(R.string.passbook_active_filter_currency, selectedCurrencyCode)
            ActiveFilterDismissChip(
                label = chipLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, chipLabel),
                testTag = PassbookActiveFiltersTestTags.CURRENCY_CHIP,
                onClick = onClearCurrencyFilter,
            )
        }
        if (selectedTag != null) {
            val chipLabel = stringResource(R.string.passbook_active_filter_tag, selectedTag)
            ActiveFilterDismissChip(
                label = chipLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, chipLabel),
                testTag = PassbookActiveFiltersTestTags.TAG_CHIP,
                onClick = onClearTagFilter,
            )
        }
        if (minAmountPaise != null || maxAmountPaise != null) {
            val minDisplay = minAmountPaise?.let { passbookMaskedAmountDisplay(it, hideBalances) }
            val maxDisplay = maxAmountPaise?.let { passbookMaskedAmountDisplay(it, hideBalances) }
            val visualAmountLabel =
                when {
                    minDisplay != null && maxDisplay != null ->
                        stringResource(
                            R.string.passbook_amount_filter_chip_range,
                            minDisplay.visualText,
                            maxDisplay.visualText,
                        )
                    minDisplay != null ->
                        stringResource(
                            R.string.passbook_amount_filter_chip_min,
                            minDisplay.visualText,
                        )
                    else ->
                        stringResource(
                            R.string.passbook_amount_filter_chip_max,
                            maxDisplay?.visualText ?: passbookMaskedAmountDisplay(0L, hideBalances).visualText,
                        )
                }
            val spokenAmountLabel =
                when {
                    minDisplay != null && maxDisplay != null ->
                        stringResource(
                            R.string.passbook_amount_filter_chip_range,
                            minDisplay.spokenText,
                            maxDisplay.spokenText,
                        )
                    minDisplay != null ->
                        stringResource(
                            R.string.passbook_amount_filter_chip_min,
                            minDisplay.spokenText,
                        )
                    else ->
                        stringResource(
                            R.string.passbook_amount_filter_chip_max,
                            maxDisplay?.spokenText ?: passbookMaskedAmountDisplay(0L, hideBalances).spokenText,
                        )
                }
            ActiveFilterDismissChip(
                label = visualAmountLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, spokenAmountLabel),
                testTag = PassbookActiveFiltersTestTags.AMOUNT_CHIP,
                onClick = onClearAmountFilter,
            )
        }
        if (periodScope is PassbookPeriodScope.CustomRange) {
            val rangeLabel = PassbookDateFormatters.formatDateRange(periodScope.startDate, periodScope.endDate)
            ActiveFilterDismissChip(
                label = rangeLabel,
                contentDescription = stringResource(R.string.passbook_active_filter_remove_cd, rangeLabel),
                testTag = PassbookActiveFiltersTestTags.DATE_RANGE_CHIP,
                onClick = onClearDateRangeFilter,
            )
        }
        TextButton(
            onClick = onClearAllFilters,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON),
        ) {
            Text(
                text = stringResource(R.string.passbook_clear_filters),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun ActiveFilterDismissChip(
    label: String,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    this.contentDescription = contentDescription
                }.testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}
