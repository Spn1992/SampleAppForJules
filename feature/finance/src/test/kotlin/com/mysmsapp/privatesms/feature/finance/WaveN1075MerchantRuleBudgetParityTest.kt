package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1075MerchantRuleBudgetParityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val zone: ZoneId = ZoneId.systemDefault()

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

    private fun debit(
        id: String,
        merchant: String,
        amountPaise: Long,
        epochMillis: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant.uppercase(Locale.ROOT),
            merchantNormalized = merchant.lowercase(Locale.ROOT),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = epochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )

    private fun buildParityFixture(): MerchantRuleParityFixture {
        val febBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(YearMonth.of(2026, 2), zone)
        val marBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(YearMonth.of(2026, 3), zone)
        val febTxns =
            listOf(
                debit("feb-swiggy", "Swiggy Instamart 42", 40_000L, epochMillis(2026, 2, 5)),
                debit("feb-zomato", "Zomato Gold", 30_000L, epochMillis(2026, 2, 10)),
                debit("feb-excluded", "Corp Expense Exact", 90_000L, epochMillis(2026, 2, 12)),
                debit("feb-optout", "Corp Expense Exact", 15_000L, epochMillis(2026, 2, 15)),
            )
        val marTxns =
            listOf(
                debit("mar-swiggy", "Swiggy Instamart 99", 45_000L, epochMillis(2026, 3, 5)),
                debit("mar-zomato", "Zomato Gold", 25_000L, epochMillis(2026, 3, 10)),
                debit("mar-excluded", "Corp Expense Exact", 80_000L, epochMillis(2026, 3, 12)),
                debit("mar-optout", "Corp Expense Exact", 10_000L, epochMillis(2026, 3, 15)),
            )
        val annotations =
            mapOf(
                "feb-optout" to TransactionAnnotation(transactionId = "feb-optout", excludeFromSpendOverride = false),
                "mar-optout" to TransactionAnnotation(transactionId = "mar-optout", excludeFromSpendOverride = false),
            )
        val patternRules =
            listOf(
                PassbookMerchantPatternRule(
                    pattern = "swiggy",
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                    renameMerchantTo = "Swiggy Groceries",
                ),
            )
        val exactActions =
            mapOf(
                "zomato gold" to
                    PassbookMerchantRuleActions(
                        categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                        renameMerchantTo = "Zomato Dining",
                    ),
                "corp expense exact" to
                    PassbookMerchantRuleActions(
                        excludeFromSpend = true,
                    ),
            )
        return MerchantRuleParityFixture(
            febBounds = febBounds,
            marBounds = marBounds,
            febTxns = febTxns,
            marTxns = marTxns,
            annotations = annotations,
            patternRules = patternRules,
            exactActions = exactActions,
            budgets = buildParityBudgets(),
        )
    }

    @Test
    fun viewModelRolloverAndBackgroundAlerts_matchForRenamesExclusionsAndManualOptOuts() =
        runBlocking {
            val fx = buildParityFixture()
            val summary = buildParitySummary(fx, epochMillis(2026, 3, 20))
            val uiState =
                PassbookUiState(
                    messages = emptyList(),
                    summary = summary,
                    selectedTab = PassbookTab.BUDGETS_AND_BILLS,
                    referenceTimeMillis = epochMillis(2026, 3, 20),
                    merchantPatternRules = fx.patternRules,
                    exactMerchantRuleActions = fx.exactActions,
                    transactionAnnotations = fx.annotations,
                    budgetConfigs = fx.budgets,
                    loadedLedgerWindowBounds = fx.febBounds.first to fx.marBounds.second,
                )

            val uiBudget = uiState.budgetSummary
            val alertBudget = evaluateBackgroundAlerts(fx)

            // Overall: Feb = 40k + 30k + 15k (opt-out) = 85k (90k excluded) -> +115k surplus.
            // Mar = 45k + 25k + 10k (opt-out) = 80k (80k excluded).
            assertEquals(80_000L, uiBudget.overallProgress?.spentPaise)
            assertEquals(115_000L, uiBudget.overallProgress?.carriedOverPaise)
            assertEquals(uiBudget.overallProgress?.spentPaise, alertBudget.overallProgress?.spentPaise)
            assertEquals(uiBudget.overallProgress?.carriedOverPaise, alertBudget.overallProgress?.carriedOverPaise)

            assertRenamedMerchantParity(uiBudget, alertBudget, "Swiggy Groceries", expectedSpent = 45_000L, expectedCarry = 10_000L)
            assertRenamedMerchantParity(uiBudget, alertBudget, "Zomato Dining", expectedSpent = 25_000L, expectedCarry = 10_000L)

            val febHistory = uiState.derivedCache.historicalBudgetSpendByYearMonth(uiState)["2026-02"]
            assertNotNull(febHistory)
            assertEquals(
                40_000L,
                febHistory!!.categoryTotalsByKeyPaise[PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)],
            )
            assertEquals(40_000L, febHistory.merchantTotalsByKeyPaise[PassbookMonthlyBudgetEntity.normalizeMerchantKey("Swiggy Groceries")])
            assertEquals(30_000L, febHistory.merchantTotalsByKeyPaise[PassbookMonthlyBudgetEntity.normalizeMerchantKey("Zomato Dining")])
            assertNull(febHistory.merchantTotalsByKeyPaise[PassbookMonthlyBudgetEntity.normalizeMerchantKey("Swiggy Instamart 42")])
        }

    @Test
    fun exactMerchantRuleActionsEdit_invalidatesRolloverCacheAndPreservesMemoization() {
        val fx = buildParityFixture()
        val summary = buildParitySummary(fx, epochMillis(2026, 3, 20))
        val stateBefore =
            PassbookUiState(
                messages = emptyList(),
                summary = summary,
                selectedTab = PassbookTab.BUDGETS_AND_BILLS,
                referenceTimeMillis = epochMillis(2026, 3, 20),
                merchantPatternRules = fx.patternRules,
                exactMerchantRuleActions = emptyMap(),
                transactionAnnotations = fx.annotations,
                budgetConfigs = fx.budgets,
                loadedLedgerWindowBounds = fx.febBounds.first to fx.marBounds.second,
            )

        // Initial compute: corp expense NOT excluded -> Feb = 40k + 30k + 90k + 15k = 175k -> +25k surplus.
        val beforeBudget = stateBefore.budgetSummary
        assertEquals(25_000L, beforeBudget.overallProgress?.carriedOverPaise)
        assertEquals(1, stateBefore.derivedCache.historicalBudgetSpendComputeCount.get())
        assertEquals(1, stateBefore.derivedCache.budgetSummaryComputeCount.get())
        assertEquals(1, stateBefore.derivedCache.settledLedgerRuleOverlayComputeCount.get())

        // Repeated read hits memoized caches with zero extra recomputation.
        assertEquals(25_000L, stateBefore.budgetSummary.overallProgress?.carriedOverPaise)
        assertEquals(1, stateBefore.derivedCache.historicalBudgetSpendComputeCount.get())
        assertEquals(1, stateBefore.derivedCache.budgetSummaryComputeCount.get())

        // Editing exactMerchantRuleActions invalidates BOTH budgetSummary and historical rollover cache.
        val stateAfter = stateBefore.copy(exactMerchantRuleActions = fx.exactActions)
        val afterBudget = stateAfter.budgetSummary
        assertEquals(115_000L, afterBudget.overallProgress?.carriedOverPaise)
        assertEquals(2, stateAfter.derivedCache.historicalBudgetSpendComputeCount.get())
        assertEquals(2, stateAfter.derivedCache.budgetSummaryComputeCount.get())
        assertEquals(2, stateAfter.derivedCache.settledLedgerRuleOverlayComputeCount.get())
    }

    private suspend fun evaluateBackgroundAlerts(fx: MerchantRuleParityFixture): PassbookBudgetSummary {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        return try {
            val budgetDao = db.passbookMonthlyBudgetDao()
            val metadataDao = db.appMetadataDao()
            val now = epochMillis(2026, 3, 20)
            fx.budgets.forEach { cfg ->
                budgetDao.upsert(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = cfg.scopeKey,
                        yearMonth = cfg.yearMonth,
                        limitPaise = cfg.limitPaise,
                        rolloverPolicy = cfg.rolloverPolicy.name,
                        rolloverStartYearMonth = cfg.rolloverStartYearMonth,
                        updatedAtEpochMillis = now,
                    ),
                )
            }
            val rulesJson =
                PassbookCustomCategoryCodec.encodeMerchantRules(
                    rules = emptyMap(),
                    patternRules = fx.patternRules,
                    exactRuleActions = fx.exactActions,
                )
            metadataDao.upsertValue(PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES, rulesJson, now)
            metadataDao.upsertValue(
                RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS,
                PassbookLocalMetadataCodec.encodeAnnotations(fx.annotations),
                now,
            )
            PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                yearMonth = YearMonth.of(2026, 3),
                monthTransactions = fx.marTxns,
                daos =
                    PassbookBudgetEvaluationDaos(
                        budgetDao = budgetDao,
                        categoryOverrideDao = db.passbookCategoryOverrideDao(),
                        appMetadataDao = metadataDao,
                    ),
                monthBounds = fx.marBounds,
                zoneId = zone,
                loadHistoricalTransactions = { _, _ -> fx.febTxns },
            )
        } finally {
            db.close()
        }
    }
}

