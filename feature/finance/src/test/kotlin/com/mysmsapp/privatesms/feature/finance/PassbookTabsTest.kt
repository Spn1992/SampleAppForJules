package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookTabsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, 12, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    private fun seededSmsRecords(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "tab-sep-netflix",
                senderAddress = "HDFCBK",
                body = "Rs.649.00 debited from A/c XX1234 for Netflix subscription on 05-Sep-26. Avl Bal Rs.50,000.00.",
                timestampEpochMillis = utcEpoch(2026, 9, 5),
            ),
            PassbookSmsRecord(
                smsId = "tab-oct-netflix",
                senderAddress = "HDFCBK",
                body = "Rs.649.00 debited from A/c XX1234 for Netflix subscription on 05-Oct-26. Avl Bal Rs.49,351.00.",
                timestampEpochMillis = utcEpoch(2026, 10, 5),
            ),
            PassbookSmsRecord(
                smsId = "tab-oct-swiggy",
                senderAddress = "HDFCBK",
                body =
                    "Rs.850.00 debited from A/c XX1234 to VPA swiggy@axisbank on 12-Oct-26. " +
                        "UPI Ref 628510001122. Avl Bal Rs.48,501.00.",
                timestampEpochMillis = utcEpoch(2026, 10, 12),
            ),
            PassbookSmsRecord(
                smsId = "tab-nov-netflix",
                senderAddress = "HDFCBK",
                body = "Rs.649.00 debited from A/c XX1234 for Netflix subscription on 05-Nov-26. Avl Bal Rs.47,852.00.",
                timestampEpochMillis = utcEpoch(2026, 11, 5),
            ),
            PassbookSmsRecord(
                smsId = "tab-nov-swiggy",
                senderAddress = "HDFCBK",
                body =
                    "Rs.1,200.00 debited from A/c XX1234 to VPA swiggy@axisbank on 14-Nov-26. " +
                        "UPI Ref 631810009988. Avl Bal Rs.46,652.00.",
                timestampEpochMillis = utcEpoch(2026, 11, 14),
            ),
            PassbookSmsRecord(
                smsId = "tab-nov-autopay",
                senderAddress = "HDFCBK",
                body =
                    "Pre-debit notification: INR 499.00 will be debited on 22 Nov 2026 from HDFC Bank A/c XX1234 " +
                        "for Spotify e-Mandate (Ref: UMN123456).",
                timestampEpochMillis = utcEpoch(2026, 11, 21),
            ),
        )

    private fun createSeededViewModel(): PassbookViewModel {
        val vm = PassbookViewModel(repository = repository, engine = engine).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = seededSmsRecords(),
                referenceTimeMillis = utcEpoch(2026, 11, 21),
                monthLabelOverride = "Nov 2026",
            )
        }
        vm.setBudgetForCategoryKey(
            categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
            limitPaise = 100_000L,
            monthOnly = false,
        )
        return vm
    }

    private fun renderPassbook(vm: PassbookViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val uiState by vm.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onToggleAccountFilter = vm::toggleAccountFilter,
                    onPreviousMonthClick = vm::previousMonth,
                    onNextMonthClick = vm::nextMonth,
                    onSelectPeriodScope = vm::setPeriodScope,
                    onPreviousPeriodClick = vm::previousPeriod,
                    onNextPeriodClick = vm::nextPeriod,
                    onSetAmountRangeFilter = vm::setAmountRangeFilter,
                    onSearchQueryChange = vm::setSearchQuery,
                    onSelectDirectionFilter = vm::setDirectionFilter,
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onToggleCategoryKeyFilter = vm::toggleCategoryKeyFilter,
                    onToggleCurrencyFilter = vm::toggleCurrencyFilter,
                    onToggleMerchantFilter = vm::toggleMerchantFilter,
                    onToggleTrendMonthFilter = vm::toggleTrendMonthFilter,
                    onToggleRecurringBillFilter = vm::toggleRecurringBillFilter,
                    onClearAllFilters = vm::clearActivityFilters,
                    onSaveManualCashExpense = vm::upsertManualCashExpense,
                    onRequestExportCsv = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    @Suppress("LongMethod")
    fun tabs_defaultToOverview_meetTouchTargetsAndRoleSemantics_andPartitionSections() {
        val vm = createSeededViewModel()
        renderPassbook(vm)

        // All three tabs meet 48.dp touch target height and expose Role.Tab + selected semantics
        val tabRoleMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        composeRule
            .onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(tabRoleMatcher)
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(tabRoleMatcher)
            .assertIsNotSelected()
        composeRule
            .onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(tabRoleMatcher)
            .assertIsNotSelected()
        composeRule
            .onNodeWithTag(PassbookTabTestTags.TRACKERS_TAB)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(tabRoleMatcher)
            .assertIsNotSelected()

        // Overview surfaces Net Spend, Accounts & Cards, and the four spend/cashflow analytics cards
        composeRule.onNodeWithTag("net_spend_title").assertIsDisplayed()
        composeRule.onNodeWithTag("accounts_carousel").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("category_spend_breakdown")
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("top_merchants_card")
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.TOP_MERCHANTS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("spend_trends_card")
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.SPEND_TRENDS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("cashflow_trend_card")
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_TREND_CARD).assertIsDisplayed()

        // Settled Activity, Budgets, and Trackers items are not inline on Overview
        composeRule.onNodeWithTag("passbook_search_input").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag("upcoming_autopay_banner").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.SECTION_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookNetWorthTestTags.SUMMARY_CARD).assertDoesNotExist()

        // Switch to Activity tab -> Settled Activity search, Filters pill, Add cash, and More overflow menu at top
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag("passbook_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.ADD_CASH_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag("net_spend_title").assertDoesNotExist()

        // Switch to Budgets & Bills tab -> budget alerts, Category Budgets, Upcoming AutoPay, Recurring Commitments
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).assertIsSelected()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag("upcoming_autopay_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("recurring_bills_card")
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.RECURRING_BILLS_CARD).assertIsDisplayed()
    }

    @Test
    fun activeFilterBadge_shownOnOtherTabsWhenFiltersActive_andHiddenOnActivityOrWhenCleared() {
        val vm = createSeededViewModel()
        renderPassbook(vm)

        // Initially no filters -> no badge
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE).assertDoesNotExist()

        // Apply 2 filters (search + direction) on Activity tab
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_search_input").performTextInput("Swiggy")
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_direction_DEBIT").performClick()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, vm.uiState.value.activeActivityFilterCount)

        // Badge is NOT shown while already viewing Activity
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE).assertDoesNotExist()

        // Switch to Overview -> compact badge "2" appears on Activity tab
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()

        // Switch to Budgets & Bills -> badge "2" still shown on Activity tab
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE, useUnmergedTree = true).assertIsDisplayed()

        // Clearing filters from ViewModel removes badge without losing current tab selection (Budgets & Bills)
        vm.clearActivityFilters()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).assertIsSelected()
    }

    @Test
    fun analyticsAndRecurringDrillDowns_applyFilterAndSwitchToActivityTab() {
        val vm = createSeededViewModel()
        renderPassbook(vm)

        // 1. Category drill-down from Overview -> switches to Activity with category chip
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("category_spend_breakdown")
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.categoryGroupRow(PassbookDefaultCategoryGroups.ESSENTIALS_ID))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CATEGORY_CHIP).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).performClick()
        composeRule.waitForIdle()

        // 2. Top merchant drill-down from Overview -> switches to Activity with merchant chip
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("top_merchants_card")
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantRow(0)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.MERCHANT_CHIP).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).performClick()
        composeRule.waitForIdle()

        // 3. Trend month drill-down from Overview -> switches to Activity with trend month chip
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        val firstTrendMonth =
            vm.uiState.value.spendTrendComparison.points
                .first()
                .yearMonth
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("spend_trends_card")
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.trendMonthRow(firstTrendMonth.toString()))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.TREND_MONTH_CHIP).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).performClick()
        composeRule.waitForIdle()

        // 4. Recurring bill drill-down from Budgets & Bills -> switches to Activity with recurring chip
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("recurring_bills_card")
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.recurringBillRow(0)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.RECURRING_BILL_CHIP).assertIsDisplayed()
    }

    @Test
    fun sharedStateAcrossTabs_preservesPeriodScopeAccountFilterHideBalances_withoutRecomputingAnalytics() {
        val vm = createSeededViewModel()
        renderPassbook(vm)

        // Select Quarter scope on Overview via compact period scope menu
        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_period_scope_QUARTER").performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookPeriodScope.Quarter(2026, 4), vm.uiState.value.periodScope)

        // Select an account card in AccountAndCardGrid
        composeRule.onNodeWithTag("bank_account_tile").performClick()
        composeRule.waitForIdle()
        assertNotNull(vm.uiState.value.selectedAccountId)
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertIsDisplayed()
        assertAccountFilterIndicatorSemantics()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE, useUnmergedTree = true).assertIsDisplayed()

        // Record analytics compute counts before switching tabs
        val cache = vm.uiState.value.derivedCache
        val categoryBefore = cache.categoryTotalsComputeCount.get()
        val merchantsBefore = cache.topMerchantSpendsComputeCount.get()
        val trendsBefore = cache.spendTrendComparisonComputeCount.get()
        val cashflowBefore = cache.cashflowTrendSummaryComputeCount.get()
        val recurringBefore = cache.recurringBillsSummaryComputeCount.get()

        // Switch to Activity -> account filter chip is active and period scope is Quarter
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACCOUNT_CHIP).assertIsDisplayed()
        assertActiveFiltersRowSemantics()
        assertEquals(PassbookPeriodScope.Quarter(2026, 4), vm.uiState.value.periodScope)

        // Toggle hideBalances while on Activity -> stays on Activity tab
        composeRule.onNodeWithTag("toggle_hide_balances").performClick()
        composeRule.waitForIdle()
        assertTrue(vm.uiState.value.hideBalances)
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()

        // Switch to Budgets & Bills -> account filter indicator is visible, hideBalances stays true
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertIsDisplayed()
        assertTrue(vm.uiState.value.hideBalances)

        // Switch back to Overview -> zero redundant Overview analytics recomputation occurred during tab switches;
        // recurringBillsSummary was skipped on Overview (0) and computed once on first Budgets & Bills visit (1).
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        assertEquals(categoryBefore, cache.categoryTotalsComputeCount.get())
        assertEquals(merchantsBefore, cache.topMerchantSpendsComputeCount.get())
        assertEquals(trendsBefore, cache.spendTrendComparisonComputeCount.get())
        assertEquals(cashflowBefore, cache.cashflowTrendSummaryComputeCount.get())
        assertEquals(0, recurringBefore)
        assertEquals(1, cache.recurringBillsSummaryComputeCount.get())

        // Re-visiting Budgets & Bills reuses the cached recurringBillsSummary without recomputing
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        assertEquals(1, cache.recurringBillsSummaryComputeCount.get())
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()

        // Verify Year and Custom scopes also update ViewModel consistently
        vm.setPeriodScope(PassbookPeriodScope.Year(2026))
        composeRule.waitForIdle()
        assertEquals(PassbookPeriodScope.Year(2026), vm.uiState.value.periodScope)

        val customScope = PassbookPeriodScope.CustomRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 21))
        vm.setPeriodScope(customScope)
        composeRule.waitForIdle()
        assertEquals(customScope, vm.uiState.value.periodScope)
        // Account + CustomRange = 2 active filters
        assertEquals(2, vm.uiState.value.activeActivityFilterCount)
        composeRule.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
    fun tabBar_at320dpAnd200PercentFontScale_keeps48dpTouchTargetsWithoutOverlap() {
        val vm = PassbookViewModel(repository = repository, engine = engine).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
        }
        vm.setSearchQuery("Swiggy")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    val uiState by vm.uiState.collectAsState()
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = vm::toggleHideBalances,
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = vm::selectTransaction,
                        onApplyOverride = vm::applyTransactionOverride,
                        onOpenSourceSms = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val barBounds = composeRule.onNodeWithTag(PassbookTabTestTags.TAB_BAR).fetchSemanticsNode().boundsInRoot
        val tabs =
            listOf(
                PassbookTabTestTags.OVERVIEW_TAB,
                PassbookTabTestTags.ACTIVITY_TAB,
                PassbookTabTestTags.BUDGETS_BILLS_TAB,
                PassbookTabTestTags.TRACKERS_TAB,
            ).map { tag ->
                val node = composeRule.onNodeWithTag(tag)
                node.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                node.fetchSemanticsNode().boundsInRoot
            }

        tabs.forEach { bounds ->
            assertTrue("Tab left bound outside container", bounds.left >= barBounds.left - 1f)
            assertTrue("Tab right bound outside container", bounds.right <= barBounds.right + 1f)
        }
        for (i in tabs.indices) {
            for (j in i + 1 until tabs.size) {
                val overlapsHorizontally = tabs[i].right > tabs[j].left + 1f && tabs[j].right > tabs[i].left + 1f
                val overlapsVertically = tabs[i].bottom > tabs[j].top + 1f && tabs[j].bottom > tabs[i].top + 1f
                assertFalse("Tabs $i and $j should not overlap", overlapsHorizontally && overlapsVertically)
            }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
    fun activityFilterBadge_at320dpAnd200PercentFontScale_keepsLabelSmallTabularStyleWithoutOverflow() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    PassbookTabBar(
                        selectedTab = PassbookTab.OVERVIEW,
                        activeFilterCount = 3,
                        onSelectTab = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val activityTabBounds =
            composeRule
                .onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val badgeBounds =
            composeRule
                .onNodeWithTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Expected filter badge inside Activity tab left bound", badgeBounds.left >= activityTabBounds.left - 1f)
        assertTrue("Expected filter badge inside Activity tab right bound", badgeBounds.right <= activityTabBounds.right + 1f)

        val badgeTextNode = composeRule.onNodeWithText("3", useUnmergedTree = true)
        badgeTextNode.assertIsDisplayed()
        val layoutResults = mutableListOf<TextLayoutResult>()
        val action = badgeTextNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertNotNull("Expected GetTextLayoutResult semantics action for filter badge", action)
        action?.action?.invoke(layoutResults)
        assertTrue("Expected non-empty TextLayoutResult for filter badge", layoutResults.isNotEmpty())
        val layout = layoutResults.first()
        assertEquals(11.sp, layout.layoutInput.style.fontSize)
        assertEquals("tnum", layout.layoutInput.style.fontFeatureSettings)
        assertEquals(FontWeight.SemiBold, layout.layoutInput.style.fontWeight)
        val maxLineRight = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) } ?: 0f
        val ellipsized = (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
        val hasActualClipping = layout.didOverflowHeight || ellipsized || maxLineRight > layout.size.width + 1f
        assertFalse(
            "Expected filter badge text not to clip or ellipsize " +
                "(lines=${layout.lineCount}, size=${layout.size.width}x${layout.size.height}, " +
                "maxLineRight=$maxLineRight, wOverflow=${layout.didOverflowWidth}, " +
                "hOverflow=${layout.didOverflowHeight}, ellipsized=$ellipsized)",
            hasActualClipping,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
    fun trackersScopeCaption_at320dpAnd200PercentFontScale_wrapsWithoutClippingAndPreservesSemantics() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val expectedText = context.getString(R.string.passbook_trackers_scope_caption)
        val expectedCd = context.getString(R.string.passbook_trackers_scope_caption_cd)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    PassbookTrackersScopeCaption()
                }
            }
        }
        composeRule.waitForIdle()

        val captionSurfaceNode =
            composeRule
                .onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val actualCd =
            captionSurfaceNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertEquals(expectedCd, actualCd)

        val captionTextNode = composeRule.onNodeWithText(expectedText, useUnmergedTree = true)
        captionTextNode.assertIsDisplayed()
        val layoutResults = mutableListOf<TextLayoutResult>()
        val action = captionTextNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertNotNull("Expected GetTextLayoutResult semantics action for trackers scope caption", action)
        action?.action?.invoke(layoutResults)
        assertTrue("Expected non-empty TextLayoutResult for trackers scope caption", layoutResults.isNotEmpty())
        val layout = layoutResults.first()
        assertEquals(Int.MAX_VALUE, layout.layoutInput.maxLines)
        assertTrue("Expected softWrap = true for trackers scope caption", layout.layoutInput.softWrap)
        val maxLineRight = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) } ?: 0f
        val ellipsized = (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
        val hasActualClipping = layout.didOverflowHeight || ellipsized || maxLineRight > layout.size.width + 1f
        assertFalse(
            "Expected trackers scope caption not to clip or ellipsize at 320dp / 200% fontScale " +
                "(lines=${layout.lineCount}, size=${layout.size.width}x${layout.size.height}, " +
                "maxLineRight=$maxLineRight, wOverflow=${layout.didOverflowWidth}, " +
                "hOverflow=${layout.didOverflowHeight}, ellipsized=$ellipsized)",
            hasActualClipping,
        )
    }

    private fun assertAccountFilterIndicatorSemantics() {
        val indicatorNode = composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).fetchSemanticsNode()
        indicatorNode.assertSubtreeVoiceLabelAndToggleSemantics()
        val indicatorCd =
            indicatorNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue(
            "Expected ACCOUNT_FILTER_INDICATOR contentDescription to start with 'Account: ', got '$indicatorCd'",
            indicatorCd.startsWith("Account: ") && indicatorCd.endsWith(", clear filter"),
        )
    }

    private fun assertActiveFiltersRowSemantics() {
        composeRule
            .onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW)
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
    }
}
