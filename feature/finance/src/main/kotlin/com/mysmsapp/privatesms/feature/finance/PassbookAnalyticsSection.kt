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
import com.mysmsapp.privatesms.core.common.MaskedAmountDisplay
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.YearMonth
import java.util.Locale
import kotlin.math.abs

object PassbookAnalyticsTestTags {
    const val CATEGORY_BREAKDOWN_CARD = "passbook_category_breakdown_card"
    const val CATEGORY_BREAKDOWN_EMPTY = "passbook_category_breakdown_empty"
    const val TOP_MERCHANTS_CARD = "passbook_top_merchants_card"
    const val TOP_MERCHANTS_EMPTY = "passbook_top_merchants_empty"
    const val TAG_BREAKDOWN_CARD = "passbook_tag_breakdown_card"
    const val TAG_BREAKDOWN_EMPTY = "passbook_tag_breakdown_empty"
    const val SPEND_TRENDS_CARD = "passbook_spend_trends_card"
    const val SPEND_TRENDS_EMPTY = "passbook_spend_trends_empty"
    const val SPEND_TRENDS_DELTA = "passbook_spend_trends_delta"
    const val RECURRING_BILLS_CARD = "passbook_recurring_bills_card"
    const val RECURRING_BILLS_EMPTY = "passbook_recurring_bills_empty"
    const val RECURRING_BILLS_TOTAL = "passbook_recurring_bills_total"
    const val RECURRING_BILLS_ANNUAL_TOTAL = "passbook_recurring_bills_annual_total"
    const val RECURRING_BILLS_EXPAND_TOGGLE = "passbook_recurring_bills_expand_toggle"
    const val CASHFLOW_TREND_CARD = "passbook_cashflow_trend_card"
    const val CASHFLOW_TREND_EMPTY = "passbook_cashflow_trend_empty"

    fun categoryRow(category: PassbookExpenseCategory): String = "passbook_breakdown_category_${category.name}"

    fun categoryRowByKey(categoryKey: PassbookCategoryKey): String = "passbook_breakdown_category_${categoryKey.rawKey}"

    fun merchantRow(index: Int): String = "passbook_top_merchant_$index"