private fun buildParityBudgets(): List<PassbookBudgetConfig> =
    listOf(
        PassbookBudgetConfig(
            scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
            limitPaise = 200_000L,
            rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
            rolloverStartYearMonth = "2026-02",
        ),
        PassbookBudgetConfig(
            scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy Groceries"),
            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
            limitPaise = 50_000L,
            rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
            rolloverStartYearMonth = "2026-02",
        ),
        PassbookBudgetConfig(
            scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Zomato Dining"),
            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
            limitPaise = 40_000L,
            rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
            rolloverStartYearMonth = "2026-02",
        ),
    )

private fun buildParitySummary(
    fx: MerchantRuleParityFixture,
    referenceEpochMillis: Long,
): MonthlyPassbookSummary {
    val allSettled = fx.marTxns + fx.febTxns
    return MonthlyPassbookSummary(
        monthLabel = SmsDateFormatter.formatMonthYear(referenceEpochMillis),
        netSpendPaise = fx.marTxns.sumOf { it.amountPaise },
        settledExpenseCount = fx.marTxns.size,
        excludedInternalTransferPaise = 0L,
        excludedMandateCapPaise = 0L,
        accounts = emptyList(),
        openUpcomingMandates = emptyList(),
        expiredMandates = emptyList(),
        mandateRegistrations = emptyList(),
        settledActivity = allSettled,
        allTransactions = allSettled,
        syncedReminders = emptyList(),
        spendChartBuckets = emptyList(),
    )
}

