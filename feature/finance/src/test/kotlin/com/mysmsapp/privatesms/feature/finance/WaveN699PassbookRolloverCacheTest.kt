package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

class WaveN699PassbookRolloverCacheTest {
    private val zone: ZoneId = ZoneId.systemDefault()

    @Test
    fun computeHistoricalMonthlySpend_matchesMultiPassCategoryAggregationWithCustomStartDayAndSplits() {
        val customCategory = PassbookCustomCategory(id = "cat_coffee", label = "Coffee")
        val customKey = PassbookCategoryKey.custom(customCategory.id)
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        val startDay = 15
        val lookbackMonths = listOf(YearMonth.of(2026, 1), YearMonth.of(2026, 2), YearMonth.of(2026, 3))
        val settled = buildEquivalenceTransactions(zone)
        val annotations = buildEquivalenceAnnotations(customKey, travelKey)
        val refunds = mapOf("jan_food" to 15_000L)
        val customCategories = listOf(customCategory)
        val categorizer = testCategorizer(customCategories)

        val expected =
            computeMultiPassHistoricalSpend(
                settledActivity = settled,
                lookbackMonths = lookbackMonths,
                selectedAccountId = "acct_1",
                categorizer = categorizer,
                annotations = annotations,
                refundTotalsByDebitId = refunds,
                customCategories = customCategories,
                financialMonthStartDay = startDay,
            )

        val actual =
            PassbookAnalyticsCalculator.computeHistoricalMonthlySpend(
                settledActivity = settled,
                lookbackMonths = lookbackMonths,
                selectedAccountId = "acct_1",
                categorizer = categorizer,
                annotations = annotations,
                refundTotalsByDebitId = refunds,
                customCategories = customCategories,
                financialMonthStartDay = startDay,
                zoneId = zone,
            )

        assertEquals(expected, actual)
        assertEquals(setOf("2026-01", "2026-02", "2026-03"), actual.keys)
        assertEquals(0L, actual.getValue("2026-02").netSpendPaise)
        assertEquals(45_000L, actual.getValue("2026-01").categoryTotalsByKeyPaise[foodKey])
        assertEquals(50_000L, actual.getValue("2026-03").categoryTotalsByKeyPaise[customKey])
        assertEquals(mapOf("swiggy" to 45_000L), actual.getValue("2026-01").merchantTotalsByKeyPaise)
        assertEquals(emptyMap<String, Long>(), actual.getValue("2026-02").merchantTotalsByKeyPaise)
        assertEquals(mapOf("uber" to 80_000L), actual.getValue("2026-03").merchantTotalsByKeyPaise)
    }

    @Test
    fun computeHistoricalMonthlySpend_skipsOutOfWindowTransactionsBeforeCategorizing() {
        val lookbackMonths = listOf(YearMonth.of(2026, 2), YearMonth.of(2026, 3))
        val settled =
            listOf(
                sampleExpense("too_old", "acct_1", "Swiggy", 10_000L, epochMillis(2025, 11, 10, zone)),
                sampleExpense("feb_ok", "acct_1", "Swiggy", 20_000L, epochMillis(2026, 2, 10, zone)),
                sampleExpense("mar_ok", "acct_1", "Uber", 30_000L, epochMillis(2026, 3, 10, zone)),
                sampleExpense("too_new", "acct_1", "Zomato", 40_000L, epochMillis(2026, 4, 10, zone)),
            )
        val categorizerCalls = AtomicInteger(0)
        val baseCategorizer = testCategorizer(emptyList())

        val result =
            PassbookAnalyticsCalculator.computeHistoricalMonthlySpend(
                settledActivity = settled,
                lookbackMonths = lookbackMonths,
                selectedAccountId = null,
                categorizer = { txn ->
                    categorizerCalls.incrementAndGet()
                    baseCategorizer(txn)
                },
                zoneId = zone,
            )

        assertEquals(2, categorizerCalls.get())
        assertEquals(20_000L, result.getValue("2026-02").netSpendPaise)
        assertEquals(30_000L, result.getValue("2026-03").netSpendPaise)
    }

    @Test
    fun derivedCache_sharesCached12MonthHistoryAcrossBudgetSummaryAndEditorPreview() {
        val state = buildRolloverUiState(activeYearMonth = YearMonth.of(2026, 4), rolloverStartYearMonth = "2026-02")
        val cache = state.derivedCache

        val summary = cache.budgetSummary(state)
        assertEquals(1, cache.historicalBudgetSpendComputeCount.get())
        assertEquals(50_000L, summary.overallProgress?.carriedOverPaise)

        // Editor preview and historicalBudgetSpendByYearMonth must hit the same 12-month cache
        val preview = cache.rolloverHistoryForEditorPreview(state)
        val historicalMap = cache.historicalBudgetSpendByYearMonth(state)
        val repeatedSummary = cache.budgetSummary(state)

        assertEquals(1, cache.historicalBudgetSpendComputeCount.get())
        assertEquals(preview.snapshotsByYearMonth, historicalMap)
        assertEquals(summary, repeatedSummary)
        assertTrue(historicalMap.containsKey("2026-01"))
        assertTrue(historicalMap.containsKey("2026-03"))
    }

