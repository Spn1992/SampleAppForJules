package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PassbookFeedContentTypeTest {
    private data class RecordedSlot(
        val key: Any?,
        val contentType: Any?,
    )

    private class RecordingLazyListScope : LazyListScope {
        val slots = mutableListOf<RecordedSlot>()

        override fun item(
            key: Any?,
            contentType: Any?,
            content: @Composable LazyItemScope.() -> Unit,
        ) {
            slots.add(RecordedSlot(key = key, contentType = contentType))
        }

        override fun items(
            count: Int,
            key: ((index: Int) -> Any)?,
            contentType: (index: Int) -> Any?,
            itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
        ) {
            repeat(count) { index ->
                slots.add(
                    RecordedSlot(
                        key = key?.invoke(index),
                        contentType = contentType(index),
                    ),
                )
            }
        }
    }

    @Test
    fun passbookTopHeaderAndBanners_emitNonNullLayoutMatchedContentTypes() {
        val scope = RecordingLazyListScope()
        scope.passbookTopHeaderAndBannerItems(
            flags =
                PassbookTopBannerFlags(
                    hasLoadError = true,
                    isFinanceLockEnabled = true,
                    hasIntrusionAlert = true,
                    hasAuthFeedback = true,
                    isExportingCsv = true,
                    hasCsvFeedback = true,
                    showPeriodHeader = true,
                    showAccountFilterIndicator = true,
                ),
            slots =
                PassbookTopBannerSlots(
                    header = {},
                    loadErrorBanner = {},
                    financeLockBanner = {},
                    intrusionAlertBanner = {},
                    authFeedbackBanner = {},
                    csvExportingBanner = {},
                    csvExportFeedbackBanner = {},
                    tabBar = {},
                    periodHeader = {},
                    accountFilterIndicator = {},
                ),
        )
        scope.slots.forEach { assertNotNull("Null contentType for ${it.key}", it.contentType) }
        assertEquals(
            listOf(
                RecordedSlot("passbook_header", PassbookListContentType.HEADER),
                RecordedSlot("passbook_load_error_banner", PassbookListContentType.LOAD_ERROR_BANNER),
                RecordedSlot("finance_lock_banner", PassbookListContentType.FINANCE_LOCK_BANNER),
                RecordedSlot("finance_intrusion_alert_banner", PassbookListContentType.INTRUSION_ALERT_BANNER),
                RecordedSlot("auth_feedback", PassbookListContentType.AUTH_FEEDBACK_BANNER),
                RecordedSlot("csv_exporting_banner", PassbookListContentType.CSV_EXPORTING_BANNER),
                RecordedSlot("csv_export_feedback", PassbookListContentType.CSV_EXPORT_FEEDBACK_BANNER),
                RecordedSlot("passbook_tab_bar", PassbookListContentType.TAB_BAR),
                RecordedSlot("passbook_period_header", PassbookListContentType.PERIOD_HEADER),
                RecordedSlot("passbook_account_filter_indicator", PassbookListContentType.ACCOUNT_FILTER_INDICATOR),
            ),
            scope.slots,
        )
    }

    @Test
    fun passbookTopHeaderAndBanners_omitsPeriodHeaderAndAccountIndicatorWhenDisabled() {
        val scope = RecordingLazyListScope()
        scope.passbookTopHeaderAndBannerItems(
            flags =
                PassbookTopBannerFlags(
                    hasLoadError = false,
                    isFinanceLockEnabled = false,
                    hasIntrusionAlert = false,
                    hasAuthFeedback = false,
                    isExportingCsv = false,
                    hasCsvFeedback = false,
                    showPeriodHeader = false,
                    showAccountFilterIndicator = false,
                ),
            slots =
                PassbookTopBannerSlots(
                    header = {},
                    loadErrorBanner = {},
                    financeLockBanner = {},
                    intrusionAlertBanner = {},
                    authFeedbackBanner = {},
                    csvExportingBanner = {},
                    csvExportFeedbackBanner = {},
                    tabBar = {},
                    periodHeader = {},
                    accountFilterIndicator = {},
                ),
        )
        assertEquals(
            listOf(
                RecordedSlot("passbook_header", PassbookListContentType.HEADER),
                RecordedSlot("passbook_tab_bar", PassbookListContentType.TAB_BAR),
            ),
            scope.slots,
        )
    }

    @Test
    fun passbookOverviewTab_emitsNonNullLayoutMatchedContentTypes() {
        val scope = RecordingLazyListScope()
        scope.passbookOverviewTabItems(
            showLiquidPositionSummary = true,
            showAccountAndCardGrid = true,
            slots =
                PassbookOverviewTabSlots(
                    netSpendHero = {},
                    liquidPositionSummary = {},
                    accountAndCardGrid = {},
                    categorySpendBreakdown = {},
                    topMerchantsCard = {},
                    tagSpendBreakdown = {},
                    spendTrendsCard = {},
                    cashflowTrendCard = {},
                ),
        )
        scope.slots.forEach { assertNotNull("Null contentType for ${it.key}", it.contentType) }
        assertEquals(8, scope.slots.size)
        assertEquals(
            listOf(
                RecordedSlot("net_spend_hero", PassbookListContentType.NET_SPEND_HERO),
                RecordedSlot("liquid_position_summary", PassbookListContentType.LIQUID_POSITION_SUMMARY),
                RecordedSlot("account_and_card_grid", PassbookListContentType.ACCOUNT_AND_CARD_GRID),
                RecordedSlot("category_spend_breakdown", PassbookListContentType.CATEGORY_SPEND_BREAKDOWN),
                RecordedSlot("top_merchants_card", PassbookListContentType.TOP_MERCHANTS_CARD),
                RecordedSlot("tag_spend_breakdown", PassbookListContentType.TAG_SPEND_BREAKDOWN),
                RecordedSlot("spend_trends_card", PassbookListContentType.SPEND_TRENDS_CARD),
                RecordedSlot("cashflow_trend_card", PassbookListContentType.CASHFLOW_TREND_CARD),
            ),
            scope.slots,
        )
    }

    @Test
    fun passbookOverviewTab_whenEmptyAnalyticsState_emitsSingleGuidedEmptySlot() {
        val scope = RecordingLazyListScope()
        scope.passbookOverviewTabItems(
            showLiquidPositionSummary = false,
            showAccountAndCardGrid = false,
            showEmptyAnalyticsState = true,
            slots =
                PassbookOverviewTabSlots(
                    netSpendHero = {},
                    liquidPositionSummary = {},
                    accountAndCardGrid = {},
                    categorySpendBreakdown = {},
                    topMerchantsCard = {},
                    tagSpendBreakdown = {},
                    spendTrendsCard = {},
                    cashflowTrendCard = {},
                    emptyAnalyticsCard = {},
                ),
        )
        scope.slots.forEach { assertNotNull("Null contentType for ${it.key}", it.contentType) }
        assertEquals(
            listOf(
                RecordedSlot("net_spend_hero", PassbookListContentType.NET_SPEND_HERO),
                RecordedSlot("overview_empty_analytics_card", PassbookOverviewEmptyAnalyticsContentType),
            ),
            scope.slots,
        )
    }

    @Test
    fun passbookOverviewAnalyticsData_isAllEmptyOnlyWhenAllFiveSectionsLackData() {
        assertEquals(true, PassbookOverviewAnalyticsData().isAllEmpty)
        val nonEmptyForecast =
            PassbookForwardCashflowSummary(
                billsOnlyByHorizon =
                    mapOf(
                        PassbookForecastHorizon.DAYS_30 to
                            PassbookHorizonForecast(
                                horizon = PassbookForecastHorizon.DAYS_30,
                                includeRecurringIncome = false,
                                startingLiquidBalancePaise = null,
                                billCount = 1,
                                totalProjectedBillsPaise = 50_000L,
                            ),
                    ),
            )
        assertEquals(
            false,
            PassbookOverviewAnalyticsData(forwardCashflowSummary = nonEmptyForecast).isAllEmpty,
        )
    }

    @Test
    fun passbookBudgetsAndBillsTab_emitsNonNullLayoutMatchedContentTypes() {
        val scope = RecordingLazyListScope()
        scope.passbookBudgetsAndBillsTabItems(
            activeAlerts =
                listOf(
                    PassbookBudgetAlertBanner(
                        scopeKey = "overall",
                        yearMonth = "2026-12",
                        category = null,
                        limitPaise = 100_000L,
                        spentPaise = 90_000L,
                        overspentPaise = 0L,
                        utilizationPercent = 90,
                        alertLevel = BudgetAlertLevel.WARNING_80,
                    ),
                ),
            showCategoryBudgets = true,
            hasUpcomingMandates = true,
            showMerchantBudgets = true,
            slots =
                PassbookBudgetsAndBillsTabSlots(
                    monthlyBudgetSummary = {},
                    budgetAlertBanner = {},
                    categoryBudgetsCard = {},
                    upcomingAutoPayBanner = {},
                    recurringBillsCard = {},
                    merchantBudgetsCard = {},
                ),
        )
        scope.slots.forEach { assertNotNull("Null contentType for ${it.key}", it.contentType) }
        assertEquals(6, scope.slots.size)
        assertEquals(
            listOf(
                RecordedSlot("monthly_budget_summary_card", PassbookListContentType.MONTHLY_BUDGET_SUMMARY),
                RecordedSlot("budget_alert_overall_2026-12", PassbookListContentType.BUDGET_ALERT_BANNER),
                RecordedSlot("category_budgets_card", PassbookListContentType.CATEGORY_BUDGETS_CARD),
                RecordedSlot("merchant_budgets_card", PassbookListContentType.MERCHANT_BUDGETS_CARD),
                RecordedSlot("upcoming_autopay", PassbookListContentType.UPCOMING_AUTOPAY_BANNER),
                RecordedSlot("recurring_bills_card", PassbookListContentType.RECURRING_BILLS_CARD),
            ),
            scope.slots,
        )
    }

    @Test
    fun passbookTrackersTab_emitsNonNullLayoutMatchedContentTypes() {
        val scope = RecordingLazyListScope()
        scope.passbookTrackersTabItems(
            slots =
                PassbookTrackersTabSlots(
                    scopeCaption = {},
                    netWorthSummaryCard = {},
                    netWorthTrendCard = {},
                    iouLedgerCard = {},
                    savingsGoalsCard = {},
                ),
        )
        scope.slots.forEach { assertNotNull("Null contentType for ${it.key}", it.contentType) }
        assertEquals(
            5,
            scope.slots
                .map { it.contentType }
                .toSet()
                .size,
        )
        assertEquals(
            listOf(
                RecordedSlot("trackers_scope_caption", PassbookListContentType.TRACKERS_SCOPE_CAPTION),
                RecordedSlot("net_worth_summary_card", PassbookListContentType.NET_WORTH_SUMMARY_CARD),
                RecordedSlot("net_worth_trend_card", PassbookListContentType.NET_WORTH_TREND_CARD),
                RecordedSlot("iou_ledger_card", PassbookListContentType.IOU_LEDGER_CARD),
                RecordedSlot("savings_goals_card", PassbookListContentType.SAVINGS_GOALS_CARD),
            ),
            scope.slots,
        )
    }

    @Test
    fun passbookCarouselContentType_mapsAllAccountKindsExhaustively() {
        assertEquals(
            PassbookCarouselContentType.BANK_ACCOUNT,
            passbookCarouselContentType(AccountKind.BANK_ACCOUNT),
        )
        assertEquals(
            PassbookCarouselContentType.CREDIT_CARD,
            passbookCarouselContentType(AccountKind.CREDIT_CARD),
        )
        assertEquals(
            PassbookCarouselContentType.CREDIT_CARD,
            passbookCarouselContentType(AccountKind.RUPAY_CREDIT_CARD),
        )
        assertNull(passbookCarouselContentType(AccountKind.WALLET))
    }

    @Test
    fun passbookAccountCarouselItems_emitsNonNullLayoutMatchedContentTypes() {
        val accounts =
            listOf(
                testAccount(accountId = "bank_1", accountKind = AccountKind.BANK_ACCOUNT, last4 = "1111"),
                testAccount(accountId = "cc_1", accountKind = AccountKind.CREDIT_CARD, last4 = "2222"),
                testAccount(accountId = "rupay_1", accountKind = AccountKind.RUPAY_CREDIT_CARD, last4 = "3333"),
                testAccount(accountId = "wallet_1", accountKind = AccountKind.WALLET, last4 = "4444"),
            )
        val partitioned = partitionPassbookAccounts(accounts)
        val scope = RecordingLazyListScope()

        scope.passbookAccountCarouselItems(carouselAccounts = partitioned.carouselAccounts) { _, _ -> }

        scope.slots.forEach { assertNotNull("Null contentType for ${it.key}", it.contentType) }
        assertEquals(
            listOf(
                RecordedSlot("bank_1", PassbookCarouselContentType.BANK_ACCOUNT),
                RecordedSlot("cc_1", PassbookCarouselContentType.CREDIT_CARD),
                RecordedSlot("rupay_1", PassbookCarouselContentType.CREDIT_CARD),
            ),
            scope.slots,
        )
    }

    private fun testAccount(
        accountId: String,
        accountKind: AccountKind,
        last4: String,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "TestBank",
            displayName = "Test $accountId",
            accountKind = accountKind,
            last4 = last4,
            reportedBalancePaise = 100_000L,
            availableCreditLimitPaise = 500_000L,
            lastSmsTimestampMillis = 1_700_000_000_000L,
            lastSmsId = "sms_$accountId",
        )
}