    fun tagRow(tagKey: String): String = "passbook_breakdown_tag_${tagKey.trim().lowercase(Locale.ROOT)}"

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
    val amountDisplay = passbookMaskedAmountDisplay(item.amountPaise, hideBalances)
    val countText = pluralStringResource(R.plurals.passbook_insights_txn_count, item.transactionCount, item.transactionCount)
    val rowCd =
        stringResource(
            R.string.passbook_insights_category_row_cd,
            categoryLabel,
            amountDisplay.spokenText,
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
                    text = "${amountDisplay.visualText} (${item.sharePercent}%)",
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
    val amountDisplay = passbookMaskedAmountDisplay(item.amountPaise, hideBalances)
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
            amountDisplay.spokenText,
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
                    text = "${amountDisplay.visualText} (${item.sharePercent}%)",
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
internal fun PassbookTagSpendBreakdownCard(
    items: List<PassbookTagSpendBreakdownItem>,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    selectedTag: String? = null,
    onSelectTag: ((PassbookTagSpendBreakdownItem) -> Unit)? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.TAG_BREAKDOWN_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_insights_tags_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (items.isEmpty()) {
                Text(
                    text = stringResource(R.string.passbook_insights_tags_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.TAG_BREAKDOWN_EMPTY),
                )
            } else {
                val normalizedSelected = selectedTag?.trim()?.lowercase(Locale.ROOT)
                items.forEach { item ->
                    TagBreakdownRow(
                        item = item,
                        hideBalances = hideBalances,
                        isSelected = normalizedSelected == item.tagKey,
                        onClick = onSelectTag?.let { callback -> { callback(item) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun TagBreakdownRow(
    item: PassbookTagSpendBreakdownItem,
    hideBalances: Boolean,
    isSelected: Boolean,
    onClick: (() -> Unit)?,
) {
    val amountDisplay = passbookMaskedAmountDisplay(item.amountPaise, hideBalances)
    val countText = pluralStringResource(R.plurals.passbook_insights_txn_count, item.transactionCount, item.transactionCount)
    val rowCd =
        stringResource(
            R.string.passbook_insights_tag_row_cd,
            item.tagLabel,
            amountDisplay.spokenText,
            item.sharePercent,
            item.transactionCount,
        )
    AnalyticsSelectableRowContainer(
        isSelected = isSelected,
        testTag = PassbookAnalyticsTestTags.tagRow(item.tagKey),
        contentDescription = rowCd,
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
                    text = "#${item.tagLabel} · $countText",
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
                    text = "${amountDisplay.visualText} (${item.sharePercent}%)",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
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
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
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
                val deltaDisplay = formatSpendTrendDeltaDisplay(trend = trend, hideBalances = hideBalances)
                PassbookMaskedText(
                    visualText = deltaDisplay.visualText,
                    spokenText = deltaDisplay.spokenText,
                    isMasked = hideBalances && deltaDisplay.visualText != deltaDisplay.spokenText,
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
    val amountDisplay = passbookMaskedAmountDisplay(point.spendPaise, hideBalances)
    val fraction = (point.spendPaise.toDouble() / maxSpend.toDouble()).toFloat().coerceIn(0f, 1f)
    val barCd =
        stringResource(
            R.string.passbook_insights_trends_bar_cd,
            point.monthLabel,
            amountDisplay.spokenText,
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
                    text = amountDisplay.visualText,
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
internal fun AnalyticsSelectableRowContainer(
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
private fun formatSpendTrendDeltaDisplay(
    trend: PassbookSpendTrendComparison,
    hideBalances: Boolean,
): MaskedAmountDisplay {
    val prevLabel = trend.previousMonthLabel
    val deltaPaise = trend.deltaPaise
    if (!trend.hasMultiPeriodData || prevLabel == null || deltaPaise == null) {
        val singleMonth = stringResource(R.string.passbook_insights_trends_single_month)
        return MaskedAmountDisplay(visualText = singleMonth, spokenText = singleMonth)
    }
    val absDeltaDisplay = passbookMaskedAmountDisplay(abs(deltaPaise), hideBalances)
    val pct = trend.deltaPercent
    return when {
        deltaPaise == 0L -> {
            val flat = stringResource(R.string.passbook_insights_trends_flat, prevLabel)
            MaskedAmountDisplay(visualText = flat, spokenText = flat)
        }
        deltaPaise > 0L && pct != null ->
            MaskedAmountDisplay(
                visualText = stringResource(R.string.passbook_insights_trends_up, absDeltaDisplay.visualText, abs(pct), prevLabel),
                spokenText = stringResource(R.string.passbook_insights_trends_up, absDeltaDisplay.spokenText, abs(pct), prevLabel),
            )
        deltaPaise > 0L ->
            MaskedAmountDisplay(
                visualText = stringResource(R.string.passbook_insights_trends_up_no_pct, absDeltaDisplay.visualText, prevLabel),
                spokenText = stringResource(R.string.passbook_insights_trends_up_no_pct, absDeltaDisplay.spokenText, prevLabel),
            )
        pct != null ->
            MaskedAmountDisplay(
                visualText = stringResource(R.string.passbook_insights_trends_down, absDeltaDisplay.visualText, abs(pct), prevLabel),
                spokenText = stringResource(R.string.passbook_insights_trends_down, absDeltaDisplay.spokenText, abs(pct), prevLabel),
            )
        else -> {
            val flat = stringResource(R.string.passbook_insights_trends_flat, prevLabel)
            MaskedAmountDisplay(visualText = flat, spokenText = flat)
        }
    }
}
