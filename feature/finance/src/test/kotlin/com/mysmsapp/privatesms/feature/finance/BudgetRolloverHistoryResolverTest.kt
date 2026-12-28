package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BudgetRolloverHistoryResolverTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val zone: ZoneId = ZoneId.systemDefault()

    @Suppress("LongMethod")
    @Test
    fun resolveWindowRequirement_returnsNoneExplicitStartAndFullLookbackContracts() {
        val activeYm = YearMonth.of(2026, 4)

        // No rollover budgets -> None
        val noRollover =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.NONE,
                ),
            )
        assertEquals(
            RolloverWindowRequirement.None,
            BudgetRolloverHistoryResolver.resolveWindowRequirement(noRollover, activeYm),
        )

        // Explicit start month -> ExplicitStart
        val explicitBudgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = "2026-01",
                ),
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 50_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                    rolloverStartYearMonth = "2025-10",
                ),
            )
        assertEquals(
            RolloverWindowRequirement.ExplicitStart(YearMonth.of(2025, 10)),
            BudgetRolloverHistoryResolver.resolveWindowRequirement(explicitBudgets, activeYm),
        )

        // Null rolloverStartYearMonth -> FullLookback
        val nullStartBudgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = null,
                ),
            )
        assertEquals(
            RolloverWindowRequirement.FullLookback,
            BudgetRolloverHistoryResolver.resolveWindowRequirement(nullStartBudgets, activeYm),
        )
        val fullLookback =
            BudgetRolloverHistoryResolver.resolveLookbackYearMonths(
                activeYearMonth = activeYm,
                requirement = RolloverWindowRequirement.FullLookback,
            )
        assertEquals(12, fullLookback.size)
        assertEquals(YearMonth.of(2025, 4), fullLookback.first())
        assertEquals(YearMonth.of(2026, 3), fullLookback.last())

        // Editor preview without explicit start -> FullLookback even when no saved rollover budget exists
        assertEquals(
            RolloverWindowRequirement.FullLookback,
            BudgetRolloverHistoryResolver.resolveWindowRequirement(
                budgets = noRollover,
                activeYearMonth = activeYm,
                includeEditorPreview = true,
            ),
        )
    }

    @Test
    fun calculator_unloadedLookbackMonths_neverManufacturePhantomZeroSpendSurpluses() {
        val activeYm = YearMonth.of(2026, 4)
        val budgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = "2025-04",
                ),
            )

        // Only 2 prior months (2026-02, 2026-03) are loaded; 2025-04..2026-01 are NOT loaded.
        // 2026-02 spent 80,000 (+20,000 surplus); 2026-03 spent 90,000 (100,000 + 20,000 - 90,000 = +30,000).
        // Unloaded 2025-04..2026-01 must NOT synthesize 10 * 100,000 = 1,000,000 phantom surplus!
        val loadedMonths = setOf(YearMonth.of(2026, 2), YearMonth.of(2026, 3))
        val snapshots =
            mapOf(
                "2026-02" to PassbookMonthlySpendSnapshot(netSpendPaise = 80_000L),
                "2026-03" to PassbookMonthlySpendSnapshot(netSpendPaise = 90_000L),
            )

        val summary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = activeYm.toString(),
                netSpendPaise = 40_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = budgets,
                historicalSpendByYearMonth = snapshots,
                loadedLookbackMonths = loadedMonths,
            )

        val overall = summary.overallProgress!!
        assertEquals(30_000L, overall.carriedOverPaise)
        assertEquals(130_000L, overall.effectiveLimitPaise)

        // Empty loadedLookbackMonths -> 0L carryover in both summary and editor preview
        val unloadedSummary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = activeYm.toString(),
                netSpendPaise = 40_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = budgets,
                historicalSpendByYearMonth = emptyMap(),
                loadedLookbackMonths = emptySet(),
            )
        val unloadedOverall = unloadedSummary.overallProgress!!
        assertEquals(0L, unloadedOverall.carriedOverPaise)
        assertEquals(100_000L, unloadedOverall.effectiveLimitPaise)

        val unloadedPreview =
            PassbookBudgetCalculator.previewCarryoverPaise(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                activeYearMonth = activeYm.toString(),
                candidateRolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                candidateStartYearMonth = "2025-04",
                budgets = budgets,
                historicalSpendByYearMonth = emptyMap(),
                loadedLookbackMonths = emptySet(),
            )
        assertEquals(0L, unloadedPreview)
    }

    @Test
    fun resolveHistoricalSpend_aggregatesAllNonHiddenAccountsWithOverridesManualCashSplitsAndRefunds() {
        val activeYm = YearMonth.of(2026, 4)
        val lookback = listOf(YearMonth.of(2026, 3))
        val marTs = epochMillis(2026, 3, 15)
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)

        val txns =
            listOf(
                sampleExpense("txn_acct1", "acct_1", "Swiggy", 60_000L, marTs),
                sampleExpense("txn_acct2", "acct_2", "Uber", 40_000L, marTs + 1_000L),
                sampleExpense("txn_hidden", "acct_hidden", "Swiggy", 500_000L, marTs + 2_000L),
            )
        val manualCash =
            listOf(
                ManualCashExpense(
                    id = "cash_1",
                    merchantName = "Cafe",
                    amountPaise = 10_000L,
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    occurredAtEpochMillis = marTs + 3_000L,
                ),
            )
        val refundLinks =
            listOf(
                RefundLink(
                    debitTransactionId = "txn_acct1",
                    refundTransactionId = "refund_1",
                    appliedAmountPaise = 15_000L,
                ),
            )

        val result =
            BudgetRolloverHistoryResolver.resolveHistoricalSpend(
                RolloverHistoryResolutionInput(
                    lookbackMonths = lookback,
                    transactions = txns,
                    manualCashExpenses = manualCash,
                    hiddenAccountIds = setOf("acct_hidden"),
                    refundLinks = refundLinks,
                    zoneId = zone,
                ),
            )

        assertEquals(setOf(YearMonth.of(2026, 3)), result.loadedLookbackMonths)
        val snapshot = result.snapshotsByYearMonth["2026-03"]
        assertNotNull(snapshot)
        // acct_1 (60k - 15k refund = 45k FOOD) + acct_2 (40k TRAVEL) + cash_1 (10k FOOD) = 95k total; hidden acct ignored
        assertEquals(95_000L, snapshot!!.netSpendPaise)
        assertEquals(55_000L, snapshot.categoryTotalsByKeyPaise[foodKey])
        assertEquals(40_000L, snapshot.categoryTotalsByKeyPaise[travelKey])
    }

    @Suppress("LongMethod")
    @Test
    fun viewModel_accountFilter_preservesUnfilteredRolloverCarryoverForOverallAndCategoryBudgets() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val viewModelTeardown = PassbookViewModelTeardownTracker()
        try {
            val repo = OfflinePassbookRepository(db.passbookDao())
            val budgetStore = InMemoryPassbookBudgetStore()
            val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
            val foodScope = PassbookMonthlyBudgetEntity.categoryScopeKey(foodKey.rawKey)

            val marTs = epochMillis(2026, 3, 12)
            val aprTs = epochMillis(2026, 4, 10)

            // Seed two accounts with March (prior) and April (current) spend:
            // March: acct_1 spent 30,000 (Food), acct_2 spent 50,000 (Food) -> total 80,000 across all accounts
            // April: acct_1 spent 25,000 (Food), acct_2 spent 15,000 (Food) -> total 40,000 across all accounts
            runBlocking {
                seedLedger(
                    repo = repo,
                    accounts = listOf(sampleAccount("acct_1", "1111", aprTs), sampleAccount("acct_2", "2222", aprTs)),
                    transactions =
                        listOf(
                            sampleExpense("txn_mar_a1", "acct_1", "Swiggy", 30_000L, marTs),
                            sampleExpense("txn_mar_a2", "acct_2", "Zomato", 50_000L, marTs + 1_000L),
                            sampleExpense("txn_apr_a1", "acct_1", "Swiggy", 25_000L, aprTs),
                            sampleExpense("txn_apr_a2", "acct_2", "Zomato", 15_000L, aprTs + 1_000L),
                        ),
                    nowMillis = aprTs,
                )
                budgetStore.setBudget(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = "2026-03",
                )
                budgetStore.setBudget(
                    scopeKey = foodScope,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 90_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = "2026-03",
                )
            }

            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = aprTs,
                    engine = PassbookLedgerEngine(),
                    repository = repo,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    budgetStore = budgetStore,
                    defaultDispatcher = Dispatchers.IO,
                    ioDispatcher = Dispatchers.IO,
                    ledgerDebounceMillis = 10L,
                ).also(viewModelTeardown::track)

            waitUntil { !vm.uiState.value.isLoading && vm.uiState.value.budgetSummary.overallProgress != null }

            val unfilteredSummary = vm.uiState.value.budgetSummary
            val unfilteredOverall = unfilteredSummary.overallProgress!!
            val unfilteredFood = unfilteredSummary.categoryProgresses.single()

            // March overall: 100k - 80k = +20k carry -> effective 120k
            assertEquals(20_000L, unfilteredOverall.carriedOverPaise)
            assertEquals(120_000L, unfilteredOverall.effectiveLimitPaise)
            assertEquals(40_000L, unfilteredOverall.spentPaise)
            // March food: 90k - 80k = +10k carry -> effective 100k
            assertEquals(10_000L, unfilteredFood.carriedOverPaise)
            assertEquals(100_000L, unfilteredFood.effectiveLimitPaise)
            assertEquals(40_000L, unfilteredFood.spentPaise)

            // Now filter UI to acct_1 only!
            vm.toggleAccountFilter("acct_1")
            waitUntil { vm.uiState.value.selectedAccountId == "acct_1" }

            val filteredSummary = vm.uiState.value.budgetSummary
            val filteredOverall = filteredSummary.overallProgress!!
            val filteredFood = filteredSummary.categoryProgresses.single()

            // Current-month spend reflects acct_1 (25,000), while rollover carryover MUST match unfiltered all-accounts!
            assertEquals(25_000L, filteredOverall.spentPaise)
            assertEquals(unfilteredOverall.carriedOverPaise, filteredOverall.carriedOverPaise)
            assertEquals(unfilteredOverall.effectiveLimitPaise, filteredOverall.effectiveLimitPaise)

            assertEquals(25_000L, filteredFood.spentPaise)
            assertEquals(unfilteredFood.carriedOverPaise, filteredFood.carriedOverPaise)
            assertEquals(unfilteredFood.effectiveLimitPaise, filteredFood.effectiveLimitPaise)
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Suppress("LongMethod")
    @Test
    fun nullStartRollover_expandsUiWindowTo12CyclesAndMatchesAlertEvaluatorExactly() =
        runTest {
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val viewModelTeardown = PassbookViewModelTeardownTracker()
            try {
                val repo = OfflinePassbookRepository(db.passbookDao())
                val budgetStore = InMemoryPassbookBudgetStore()

                // Active month = 2026-04. Seed a transaction 10 months earlier (2025-06) + 2026-03 + 2026-04.
                // 2025-06 is outside the 5-month trend lookback (2025-11..2026-03) and requires 12-cycle expansion!
                val jun2025Ts = epochMillis(2025, 6, 15)
                val mar2026Ts = epochMillis(2026, 3, 15)
                val apr2026Ts = epochMillis(2026, 4, 10)

                val allTxns =
                    listOf(
                        sampleExpense("txn_jun25", "acct_1", "Swiggy", 90_000L, jun2025Ts),
                        sampleExpense("txn_mar26", "acct_1", "Swiggy", 70_000L, mar2026Ts),
                        sampleExpense("txn_apr26", "acct_1", "Swiggy", 50_000L, apr2026Ts),
                    )
                seedLedger(
                    repo = repo,
                    accounts = listOf(sampleAccount("acct_1", "1111", apr2026Ts)),
                    transactions = allTxns,
                    nowMillis = apr2026Ts,
                )

                // Persist a null-start rollover budget in both Room DAO (for alerts) and ViewModel store (for UI)
                db.passbookMonthlyBudgetDao().upsert(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 100_000L,
                        rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY,
                        rolloverStartYearMonth = null,
                        updatedAtEpochMillis = apr2026Ts,
                    ),
                )
                budgetStore.setBudget(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = null,
                )

                val vm =
                    PassbookViewModel(
                        initialReferenceTimeMillis = apr2026Ts,
                        engine = PassbookLedgerEngine(),
                        repository = repo,
                        financeAuthSessionManager = FinanceAuthSessionManager(),
                        localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                        categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                        budgetStore = budgetStore,
                        defaultDispatcher = Dispatchers.IO,
                        ioDispatcher = Dispatchers.IO,
                        ledgerDebounceMillis = 10L,
                    ).also(viewModelTeardown::track)

                val expected12MonthStart =
                    SmsDateFormatter
                        .financialCycleEpochBounds(
                            cycleYearMonth = YearMonth.of(2025, 4),
                            startDay = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
                            zoneId = zone,
                        ).first
                waitUntil {
                    val state = vm.uiState.value
                    val bounds = state.loadedLedgerWindowBounds
                    !state.isLoading &&
                        bounds != null &&
                        bounds.first <= expected12MonthStart &&
                        state.budgetSummary.overallProgress != null
                }

                val uiOverall = vm.uiState.value.budgetSummary.overallProgress!!

                val aprBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(YearMonth.of(2026, 4), zone)
                val alertSummary =
                    PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                        yearMonth = YearMonth.of(2026, 4),
                        monthTransactions = repo.observeTransactionsInWindow(aprBounds.first, aprBounds.second).first(),
                        daos =
                            PassbookBudgetEvaluationDaos(
                                budgetDao = db.passbookMonthlyBudgetDao(),
                                categoryOverrideDao = db.passbookCategoryOverrideDao(),
                                appMetadataDao = db.appMetadataDao(),
                            ),
                        monthBounds = aprBounds,
                        zoneId = zone,
                        loadHistoricalTransactions = { startMillis, endExclusiveMillis ->
                            repo.observeTransactionsInWindow(startMillis, endExclusiveMillis).first()
                        },
                    )
                val alertOverall = alertSummary.overallProgress!!

                assertEquals(alertOverall.carriedOverPaise, uiOverall.carriedOverPaise)
                assertEquals(alertOverall.effectiveLimitPaise, uiOverall.effectiveLimitPaise)
                assertEquals(alertOverall.spentPaise, uiOverall.spentPaise)
            } finally {
                viewModelTeardown.cancelAndJoinAll()
                db.close()
            }
        }

    @Suppress("LongMethod")
    @Test
    fun nonRolloverBudget_keeps5MonthWindowAndEditorPreviewNeverEmitsPhantomCarryoverForUnloadedMonths() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val viewModelTeardown = PassbookViewModelTeardownTracker()
        try {
            val repo = OfflinePassbookRepository(db.passbookDao())
            val budgetStore = InMemoryPassbookBudgetStore()

            // Seed 6 consecutive recent months (2025-11..2026-04) so the 6-month trend window stops at 2025-11,
            // plus an older transaction in 2025-06 that lies outside the 5-month lookback window.
            val jun2025Ts = epochMillis(2025, 6, 15)
            val nov2025Ts = epochMillis(2025, 11, 15)
            val dec2025Ts = epochMillis(2025, 12, 15)
            val jan2026Ts = epochMillis(2026, 1, 15)
            val feb2026Ts = epochMillis(2026, 2, 15)
            val mar2026Ts = epochMillis(2026, 3, 15)
            val apr2026Ts = epochMillis(2026, 4, 10)

            runBlocking {
                seedLedger(
                    repo = repo,
                    accounts = listOf(sampleAccount("acct_1", "1111", apr2026Ts)),
                    transactions =
                        listOf(
                            sampleExpense("txn_jun25", "acct_1", "Swiggy", 100_000L, jun2025Ts),
                            sampleExpense("txn_nov25", "acct_1", "Swiggy", 100_000L, nov2025Ts),
                            sampleExpense("txn_dec25", "acct_1", "Swiggy", 100_000L, dec2025Ts),
                            sampleExpense("txn_jan26", "acct_1", "Swiggy", 100_000L, jan2026Ts),
                            sampleExpense("txn_feb26", "acct_1", "Swiggy", 100_000L, feb2026Ts),
                            sampleExpense("txn_mar26", "acct_1", "Swiggy", 100_000L, mar2026Ts),
                            sampleExpense("txn_apr26", "acct_1", "Swiggy", 50_000L, apr2026Ts),
                        ),
                    nowMillis = apr2026Ts,
                )
                // Non-rollover budget
                budgetStore.setBudget(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.NONE,
                    rolloverStartYearMonth = null,
                )
            }

            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = apr2026Ts,
                    engine = PassbookLedgerEngine(),
                    repository = repo,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    budgetStore = budgetStore,
                    defaultDispatcher = Dispatchers.IO,
                    ioDispatcher = Dispatchers.IO,
                    ledgerDebounceMillis = 10L,
                ).also(viewModelTeardown::track)

            waitUntil { !vm.uiState.value.isLoading && vm.uiState.value.loadedLedgerWindowBounds != null }

            val state = vm.uiState.value
            val previewHistory = vm.rolloverHistoryForEditorPreview(state)

            // Months 2025-04..2025-10 were NOT loaded because no rollover budget is enabled
            assertEquals(
                setOf(
                    YearMonth.of(2025, 11),
                    YearMonth.of(2025, 12),
                    YearMonth.of(2026, 1),
                    YearMonth.of(2026, 2),
                    YearMonth.of(2026, 3),
                ),
                previewHistory.loadedLookbackMonths,
            )
            assertFalse(YearMonth.of(2025, 6) in previewHistory.loadedLookbackMonths)

            // All 5 loaded months spent the full 100,000 limit; previewing rollover starting 2025-04
            // MUST return 0L (never manufacturing 7 * 100,000 = 700,000 phantom surplus for unloaded months).
            val previewCarryWithUnloadedStart =
                PassbookBudgetCalculator.previewCarryoverPaise(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    activeYearMonth = "2026-04",
                    candidateRolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    candidateStartYearMonth = "2025-04",
                    budgets = state.budgetConfigs,
                    historicalSpendByYearMonth = previewHistory.snapshotsByYearMonth,
                    loadedLookbackMonths = previewHistory.loadedLookbackMonths,
                )
            assertEquals(0L, previewCarryWithUnloadedStart)
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun passbookBudgetCalculator_resolveEffectiveBudgets_appliesOverridePrecedenceCanonicalKeysAndPositiveLimits() {
        val canonicalMerchant = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy")
        val foodScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name)
        val travelScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.TRAVEL.name)
        val recurring = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
        val overall = PassbookMonthlyBudgetEntity.SCOPE_OVERALL
        val budgets =
            listOf(
                PassbookBudgetConfig(overall, recurring, 100_000L),
                PassbookBudgetConfig(overall, "2026-04", 150_000L),
                PassbookBudgetConfig(overall, "2026-03", 200_000L),
                PassbookBudgetConfig("${PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX}  SWIGGY  ", recurring, 25_000L),
                PassbookBudgetConfig("${PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX} swiggy ", "2026-04", 40_000L),
                PassbookBudgetConfig(foodScope, recurring, 50_000L),
                PassbookBudgetConfig(travelScope, recurring, 0L),
                PassbookBudgetConfig(foodScope, "2026-04", -5_000L),
            )

        val effective = PassbookBudgetCalculator.resolveEffectiveBudgets("2026-04", budgets)
        assertEquals(setOf(overall, canonicalMerchant, foodScope), effective.keys)
        assertEquals(150_000L, effective[overall]?.limitPaise)
        assertEquals("2026-04", effective[overall]?.yearMonth)
        assertEquals(40_000L, effective[canonicalMerchant]?.limitPaise)
        assertEquals(canonicalMerchant, effective[canonicalMerchant]?.scopeKey)
        assertEquals(50_000L, effective[foodScope]?.limitPaise)
        assertNull(effective[travelScope])

        val recurringOnly = PassbookBudgetCalculator.resolveEffectiveBudgets("", budgets)
        assertEquals(100_000L, recurringOnly[overall]?.limitPaise)
        assertEquals(25_000L, recurringOnly[canonicalMerchant]?.limitPaise)
        assertEquals(canonicalMerchant, recurringOnly[canonicalMerchant]?.scopeKey)
    }

    @Test
    fun passbookBudgetCalculator_parseYearMonthOrNull_trimsWhitespaceAndHandlesBlankOrMalformed() {
        assertEquals(YearMonth.of(2026, 4), PassbookBudgetCalculator.parseYearMonthOrNull("2026-04"))
        assertEquals(YearMonth.of(2025, 12), PassbookBudgetCalculator.parseYearMonthOrNull("  2025-12 \t "))
        listOf(null, "", "   ", "2026-13", "2026/04", "not-a-month").forEach { raw ->
            assertNull(PassbookBudgetCalculator.parseYearMonthOrNull(raw))
        }
    }

    private suspend fun seedLedger(
        repo: OfflinePassbookRepository,
        accounts: List<FinancialAccountRef>,
        transactions: List<FinancialTransaction>,
        nowMillis: Long,
    ) {
        val smsRecords =
            (
                transactions.map { txn ->
                    PassbookSmsRecord(
                        smsId = txn.sourceSmsId,
                        senderAddress = "HDFCBK",
                        body = "Debited Rs.${txn.amountPaise / 100} at ${txn.merchantDisplayName}",
                        timestampEpochMillis = txn.occurredAtEpochMillis,
                    )
                } +
                    accounts.map { acct ->
                        PassbookSmsRecord(
                            smsId = acct.lastSmsId,
                            senderAddress = "HDFCBK",
                            body = "Account summary ${acct.displayName}",
                            timestampEpochMillis = acct.lastSmsTimestampMillis,
                        )
                    }
            ).distinctBy { it.smsId }
        repo.upsertSmsMessages(smsRecords)
        repo.persistDerivedLedgerDelta(
            accounts = accounts,
            transactions = transactions,
            nowMillis = nowMillis,
            pruneHiddenSuppressed = false,
        )
    }

    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(12, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private fun sampleAccount(
        accountId: String,
        last4: String,
        lastSmsTs: Long,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "HDFC",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            displayName = "HDFC ••$last4",
            reportedBalancePaise = 1_000_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = lastSmsTs,
            lastSmsId = "sms_$accountId",
        )

    private fun sampleExpense(
        id: String,
        accountId: String,
        merchant: String,
        amountPaise: Long,
        occurredAt: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            pairedSourceSmsId = null,
            accountId = accountId,
            counterpartyAccountId = null,
            institution = "HDFC",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = if (accountId == "acct_1") "1111" else "2222",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = null,
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            direction = TransactionDirection.DEBIT,
            paymentRail = PaymentRail.UPI,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = occurredAt,
            confidence = 0.95f,
            userOverridden = false,
        )

    private fun waitUntil(
        timeoutMillis: Long = 5_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20L)
        }
        assertTrue("Condition was not satisfied within ${timeoutMillis}ms", predicate())
    }
}
