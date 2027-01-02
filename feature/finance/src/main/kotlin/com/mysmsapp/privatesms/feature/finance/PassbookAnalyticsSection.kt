@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTonalButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.PaymentRail
import java.time.YearMonth
import java.util.Locale
import kotlin.math.abs

object PassbookAnalyticsTestTags {
    const val OVERVIEW_EMPTY_ANALYTICS_CARD = "passbook_overview_empty_analytics_card"
    const val OVERVIEW_EMPTY_ADD_CASH_BUTTON = "passbook_overview_empty_add_cash_btn"
    const val OVERVIEW_EMPTY_IMPORT_CSV_BUTTON = "passbook_overview_empty_import_csv_btn"
    const val OVERVIEW_EMPTY_PREVIOUS_PERIOD_BUTTON = "passbook_overview_empty_previous_period_btn"
    const val CATEGORY_BREAKDOWN_CARD = "passbook_category_breakdown_card"
    const val CATEGORY_BREAKDOWN_EMPTY = "passbook_category_breakdown_empty"
    const val CATEGORY_BREAKDOWN_EXPAND_ALL_TOGGLE = "passbook_category_breakdown_expand_all_toggle"
    const val TOP_MERCHANTS_CARD = "passbook_top_merchants_card"
    const val TOP_MERCHANTS_EMPTY = "passbook_top_merchants_empty"
    const val TAG_BREAKDOWN_CARD = "passbook_tag_breakdown_card"
    const val TAG_BREAKDOWN_EMPTY = "passbook_tag_breakdown_empty"
    const val PAYMENT_RAIL_BREAKDOWN_CARD = "passbook_payment_rail_breakdown_card"
    const val PAYMENT_RAIL_BREAKDOWN_EMPTY = "passbook_payment_rail_breakdown_empty"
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
    const val CASHFLOW_MODE_GROUP = "passbook_cashflow_mode_group"
    const val CASHFLOW_MODE_HISTORY = "passbook_cashflow_mode_history"
    const val CASHFLOW_MODE_FORECAST = "passbook_cashflow_mode_forecast"
    const val CASHFLOW_FORECAST_HORIZON_GROUP = "passbook_cashflow_forecast_horizon_group"
    const val CASHFLOW_FORECAST_HORIZON_30D = "passbook_cashflow_forecast_horizon_30d"
    const val CASHFLOW_FORECAST_HORIZON_60D = "passbook_cashflow_forecast_horizon_60d"
    const val CASHFLOW_FORECAST_HORIZON_90D = "passbook_cashflow_forecast_horizon_90d"
    const val CASHFLOW_FORECAST_INCLUDE_INCOME_TOGGLE = "passbook_cashflow_forecast_include_income_toggle"
    const val CASHFLOW_FORECAST_SUMMARY_STRIP = "passbook_cashflow_forecast_summary_strip"
    const val CASHFLOW_FORECAST_BILLS_TOTAL = "passbook_cashflow_forecast_bills_total"
    const val CASHFLOW_FORECAST_BILL_COUNT = "passbook_cashflow_forecast_bill_count"
    const val CASHFLOW_FORECAST_INCOME_TOTAL = "passbook_cashflow_forecast_income_total"
    const val CASHFLOW_FORECAST_NET_TOTAL = "passbook_cashflow_forecast_net_total"
    const val CASHFLOW_FORECAST_ENDING_BALANCE = "passbook_cashflow_forecast_ending_balance"
    const val CASHFLOW_FORECAST_SHORTFALL_INDICATOR = "passbook_cashflow_forecast_shortfall_indicator"
    const val CASHFLOW_FORECAST_OVERDUE_ROW = "passbook_cashflow_forecast_overdue_row"
    const val CASHFLOW_FORECAST_EMPTY = "passbook_cashflow_forecast_empty"
    const val CASHFLOW_FORECAST_BILLS_SECTION = "passbook_cashflow_forecast_bills_section"
    const val CASHFLOW_FORECAST_BILLS_EXPAND_TOGGLE = "passbook_cashflow_forecast_bills_expand_toggle"

