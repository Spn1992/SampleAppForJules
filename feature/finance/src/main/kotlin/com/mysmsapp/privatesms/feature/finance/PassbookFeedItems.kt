package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable

internal data class PassbookTopBannerFlags(
    val isRefreshing: Boolean = false,
    val hasLoadError: Boolean,
    val isFinanceLockEnabled: Boolean,
    val hasIntrusionAlert: Boolean,
    val hasAuthFeedback: Boolean,
    val isExportingCsv: Boolean,
    val hasCsvFeedback: Boolean,
    val showPeriodHeader: Boolean,
    val showAccountFilterIndicator: Boolean,
)

@Suppress("LongParameterList")
internal class PassbookTopBannerSlots(
    val header: @Composable LazyItemScope.() -> Unit,
    val refreshIndicator: @Composable LazyItemScope.() -> Unit = {},
    val loadErrorBanner: @Composable LazyItemScope.() -> Unit,
    val financeLockBanner: @Composable LazyItemScope.() -> Unit,
    val intrusionAlertBanner: @Composable LazyItemScope.() -> Unit,
    val authFeedbackBanner: @Composable LazyItemScope.() -> Unit,
    val csvExportingBanner: @Composable LazyItemScope.() -> Unit,
    val csvExportFeedbackBanner: @Composable LazyItemScope.() -> Unit,
    val tabBar: @Composable LazyItemScope.() -> Unit,
    val periodHeader: @Composable LazyItemScope.() -> Unit,
    val accountFilterIndicator: @Composable LazyItemScope.() -> Unit,
)

internal data object PassbookOverviewEmptyAnalyticsContentType

@Suppress("LongParameterList")
internal class PassbookOverviewTabSlots(
    val netSpendHero: @Composable LazyItemScope.() -> Unit,
    val liquidPositionSummary: @Composable LazyItemScope.() -> Unit,
    val accountAndCardGrid: @Composable LazyItemScope.() -> Unit,
    val categorySpendBreakdown: @Composable LazyItemScope.() -> Unit,
    val topMerchantsCard: @Composable LazyItemScope.() -> Unit,
    val tagSpendBreakdown: @Composable LazyItemScope.() -> Unit,
    val paymentRailSpendBreakdown: (@Composable LazyItemScope.() -> Unit)? = null,
    val spendTrendsCard: @Composable LazyItemScope.() -> Unit,
    val cashflowTrendCard: @Composable LazyItemScope.() -> Unit,
    val emptyAnalyticsCard: (@Composable LazyItemScope.() -> Unit)? = null,
)

@Suppress("LongParameterList")
internal class PassbookBudgetsAndBillsTabSlots(
    val monthlyBudgetSummary: @Composable LazyItemScope.() -> Unit,
    val budgetAlertBanner: @Composable LazyItemScope.(PassbookBudgetAlertBanner) -> Unit,
    val categoryBudgetsCard: @Composable LazyItemScope.() -> Unit,
    val upcomingAutoPayBanner: @Composable LazyItemScope.() -> Unit,
    val recurringBillsCard: @Composable LazyItemScope.() -> Unit,
    val merchantBudgetsCard: (@Composable LazyItemScope.() -> Unit)? = null,
    val dueRecurringPromptCard: (@Composable LazyItemScope.() -> Unit)? = null,
)

internal class PassbookTrackersTabSlots(
    val scopeCaption: @Composable LazyItemScope.() -> Unit,
    val netWorthSummaryCard: @Composable LazyItemScope.() -> Unit,
    val netWorthTrendCard: @Composable LazyItemScope.() -> Unit,
    val iouLedgerCard: @Composable LazyItemScope.() -> Unit,
    val savingsGoalsCard: @Composable LazyItemScope.() -> Unit,
)

private fun LazyListScope.optionalItem(
    show: Boolean,
    key: String,
    contentType: PassbookListContentType,
    content: @Composable LazyItemScope.() -> Unit,
) {
    if (show) {
        item(key = key, contentType = contentType, content = content)
    }
}

internal fun LazyListScope.passbookTopHeaderAndBannerItems(
    flags: PassbookTopBannerFlags,
    slots: PassbookTopBannerSlots,
) {
    item(key = "passbook_header", contentType = PassbookListContentType.HEADER, content = slots.header)
    optionalItem(
        flags.isRefreshing,
        "passbook_refresh_indicator",
        PassbookListContentType.REFRESH_INDICATOR,
        slots.refreshIndicator,
    )
    optionalItem(flags.hasLoadError, "passbook_load_error_banner", PassbookListContentType.LOAD_ERROR_BANNER, slots.loadErrorBanner)
    optionalItem(flags.isFinanceLockEnabled, "finance_lock_banner", PassbookListContentType.FINANCE_LOCK_BANNER, slots.financeLockBanner)
    optionalItem(
        flags.hasIntrusionAlert,
        "finance_intrusion_alert_banner",
        PassbookListContentType.INTRUSION_ALERT_BANNER,
        slots.intrusionAlertBanner,
    )
    optionalItem(flags.hasAuthFeedback, "auth_feedback", PassbookListContentType.AUTH_FEEDBACK_BANNER, slots.authFeedbackBanner)
    optionalItem(flags.isExportingCsv, "csv_exporting_banner", PassbookListContentType.CSV_EXPORTING_BANNER, slots.csvExportingBanner)
    optionalItem(
        flags.hasCsvFeedback,
        "csv_export_feedback",
        PassbookListContentType.CSV_EXPORT_FEEDBACK_BANNER,
        slots.csvExportFeedbackBanner,
    )
    item(key = "passbook_tab_bar", contentType = PassbookListContentType.TAB_BAR, content = slots.tabBar)
    optionalItem(flags.showPeriodHeader, "passbook_period_header", PassbookListContentType.PERIOD_HEADER, slots.periodHeader)
    optionalItem(
        flags.showAccountFilterIndicator,
        "passbook_account_filter_indicator",
        PassbookListContentType.ACCOUNT_FILTER_INDICATOR,
        slots.accountFilterIndicator,
    )
}

