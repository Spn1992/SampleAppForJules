package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Locale

@Suppress("TooManyFunctions", "LargeClass")
class WaveN1048PassbookRuleOverlayAndBudgetCacheTest {
    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 10,
    ): Long = Instant.parse("%04d-%02d-%02dT%02d:00:00Z".format(Locale.ROOT, year, month, day, hour)).toEpochMilli()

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
            merchantRaw = merchant.uppercase(Locale.ROOT),
            merchantNormalized = merchant.lowercase(Locale.ROOT),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = epochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )

    private fun buildRuleRichSummary(): MonthlyPassbookSummary {
        val settled =
            listOf(
                makeDebit("t-1", "Swiggy Instamart 42", 40_000L, utcEpoch(2026, 3, 5), accountId = "acct-hdfc"),
                makeDebit("t-2", "Uber Trip 99", 30_000L, utcEpoch(2026, 3, 10), accountId = "acct-icici"),
                makeDebit("t-3", "Corp Reimbursable 7", 90_000L, utcEpoch(2026, 3, 12), accountId = "acct-hdfc"),
                makeDebit("t-4", "Zomato Gold", 25_000L, utcEpoch(2026, 3, 14), accountId = "acct-hdfc"),
                makeDebit("t-old", "Swiggy Instamart 10", 50_000L, utcEpoch(2026, 2, 10), accountId = "acct-hdfc"),
            )
        val mandates =
            listOf(
                makeDebit("m-1", "Uber Autopay", 150_000L, utcEpoch(2026, 3, 11), accountId = "acct-hdfc")
                    .copy(state = FinancialTransactionState.MANDATE_REGISTRATION),
            )
        return MonthlyPassbookSummary(
            monthLabel = SmsDateFormatter.formatMonthYear(utcEpoch(2026, 3, 10)),
            netSpendPaise = 185_000L,
            settledExpenseCount = 4,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 150_000L,
            accounts = emptyList(),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = mandates,
            settledActivity = settled,
            allTransactions = settled + mandates,
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )
    }

    private fun buildRuleRichState(selectedTab: PassbookTab = PassbookTab.OVERVIEW): PassbookUiState =
        PassbookUiState(
            messages = emptyList(),
            summary = buildRuleRichSummary(),
            selectedTab = selectedTab,
            referenceTimeMillis = utcEpoch(2026, 3, 20),
            merchantCategoryRules =
                mapOf(
                    "zomato gold" to PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                ),
            merchantPatternRules =
                listOf(
                    PassbookMerchantPatternRule(
                        pattern = "swiggy",
                        categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                        renameMerchantTo = "Swiggy Groceries",
                        tagsToAdd = listOf("groceries", "delivery"),
                    ),
                    PassbookMerchantPatternRule(
                        pattern = "reimbursable",
                        categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.OTHER),
                        tagsToAdd = listOf("work"),
                        excludeFromSpend = true,
                    ),
                ),
            exactMerchantRuleActions =
                mapOf(
                    "zomato gold" to
                        PassbookMerchantRuleActions(
                            categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                            renameMerchantTo = "Zomato Dining",
                            tagsToAdd = listOf("dining"),
                        ),
                ),
            budgetConfigs =
                listOf(
                    PassbookBudgetConfig(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = "2026-03",
                        limitPaise = 200_000L,
                    ),
                    PassbookBudgetConfig(
                        scopeKey = "${PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX}swiggy groceries",
                        yearMonth = "2026-03",
                        limitPaise = 60_000L,
                    ),
                ),
        )

    @Test
    fun `overview precompute followed by budgetSummary availableTags and periodTotals compiles rules and scans overlays once`() {
        val state = buildRuleRichState(selectedTab = PassbookTab.OVERVIEW)

        val snapshot = state.derivedCache.precomputeAnalytics(state)
        val budget = state.budgetSummary
        val tags = state.availableTags
        val periodTotals = state.derivedCache.periodTotals(state)

        // Regression guardrail: at most 1 compiled rule index build and 1 settled-ledger overlay pass.
        assertEquals(1, state.derivedCache.compiledRuleIndexComputeCount.get())
        assertEquals(1, state.derivedCache.settledLedgerRuleOverlayComputeCount.get())

        // Verify snapshot precomputed budgetSummary matches cached synchronous fallback.
        assertNotNull(snapshot.budgetSummary)
        assertSame(snapshot.budgetSummary, budget)

        // Verify rule semantics are preserved:
        // - "Corp Reimbursable 7" (90_000) is excluded by spend-exclusion rule -> net spend = 40_000 + 30_000 + 25_000 = 95_000
        assertEquals(95_000L, periodTotals.netSpendPaise)
        assertEquals(95_000L, budget.overallProgress?.spentPaise)
        // - Renamed merchant "Swiggy Groceries" and "Zomato Dining" appear in top merchants & merchant budget progress
        val topMerchantNames =
            snapshot.topMerchantSpends
                .orEmpty()
                .map { it.merchantDisplayName }
                .toSet()
        assertTrue("Expected renamed Swiggy Groceries in top merchants: $topMerchantNames", "Swiggy Groceries" in topMerchantNames)
        assertTrue("Expected renamed Zomato Dining in top merchants: $topMerchantNames", "Zomato Dining" in topMerchantNames)
        // - Auto-tags appear in both tagSpendBreakdown and availableTags
        val breakdownTags =
            snapshot.tagSpendBreakdown
                .orEmpty()
                .map { it.tagLabel.lowercase(Locale.ROOT) }
                .toSet()
        assertTrue("groceries" in breakdownTags)
        assertTrue("dining" in breakdownTags)
        val availableTagKeys = tags.map { it.lowercase(Locale.ROOT) }.toSet()
        assertTrue("groceries" in availableTagKeys)
        assertTrue("dining" in availableTagKeys)
        assertTrue("work" in availableTagKeys)
    }

    @Test
    fun `no overlay or rename rules preserves fast path with zero overlay passes`() {
        val base = buildRuleRichState(selectedTab = PassbookTab.OVERVIEW)
        val state =
            base.copy(
                merchantPatternRules = emptyList(),
                exactMerchantRuleActions = emptyMap(),
                derivedCache = PassbookDerivedCache(),
            )

        val snapshot = state.derivedCache.precomputeAnalytics(state)

        assertNotNull(snapshot.budgetSummary)
        assertEquals(0, state.derivedCache.settledLedgerRuleOverlayComputeCount.get())
    }

    @Test
    fun `filterList runs cheap filters before overlay resolution and skips overlays when unused`() {
        val base = buildRuleRichState(selectedTab = PassbookTab.ACTIVITY)

        // 1. No tag, no category, empty query -> overlay resolution skipped completely (0 overlay resolves, 0 rule compiles).
        val cheapOnlyState =
            base.copy(
                selectedAccountId = "acct-hdfc",
                selectedTag = null,
                selectedCategoryKey = null,
                searchQuery = "",
                derivedCache = PassbookDerivedCache(),
            )
        val cheapSettled = cheapOnlyState.filteredSettledActivity
        val cheapMandates = cheapOnlyState.filteredMandateCaps
        assertEquals(listOf("t-1", "t-3", "t-4"), cheapSettled.map { it.id })
        assertEquals(listOf("m-1"), cheapMandates.map { it.id })
        assertEquals(0, cheapOnlyState.derivedCache.filterOverlayResolveCount.get())
        assertEquals(0, cheapOnlyState.derivedCache.compiledRuleIndexComputeCount.get())

        // 2. All transactions rejected by cheap account filter -> 0 overlay resolves even with selectedTag active.
        val rejectedAccountState =
            base.copy(
                selectedAccountId = "acct-nonexistent",
                selectedTag = "groceries",
                derivedCache = PassbookDerivedCache(),
            )
        assertTrue(rejectedAccountState.filteredSettledActivity.isEmpty())
        assertTrue(rejectedAccountState.filteredMandateCaps.isEmpty())
        assertEquals(0, rejectedAccountState.derivedCache.filterOverlayResolveCount.get())

        // 3. Only transactions passing cheap filters (March + acct-hdfc = 3 settled + 1 mandate = 4) trigger overlay resolution,
        // and the compiled rule index is reused across both settledActivity and mandateRegistrations (1 compile total).
        val tagFilteredState =
            base.copy(
                selectedAccountId = "acct-hdfc",
                selectedTag = "groceries",
                derivedCache = PassbookDerivedCache(),
            )
        val tagSettled = tagFilteredState.filteredSettledActivity
        assertEquals(listOf("t-1"), tagSettled.map { it.id })
        assertEquals(4, tagFilteredState.derivedCache.filterOverlayResolveCount.get())
        assertEquals(1, tagFilteredState.derivedCache.compiledRuleIndexComputeCount.get())

        // 4. Search query matches renamed merchant display name and auto-added tag via overlay.
        val renamedSearchState =
            base.copy(
                searchQuery = "Zomato Dining",
                derivedCache = PassbookDerivedCache(),
            )
        assertEquals(listOf("t-4"), renamedSearchState.filteredSettledActivity.map { it.id })
        assertEquals(1, renamedSearchState.derivedCache.compiledRuleIndexComputeCount.get())
    }

    @Test
    fun `precomputeAnalytics populates budgetSummary on overview and budgets tabs and invalidates on budget or rule changes`() {
        val overviewState = buildRuleRichState(selectedTab = PassbookTab.OVERVIEW)
        val overviewSnapshot = overviewState.derivedCache.precomputeAnalytics(overviewState)
        assertNotNull(overviewSnapshot.budgetSummary)
        assertEquals(95_000L, overviewSnapshot.budgetSummary?.overallProgress?.spentPaise)

        // Switching to ACTIVITY retains the valid cached budgetSummary without recomputing.
        val activityState = overviewState.copy(selectedTab = PassbookTab.ACTIVITY)
        val activitySnapshot = activityState.derivedCache.precomputeAnalytics(activityState)
        assertSame(overviewSnapshot.budgetSummary, activitySnapshot.budgetSummary)
        assertEquals(1, activityState.derivedCache.budgetSummaryComputeCount.get())

        // Fresh cache on BUDGETS_AND_BILLS precomputes budgetSummary directly.
        val budgetsTabState = buildRuleRichState(selectedTab = PassbookTab.BUDGETS_AND_BILLS)
        val budgetsSnapshot = budgetsTabState.derivedCache.precomputeAnalytics(budgetsTabState)
        assertNotNull(budgetsSnapshot.budgetSummary)
        assertEquals(95_000L, budgetsSnapshot.budgetSummary?.overallProgress?.spentPaise)
        assertEquals(1, budgetsTabState.derivedCache.budgetSummaryComputeCount.get())

        // Changing budgetConfigs invalidates PassbookAnalyticsInputKey and recomputes budgetSummary.
        val updatedBudgetsState =
            budgetsTabState.copy(
                budgetConfigs =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                            yearMonth = "2026-03",
                            limitPaise = 500_000L,
                        ),
                    ),
            )
        assertNotEquals(budgetsTabState.toAnalyticsInputKey(), updatedBudgetsState.toAnalyticsInputKey())
        val updatedBudgetsSnapshot = updatedBudgetsState.derivedCache.precomputeAnalytics(updatedBudgetsState)
        assertEquals(500_000L, updatedBudgetsSnapshot.budgetSummary?.overallProgress?.limitPaise)
        assertEquals(2, updatedBudgetsState.derivedCache.budgetSummaryComputeCount.get())

        // Changing exactMerchantRuleActions invalidates PassbookAnalyticsInputKey and recomputes fresh results.
        val updatedExactActionsState =
            updatedBudgetsState.copy(
                exactMerchantRuleActions =
                    mapOf(
                        "zomato gold" to
                            PassbookMerchantRuleActions(
                                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                                renameMerchantTo = "Zomato Dining",
                                excludeFromSpend = true,
                            ),
                    ),
            )
        assertNotEquals(updatedBudgetsState.toAnalyticsInputKey(), updatedExactActionsState.toAnalyticsInputKey())
        val afterExactExclusionSnapshot = updatedExactActionsState.derivedCache.precomputeAnalytics(updatedExactActionsState)
        assertEquals(70_000L, afterExactExclusionSnapshot.budgetSummary?.overallProgress?.spentPaise)

        assertAuxiliaryBudgetInputKeyInvalidations(budgetsTabState)

        // Finance lock returns empty snapshot with null budgetSummary.
        val lockedState = overviewState.copy(isFinanceLocked = true)
        assertNull(lockedState.derivedCache.precomputeAnalytics(lockedState).budgetSummary)
    }

    private fun assertAuxiliaryBudgetInputKeyInvalidations(budgetsTabState: PassbookUiState) {
        val dismissedKey =
            FilteredBudgetAlertDismissalKey(
                accountId = "acct-hdfc",
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "2026-03",
                alertLevel = BudgetAlertLevel.WARNING_80,
            )
        assertNotEquals(
            budgetsTabState.toAnalyticsInputKey(),
            budgetsTabState.copy(filteredDismissedBudgetAlerts = setOf(dismissedKey)).toAnalyticsInputKey(),
        )
        assertNotEquals(
            budgetsTabState.toAnalyticsInputKey(),
            budgetsTabState.copy(loadedLedgerWindowBounds = 1000L to 2000L).toAnalyticsInputKey(),
        )
        assertNotEquals(
            budgetsTabState.toAnalyticsInputKey(),
            budgetsTabState
                .copy(
                    manualCashExpenses =
                        listOf(
                            ManualCashExpense(
                                id = "cash-1",
                                merchantName = "Local Tea",
                                amountPaise = 5_000L,
                                occurredAtEpochMillis = utcEpoch(2026, 3, 15),
                                category = PassbookExpenseCategory.FOOD_AND_DINING,
                            ),
                        ),
                ).toAnalyticsInputKey(),
        )
    }

    private fun buildBenchmarkState(
        txnCount: Int,
        ruleCount: Int,
    ): PassbookUiState {
        val baseEpoch = utcEpoch(2026, 3, 1)
        val patternRules =
            (0 until ruleCount).map { idx ->
                PassbookMerchantPatternRule(
                    pattern = "merchant pattern $idx",
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                    renameMerchantTo = "Brand $idx",
                    tagsToAdd = listOf("tag-$idx"),
                    excludeFromSpend = idx % 10 == 0,
                )
            }
        val settled =
            (0 until txnCount).map { idx ->
                val accountId = if (idx % 5 == 0) "acct-hdfc" else "acct-icici"
                val monthOffsetDays = (idx % 60).toLong()
                makeDebit(
                    id = "bench-$idx",
                    merchant = "POS Merchant Pattern ${idx % (ruleCount + 15)} Store $idx",
                    amountPaise = 10_000L + (idx % 50) * 500L,
                    epochMillis = baseEpoch + monthOffsetDays * 86_400_000L - 30L * 86_400_000L,
                    accountId = accountId,
                )
            }
        val summary =
            MonthlyPassbookSummary(
                monthLabel = SmsDateFormatter.formatMonthYear(utcEpoch(2026, 3, 10)),
                netSpendPaise = settled.sumOf { it.amountPaise },
                settledExpenseCount = settled.size,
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
        val budgetConfigs =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = "2026-03",
                    limitPaise = 50_000_000L,
                ),
            )
        return PassbookUiState(
            messages = emptyList(),
            summary = summary,
            selectedTab = PassbookTab.OVERVIEW,
            referenceTimeMillis = utcEpoch(2026, 3, 25),
            merchantPatternRules = patternRules,
            budgetConfigs = budgetConfigs,
        )
    }

    @Test
    fun `benchmark overview precomputation budget reads and activity filtering with contains pattern rules`() {
        val txnCount = 1_500
        val ruleCount = 40
        val baseState = buildBenchmarkState(txnCount = txnCount, ruleCount = ruleCount)

        // Warm up JIT.
        runBaselineUncachedOverviewAndBudget(baseState)
        runOptimizedOverviewAndBudget(baseState)

        val iterations = 5
        val baselineOverviewNs = LongArray(iterations)
        val optimizedOverviewNs = LongArray(iterations)
        val baselineBudgetNs = LongArray(iterations)
        val optimizedBudgetNs = LongArray(iterations)
        val baselineFilterNs = LongArray(iterations)
        val optimizedFilterNs = LongArray(iterations)

        for (i in 0 until iterations) {
            baselineOverviewNs[i] = measureNanos { runBaselineUncachedOverviewAndBudget(baseState) }
            val (optOverviewNs, optState) = measureNanosWithResult { runOptimizedOverviewAndBudget(baseState) }
            optimizedOverviewNs[i] = optOverviewNs
            baselineBudgetNs[i] = measureNanos { runBaselineUncachedBudgetOverlays(baseState) }
            optimizedBudgetNs[i] =
                measureNanos {
                    assertNotNull(optState.precomputedAnalytics?.budgetSummary ?: optState.budgetSummary)
                }

            val filterState =
                baseState.copy(
                    selectedTab = PassbookTab.ACTIVITY,
                    selectedAccountId = "acct-hdfc",
                    derivedCache = PassbookDerivedCache(),
                )
            val (baseFNs, baselineFiltered) = measureNanosWithResult { runBaselineOverlayBeforeCheapFilter(filterState) }
            val (optFNs, optimizedFiltered) = measureNanosWithResult { filterState.filteredSettledActivity }
            baselineFilterNs[i] = baseFNs
            optimizedFilterNs[i] = optFNs
            assertEquals(baselineFiltered.map { it.id }, optimizedFiltered.map { it.id })
        }

        val baseOverviewMs = medianMs(baselineOverviewNs)
        val optOverviewMs = medianMs(optimizedOverviewNs)
        val baseBudgetMs = medianMs(baselineBudgetNs)
        val optBudgetMs = medianMs(optimizedBudgetNs)
        val baseFilterMs = medianMs(baselineFilterNs)
        val optFilterMs = medianMs(optimizedFilterNs)

        println(
            "BENCHMARK WaveN1048 ($txnCount txns, $ruleCount contains rules): " +
                "overview_baseline_ms=${"%.2f".format(Locale.ROOT, baseOverviewMs)}, " +
                "overview_optimized_ms=${"%.2f".format(Locale.ROOT, optOverviewMs)} | " +
                "budget_baseline_ms=${"%.2f".format(Locale.ROOT, baseBudgetMs)}, " +
                "budget_optimized_ms=${"%.4f".format(Locale.ROOT, optBudgetMs)} | " +
                "filter_baseline_ms=${"%.2f".format(Locale.ROOT, baseFilterMs)}, " +
                "filter_optimized_ms=${"%.2f".format(Locale.ROOT, optFilterMs)}",
        )

        assertTrue(optOverviewMs < baseOverviewMs)
        assertTrue(optBudgetMs < baseBudgetMs)
        assertTrue(optFilterMs < baseFilterMs)
    }

    private inline fun measureNanos(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    private inline fun <T> measureNanosWithResult(block: () -> T): Pair<Long, T> {
        val start = System.nanoTime()
        val result = block()
        return (System.nanoTime() - start) to result
    }

    private fun medianMs(samplesNs: LongArray): Double = samplesNs.sorted()[samplesNs.size / 2] / 1_000_000.0

    private fun runBaselineUncachedOverviewAndBudget(state: PassbookUiState) {
        // Pre-Wave-N1048: 6 uncached overlay compiles+scans in overview precompute + 2 in budgetSummary.
        repeat(6) {
            runUncachedOverlayPass(state)
        }
        runBaselineUncachedBudgetOverlays(state)
    }

    private fun runBaselineUncachedBudgetOverlays(state: PassbookUiState): Int {
        val annotations = runUncachedOverlayPass(state)
        val index =
            CompiledMerchantRuleIndex.compile(
                exactRules = state.merchantCategoryRules,
                patternRules = state.merchantPatternRules,
                exactRuleActions = state.exactMerchantRuleActions,
            )
        val renamed =
            state.summary.settledActivity.map { txn ->
                val rename = index.resolveActions(txn)?.renameMerchantTo
                if (rename != null) txn.copy(merchantDisplayName = rename) else txn
            }
        return annotations.size + renamed.size
    }

    private fun runUncachedOverlayPass(state: PassbookUiState): Map<String, TransactionAnnotation> {
        val index =
            CompiledMerchantRuleIndex.compile(
                exactRules = state.merchantCategoryRules,
                patternRules = state.merchantPatternRules,
                exactRuleActions = state.exactMerchantRuleActions,
            )
        val merged = LinkedHashMap<String, TransactionAnnotation>(state.transactionAnnotations)
        state.summary.settledActivity.forEach { txn ->
            val existing = state.transactionAnnotations[txn.id]
            val overlay = resolveEffectiveTransactionOverlay(txn, existing, index)
            if (overlay.isExcludedByRule || overlay.ruleTagsAdded.isNotEmpty()) {
                overlay.toEffectiveAnnotation(txn.id, existing)?.let { merged[txn.id] = it }
            }
        }
        return merged
    }

    private fun runOptimizedOverviewAndBudget(baseState: PassbookUiState): PassbookUiState {
        val fresh = baseState.copy(derivedCache = PassbookDerivedCache())
        val snapshot = fresh.derivedCache.precomputeAnalytics(fresh)
        assertEquals(1, fresh.derivedCache.compiledRuleIndexComputeCount.get())
        assertEquals(1, fresh.derivedCache.settledLedgerRuleOverlayComputeCount.get())
        return fresh.copy(precomputedAnalytics = snapshot)
    }

    private fun runBaselineOverlayBeforeCheapFilter(state: PassbookUiState): List<FinancialTransaction> {
        val index =
            CompiledMerchantRuleIndex.compile(
                exactRules = state.merchantCategoryRules,
                patternRules = state.merchantPatternRules,
                exactRuleActions = state.exactMerchantRuleActions,
            )
        val bounds = state.activePeriodBounds
        return state.summary.settledActivity.filter { txn ->
            resolveEffectiveTransactionOverlay(txn, state.transactionAnnotations[txn.id], index)
            if (bounds != null && txn.occurredAtEpochMillis !in bounds.first until bounds.second) {
                return@filter false
            }
            state.selectedAccountId == null || txn.accountId == state.selectedAccountId
        }
    }
}
