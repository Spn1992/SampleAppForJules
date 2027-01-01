package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookAnalyticsFiltersAndDeleteConfirmTest {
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

    @Test
    fun viewModel_merchantTrendMonthAndRecurringBillFilters_composeToggleAndClear() {
        val vm = createRichAnalyticsViewModel()
        val initial = vm.uiState.value
        assertFalse(initial.hasActiveActivityFilters)
        assertTrue(initial.topMerchantSpends.isNotEmpty())
        assertTrue(initial.spendTrendComparison.points.size >= 2)
        assertTrue(initial.recurringBillsSummary.items.isNotEmpty())

        // 1. Top merchant filter
        val topMerchant = initial.topMerchantSpends.first()
        vm.toggleMerchantFilter(topMerchant.merchantKey, topMerchant.merchantDisplayName)
        val afterMerchant = vm.uiState.value
        assertTrue(afterMerchant.hasActiveActivityFilters)
        assertEquals(topMerchant.merchantKey, afterMerchant.selectedMerchantKey)
        assertTrue(afterMerchant.filteredSettledActivity.isNotEmpty())
        assertTrue(
            afterMerchant.filteredSettledActivity.all {
                resolvePassbookMerchantKey(it) == topMerchant.merchantKey
            },
        )
        // Re-tap toggles off
        vm.toggleMerchantFilter(topMerchant.merchantKey, topMerchant.merchantDisplayName)
        assertNull(vm.uiState.value.selectedMerchantKey)
        assertFalse(vm.uiState.value.hasActiveActivityFilters)

        // 2. Trend month filter (pick an earlier month in the trend)
        val earlierMonth = initial.spendTrendComparison.points.first()
        vm.toggleTrendMonthFilter(earlierMonth.yearMonth)
        val afterTrend = vm.uiState.value
        assertTrue(afterTrend.hasActiveActivityFilters)
        assertEquals(earlierMonth.yearMonth, afterTrend.selectedTrendYearMonth)
        assertTrue(afterTrend.filteredSettledActivity.isNotEmpty())
        val zone = ZoneId.systemDefault()
        assertTrue(
            afterTrend.filteredSettledActivity.all { txn ->
                YearMonth.from(Instant.ofEpochMilli(txn.occurredAtEpochMillis).atZone(zone)) == earlierMonth.yearMonth
            },
        )
        vm.toggleTrendMonthFilter(earlierMonth.yearMonth)
        assertNull(vm.uiState.value.selectedTrendYearMonth)

        // 3. Recurring bill filter
        val recurringBill = initial.recurringBillsSummary.items.first()
        vm.toggleRecurringBillFilter(recurringBill.merchantKey, recurringBill.merchantDisplayName)
        val afterRecurring = vm.uiState.value
        assertTrue(afterRecurring.hasActiveActivityFilters)
        assertEquals(recurringBill.merchantKey, afterRecurring.selectedRecurringMerchantKey)
        assertTrue(afterRecurring.filteredSettledActivity.isNotEmpty())
        assertTrue(
            afterRecurring.filteredSettledActivity.all {
                resolvePassbookMerchantKey(it) == recurringBill.merchantKey
            },
        )

        // 4. clearActivityFilters clears all active filters including analytics drill-downs
        vm.toggleMerchantFilter(topMerchant.merchantKey, topMerchant.merchantDisplayName)
        vm.toggleTrendMonthFilter(earlierMonth.yearMonth)
        vm.clearActivityFilters()
        val cleared = vm.uiState.value
        assertFalse(cleared.hasActiveActivityFilters)
        assertNull(cleared.selectedMerchantKey)
        assertNull(cleared.selectedTrendYearMonth)
        assertNull(cleared.selectedRecurringMerchantKey)
    }

    @Test
    fun analyticsCards_categoryMerchantTrendAndRecurring_filterShowSelectedStateAndToggleOff() {
        val vm = createRichAnalyticsViewModel()
        val initial = vm.uiState.value
        val firstTrendMonth = initial.spendTrendComparison.points.first()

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
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onToggleCategoryKeyFilter = vm::toggleCategoryKeyFilter,
                    onToggleMerchantFilter = vm::toggleMerchantFilter,
                    onToggleTrendMonthFilter = vm::toggleTrendMonthFilter,
                    onToggleRecurringBillFilter = vm::toggleRecurringBillFilter,
                    onSearchQueryChange = vm::setSearchQuery,
                    onSelectDirectionFilter = vm::setDirectionFilter,
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()

        assertAnalyticsDrillDownToggles(
            sourceTabTag = PassbookTabTestTags.OVERVIEW_TAB,
            cardKey = "category_spend_breakdown",
            preClickRowTag = PassbookAnalyticsTestTags.categoryGroupRow(PassbookDefaultCategoryGroups.ESSENTIALS_ID),
            rowTag = PassbookAnalyticsTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING),
            activeChipTag = PassbookActiveFiltersTestTags.CATEGORY_CHIP,
        )
        assertAnalyticsDrillDownToggles(
            sourceTabTag = PassbookTabTestTags.OVERVIEW_TAB,
            cardKey = "top_merchants_card",
            rowTag = PassbookAnalyticsTestTags.merchantRow(0),
            activeChipTag = PassbookActiveFiltersTestTags.MERCHANT_CHIP,
        )
        assertAnalyticsDrillDownToggles(
            sourceTabTag = PassbookTabTestTags.OVERVIEW_TAB,
            cardKey = "spend_trends_card",
            rowTag = PassbookAnalyticsTestTags.trendMonthRow(firstTrendMonth.yearMonth.toString()),
            activeChipTag = PassbookActiveFiltersTestTags.TREND_MONTH_CHIP,
        )
        assertAnalyticsDrillDownToggles(
            sourceTabTag = PassbookTabTestTags.BUDGETS_BILLS_TAB,
            cardKey = "recurring_bills_card",
            rowTag = PassbookAnalyticsTestTags.recurringBillRow(0),
            activeChipTag = PassbookActiveFiltersTestTags.RECURRING_BILL_CHIP,
        )
    }

    private fun assertAnalyticsDrillDownToggles(
        sourceTabTag: String,
        cardKey: String,
        rowTag: String,
        activeChipTag: String,
        preClickRowTag: String? = null,
    ) {
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(sourceTabTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey(cardKey)
        if (preClickRowTag != null) {
            composeRule.onNodeWithTag(preClickRowTag).performScrollTo().performClick()
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag(rowTag).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag(activeChipTag).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(sourceTabTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey(cardKey)
        composeRule.onNodeWithTag(rowTag).performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag(rowTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertDoesNotExist()
    }

    @Test
    fun analyticsCards_omittedOptionalCallbacksDoNotCreateEphemeralLocalState() {
        val vm = createRichAnalyticsViewModel()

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
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()

        val merchantTag = PassbookAnalyticsTestTags.merchantRow(0)
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("top_merchants_card")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(merchantTag).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertNull(vm.uiState.value.selectedMerchantKey)
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.MERCHANT_CHIP).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertDoesNotExist()
    }

    @Test
    fun activeFiltersSummaryRow_visibleOnNonEmptyResults_supportsIndividualDismissAndClearAll() {
        val vm = createRichAnalyticsViewModel()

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
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onSearchQueryChange = vm::setSearchQuery,
                    onSelectDirectionFilter = vm::setDirectionFilter,
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()

        // Apply category + search that still match Swiggy (non-empty results!)
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_category_FOOD_AND_DINING").performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_search_input").performTextInput("Swiggy")
        composeRule.waitForIdle()

        assertTrue(
            vm.uiState.value.filteredSettledActivity
                .isNotEmpty(),
        )
        composeRule.onNodeWithTag("settled_activity_empty_card").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CATEGORY_CHIP).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.SEARCH_CHIP).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).assertIsDisplayed()

        // Dismiss search chip individually -> category chip stays visible
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.SEARCH_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.SEARCH_CHIP).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CATEGORY_CHIP).assertIsDisplayed()

        // One-tap Clear filters resets remaining filters
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.hasActiveActivityFilters)
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun customCategoryDelete_requiresConfirmationDialog_cancelPreservesAndConfirmDeletes() {
        val vm = createRichAnalyticsViewModel()
        val txn =
            vm.uiState.value.summary.settledActivity
                .first()
        val created = vm.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created
        val pets = created.category
        vm.setCategoryKeyOverride(txn.id, pets.key)
        vm.setMerchantCategoryRule(txn.merchantNormalized, pets.key)
        vm.setBudgetForCategoryKey(categoryKey = pets.key, limitPaise = 500_00L, monthOnly = false)
        vm.selectTransaction(txn.id)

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
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSetCategoryKeyOverride = vm::setCategoryKeyOverride,
                    onSetMerchantCategoryRule = vm::setMerchantCategoryRule,
                    onAddCustomCategory = vm::addCustomCategory,
                    onDeleteCustomCategory = vm::deleteCustomCategory,
                )
            }
        }
        composeRule.waitForIdle()

        // Tap delete icon on custom category chip -> dialog appears, category NOT yet deleted
        composeRule.onNodeWithTag("category_delete_${pets.id}").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Delete \"Pets\" category?", substring = true).assertIsDisplayed()
        assertEquals(1, vm.uiState.value.customCategories.size)

        // Cancel preserves custom category, overrides, merchant rules, and monthly budget
        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, vm.uiState.value.customCategories.size)
        assertEquals(pets.key, vm.uiState.value.effectiveCategoryKeyOverrides[txn.id])
        assertTrue(
            vm.uiState.value.merchantCategoryRules
                .isNotEmpty(),
        )
        assertTrue(
            vm.uiState.value.budgetSummary.categoryProgresses
                .any { it.categoryKey == pets.key },
        )

        // Tap delete again and confirm -> removes category and associated overrides/rules/budgets
        composeRule.onNodeWithTag("category_delete_${pets.id}").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.DIALOG).assertDoesNotExist()
        assertTrue(
            vm.uiState.value.customCategories
                .isEmpty(),
        )
        assertFalse(
            vm.uiState.value.effectiveCategoryKeyOverrides
                .containsKey(txn.id),
        )
        assertTrue(
            vm.uiState.value.merchantCategoryRules
                .isEmpty(),
        )
        assertFalse(
            vm.uiState.value.budgetSummary.categoryProgresses
                .any { it.categoryKey == pets.key },
        )
    }

    private fun createRichAnalyticsViewModel(): PassbookViewModel {
        val nov18 = 1_794_998_400_000L // 2026-11-18T10:40:00Z
        val messages =
            listOf(
                debitSms("SMS-OCT-NETFLIX", "Rs 649.00", "10-Oct-26", "Netflix", "100001", "25,000.00", 1_791_628_800_000L),
                debitSms("SMS-NOV-NETFLIX", "Rs 649.00", "10-Nov-26", "Netflix", "200001", "24,351.00", 1_794_307_200_000L),
                debitSms("SMS-NOV-SWIGGY", "Rs 850.00", "12-Nov-26", "Swiggy", "200002", "23,501.00", 1_794_480_000_000L),
                debitSms("SMS-NOV-AMAZON", "Rs 1,299.00", "18-Nov-26", "Amazon", "200003", "22,202.00", nov18),
            )
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                defaultDispatcher = Dispatchers.Unconfined,
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = messages,
                referenceTimeMillis = nov18,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }

    @Suppress("LongParameterList")
    private fun debitSms(
        smsId: String,
        amount: String,
        date: String,
        merchant: String,
        ref: String,
        balance: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "AX-HDFCBK-S",
            body = "$amount debited from HDFC Bank A/c XX4321 on $date to $merchant via UPI Ref $ref. Avl Bal Rs $balance.",
            timestampEpochMillis = timestampEpochMillis,
        )

    @Test
    fun recurringBillsSummary_filtersUpcomingMandatesByPeriodBoundsAndPreservesAllTime() {
        val novBounds = SmsDateFormatter.monthEpochBounds(YearMonth.of(2026, 11))
        val decBounds = SmsDateFormatter.monthEpochBounds(YearMonth.of(2026, 12))
        val summary = buildPeriodBoundedMandateSummary(novBounds, decBounds)
        val categorizer: (FinancialTransaction) -> PassbookResolvedCategory = {
            PassbookResolvedCategory(
                key = PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
                label = "Subscriptions",
                builtIn = PassbookExpenseCategory.SUBSCRIPTIONS,
            )
        }

        // Historical month (Nov 2026): excludes Dec mandates and Nov 30 -> Dec 1 pre-debit boundary notice
        val novRecurring =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(summary, novBounds, "acct-hdfc-4321", categorizer)
        assertEquals(listOf("hotstar"), novRecurring.items.map { it.merchantKey })
        assertEquals(1, novRecurring.upcomingCount)

        // Dec 2026: includes Nov 30 -> Dec 1 boundary notice and mid-Dec mandate; excludes Nov mandate and other account
        val decRecurring =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(summary, decBounds, "acct-hdfc-4321", categorizer)
        assertEquals(setOf("netflix", "spotify"), decRecurring.items.map { it.merchantKey }.toSet())
        assertEquals(2, decRecurring.upcomingCount)

        // Custom date range [decStart, decStart + 10 days): includes inclusive start (Netflix) and fallback (JioFiber)
        val customBounds = decBounds.first to (decBounds.first + 86_400_000L * 10)
        val customRecurring =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(summary, customBounds, null, categorizer)
        assertEquals(setOf("netflix", "jiofiber"), customRecurring.items.map { it.merchantKey }.toSet())
        assertEquals(2, customRecurring.upcomingCount)

        // All-time (periodBounds = null): preserves all open INR mandates for the selected account (and across all accounts)
        val allTimeAccount =
            PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(summary, null, "acct-hdfc-4321", categorizer)
        assertEquals(setOf("hotstar", "netflix", "spotify"), allTimeAccount.items.map { it.merchantKey }.toSet())
        assertEquals(3, allTimeAccount.upcomingCount)

        val allTimeAll = PassbookAnalyticsCalculator.computeRecurringBillsSummaryByKey(summary, null, null, categorizer)
        assertEquals(4, allTimeAll.upcomingCount)
    }

    private fun buildPeriodBoundedMandateSummary(
        novBounds: Pair<Long, Long>,
        decBounds: Pair<Long, Long>,
    ): MonthlyPassbookSummary {
        val decStart = decBounds.first
        val mandates =
            listOf(
                openMandate(
                    "mand-nov",
                    "Hotstar",
                    29_900L,
                    novBounds.first + 86_400_000L * 10,
                    novBounds.first + 86_400_000L * 11,
                    "acct-hdfc-4321",
                ),
                openMandate("mand-boundary", "Netflix", 64_900L, decStart - 3_600_000L, decStart, "acct-hdfc-4321"),
                openMandate("mand-dec", "Spotify", 11_900L, decStart + 86_400_000L * 14, decStart + 86_400_000L * 15, "acct-hdfc-4321"),
                openMandate("mand-other-acct", "JioFiber", 99_900L, decStart + 86_400_000L * 5, null, "acct-icici-9999"),
            )
        return MonthlyPassbookSummary(
            monthLabel = "Dec 2026",
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            accounts = emptyList(),
            openUpcomingMandates = mandates,
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = mandates,
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )
    }

    @Suppress("LongParameterList")
    private fun openMandate(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtEpochMillis: Long,
        scheduledDebitEpochMillis: Long?,
        accountId: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "SMS-$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = accountId.takeLast(4),
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            scheduledDebitEpochMillis = scheduledDebitEpochMillis,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.NOTICE,
        )
}