internal fun LazyListScope.passbookOverviewTabItems(
    showLiquidPositionSummary: Boolean,
    showAccountAndCardGrid: Boolean,
    slots: PassbookOverviewTabSlots,
    showEmptyAnalyticsState: Boolean = false,
) {
    item(key = "net_spend_hero", contentType = PassbookListContentType.NET_SPEND_HERO, content = slots.netSpendHero)
    if (showLiquidPositionSummary) {
        item(
            key = "liquid_position_summary",
            contentType = PassbookListContentType.LIQUID_POSITION_SUMMARY,
            content = slots.liquidPositionSummary,
        )
    }
    if (showAccountAndCardGrid) {
        item(
            key = "account_and_card_grid",
            contentType = PassbookListContentType.ACCOUNT_AND_CARD_GRID,
            content = slots.accountAndCardGrid,
        )
    }
    if (showEmptyAnalyticsState && slots.emptyAnalyticsCard != null) {
        item(
            key = "overview_empty_analytics_card",
            contentType = PassbookOverviewEmptyAnalyticsContentType,
            content = slots.emptyAnalyticsCard,
        )
    } else {
        item(
            key = "category_spend_breakdown",
            contentType = PassbookListContentType.CATEGORY_SPEND_BREAKDOWN,
            content = slots.categorySpendBreakdown,
        )
        item(key = "top_merchants_card", contentType = PassbookListContentType.TOP_MERCHANTS_CARD, content = slots.topMerchantsCard)
        item(
            key = "tag_spend_breakdown",
            contentType = PassbookListContentType.TAG_SPEND_BREAKDOWN,
            content = slots.tagSpendBreakdown,
        )
        slots.paymentRailSpendBreakdown?.let { paymentRailContent ->
            item(
                key = "payment_rail_spend_breakdown",
                contentType = PassbookListContentType.PAYMENT_RAIL_SPEND_BREAKDOWN,
                content = paymentRailContent,
            )
        }
        item(key = "spend_trends_card", contentType = PassbookListContentType.SPEND_TRENDS_CARD, content = slots.spendTrendsCard)
        item(key = "cashflow_trend_card", contentType = PassbookListContentType.CASHFLOW_TREND_CARD, content = slots.cashflowTrendCard)
    }
}

internal fun LazyListScope.passbookTrackersTabItems(slots: PassbookTrackersTabSlots) {
    item(
        key = "trackers_scope_caption",
        contentType = PassbookListContentType.TRACKERS_SCOPE_CAPTION,
        content = slots.scopeCaption,
    )
    item(
        key = "net_worth_summary_card",
        contentType = PassbookListContentType.NET_WORTH_SUMMARY_CARD,
        content = slots.netWorthSummaryCard,
    )
    item(
        key = "net_worth_trend_card",
        contentType = PassbookListContentType.NET_WORTH_TREND_CARD,
        content = slots.netWorthTrendCard,
    )
    item(
        key = "iou_ledger_card",
        contentType = PassbookListContentType.IOU_LEDGER_CARD,
        content = slots.iouLedgerCard,
    )
    item(
        key = "savings_goals_card",
        contentType = PassbookListContentType.SAVINGS_GOALS_CARD,
        content = slots.savingsGoalsCard,
    )
}

internal fun LazyListScope.passbookBudgetsAndBillsTabItems(
    activeAlerts: List<PassbookBudgetAlertBanner>,
    showCategoryBudgets: Boolean,
    hasUpcomingMandates: Boolean,
    slots: PassbookBudgetsAndBillsTabSlots,
    showMerchantBudgets: Boolean = false,
) {
    item(
        key = "monthly_budget_summary_card",
        contentType = PassbookListContentType.MONTHLY_BUDGET_SUMMARY,
        content = slots.monthlyBudgetSummary,
    )
    if (activeAlerts.isNotEmpty()) {
        items(
            items = activeAlerts,
            key = { alert -> "budget_alert_${alert.scopeKey}_${alert.yearMonth}" },
            contentType = { PassbookListContentType.BUDGET_ALERT_BANNER },
            itemContent = slots.budgetAlertBanner,
        )
    }
    if (showCategoryBudgets) {
        item(
            key = "category_budgets_card",
            contentType = PassbookListContentType.CATEGORY_BUDGETS_CARD,
            content = slots.categoryBudgetsCard,
        )
    }
    if (showMerchantBudgets && slots.merchantBudgetsCard != null) {
        item(
            key = "merchant_budgets_card",
            contentType = PassbookListContentType.MERCHANT_BUDGETS_CARD,
            content = slots.merchantBudgetsCard,
        )
    }
    if (hasUpcomingMandates) {
        item(
            key = "upcoming_autopay",
            contentType = PassbookListContentType.UPCOMING_AUTOPAY_BANNER,
            content = slots.upcomingAutoPayBanner,
        )
    }
    slots.dueRecurringPromptCard?.let { duePromptContent ->
        item(
            key = "due_manual_recurring_prompt",
            contentType = PassbookListContentType.DUE_RECURRING_PROMPT_CARD,
            content = duePromptContent,
        )
    }
    item(
        key = "recurring_bills_card",
        contentType = PassbookListContentType.RECURRING_BILLS_CARD,
        content = slots.recurringBillsCard,
    )
}