    @Test
    fun derivedCache_invalidatesHistoricalSpendWhenCategorizationOrMonthInputsChange() {
        val baseState = buildRolloverUiState(activeYearMonth = YearMonth.of(2026, 4), rolloverStartYearMonth = "2026-02")
        val cache = baseState.derivedCache

        cache.historicalBudgetSpendByYearMonth(baseState)
        assertEquals(1, cache.historicalBudgetSpendComputeCount.get())

        // Unrelated UI state change (search query / tab) must stay a cache hit
        cache.historicalBudgetSpendByYearMonth(baseState.copy(searchQuery = "swiggy"))
        assertEquals(1, cache.historicalBudgetSpendComputeCount.get())

        // Category override change invalidates cache
        val overrideState =
            baseState.copy(
                categoryKeyOverrides = mapOf("txn_mar" to PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)),
            )
        cache.historicalBudgetSpendByYearMonth(overrideState)
        assertEquals(2, cache.historicalBudgetSpendComputeCount.get())

        // Financial month start day change invalidates cache
        val startDayState = overrideState.copy(financialMonthStartDay = 10)
        cache.historicalBudgetSpendByYearMonth(startDayState)
        assertEquals(3, cache.historicalBudgetSpendComputeCount.get())

        // Selected month change invalidates cache
        val otherMonthSummary = baseState.summary.copy(monthLabel = "Mar 2026")
        val otherMonthState = startDayState.copy(summary = otherMonthSummary)
        cache.historicalBudgetSpendByYearMonth(otherMonthState)
        assertEquals(4, cache.historicalBudgetSpendComputeCount.get())

        // Refund links change invalidates cache
        val refundState =
            otherMonthState.copy(
                refundLinks =
                    listOf(
                        RefundLink(
                            debitTransactionId = "txn_feb",
                            refundTransactionId = "ref_1",
                            appliedAmountPaise = 5_000L,
                        ),
                    ),
            )
        cache.historicalBudgetSpendByYearMonth(refundState)
        assertEquals(5, cache.historicalBudgetSpendComputeCount.get())
    }

    @Test
    fun benchmark_12MonthLedgerSinglePassScansAndCategorizesOncePerTransaction() {
        val activeYm = YearMonth.of(2026, 4)
        val lookbackMonths =
            (12L downTo 1L).map { activeYm.minusMonths(it) }
        val settled =
            buildList(12 * 100) {
                for (month in lookbackMonths) {
                    for (idx in 0 until 100) {
                        val day = (idx % 25) + 1
                        add(
                            sampleExpense(
                                id = "txn_${month}_$idx",
                                accountId = "acct_1",
                                merchant = if (idx % 2 == 0) "Swiggy" else "Uber",
                                amountPaise = 1_000L + idx,
                                occurredAt = epochMillis(month.year, month.monthValue, day, zone) + idx,
                            ),
                        )
                    }
                }
            }
        val baseCategorizer = testCategorizer(emptyList())
        val singlePassCalls = AtomicInteger(0)
        val multiPassCalls = AtomicInteger(0)

        val singlePassResult =
            PassbookAnalyticsCalculator.computeHistoricalMonthlySpend(
                settledActivity = settled,
                lookbackMonths = lookbackMonths,
                selectedAccountId = null,
                categorizer = { txn ->
                    singlePassCalls.incrementAndGet()
                    baseCategorizer(txn)
                },
                zoneId = zone,
            )

        val multiPassResult =
            computeMultiPassHistoricalSpend(
                settledActivity = settled,
                lookbackMonths = lookbackMonths,
                selectedAccountId = null,
                categorizer = { txn ->
                    multiPassCalls.incrementAndGet()
                    baseCategorizer(txn)
                },
            )

        assertEquals(multiPassResult, singlePassResult)
        assertEquals(settled.size, singlePassCalls.get())
        assertEquals(settled.size, multiPassCalls.get())
    }

    @Suppress("LongParameterList")
    private fun computeMultiPassHistoricalSpend(
        settledActivity: List<FinancialTransaction>,
        lookbackMonths: List<YearMonth>,
        selectedAccountId: String?,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        customCategories: List<PassbookCustomCategory> = emptyList(),
        financialMonthStartDay: Int = 1,
    ): Map<String, PassbookMonthlySpendSnapshot> =
        lookbackMonths.associate { ym ->
            val bounds = SmsDateFormatter.financialCycleEpochBounds(ym, financialMonthStartDay, zone)
            val agg =
                PassbookAnalyticsCalculator.computeCategoryAggregation(
                    settledActivity = settledActivity,
                    periodBounds = bounds,
                    selectedAccountId = selectedAccountId,
                    categorizer = categorizer,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                    customCategories = customCategories,
                )
            val merchantAgg =
                PassbookAnalyticsCalculator.computeMerchantSpendAggregation(
                    settledActivity = settledActivity,
                    periodBounds = bounds,
                    selectedAccountId = selectedAccountId,
                    annotations = annotations,
                    refundTotalsByDebitId = refundTotalsByDebitId,
                )
            ym.toString() to
                PassbookMonthlySpendSnapshot(
                    netSpendPaise = agg.totalSpendPaise,
                    categoryTotalsByKeyPaise = agg.totalsByKey,
                    merchantTotalsByKeyPaise = merchantAgg.totalsByKeyPaise,
                )
        }

    private fun buildRolloverUiState(
        activeYearMonth: YearMonth,
        rolloverStartYearMonth: String,
    ): PassbookUiState {
        val txns =
            listOf(
                sampleExpense("txn_jan", "acct_1", "Swiggy", 40_000L, epochMillis(2026, 1, 15, zone)),
                sampleExpense("txn_feb", "acct_1", "Swiggy", 70_000L, epochMillis(2026, 2, 15, zone)),
                sampleExpense("txn_mar", "acct_1", "Uber", 80_000L, epochMillis(2026, 3, 15, zone)),
                sampleExpense("txn_apr", "acct_1", "Swiggy", 30_000L, epochMillis(2026, 4, 10, zone)),
            )
        val monthLabel =
            PassbookDateFormatters.formatMonthYear(
                SmsDateFormatter.financialCycleEpochBounds(activeYearMonth, 1, zone).first,
            )
        val summary =
            MonthlyPassbookSummary(
                monthLabel = monthLabel,
                netSpendPaise = 0L,
                settledExpenseCount = txns.size,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                expiredOptOutMandatePaise = 0L,
                supersededNoticeCount = 0,
                expiredNoticeCount = 0,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = txns,
                allTransactions = txns,
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        val budgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = rolloverStartYearMonth,
                ),
            )
        return PassbookUiState(
            messages = emptyList(),
            summary = summary,
            periodScope = PassbookPeriodScope.Month,
            budgetConfigs = budgets,
            derivedCache = PassbookDerivedCache(),
        )
    }
}

