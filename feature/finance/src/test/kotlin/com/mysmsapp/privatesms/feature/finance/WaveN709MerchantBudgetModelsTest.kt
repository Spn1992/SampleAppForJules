package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN709MerchantBudgetModelsTest {
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")

    @Test
    fun merchantSpendAggregation_matchesTopMerchantsWithNormalizationAndRefunds() {
        val txns =
            listOf(
                debitTxn("t1", merchant = "  Swiggy  ", amountPaise = 40_000L, epochMillis = aprilDay(5)),
                debitTxn("t2", merchant = "SWIGGY", amountPaise = 25_000L, epochMillis = aprilDay(8)),
                debitTxn("t3", merchant = "Uber   Eats", amountPaise = 30_000L, epochMillis = aprilDay(10)),
            )
        val refundTotalsByDebitId = mapOf("t1" to 10_000L)

        val aggregation =
            PassbookAnalyticsCalculator.computeMerchantSpendAggregation(
                settledActivity = txns,
                periodBounds = null,
                selectedAccountId = null,
                refundTotalsByDebitId = refundTotalsByDebitId,
            )
        val topMerchants =
            PassbookAnalyticsCalculator.computeTopMerchants(
                settledActivity = txns,
                periodBounds = null,
                selectedAccountId = null,
                refundTotalsByDebitId = refundTotalsByDebitId,
            )

        assertEquals(55_000L, aggregation.totalsByKeyPaise["swiggy"])
        assertEquals(30_000L, aggregation.totalsByKeyPaise["uber eats"])
        assertEquals("Swiggy", aggregation.displayNamesByKey["swiggy"])
        assertEquals("Uber Eats", aggregation.displayNamesByKey["uber eats"])
        topMerchants.forEach { item ->
            assertEquals(item.amountPaise, aggregation.totalsByKeyPaise[item.merchantKey])
        }
    }

    @Test
    fun spendSnapshot_spendForScope_resolvesOverallCategoryAndMerchantScopes() {
        val snapshot =
            PassbookMonthlySpendSnapshot(
                netSpendPaise = 120_000L,
                categoryTotalsByKeyPaise = mapOf(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING) to 50_000L),
                merchantTotalsByKeyPaise = mapOf("swiggy" to 35_000L),
            )

        assertEquals(120_000L, snapshot.spendForScope(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
        assertEquals(50_000L, snapshot.spendForScope("CATEGORY:FOOD_AND_DINING"))
        assertEquals(50_000L, snapshot.spendForScope("FOOD_AND_DINING"))
        assertEquals(35_000L, snapshot.spendForScope("MERCHANT:swiggy"))
        assertEquals(0L, snapshot.spendForScope("MERCHANT:FOOD_AND_DINING"))
        assertEquals(0L, snapshot.spendForScope("MERCHANT:zomato"))
        assertEquals(0L, snapshot.spendForScope("MERCHANT:   "))
    }

    @Test
    fun calculator_merchantBudgets_computeProgressFallbackLabelAndAlerts() {
        val swiggyScope = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy")
        val blueTokaiScope = PassbookMonthlyBudgetEntity.merchantScopeKey("blue tokai")
        val configs =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = swiggyScope,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                ),
                PassbookBudgetConfig(
                    scopeKey = blueTokaiScope,
                    yearMonth = "2026-04",
                    limitPaise = 50_000L,
                ),
            )

        val summary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-04",
                netSpendPaise = 105_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = configs,
                merchantTotalsByKeyPaise = mapOf("swiggy" to 105_000L),
                merchantDisplayNamesByKey = mapOf("swiggy" to "Swiggy"),
            )

        assertTrue(summary.hasAnyBudget)
        assertEquals(2, summary.merchantProgresses.size)
        val first = summary.merchantProgresses[0]
        assertEquals("swiggy", first.merchantKey)
        assertEquals("Swiggy", first.merchantLabel)
        assertEquals(BudgetAlertLevel.EXCEEDED_100, first.alertLevel)
        assertEquals(5_000L, first.overspentPaise)

        val second = summary.merchantProgresses[1]
        assertEquals("blue tokai", second.merchantKey)
        assertEquals("Blue Tokai", second.merchantLabel)
        assertEquals(0L, second.spentPaise)
        assertEquals(BudgetAlertLevel.NORMAL, second.alertLevel)

        assertEquals(1, summary.activeAlerts.size)
        assertEquals(swiggyScope, summary.activeAlerts.first().scopeKey)
        assertEquals("Swiggy", summary.activeAlerts.first().merchantLabel)
    }

    @Test
    fun calculator_merchantRollover_supportsSurplusOnlyAndSurplusAndDeficit() {
        val scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy")
        val historical =
            mapOf(
                "2026-02" to PassbookMonthlySpendSnapshot(netSpendPaise = 40_000L, merchantTotalsByKeyPaise = mapOf("swiggy" to 40_000L)),
                "2026-03" to PassbookMonthlySpendSnapshot(netSpendPaise = 180_000L, merchantTotalsByKeyPaise = mapOf("swiggy" to 180_000L)),
            )

        val surplusOnlySummary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-04",
                netSpendPaise = 85_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = scopeKey,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 100_000L,
                            rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                            rolloverStartYearMonth = "2026-02",
                        ),
                    ),
                historicalSpendByYearMonth = historical,
                merchantTotalsByKeyPaise = mapOf("swiggy" to 85_000L),
                merchantDisplayNamesByKey = mapOf("swiggy" to "Swiggy"),
            )
        val surplusOnly = surplusOnlySummary.merchantProgresses.single()
        assertEquals(0L, surplusOnly.carriedOverPaise)
        assertEquals(100_000L, surplusOnly.effectiveLimitPaise)
        assertEquals(BudgetAlertLevel.WARNING_80, surplusOnly.alertLevel)

        val deficitSummary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-04",
                netSpendPaise = 85_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = scopeKey,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 100_000L,
                            rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                            rolloverStartYearMonth = "2026-02",
                        ),
                    ),
                historicalSpendByYearMonth = historical,
                merchantTotalsByKeyPaise = mapOf("swiggy" to 85_000L),
                merchantDisplayNamesByKey = mapOf("swiggy" to "Swiggy"),
            )
        // Feb: 1000 - 400 = +600; Mar: 1600 - 1800 = -200; Apr effective: 1000 - 200 = 800
        val deficit = deficitSummary.merchantProgresses.single()
        assertEquals(-20_000L, deficit.carriedOverPaise)
        assertEquals(80_000L, deficit.effectiveLimitPaise)
        assertEquals(BudgetAlertLevel.EXCEEDED_100, deficit.alertLevel)
    }

    @Test
    fun inMemoryBudgetStore_rejectsBlankMerchantScopeAndPersistsValidMerchantScope() =
        runTest {
            val store = InMemoryPassbookBudgetStore()
            store.setBudget("MERCHANT:   ", "", 50_000L)
            assertTrue(store.budgets.value.isEmpty())

            val validScope = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy")
            store.setBudget(validScope, "", 50_000L, BudgetRolloverPolicy.SURPLUS_ONLY, "2026-04")
            val saved = store.budgets.value
            assertEquals(1, saved.size)
            assertEquals(validScope, saved.first().scopeKey)
            assertEquals("swiggy", saved.first().merchantKey)
            assertTrue(saved.first().isMerchantScope)
            assertNull(saved.first().category)
        }

    @Test
    fun alertEvaluationSupport_evaluatesMerchantBudgetsWithResolvedDisplayLabel() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val marchStart =
                    LocalDate
                        .of(2026, 3, 10)
                        .atStartOfDay(zone)
                        .toInstant()
                        .toEpochMilli()
                val txn = debitTxn("m1", merchant = "Swiggy", amountPaise = 90_000L, epochMillis = marchStart)
                db.passbookMonthlyBudgetDao().upsert(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy"),
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 100_000L,
                        updatedAtEpochMillis = marchStart,
                    ),
                )

                val summary =
                    PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                        yearMonth = YearMonth.of(2026, 3),
                        monthTransactions = listOf(txn),
                        daos =
                            PassbookBudgetEvaluationDaos(
                                budgetDao = db.passbookMonthlyBudgetDao(),
                                categoryOverrideDao = db.passbookCategoryOverrideDao(),
                                appMetadataDao = db.appMetadataDao(),
                            ),
                        zoneId = zone,
                    )

                assertNotNull(summary)
                val alert = summary.activeAlerts.single()
                assertEquals("MERCHANT:swiggy", alert.scopeKey)
                assertEquals("swiggy", alert.merchantKey)
                assertEquals("Swiggy", alert.merchantLabel)
                assertEquals(BudgetAlertLevel.WARNING_80, alert.alertLevel)
            } finally {
                db.close()
            }
        }

    @Test
    fun viewModel_setAndClearMerchantBudget_updatesSummary() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val txDate =
                LocalDate
                    .of(2026, 4, 12)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli()
            val budgetStore = InMemoryPassbookBudgetStore()
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = txDate,
                    defaultDispatcher = dispatcher,
                    ioDispatcher = dispatcher,
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    budgetStore = budgetStore,
                    customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                )
            viewModel.ingestMessages(
                messages =
                    listOf(
                        com.mysmsapp.privatesms.core.model.PassbookSmsRecord(
                            smsId = "SMS-SWIGGY-1",
                            senderAddress = "AX-HDFCBK-S",
                            body = "Spent Rs.850.00 on HDFC Bank A/c XX4821 at Swiggy on 12-04-2026 via UPI Ref 400001.",
                            timestampEpochMillis = txDate,
                            category = "TRANSACTIONS",
                        ),
                        com.mysmsapp.privatesms.core.model.PassbookSmsRecord(
                            smsId = "SMS-SWIGGY-2",
                            senderAddress = "AX-HDFCBK-S",
                            body = "Spent Rs.200.00 on HDFC Bank A/c XX4821 at SWIGGY on 12-04-2026 via UPI Ref 400002.",
                            timestampEpochMillis = txDate + 60_000L,
                            category = "TRANSACTIONS",
                        ),
                    ),
                referenceTimeMillis = txDate,
            )

            val swiggyScope = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy")
            viewModel.setBudgetForScope(
                scopeKey = swiggyScope,
                limitPaise = 100_000L,
                monthOnly = false,
            )

            val summary = viewModel.uiState.value.budgetSummary
            assertEquals(1, summary.merchantProgresses.size)
            assertEquals(105_000L, summary.merchantProgresses.single().spentPaise)
            assertEquals(BudgetAlertLevel.EXCEEDED_100, summary.merchantProgresses.single().alertLevel)

            viewModel.clearBudgetForScope(scopeKey = swiggyScope, monthOnly = false)
            assertFalse(viewModel.uiState.value.budgetSummary.hasAnyBudget)
        }

    private fun aprilDay(day: Int): Long =
        LocalDate
            .of(2026, 4, day)
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli()

    private fun debitTxn(
        id: String,
        merchant: String,
        amountPaise: Long,
        epochMillis: Long = aprilDay(5),
        accountId: String = "acc-1",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            pairedSourceSmsId = null,
            accountId = accountId,
            counterpartyAccountId = null,
            institution = "HDFC",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = null,
            merchantRaw = merchant,
            merchantNormalized = PassbookMonthlyBudgetEntity.normalizeMerchantKey(merchant),
            merchantDisplayName = merchant.trim().replace(Regex("\\s+"), " "),
            amountPaise = amountPaise,
            direction = TransactionDirection.DEBIT,
            paymentRail = PaymentRail.UPI,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = epochMillis,
            confidence = 0.95f,
            userOverridden = false,
        )
}
