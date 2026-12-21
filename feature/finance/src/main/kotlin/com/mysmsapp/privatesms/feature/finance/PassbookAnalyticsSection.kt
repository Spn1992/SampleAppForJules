package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.YearMonth
import kotlin.math.abs

object PassbookAnalyticsTestTags {
    const val CATEGORY_BREAKDOWN_CARD = "passbook_category_breakdown_card"
    const val CATEGORY_BREAKDOWN_EMPTY = "passbook_category_breakdown_empty"
    const val TOP_MERCHANTS_CARD = "passbook_top_merchants_card"
    const val TOP_MERCHANTS_EMPTY = "passbook_top_merchants_empty"
    const val SPEND_TRENDS_CARD = "passbook_spend_trends_card"
    const val SPEND_TRENDS_EMPTY = "passbook_spend_trends_empty"
    const val SPEND_TRENDS_DELTA = "passbook_spend_trends_delta"
    const val RECURRING_BILLS_CARD = "passbook_recurring_bills_card"
    const val RECURRING_BILLS_EMPTY = "passbook_recurring_bills_empty"
    const val RECURRING_BILLS_TOTAL = "passbook_recurring_bills_total"
    const val CASHFLOW_TREND_CARD = "passbook_cashflow_trend_card"
    const val CASHFLOW_TREND_EMPTY = "passbook_cashflow_trend_empty"

    fun categoryRow(category: PassbookExpenseCategory): String = "passbook_breakdown_category_${category.name}"

    fun categoryRowByKey(categoryKey: PassbookCategoryKey): String = "passbook_breakdown_category_${categoryKey.rawKey}"

    fun merchantRow(index: Int): String = "passbook_top_merchant_$index"

    fun trendMonthRow(yearMonth: String): String = "passbook_trend_month_$yearMonth"

    fun cashflowMonthRow(yearMonth: String): String = "passbook_cashflow_month_$yearMonth"

    fun recurringBillRow(index: Int): String = "passbook_recurring_bill_$index"
}