private fun assertRenamedMerchantParity(
    uiBudget: PassbookBudgetSummary,
    alertBudget: PassbookBudgetSummary,
    merchantLabel: String,
    expectedSpent: Long,
    expectedCarry: Long,
) {
    val scope = PassbookMonthlyBudgetEntity.merchantScopeKey(merchantLabel)
    val uiProgress = uiBudget.merchantProgresses.first { it.scopeKey == scope }
    val alertProgress = alertBudget.merchantProgresses.first { it.scopeKey == scope }
    assertEquals(expectedSpent, uiProgress.spentPaise)
    assertEquals(expectedCarry, uiProgress.carriedOverPaise)
    assertEquals(merchantLabel, uiProgress.merchantLabel)
    assertEquals(uiProgress.spentPaise, alertProgress.spentPaise)
    assertEquals(uiProgress.carriedOverPaise, alertProgress.carriedOverPaise)
    assertEquals(uiProgress.merchantLabel, alertProgress.merchantLabel)
}

private data class MerchantRuleParityFixture(
    val febBounds: Pair<Long, Long>,
    val marBounds: Pair<Long, Long>,
    val febTxns: List<FinancialTransaction>,
    val marTxns: List<FinancialTransaction>,
    val annotations: Map<String, TransactionAnnotation>,
    val patternRules: List<PassbookMerchantPatternRule>,
    val exactActions: Map<String, PassbookMerchantRuleActions>,
    val budgets: List<PassbookBudgetConfig>,
)