    fun categoryRow(category: PassbookExpenseCategory): String = "passbook_breakdown_category_${category.name}"

    fun categoryRowByKey(categoryKey: PassbookCategoryKey): String = "passbook_breakdown_category_${categoryKey.rawKey}"

    fun categoryGroupRow(groupId: String): String = "passbook_breakdown_group_$groupId"

    fun merchantRow(index: Int): String = "passbook_top_merchant_$index"

    fun merchantBudgetAction(index: Int): String = "passbook_top_merchant_budget_$index"

    fun tagRow(tagKey: String): String = "passbook_breakdown_tag_${tagKey.trim().lowercase(Locale.ROOT)}"

    fun paymentRailRow(paymentRail: PaymentRail): String = "passbook_breakdown_payment_rail_${paymentRail.name}"

    fun trendMonthRow(yearMonth: String): String = "passbook_trend_month_$yearMonth"

    fun cashflowMonthRow(yearMonth: String): String = "passbook_cashflow_month_$yearMonth"

    fun cashflowForecastMonthRow(yearMonth: String): String = "passbook_cashflow_forecast_month_$yearMonth"

    fun cashflowForecastMonthBillCount(yearMonth: String): String = "passbook_cashflow_forecast_month_bills_$yearMonth"

    fun cashflowForecastBillRow(billId: String): String = "passbook_cashflow_forecast_bill_$billId"

    fun recurringBillRow(index: Int): String = "passbook_recurring_bill_$index"

    fun categoryGroupMomBadge(groupId: String): String = "passbook_insights_group_mom_badge_$groupId"

    fun categoryMomBadge(categoryKey: PassbookCategoryKey): String = "passbook_insights_category_mom_badge_${categoryKey.rawKey}"

    fun merchantMomBadge(index: Int): String = "passbook_insights_merchant_mom_badge_$index"
}

internal data class PassbookOverviewEmptyActions(
    val onAddCashClick: () -> Unit,
    val onImportCsvClick: (() -> Unit)? = null,
    val onPreviousPeriodClick: (() -> Unit)? = null,
    val canNavigatePreviousPeriod: Boolean = false,
)

internal data class PassbookOverviewAnalyticsData(
    val categorySpendBreakdown: List<PassbookCategorySpendBreakdownItem> = emptyList(),
    val topMerchantSpends: List<PassbookTopMerchantSpendItem> = emptyList(),
    val tagSpendBreakdown: List<PassbookTagSpendBreakdownItem> = emptyList(),
    val paymentRailSpendBreakdown: List<PassbookPaymentRailSpendBreakdownItem> = emptyList(),
    val spendTrendComparison: PassbookSpendTrendComparison = PassbookSpendTrendComparison(),
    val cashflowTrendSummary: PassbookCashflowTrendSummary = PassbookCashflowTrendSummary(),
    val forwardCashflowSummary: PassbookForwardCashflowSummary = PassbookForwardCashflowSummary.EMPTY,
) {
    val isAllEmpty: Boolean
        get() {
            val hasBreakdownData =
                categorySpendBreakdown.isNotEmpty() ||
                    topMerchantSpends.isNotEmpty() ||
                    tagSpendBreakdown.isNotEmpty() ||
                    paymentRailSpendBreakdown.isNotEmpty()
            val hasTrendData =
                spendTrendComparison.points.isNotEmpty() ||
                    !cashflowTrendSummary.isEmpty ||
                    hasForwardForecastData(forwardCashflowSummary)
            return !hasBreakdownData && !hasTrendData
        }
}

private fun hasForwardForecastData(summary: PassbookForwardCashflowSummary): Boolean =
    summary.billsOnlyByHorizon.values.any { !it.isEmpty } ||
        summary.withIncomeByHorizon.values.any { !it.isEmpty }