@Composable
internal fun PassbookCategorySpendBreakdownCard(
    items: List<PassbookCategorySpendBreakdownItem>,
    hideBalances: Boolean,
    onSelectCategory: (PassbookExpenseCategory) -> Unit,
    modifier: Modifier = Modifier,
    selectedCategoryKey: PassbookCategoryKey? = null,
    onSelectCategoryKey: ((PassbookCategoryKey) -> Unit)? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_insights_category_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (items.isEmpty()) {
                Text(
                    text = stringResource(R.string.passbook_insights_category_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_EMPTY),
                )
            } else {
                items.forEach { item ->
                    CategoryBreakdownRow(
                        item = item,
                        hideBalances = hideBalances,
                        isSelected = selectedCategoryKey == item.categoryKey,
                        onClick = {
                            if (onSelectCategoryKey != null) {
                                onSelectCategoryKey(item.categoryKey)
                            } else {
                                onSelectCategory(item.category)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryBreakdownRow(
    item: PassbookCategorySpendBreakdownItem,
    hideBalances: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val builtIn = item.categoryKey.builtInOrNull
    val categoryLabel = builtIn?.let { stringResource(it.labelResId) } ?: item.categoryLabel
    val rowTag =
        if (builtIn != null) {
            PassbookAnalyticsTestTags.categoryRow(builtIn)
        } else {
            PassbookAnalyticsTestTags.categoryRowByKey(item.categoryKey)
        }
    val amountText = InrCurrencyFormatter.formatMaskedOrValue(item.amountPaise, hideBalances)
    val countText = pluralStringResource(R.plurals.passbook_insights_txn_count, item.transactionCount, item.transactionCount)
    val rowCd =
        stringResource(
            R.string.passbook_insights_category_row_cd,
            categoryLabel,
            amountText,
            item.sharePercent,
            item.transactionCount,
        )
    val selectedStateLabel = stringResource(R.string.passbook_insights_row_selected_state)
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button, onClick = onClick)
                .testTag(rowTag)
                .clearAndSetSemantics {
                    role = Role.Button
                    selected = isSelected
                    if (isSelected) {
                        stateDescription = selectedStateLabel
                    }
                    contentDescription = rowCd
                },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isSelected) 8.dp else 4.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$categoryLabel · $countText",
                    style =
                        MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    color =
                        if (isSelected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                )
                Text(
                    text = "$amountText (${item.sharePercent}%)",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            AccessibleProgressIndicator(
                contentDescription = rowCd,
                variant = AccessibleProgressIndicatorVariant.Linear,
                progress = { item.shareFraction.coerceIn(0f, 1f) },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
internal fun PassbookTopMerchantsCard(
    items: List<PassbookTopMerchantSpendItem>,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    selectedMerchantKey: String? = null,
    onSelectMerchant: ((PassbookTopMerchantSpendItem) -> Unit)? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.TOP_MERCHANTS_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_insights_merchants_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (items.isEmpty()) {
                Text(
                    text = stringResource(R.string.passbook_insights_merchants_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.TOP_MERCHANTS_EMPTY),
                )
            } else {
                val maxMerchantSpend = items.maxOfOrNull { it.amountPaise } ?: 1L
                items.forEachIndexed { index, item ->
                    TopMerchantRow(
                        index = index,
                        item = item,
                        maxMerchantSpend = maxMerchantSpend,
                        hideBalances = hideBalances,
                        isSelected = selectedMerchantKey == item.merchantKey,
                        onClick = onSelectMerchant?.let { callback -> { callback(item) } },
                    )
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun TopMerchantRow(
    index: Int,
    item: PassbookTopMerchantSpendItem,
    maxMerchantSpend: Long,
    hideBalances: Boolean,
    isSelected: Boolean,
    onClick: (() -> Unit)?,
) {
    val amountText = InrCurrencyFormatter.formatMaskedOrValue(item.amountPaise, hideBalances)
    val countText = pluralStringResource(R.plurals.passbook_insights_txn_count, item.transactionCount, item.transactionCount)
    val barFraction =
        if (maxMerchantSpend > 0L) {
            (item.amountPaise.toDouble() / maxMerchantSpend.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
    val merchantName =
        item.merchantDisplayName.ifBlank {
            stringResource(R.string.passbook_unknown_merchant)
        }
    val rowCd =
        stringResource(
            R.string.passbook_insights_merchant_row_cd,
            merchantName,
            amountText,
            item.sharePercent,
            item.transactionCount,
        )
    val selectedStateLabel = stringResource(R.string.passbook_insights_row_selected_state)
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(role = Role.Button, onClick = onClick)
                    } else {
                        Modifier
                    },
                ).testTag(PassbookAnalyticsTestTags.merchantRow(index))
                .clearAndSetSemantics {
                    if (onClick != null) {
                        role = Role.Button
                    }
                    selected = isSelected
                    if (isSelected) {
                        stateDescription = selectedStateLabel
                    }
                    contentDescription = rowCd
                },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isSelected) 8.dp else 4.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${index + 1}. $merchantName · $countText",
                    style =
                        MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    color =
                        if (isSelected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(
                    text = "$amountText (${item.sharePercent}%)",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                )
            }
            AccessibleProgressIndicator(
                contentDescription = rowCd,
                variant = AccessibleProgressIndicatorVariant.Linear,
                progress = { barFraction },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
            )
        }
    }
}

@Composable
internal fun PassbookSpendTrendsCard(
    trend: PassbookSpendTrendComparison,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    selectedTrendYearMonth: YearMonth? = null,
    onSelectTrendMonth: ((PassbookMonthlySpendTrendPoint) -> Unit)? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.SPEND_TRENDS_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_insights_trends_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (trend.points.isEmpty()) {
                Text(
                    text = stringResource(R.string.passbook_insights_trends_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.SPEND_TRENDS_EMPTY),
                )
            } else {
                val deltaText = formatSpendTrendDeltaText(trend = trend, hideBalances = hideBalances)
                Text(
                    text = deltaText,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color =
                        when {
                            (trend.deltaPaise ?: 0L) > 0L -> MaterialTheme.colorScheme.error
                            (trend.deltaPaise ?: 0L) < 0L -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.SPEND_TRENDS_DELTA),
                )
                val maxSpend = trend.maxSpendPaise.coerceAtLeast(1L)
                trend.points.forEach { point ->
                    val isDrillDownSelected = selectedTrendYearMonth == point.yearMonth
                    SpendTrendMonthRow(
                        point = point,
                        maxSpend = maxSpend,
                        hideBalances = hideBalances,
                        isSelected = isDrillDownSelected,
                        isEmphasized = isDrillDownSelected || (selectedTrendYearMonth == null && point.isSelectedMonth),
                        onClick = onSelectTrendMonth?.let { callback -> { callback(point) } },
                    )
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SpendTrendMonthRow(
    point: PassbookMonthlySpendTrendPoint,
    maxSpend: Long,
    hideBalances: Boolean,
    isSelected: Boolean,
    isEmphasized: Boolean,
    onClick: (() -> Unit)?,
) {
    val amountText = InrCurrencyFormatter.formatMaskedOrValue(point.spendPaise, hideBalances)
    val fraction = (point.spendPaise.toDouble() / maxSpend.toDouble()).toFloat().coerceIn(0f, 1f)
    val barCd =
        stringResource(
            R.string.passbook_insights_trends_bar_cd,
            point.monthLabel,
            amountText,
        )
    AnalyticsSelectableRowContainer(
        isSelected = isSelected,
        testTag = PassbookAnalyticsTestTags.trendMonthRow(point.yearMonth.toString()),
        contentDescription = barCd,
        onClick = onClick,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isSelected) 8.dp else 4.dp, vertical = 6.dp),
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
                    style =
                        if (isEmphasized) {
                            MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        } else {
                            MaterialTheme.typography.bodySmall
                        },
                    color =
                        when {
                            isSelected -> MaterialTheme.colorScheme.onSecondaryContainer
                            isEmphasized -> MaterialTheme.colorScheme.onSurface
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(
                    text = amountText,
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (isEmphasized) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                    color =
                        if (isEmphasized) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
            AccessibleProgressIndicator(
                contentDescription = barCd,
                variant = AccessibleProgressIndicatorVariant.Linear,
                progress = { fraction },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(if (isEmphasized) 8.dp else 6.dp),
                color =
                    if (isEmphasized) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.tertiary
                    },
            )
        }
    }
}

@Composable
internal fun PassbookRecurringBillsCard(
    summary: PassbookRecurringBillsSummary,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    selectedRecurringMerchantKey: String? = null,
    onSelectRecurringBill: ((PassbookRecurringBillItem) -> Unit)? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.RECURRING_BILLS_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_insights_recurring_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (summary.isEmpty) {
                Text(
                    text = stringResource(R.string.passbook_insights_recurring_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.RECURRING_BILLS_EMPTY),
                )
            } else {
                val totalAmount = InrCurrencyFormatter.formatMaskedOrValue(summary.totalMonthlyPaise, hideBalances)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text =
                            stringResource(
                                R.string.passbook_insights_recurring_total_summary,
                                totalAmount,
                                summary.items.size,
                            ),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag(PassbookAnalyticsTestTags.RECURRING_BILLS_TOTAL),
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.passbook_insights_recurring_counts_breakdown,
                                summary.upcomingCount,
                                summary.paidCount,
                            ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                summary.items.forEachIndexed { index, item ->
                    RecurringBillRow(
                        index = index,
                        item = item,
                        hideBalances = hideBalances,
                        isSelected = selectedRecurringMerchantKey == item.merchantKey,
                        onClick = onSelectRecurringBill?.let { callback -> { callback(item) } },
                    )
                }
            }
        }
    }
}

@Suppress("LongMethod")
@Composable
private fun RecurringBillRow(
    index: Int,
    item: PassbookRecurringBillItem,
    hideBalances: Boolean,
    isSelected: Boolean,
    onClick: (() -> Unit)?,
) {
    val amountText = InrCurrencyFormatter.formatMaskedOrValue(item.amountPaise, hideBalances)
    val dateLabel = PassbookDateFormatters.formatDayMonth(item.dateEpochMillis)
    val categoryLabel = item.categoryKey.builtInOrNull?.let { stringResource(it.labelResId) } ?: item.categoryLabel
    val isUpcoming = item.status == PassbookRecurringBillStatus.UPCOMING
    val statusLabel =
        stringResource(
            if (isUpcoming) {
                R.string.passbook_insights_recurring_status_upcoming
            } else {
                R.string.passbook_insights_recurring_status_paid
            },
        )
    val detailText =
        if (isUpcoming) {
            stringResource(R.string.passbook_insights_recurring_due_detail, dateLabel, item.accountLast4)
        } else {
            stringResource(R.string.passbook_insights_recurring_paid_detail, dateLabel, categoryLabel)
        }
    val merchantName =
        item.merchantDisplayName.ifBlank {
            stringResource(R.string.passbook_unknown_merchant)
        }
    val rowCd =
        stringResource(
            R.string.passbook_insights_recurring_row_cd,
            merchantName,
            amountText,
            statusLabel,
            detailText,
        )
    AnalyticsSelectableRowContainer(
        isSelected = isSelected,
        testTag = PassbookAnalyticsTestTags.recurringBillRow(index),
        contentDescription = rowCd,
        onClick = onClick,
    ) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isSelected) 8.dp else 4.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = merchantName,
                        style =
                            MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        color =
                            if (isSelected) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                    )
                    StateBadgePill(
                        text = statusLabel,
                        backgroundColor =
                            if (isUpcoming) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                        textColor =
                            if (isUpcoming) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                    )
                }
                Text(
                    text = detailText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = amountText,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color =
                    if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
            )
        }
    }
}

@Composable
private fun AnalyticsSelectableRowContainer(
    isSelected: Boolean,
    testTag: String,
    contentDescription: String,
    onClick: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val selectedStateLabel = stringResource(R.string.passbook_insights_row_selected_state)
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(role = Role.Button, onClick = onClick)
                    } else {
                        Modifier
                    },
                ).testTag(testTag)
                .clearAndSetSemantics {
                    if (onClick != null) {
                        role = Role.Button
                    }
                    selected = isSelected
                    if (isSelected) {
                        stateDescription = selectedStateLabel
                    }
                    this.contentDescription = contentDescription
                },
        content = content,
    )
}

@Composable
private fun formatSpendTrendDeltaText(
    trend: PassbookSpendTrendComparison,
    hideBalances: Boolean,
): String {
    val prevLabel = trend.previousMonthLabel
    val deltaPaise = trend.deltaPaise
    if (!trend.hasMultiPeriodData || prevLabel == null || deltaPaise == null) {
        return stringResource(R.string.passbook_insights_trends_single_month)
    }
    val absDeltaLabel = InrCurrencyFormatter.formatMaskedOrValue(abs(deltaPaise), hideBalances)
    val pct = trend.deltaPercent
    return when {
        deltaPaise == 0L -> stringResource(R.string.passbook_insights_trends_flat, prevLabel)
        deltaPaise > 0L && pct != null ->
            stringResource(R.string.passbook_insights_trends_up, absDeltaLabel, abs(pct), prevLabel)
        deltaPaise > 0L ->
            stringResource(R.string.passbook_insights_trends_up_no_pct, absDeltaLabel, prevLabel)
        pct != null ->
            stringResource(R.string.passbook_insights_trends_down, absDeltaLabel, abs(pct), prevLabel)
        else ->
            stringResource(R.string.passbook_insights_trends_flat, prevLabel)
    }
}
