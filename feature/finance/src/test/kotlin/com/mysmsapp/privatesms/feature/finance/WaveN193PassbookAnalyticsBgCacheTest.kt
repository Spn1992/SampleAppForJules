package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class WaveN193PassbookAnalyticsBgCacheTest {
    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 10,
    ): Long = Instant.parse("%04d-%02d-%02dT%02d:00:00Z".format(year, month, day, hour)).toEpochMilli()

    private fun makeDebit(
        id: String,
        merchant: String,
        amountPaise: Long,
        epochMillis: Long,
        accountId: String = "acct-hdfc",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = if (accountId == "acct-hdfc") "HDFC Bank" else "ICICI Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = if (accountId == "acct-hdfc") "1234" else "5678",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = epochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )

    private fun makeCredit(
        id: String,
        merchant: String,
        amountPaise: Long,
        epochMillis: Long,
        accountId: String = "acct-hdfc",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = epochMillis,
            paymentRail = PaymentRail.NEFT,
            direction = TransactionDirection.CREDIT,
        )

    private fun buildSampleState(): PassbookUiState {
        val settled =
            listOf(
                makeDebit("n-1", "Netflix", 64_900L, utcEpoch(2026, 2, 10)).copy(matchedMandateId = "mandate-n-1"),
                makeDebit("n-2", "Netflix", 64_900L, utcEpoch(2026, 3, 10)).copy(matchedMandateId = "mandate-n-2"),
                makeDebit("s-1", "Swiggy", 50_000L, utcEpoch(2026, 3, 12)),
                makeDebit("u-1", "Uber", 120_000L, utcEpoch(2026, 3, 15), accountId = "acct-icici"),
                makeCredit("c-1", "Acme Corp", 500_000L, utcEpoch(2026, 3, 1)),
            )
        val summary =
            MonthlyPassbookSummary(
                monthLabel = SmsDateFormatter.formatMonthYear(utcEpoch(2026, 3, 10)),
                netSpendPaise = 234_900L,
                settledExpenseCount = 3,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = settled,
                allTransactions = settled,
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        return PassbookUiState(
            messages =
                listOf(
                    PassbookSmsRecord("sms-c-1", "HDFCBK", "Rs 5000 salary credited from Acme Corp", utcEpoch(2026, 3, 1)),
                ),
            summary = summary,
            referenceTimeMillis = utcEpoch(2026, 3, 20),
        )
    }

    @Test
    fun `fused category aggregation scans settledActivity once across totals and breakdown`() {
        val state = buildSampleState()
        val totalsBuiltIn = state.categoryTotalsPaise
        val totalsByKey = state.categoryTotalsByKeyPaise
        val breakdown = state.categorySpendBreakdown

        assertEquals(1, state.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(totalsByKey.values.sum(), breakdown.sumOf { it.amountPaise })
        assertEquals(totalsBuiltIn.values.sum(), breakdown.sumOf { it.amountPaise })

        val categorizer: (FinancialTransaction) -> PassbookResolvedCategory = { txn ->
            state.derivedCache.categorizeResolved(
                summary = state.summary,
                categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
                manualCategories = state.manualCashCategories,
                merchantCategoryRules = state.merchantCategoryRules,
                customCategories = state.customCategories,
                txn = txn,
            )
        }
        val priorMonth = YearMonth.of(2026, 2)
        val priorCategoryTotals =
            PassbookAnalyticsCalculator
                .computeHistoricalMonthlySpend(
                    settledActivity = state.summary.settledActivity,
                    lookbackMonths = listOf(priorMonth),
                    selectedAccountId = state.selectedAccountId,
                    categorizer = categorizer,
                    zoneId = ZoneId.of("Asia/Kolkata"),
                    includeZeroSpendMonths = true,
                )[priorMonth.toString()]
                ?.categoryTotalsByKeyPaise
                ?: emptyMap()
        val expectedBreakdown =
            PassbookAnalyticsCalculator
                .computeCategoryAggregation(
                    settledActivity = state.summary.settledActivity,
                    periodBounds = state.activePeriodBounds,
                    selectedAccountId = state.selectedAccountId,
                    categorizer = categorizer,
                    priorCategoryTotalsByKeyPaise = priorCategoryTotals,
                ).breakdown
        assertEquals(expectedBreakdown, breakdown)

        val subscriptions = breakdown.first { it.category == PassbookExpenseCategory.SUBSCRIPTIONS }
        assertEquals(64_900L, subscriptions.priorPeriodAmountPaise)
        assertEquals(0L, subscriptions.momDeltaPaise)
        assertEquals(0, subscriptions.momDeltaPercent)
    }

    @Test
    fun `recurring commitment override edits recompute only recurringBillsSummary`() {
        val initial = buildSampleState()
        val initialCategory = initial.categorySpendBreakdown
        val initialMerchants = initial.topMerchantSpends
        val initialTrend = initial.spendTrendComparison
        val initialCashflow = initial.cashflowTrendSummary
        val initialRecurring = initial.recurringBillsSummary

        assertEquals(1, initial.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(1, initial.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(1, initial.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(1, initial.derivedCache.cashflowTrendSummaryComputeCount.get())
        assertEquals(1, initial.derivedCache.recurringBillsSummaryComputeCount.get())
        assertEquals(1, initialRecurring.activeCount)

        val cancelledOverride =
            PassbookRecurringCommitmentOverride(
                merchantKey = "netflix",
                lifecycleState = PassbookCommitmentLifecycleState.CANCELLED,
                remainingInstallments = 2,
            )
        val afterOverride = initial.copy(recurringCommitmentOverrides = mapOf("netflix" to cancelledOverride))

        assertSame(initialCategory, afterOverride.categorySpendBreakdown)
        assertSame(initialMerchants, afterOverride.topMerchantSpends)
        assertSame(initialTrend, afterOverride.spendTrendComparison)
        assertSame(initialCashflow, afterOverride.cashflowTrendSummary)
        assertEquals(0, afterOverride.recurringBillsSummary.activeCount)
        assertEquals(1, afterOverride.recurringBillsSummary.cancelledCount)

        assertEquals(1, afterOverride.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(1, afterOverride.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(1, afterOverride.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(1, afterOverride.derivedCache.cashflowTrendSummaryComputeCount.get())
        assertEquals(2, afterOverride.derivedCache.recurringBillsSummaryComputeCount.get())
    }

    @Test
    fun `category and message edits invalidate only dependent analytics slices`() {
        val initial = buildSampleState()
        initial.categorySpendBreakdown
        initial.topMerchantSpends
        initial.spendTrendComparison
        initial.cashflowTrendSummary
        initial.recurringBillsSummary

        val withCategoryOverride = initial.copy(categoryOverrides = mapOf("s-1" to PassbookExpenseCategory.SHOPPING))
        withCategoryOverride.categorySpendBreakdown
        withCategoryOverride.topMerchantSpends
        withCategoryOverride.spendTrendComparison
        withCategoryOverride.cashflowTrendSummary
        withCategoryOverride.recurringBillsSummary

        assertEquals(2, withCategoryOverride.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(2, withCategoryOverride.derivedCache.recurringBillsSummaryComputeCount.get())
        assertEquals(1, withCategoryOverride.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(1, withCategoryOverride.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(1, withCategoryOverride.derivedCache.cashflowTrendSummaryComputeCount.get())

        val withRefundSms =
            withCategoryOverride.copy(
                messages =
                    listOf(
                        PassbookSmsRecord("sms-c-1", "HDFCBK", "Rs 5000 refund credited from Acme Corp", utcEpoch(2026, 3, 1)),
                    ),
            )
        withRefundSms.categorySpendBreakdown
        withRefundSms.topMerchantSpends
        withRefundSms.spendTrendComparison
        withRefundSms.cashflowTrendSummary
        withRefundSms.recurringBillsSummary

        assertEquals(2, withRefundSms.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(2, withRefundSms.derivedCache.recurringBillsSummaryComputeCount.get())
        assertEquals(1, withRefundSms.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(1, withRefundSms.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(2, withRefundSms.derivedCache.cashflowTrendSummaryComputeCount.get())
    }

    @Test
    fun `updateRecurringCommitmentOverride emits single uiState update and recomputes only recurring slice`() =
        runTest(mainDispatcher) {
            val bgDispatcher = StandardTestDispatcher(testScheduler)
            val store = InMemoryPassbookRecurringCommitmentStore()
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = utcEpoch(2026, 3, 20),
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                    recurringCommitmentStore = store,
                )
            vm.ingestMessages(
                listOf(
                    PassbookSmsRecord("sms-1", "AD-HDFCBK", "Rs 649.00 debited for NETFLIX on A/C *1234", utcEpoch(2026, 2, 10)),
                    PassbookSmsRecord("sms-2", "AD-HDFCBK", "Rs 649.00 debited for NETFLIX on A/C *1234", utcEpoch(2026, 3, 10)),
                    PassbookSmsRecord("sms-3", "AD-HDFCBK", "Rs 500.00 debited for SWIGGY on A/C *1234", utcEpoch(2026, 3, 12)),
                ),
                referenceTimeMillis = utcEpoch(2026, 3, 20),
            )
            vm.selectTab(PassbookTab.BUDGETS_AND_BILLS)
            advanceUntilIdle()

            val cache = vm.uiState.value.derivedCache
            val catBefore = cache.categoryTotalsComputeCount.get()
            val merchBefore = cache.topMerchantSpendsComputeCount.get()
            val trendBefore = cache.spendTrendComparisonComputeCount.get()
            val cashBefore = cache.cashflowTrendSummaryComputeCount.get()
            val recBefore = cache.recurringBillsSummaryComputeCount.get()

            val overrideEmissions = mutableListOf<Map<String, PassbookRecurringCommitmentOverride>>()
            val collectJob =
                backgroundScope.launch {
                    vm.uiState.collect { state ->
                        if (overrideEmissions.lastOrNull() != state.recurringCommitmentOverrides) {
                            overrideEmissions.add(state.recurringCommitmentOverrides)
                        }
                    }
                }
            advanceUntilIdle()
            val emissionsBeforeSave = overrideEmissions.size

            vm.updateRecurringCommitmentOverride("netflix", PassbookCommitmentLifecycleState.PAUSED, 6)
            advanceUntilIdle()
            collectJob.cancel()

            assertEquals(emissionsBeforeSave + 1, overrideEmissions.size)
            val saved = vm.uiState.value.recurringCommitmentOverrides["netflix"]
            assertEquals(PassbookCommitmentLifecycleState.PAUSED, saved?.lifecycleState)
            assertEquals(6, saved?.remainingInstallments)

            assertEquals(catBefore, cache.categoryTotalsComputeCount.get())
            assertEquals(merchBefore, cache.topMerchantSpendsComputeCount.get())
            assertEquals(trendBefore, cache.spendTrendComparisonComputeCount.get())
            assertEquals(cashBefore, cache.cashflowTrendSummaryComputeCount.get())
            assertEquals(recBefore + 1, cache.recurringBillsSummaryComputeCount.get())
        }

    @Test
    fun `rapid filter updates cancel superseded analytics work and publish only latest snapshot`() =
        runTest(mainDispatcher) {
            val bgDispatcher = StandardTestDispatcher(testScheduler)
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = utcEpoch(2026, 3, 20),
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                )
            vm.ingestMessages(
                listOf(
                    PassbookSmsRecord("sms-1", "AD-HDFCBK", "Rs 500.00 debited for SWIGGY on HDFC Bank A/C *1234", utcEpoch(2026, 2, 12)),
                    PassbookSmsRecord("sms-2", "AD-HDFCBK", "Rs 800.00 debited for SWIGGY on HDFC Bank A/C *1234", utcEpoch(2026, 3, 12)),
                    PassbookSmsRecord("sms-3", "AD-ICICIB", "Rs 1200.00 debited for UBER on ICICI Bank A/C *5678", utcEpoch(2026, 3, 15)),
                ),
                referenceTimeMillis = utcEpoch(2026, 3, 20),
            )
            advanceUntilIdle()

            val hdfcId =
                vm.uiState.value.summary.accounts
                    .first { it.last4 == "1234" }
                    .accountId
            val iciciId =
                vm.uiState.value.summary.accounts
                    .first { it.last4 == "5678" }
                    .accountId
            val cache = vm.uiState.value.derivedCache
            val topMerchantsBefore = cache.topMerchantSpendsComputeCount.get()

            // Rapidly toggle filters before advancing background dispatcher
            vm.toggleAccountFilter(hdfcId)
            vm.setPeriodScope(PassbookPeriodScope.Year(2026))
            vm.toggleAccountFilter(iciciId)
            vm.setPeriodScope(PassbookPeriodScope.Month)

            // Superseded intermediate states should not have run yet
            assertEquals(topMerchantsBefore, cache.topMerchantSpendsComputeCount.get())

            advanceUntilIdle()

            // Only the final filter state was computed on bgDispatcher
            assertEquals(topMerchantsBefore + 1, cache.topMerchantSpendsComputeCount.get())
            val finalState = vm.uiState.value
            val snapshot = finalState.precomputedAnalytics
            assertNotNull(snapshot)
            assertEquals(iciciId, finalState.selectedAccountId)
            assertEquals(PassbookPeriodScope.Month, finalState.periodScope)
            assertEquals(finalState.topMerchantSpends, snapshot!!.topMerchantSpends)
            assertEquals(finalState.categorySpendBreakdown, snapshot.categorySpendBreakdown)
            assertEquals(finalState.spendTrendComparison, snapshot.spendTrendComparison)
            assertEquals(finalState.cashflowTrendSummary, snapshot.cashflowTrendSummary)
            assertEquals(null, snapshot.recurringBillsSummary)
            // Reading the 4 Overview getters after background precompute triggers zero recomputations
            assertEquals(topMerchantsBefore + 1, cache.topMerchantSpendsComputeCount.get())

            // Switching to Budgets & Bills precomputes recurringBillsSummary without recomputing Overview slices
            vm.selectTab(PassbookTab.BUDGETS_AND_BILLS)
            advanceUntilIdle()
            val budgetsState = vm.uiState.value
            assertEquals(budgetsState.recurringBillsSummary, budgetsState.precomputedAnalytics?.recurringBillsSummary)
            assertEquals(topMerchantsBefore + 1, cache.topMerchantSpendsComputeCount.get())
        }

    @Test
    fun `inferCadenceFromSortedEpochs matches legacy sorted LocalDate implementation across edge cases`() {
        val samples =
            listOf(
                emptyList(),
                listOf(utcEpoch(2026, 3, 10)),
                listOf(utcEpoch(2026, 3, 10, 9), utcEpoch(2026, 3, 10, 18)),
                listOf(utcEpoch(2026, 3, 10), utcEpoch(2026, 1, 10), utcEpoch(2026, 2, 10)),
                listOf(utcEpoch(2026, 1, 15), utcEpoch(2026, 4, 15), utcEpoch(2026, 7, 15)),
                listOf(utcEpoch(2024, 5, 1), utcEpoch(2025, 5, 1), utcEpoch(2026, 5, 1)),
                listOf(utcEpoch(2026, 1, 1), utcEpoch(2026, 1, 5), utcEpoch(2026, 1, 9)),
            )
        samples.forEach { epochs ->
            val actual = PassbookRecurringCommitmentsEngine.inferCadenceFromSortedEpochs(epochs.sorted())
            val legacy = legacyInferCadence(epochs)
            assertEquals("Mismatch for epochs=$epochs", legacy, actual)
        }
    }

    @Test
    fun `benchmark large synthetic ledger confirms lower CPU time and zero unrelated recomputes`() {
        val state = buildSyntheticBenchmarkState(txnCount = 3_000)
        readAllAnalytics(state)

        val beforeStart = System.nanoTime()
        repeat(5) { step ->
            val fresh = state.copy(recurringCommitmentOverrides = netflixOverride(step), derivedCache = PassbookDerivedCache())
            readAllAnalytics(fresh)
        }
        val beforeMs = (System.nanoTime() - beforeStart) / 1_000_000.0

        var current = state
        val afterStart = System.nanoTime()
        repeat(5) { step ->
            current = current.copy(recurringCommitmentOverrides = netflixOverride(step))
            readAllAnalytics(current)
        }
        val afterMs = (System.nanoTime() - afterStart) / 1_000_000.0
        println("WaveN193 3000-txn 5-edit benchmark: monolithic=%.2f ms, split=%.2f ms".format(beforeMs, afterMs))

        assertEquals(1, current.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(1, current.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(1, current.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(1, current.derivedCache.cashflowTrendSummaryComputeCount.get())
        assertEquals(6, current.derivedCache.recurringBillsSummaryComputeCount.get())
        assertTrue("Expected split-cache recurring edits to be faster than monolithic recomputes", afterMs < beforeMs)
    }

    private fun netflixOverride(step: Int): Map<String, PassbookRecurringCommitmentOverride> =
        mapOf(
            "netflix" to
                PassbookRecurringCommitmentOverride(
                    merchantKey = "netflix",
                    lifecycleState =
                        if (step % 2 == 0) {
                            PassbookCommitmentLifecycleState.PAUSED
                        } else {
                            PassbookCommitmentLifecycleState.ACTIVE
                        },
                ),
        )

    private fun readAllAnalytics(state: PassbookUiState) {
        state.categoryTotalsByKeyPaise
        state.categorySpendBreakdown
        state.topMerchantSpends
        state.spendTrendComparison
        state.cashflowTrendSummary
        state.recurringBillsSummary
    }

    private fun buildSyntheticBenchmarkState(txnCount: Int): PassbookUiState {
        val merchants = listOf("Netflix", "Spotify", "Swiggy", "Zomato", "Uber", "Amazon", "BigBasket", "Airtel")
        val txns =
            List(txnCount) { idx ->
                val month = (idx % 12) + 1
                val day = ((idx / 12) % 28) + 1
                val merchant = merchants[idx % merchants.size]
                val epoch = utcEpoch(2026, month, day)
                if (idx % 15 == 0) {
                    makeCredit("bench-$idx", "Salary Corp", 150_000L, epoch)
                } else {
                    val debit =
                        makeDebit(
                            id = "bench-$idx",
                            merchant = merchant,
                            amountPaise = ((idx % 20) + 1) * 5_000L,
                            epochMillis = epoch,
                            accountId = if (idx % 2 == 0) "acct-hdfc" else "acct-icici",
                        )
                    if (merchant == "Netflix" || merchant == "Spotify") {
                        debit.copy(matchedMandateId = "mandate-bench-$idx")
                    } else {
                        debit
                    }
                }
            }
        val summary =
            MonthlyPassbookSummary(
                monthLabel = SmsDateFormatter.formatMonthYear(utcEpoch(2026, 12, 10)),
                netSpendPaise = 1_000_000L,
                settledExpenseCount = txnCount,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = txns,
                allTransactions = txns,
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        return PassbookUiState(
            messages = emptyList(),
            summary = summary,
            referenceTimeMillis = utcEpoch(2026, 12, 20),
        )
    }

    private fun legacyInferCadence(debitEpochMillis: List<Long>): PassbookRecurringCadence {
        if (debitEpochMillis.size < 2) return PassbookRecurringCadence.IRREGULAR
        val distinctDates =
            debitEpochMillis
                .sorted()
                .map { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                .distinct()
        if (distinctDates.size < 2) return PassbookRecurringCadence.IRREGULAR
        val intervals =
            distinctDates
                .zipWithNext { prev, next -> ChronoUnit.DAYS.between(prev, next) }
                .filter { it > 0L }
                .sorted()
        if (intervals.isEmpty()) return PassbookRecurringCadence.IRREGULAR
        val mid = intervals.size / 2
        val median = if (intervals.size % 2 == 1) intervals[mid] else (intervals[mid - 1] + intervals[mid]) / 2L
        return when (median) {
            in 25L..35L -> PassbookRecurringCadence.MONTHLY
            in 80L..105L -> PassbookRecurringCadence.QUARTERLY
            in 345L..385L -> PassbookRecurringCadence.ANNUAL
            else -> PassbookRecurringCadence.IRREGULAR
        }
    }
}