private fun epochMillis(
    year: Int,
    month: Int,
    day: Int,
    zone: ZoneId,
): Long =
    LocalDate
        .of(year, month, day)
        .atStartOfDay(zone)
        .toInstant()
        .toEpochMilli()

private fun testCategorizer(customCategories: List<PassbookCustomCategory>): (FinancialTransaction) -> PassbookResolvedCategory {
    val customById = customCategories.associateBy { it.id }
    val validCustomIds = customById.keys
    return { txn ->
        val resolvedKey =
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                categoryOverrideKey = null,
                merchantRules = emptyMap(),
                validCustomCategoryIds = validCustomIds,
            )
        resolvePassbookCategory(resolvedKey, customById)
    }
}

private fun buildEquivalenceTransactions(zone: ZoneId): List<FinancialTransaction> =
    listOf(
        sampleExpense("out_before", "acct_1", "Swiggy", 90_000L, epochMillis(2026, 1, 10, zone)),
        sampleExpense("jan_food", "acct_1", "Swiggy", 60_000L, epochMillis(2026, 1, 20, zone)),
        sampleExpense("jan_usd", "acct_1", "Swiggy", 50_000L, epochMillis(2026, 1, 21, zone))
            .copy(currencyCode = "USD"),
        sampleExpense("jan_other_acct", "acct_2", "Uber", 40_000L, epochMillis(2026, 1, 22, zone)),
        sampleExpense("mar_split", "acct_1", "Uber", 100_000L, epochMillis(2026, 3, 25, zone)),
        sampleExpense("mar_excluded", "acct_1", "Zomato", 30_000L, epochMillis(2026, 3, 26, zone)),
        sampleExpense("out_after", "acct_1", "Swiggy", 70_000L, epochMillis(2026, 4, 20, zone)),
    )

private fun buildEquivalenceAnnotations(
    customKey: PassbookCategoryKey,
    travelKey: PassbookCategoryKey,
): Map<String, TransactionAnnotation> =
    mapOf(
        "mar_split" to
            TransactionAnnotation(
                transactionId = "mar_split",
                personalSharePaise = 80_000L,
                categorySplits =
                    listOf(
                        TransactionCategorySplit(categoryKey = customKey, amountPaise = 50_000L),
                        TransactionCategorySplit(categoryKey = travelKey, amountPaise = 30_000L),
                    ),
            ),
        "mar_excluded" to TransactionAnnotation(transactionId = "mar_excluded", excludedFromSpend = true),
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
        currencyCode = FinancialTransaction.DEFAULT_CURRENCY_CODE,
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