@Composable
internal fun PassbookOverviewEmptyAnalyticsCard(
    actions: PassbookOverviewEmptyActions,
    isFinanceLocked: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_ANALYTICS_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_overview_empty_analytics_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.passbook_overview_empty_analytics_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AdaptiveActionRow(modifier = Modifier.fillMaxWidth()) {
                PrivateSmsTonalButton(
                    onClick = {
                        if (!isFinanceLocked) {
                            actions.onAddCashClick()
                        }
                    },
                    enabled = !isFinanceLocked,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_ADD_CASH_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_add_cash_button))
                }
                actions.onImportCsvClick?.let { onImportCsv ->
                    OutlinedButton(
                        onClick = {
                            if (!isFinanceLocked) {
                                onImportCsv()
                            }
                        },
                        enabled = !isFinanceLocked,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_IMPORT_CSV_BUTTON),
                    ) {
                        Text(text = stringResource(R.string.passbook_overview_empty_import_csv_button))
                    }
                }
                actions.onPreviousPeriodClick?.let { onPreviousPeriod ->
                    val canGoPrevious = !isFinanceLocked && actions.canNavigatePreviousPeriod
                    OutlinedButton(
                        onClick = {
                            if (canGoPrevious) {
                                onPreviousPeriod()
                            }
                        },
                        enabled = canGoPrevious,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(PassbookAnalyticsTestTags.OVERVIEW_EMPTY_PREVIOUS_PERIOD_BUTTON),
                    ) {
                        Text(text = stringResource(R.string.passbook_overview_empty_previous_period_button))
                    }
                }
            }
        }
    }
}

@Suppress("LongMethod")
@Composable
internal fun PassbookCategorySpendBreakdownCard(
    items: List<PassbookCategorySpendBreakdownItem>,
    hideBalances: Boolean,
    onSelectCategory: (PassbookExpenseCategory) -> Unit,
    modifier: Modifier = Modifier,
    selectedCategoryKey: PassbookCategoryKey? = null,
    onSelectCategoryKey: ((PassbookCategoryKey) -> Unit)? = null,
    customCategoryGroups: List<PassbookCategoryGroup> = emptyList(),
) {
    val groupRollups =
        remember(items, customCategoryGroups) {
            PassbookAnalyticsCalculator.computeCategoryGroupRollups(
                breakdown = items,
                customGroups = customCategoryGroups,
            )
        }
    val selectedGroupId =
        remember(groupRollups, selectedCategoryKey) {
            selectedCategoryKey?.let { key ->
                groupRollups
                    .firstOrNull { rollup ->
                        rollup.children.any { it.categoryKey == key }
                    }?.group
                    ?.id
            }
        }
    val allGroupIds = remember(groupRollups) { groupRollups.map { it.group.id }.toSet() }
    var collapsedGroupIds by
        remember(allGroupIds) {
            mutableStateOf(
                if (selectedGroupId == null) allGroupIds else allGroupIds - selectedGroupId,
            )
        }
    LaunchedEffect(selectedGroupId) {
        if (selectedGroupId != null && selectedGroupId in collapsedGroupIds) {
            collapsedGroupIds = collapsedGroupIds - selectedGroupId
        }
    }
    val allGroupsExpanded =
        groupRollups.isNotEmpty() && groupRollups.all { it.group.id !in collapsedGroupIds }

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
            CategoryBreakdownHeader(
                hasGroups = groupRollups.isNotEmpty(),
                allGroupsExpanded = allGroupsExpanded,
                onToggleExpandAll = {
                    collapsedGroupIds =
                        if (allGroupsExpanded) {
                            allGroupIds
                        } else {
                            emptySet()
                        }
                },
            )
            if (items.isEmpty()) {
                AccessibleInlineStatusText(
                    text = stringResource(R.string.passbook_insights_category_empty),
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_EMPTY),
                )
            } else {
                groupRollups.forEach { rollup ->
                    val isExpanded = rollup.group.id !in collapsedGroupIds
                    CategoryGroupRollupHeaderRow(
                        rollup = rollup,
                        hideBalances = hideBalances,
                        isExpanded = isExpanded,
                        onToggleExpand = {
                            collapsedGroupIds =
                                if (isExpanded) {
                                    collapsedGroupIds + rollup.group.id
                                } else {
                                    collapsedGroupIds - rollup.group.id
                                }
                        },
                    )
                    if (isExpanded) {
                        Column(
                            modifier = Modifier.padding(start = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rollup.children.forEach { item ->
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
        }
    }
}

@Composable
private fun CategoryBreakdownHeader(
    hasGroups: Boolean,
    allGroupsExpanded: Boolean,
    onToggleExpandAll: () -> Unit,
) {
    if (!hasGroups) {
        SectionHeader(
            title = stringResource(R.string.passbook_insights_category_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        return
    }
    AdaptiveActionRow(
        leadingContent = {
            SectionHeader(
                title = stringResource(R.string.passbook_insights_category_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        trailingContent = {
            TextButton(
                onClick = onToggleExpandAll,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .disclosureState(allGroupsExpanded)
                        .testTag(PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_EXPAND_ALL_TOGGLE),
            ) {
                Text(
                    text =
                        stringResource(
                            if (allGroupsExpanded) {
                                R.string.passbook_insights_category_collapse_all
                            } else {
                                R.string.passbook_insights_category_expand_all
                            },
                        ),
                )
            }
        },
    )
}

@Composable
private fun CategoryGroupRollupHeaderRow(
    rollup: PassbookCategoryGroupSpendRollup,
    hideBalances: Boolean,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val groupLabel = localizedCategoryGroupLabel(rollup.group)
    val groupColors = PassbookCategoryVisualPalette.resolveColors(rollup.group.colorToken)
    val amountDisplay = passbookMaskedAmountDisplay(rollup.totalAmountPaise, hideBalances)
    val countText = pluralStringResource(R.plurals.passbook_insights_txn_count, rollup.transactionCount, rollup.transactionCount)
    val stateLabel =
        stringResource(
            if (isExpanded) {
                R.string.passbook_insights_group_expanded_state
            } else {
                R.string.passbook_insights_group_collapsed_state
            },
        )
    val baseRowCd =
        if (hideBalances) {
            stringResource(
                R.string.passbook_insights_group_row_masked_cd,
                groupLabel,
                amountDisplay.spokenText,
                rollup.transactionCount,
            )
        } else {
            stringResource(
                R.string.passbook_insights_group_row_cd,
                groupLabel,
                amountDisplay.spokenText,
                rollup.sharePercent,
                rollup.transactionCount,
            )
        }
    val momSpokenText =
        formatMomDeltaSpokenText(
            deltaPaise = rollup.momDeltaPaise,
            deltaPercent = rollup.momDeltaPercent,
            hideBalances = hideBalances,
        )
    val rowCd =
        if (momSpokenText != null) {
            stringResource(R.string.passbook_insights_row_with_mom_cd, baseRowCd, momSpokenText)
        } else {
            baseRowCd
        }
    val toggleLabel =
        stringResource(
            if (isExpanded) {
                R.string.passbook_insights_group_collapse_cd
            } else {
                R.string.passbook_insights_group_expand_cd
            },
            groupLabel,
        )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .clickable(
                    role = Role.Button,
                    onClickLabel = toggleLabel,
                    onClick = onToggleExpand,
                ).padding(horizontal = 4.dp, vertical = 6.dp)
                .testTag(PassbookAnalyticsTestTags.categoryGroupRow(rollup.group.id))
                .clearAndSetSemantics {
                    contentDescription = rowCd
                    stateDescription = stateLabel
                    role = Role.Button
                },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AdaptiveKeyValueRow(
            leadingContent = {
                PassbookCategoryIconBadge(
                    iconKey = rollup.group.iconKey,
                    colorToken = rollup.group.colorToken,
                    badgeSize = 24.dp,
                    iconSize = 14.dp,
                )
            },
            labelContent = { labelModifier ->
                Text(
                    text = "$groupLabel · $countText",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = labelModifier,
                )
            },
            valueContent = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlowRow(
                        modifier = Modifier.weight(1f, fill = false),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = passbookMaskedAmountWithShare(amountDisplay.visualText, rollup.sharePercent, hideBalances),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = passbookPrivacyStatusColor(hideBalances = hideBalances, visibleColor = groupColors.accent),
                        )
                        PassbookMomDeltaBadge(
                            deltaPaise = rollup.momDeltaPaise,
                            deltaPercent = rollup.momDeltaPercent,
                            hideBalances = hideBalances,
                            testTag = PassbookAnalyticsTestTags.categoryGroupMomBadge(rollup.group.id),
                        )
                    }
                    Icon(
                        imageVector = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            },
        )
        PassbookPrivacyGatedProgressBar(
            hideBalances = hideBalances,
            contentDescription = rowCd,
            progress = { rollup.shareFraction.coerceIn(0f, 1f) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            color = groupColors.accent,
        )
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
    val categoryColors = PassbookCategoryVisualPalette.resolveColors(item.colorToken)
    val rowTag =
        if (builtIn != null) {
            PassbookAnalyticsTestTags.categoryRow(builtIn)
        } else {
            PassbookAnalyticsTestTags.categoryRowByKey(item.categoryKey)
        }
    val amountDisplay = passbookMaskedAmountDisplay(item.amountPaise, hideBalances)
    val countText = pluralStringResource(R.plurals.passbook_insights_txn_count, item.transactionCount, item.transactionCount)
    val baseRowCd =
        if (hideBalances) {
            stringResource(
                R.string.passbook_insights_category_row_masked_cd,
                categoryLabel,
                amountDisplay.spokenText,
                item.transactionCount,
            )
        } else {
            stringResource(
                R.string.passbook_insights_category_row_cd,
                categoryLabel,
                amountDisplay.spokenText,
                item.sharePercent,
                item.transactionCount,
            )
        }
    val momSpokenText =
        formatMomDeltaSpokenText(
            deltaPaise = item.momDeltaPaise,
            deltaPercent = item.momDeltaPercent,
            hideBalances = hideBalances,
        )
    val rowCd =
        if (momSpokenText != null) {
            stringResource(R.string.passbook_insights_row_with_mom_cd, baseRowCd, momSpokenText)
        } else {
            baseRowCd
        }
    AnalyticsBreakdownRow(
        title = "$categoryLabel · $countText",
        valueText = passbookMaskedAmountWithShare(amountDisplay.visualText, item.sharePercent, hideBalances),
        progress = item.shareFraction.coerceIn(0f, 1f),
        accentColor = passbookPrivacyStatusColor(hideBalances = hideBalances, visibleColor = categoryColors.accent),
        hideBalances = hideBalances,
        isSelected = isSelected,
        testTag = rowTag,
        contentDescription = rowCd,
        onClick = onClick,
        leadingContent = {
            PassbookCategoryIconBadge(
                iconKey = item.iconKey,
                colorToken = item.colorToken,
                badgeSize = 22.dp,
                iconSize = 13.dp,
            )
        },
        trailingBadge = {
            PassbookMomDeltaBadge(
                deltaPaise = item.momDeltaPaise,
                deltaPercent = item.momDeltaPercent,
                hideBalances = hideBalances,
                testTag = PassbookAnalyticsTestTags.categoryMomBadge(item.categoryKey),
            )
        },
    )
}

@Composable
internal fun PassbookTopMerchantsCard(
    items: List<PassbookTopMerchantSpendItem>,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    selectedMerchantKey: String? = null,
    onSelectMerchant: ((PassbookTopMerchantSpendItem) -> Unit)? = null,
    budgetedMerchantKeys: Set<String> = emptySet(),
    onSetMerchantBudget: ((PassbookTopMerchantSpendItem) -> Unit)? = null,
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
                AccessibleInlineStatusText(
                    text = stringResource(R.string.passbook_insights_merchants_empty),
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
                        hasBudget = item.merchantKey in budgetedMerchantKeys,
                        onSetBudgetClick = onSetMerchantBudget?.let { callback -> { callback(item) } },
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
    hasBudget: Boolean = false,
    onSetBudgetClick: (() -> Unit)? = null,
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
    val baseRowCd =
        if (hideBalances) {
            stringResource(
                R.string.passbook_insights_merchant_row_masked_cd,
                merchantName,
                amountDisplay.spokenText,
                item.transactionCount,
            )
        } else {
            stringResource(
                R.string.passbook_insights_merchant_row_cd,
                merchantName,
                amountDisplay.spokenText,
                item.sharePercent,
                item.transactionCount,
            )
        }
    val momSpokenText =
        formatMomDeltaSpokenText(
            deltaPaise = item.momDeltaPaise,
            deltaPercent = item.momDeltaPercent,
            hideBalances = hideBalances,
        )
    val rowCd =
        if (momSpokenText != null) {
            stringResource(R.string.passbook_insights_row_with_mom_cd, baseRowCd, momSpokenText)
        } else {
            baseRowCd
        }
    val merchantBadge: @Composable () -> Unit = {
        PassbookMomDeltaBadge(
            deltaPaise = item.momDeltaPaise,
            deltaPercent = item.momDeltaPercent,
            hideBalances = hideBalances,
            testTag = PassbookAnalyticsTestTags.merchantMomBadge(index),
        )
    }
    if (onSetBudgetClick == null) {
        AnalyticsBreakdownRow(
            title = "${index + 1}. $merchantName · $countText",
            valueText = passbookMaskedAmountWithShare(amountDisplay.visualText, item.sharePercent, hideBalances),
            progress = barFraction,
            accentColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
            hideBalances = hideBalances,
            isSelected = isSelected,
            testTag = PassbookAnalyticsTestTags.merchantRow(index),
            contentDescription = rowCd,
            onClick = onClick,
            trailingBadge = merchantBadge,
        )
    } else {
        val budgetActionCd =
            stringResource(
                if (hasBudget) {
                    R.string.passbook_insights_merchant_edit_budget_cd
                } else {
                    R.string.passbook_insights_merchant_set_budget_cd
                },
                merchantName,
            )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                AnalyticsBreakdownRow(
                    title = "${index + 1}. $merchantName · $countText",
                    valueText = passbookMaskedAmountWithShare(amountDisplay.visualText, item.sharePercent, hideBalances),
                    progress = barFraction,
                    accentColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                    hideBalances = hideBalances,
                    isSelected = isSelected,
                    testTag = PassbookAnalyticsTestTags.merchantRow(index),
                    contentDescription = rowCd,
                    onClick = onClick,
                    trailingBadge = merchantBadge,
                )
            }
            IconButton(
                onClick = onSetBudgetClick,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(PassbookAnalyticsTestTags.merchantBudgetAction(index)),
            ) {
                Icon(
                    imageVector = if (hasBudget) Icons.Outlined.Edit else Icons.Outlined.AccountBalanceWallet,
                    contentDescription = budgetActionCd,
                    tint = if (hasBudget) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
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
                AccessibleInlineStatusText(
                    text = stringResource(R.string.passbook_insights_tags_empty),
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
        if (hideBalances) {
            stringResource(
                R.string.passbook_insights_tag_row_masked_cd,
                item.tagLabel,
                amountDisplay.spokenText,
                item.transactionCount,
            )
        } else {
            stringResource(
                R.string.passbook_insights_tag_row_cd,
                item.tagLabel,
                amountDisplay.spokenText,
                item.sharePercent,
                item.transactionCount,
            )
        }
    AnalyticsBreakdownRow(
        title = "#${item.tagLabel} · $countText",
        valueText = passbookMaskedAmountWithShare(amountDisplay.visualText, item.sharePercent, hideBalances),
        progress = item.shareFraction.coerceIn(0f, 1f),
        accentColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
        hideBalances = hideBalances,
        isSelected = isSelected,
        testTag = PassbookAnalyticsTestTags.tagRow(item.tagKey),
        contentDescription = rowCd,
        onClick = onClick,
    )
}

@Composable
internal fun PassbookPaymentRailSpendBreakdownCard(
    items: List<PassbookPaymentRailSpendBreakdownItem>,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    selectedPaymentRail: PaymentRail? = null,
    onSelectPaymentRail: ((PassbookPaymentRailSpendBreakdownItem) -> Unit)? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.PAYMENT_RAIL_BREAKDOWN_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_insights_payment_rails_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (items.isEmpty()) {
                AccessibleInlineStatusText(
                    text = stringResource(R.string.passbook_insights_payment_rails_empty),
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.PAYMENT_RAIL_BREAKDOWN_EMPTY),
                )
            } else {
                items.forEach { item ->
                    PaymentRailBreakdownRow(
                        item = item,
                        hideBalances = hideBalances,
                        isSelected = selectedPaymentRail == item.paymentRail,
                        onClick = onSelectPaymentRail?.let { callback -> { callback(item) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun PaymentRailBreakdownRow(
    item: PassbookPaymentRailSpendBreakdownItem,
    hideBalances: Boolean,
    isSelected: Boolean,
    onClick: (() -> Unit)?,
) {
    val railLabel = stringResource(item.paymentRail.labelResId)
    val amountDisplay = passbookMaskedAmountDisplay(item.amountPaise, hideBalances)
    val countText = pluralStringResource(R.plurals.passbook_insights_txn_count, item.transactionCount, item.transactionCount)
    val rowCd =
        if (hideBalances) {
            stringResource(
                R.string.passbook_insights_payment_rail_row_masked_cd,
                railLabel,
                amountDisplay.spokenText,
                item.transactionCount,
            )
        } else {
            stringResource(
                R.string.passbook_insights_payment_rail_row_cd,
                railLabel,
                amountDisplay.spokenText,
                item.sharePercent,
                item.transactionCount,
            )
        }
    AnalyticsBreakdownRow(
        title = "$railLabel · $countText",
        valueText = passbookMaskedAmountWithShare(amountDisplay.visualText, item.sharePercent, hideBalances),
        progress = item.shareFraction.coerceIn(0f, 1f),
        accentColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
        hideBalances = hideBalances,
        isSelected = isSelected,
        testTag = PassbookAnalyticsTestTags.paymentRailRow(item.paymentRail),
        contentDescription = rowCd,
        onClick = onClick,
    )
}

@Suppress("LongParameterList")
@Composable
private fun AnalyticsBreakdownRow(
    title: String,
    valueText: String,
    progress: Float,
    accentColor: Color,
    hideBalances: Boolean,
    isSelected: Boolean,
    testTag: String,
    contentDescription: String,
    onClick: (() -> Unit)?,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingBadge: (@Composable () -> Unit)? = null,
) {
    AnalyticsSelectableRowContainer(
        isSelected = isSelected,
        testTag = testTag,
        contentDescription = contentDescription,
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
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    leadingContent?.invoke()
                    Text(
                        text = title,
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
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = valueText,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color =
                            if (isSelected) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                accentColor
                            },
                    )
                    trailingBadge?.invoke()
                }
            }
            PassbookPrivacyGatedProgressBar(
                hideBalances = hideBalances,
                contentDescription = contentDescription,
                progress = { progress.coerceIn(0f, 1f) },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                color = accentColor,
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
                AccessibleInlineStatusText(
                    text = stringResource(R.string.passbook_insights_trends_empty),
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.SPEND_TRENDS_EMPTY),
                )
            } else {
                val deltaDisplay = formatSpendTrendDeltaDisplay(trend = trend, hideBalances = hideBalances)
                val visibleDeltaColor =
                    when {
                        (trend.deltaPaise ?: 0L) > 0L -> MaterialTheme.colorScheme.error
                        (trend.deltaPaise ?: 0L) < 0L -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                PassbookMaskedText(
                    visualText = deltaDisplay.visualText,
                    spokenText = deltaDisplay.spokenText,
                    isMasked = hideBalances && deltaDisplay.visualText != deltaDisplay.spokenText,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color =
                        passbookPrivacyStatusColor(
                            hideBalances = hideBalances,
                            visibleColor = visibleDeltaColor,
                        ),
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
            PassbookPrivacyGatedProgressBar(
                hideBalances = hideBalances,
                contentDescription = barCd,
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
private fun PassbookMomDeltaBadge(
    deltaPaise: Long?,
    deltaPercent: Int?,
    hideBalances: Boolean,
    testTag: String,
) {
    if (hideBalances || deltaPaise == null) return
    val badgeText = formatMomDeltaBadgeText(deltaPaise = deltaPaise, deltaPercent = deltaPercent)
    val (containerColor, contentColor) = momDeltaBadgeColors(deltaPaise = deltaPaise)
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = containerColor,
        modifier = Modifier.testTag(testTag),
    ) {
        Text(
            text = badgeText,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = contentColor,
            maxLines = adaptiveMaxLines(standardMaxLines = 1),
            softWrap = true,
            overflow = adaptiveTextOverflow(),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun formatMomDeltaBadgeText(
    deltaPaise: Long,
    deltaPercent: Int?,
): String {
    val absDisplay = passbookMaskedAmountDisplay(abs(deltaPaise), hideBalances = false)
    return when {
        deltaPaise == 0L -> stringResource(R.string.passbook_insights_mom_flat)
        deltaPaise > 0L && deltaPercent != null ->
            stringResource(R.string.passbook_insights_mom_up, absDisplay.visualText, abs(deltaPercent))
        deltaPaise > 0L ->
            stringResource(R.string.passbook_insights_mom_up_new, absDisplay.visualText)
        deltaPercent != null ->
            stringResource(R.string.passbook_insights_mom_down, absDisplay.visualText, abs(deltaPercent))
        else ->
            stringResource(R.string.passbook_insights_mom_down_no_pct, absDisplay.visualText)
    }
}

@Composable
private fun momDeltaBadgeColors(deltaPaise: Long): Pair<Color, Color> =
    when {
        deltaPaise > 0L -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        deltaPaise < 0L -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
    }

@Composable
private fun formatMomDeltaSpokenText(
    deltaPaise: Long?,
    deltaPercent: Int?,
    hideBalances: Boolean,
): String? {
    if (hideBalances || deltaPaise == null) return null
    val absDisplay = passbookMaskedAmountDisplay(abs(deltaPaise), hideBalances = false)
    return when {
        deltaPaise == 0L -> stringResource(R.string.passbook_insights_mom_flat_cd)
        deltaPaise > 0L && deltaPercent != null ->
            stringResource(R.string.passbook_insights_mom_up_cd, absDisplay.spokenText, abs(deltaPercent))
        deltaPaise > 0L ->
            stringResource(R.string.passbook_insights_mom_up_new_cd, absDisplay.spokenText)
        deltaPercent != null ->
            stringResource(R.string.passbook_insights_mom_down_cd, absDisplay.spokenText, abs(deltaPercent))
        else ->
            stringResource(R.string.passbook_insights_mom_down_no_pct_cd, absDisplay.spokenText)
    }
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
    if (hideBalances) {
        val maskedTrend = stringResource(R.string.passbook_insights_trends_masked, prevLabel)
        return MaskedAmountDisplay(visualText = maskedTrend, spokenText = maskedTrend)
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
