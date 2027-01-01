package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SpendBreakdownBucket
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class WaveN1357PassbookFxSummaryAdjustmentsTest {
    private val nov1Millis = Instant.parse("2026-11-01T00:00:00Z").toEpochMilli()
    private val nov15Millis = Instant.parse("2026-11-15T10:00:00Z").toEpochMilli()
    private val nov20Millis = Instant.parse("2026-11-20T12:00:00Z").toEpochMilli()

    private fun newInMemoryViewModel(
        localStore: InMemoryPassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
        categoryStore: InMemoryPassbookCategoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
    ): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = nov20Millis,
            engine = PassbookLedgerEngine(),
            repository = null,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            localMetadataStore = localStore,
            categoryOverrideStore = categoryStore,
            budgetStore = InMemoryPassbookBudgetStore(),
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
        )

    private fun accountRef(
        accountId: String,
        institution: String = "HDFC Bank",
        last4: String = "1234",
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = institution,
            displayName = "$institution ··$last4",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            reportedBalancePaise = 500_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = nov15Millis,
            lastSmsId = "sms-$accountId",
        )

    private fun sampleTransaction(
        id: String,
        amountPaise: Long,
        currencyCode: String = "INR",
        accountId: String = "hdfc_1234",
        direction: TransactionDirection = TransactionDirection.DEBIT,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "MERCHANT",
            merchantNormalized = "merchant",
            merchantDisplayName = "MERCHANT",
            amountPaise = amountPaise,
            occurredAtEpochMillis = nov15Millis,
            paymentRail = PaymentRail.CARD,
            direction = direction,
            currencyCode = currencyCode,
        )

    private fun baseSummary(
        accounts: List<FinancialAccountRef>,
        transactions: List<FinancialTransaction>,
        netSpendPaise: Long = 0L,
        spendChartBuckets: List<SpendBreakdownBucket> = emptyList(),
    ): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = netSpendPaise,
            settledExpenseCount = transactions.count { it.isInr && it.countsTowardMonthlySpend },
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            accounts = accounts,
            settledActivity = transactions,
            allTransactions = transactions,
            syncedReminders = emptyList(),
            spendChartBuckets = spendChartBuckets,
            totalIncomePaise = 0L,
            settledIncomeCount = transactions.count { it.isInr && it.countsTowardMonthlyIncome },
            netCashflowPaise = -netSpendPaise,
            foreignCurrencySpendByCode = emptyMap(),
        )

    private fun cashWalletBalance(vm: PassbookViewModel): Long? =
        vm.uiState.value.summary.accounts
            .first { it.accountId == MANUAL_CASH_ACCOUNT_ID }
            .reportedBalancePaise

    @Test
    fun `offline FX rate and billed INR override edits reactively recompute Cash Wallet balance`() {
        val vm = newInMemoryViewModel()
        ShadowLooper.idleMainLooper()

        vm.setCashWalletOpeningBalance(openingBalancePaise = 1_000_000L, effectiveDateEpochMillis = nov1Millis)
        val usdCash =
            ManualCashExpense(
                id = "${MANUAL_CASH_ID_PREFIX}usd_coffee",
                merchantName = "Airport Cafe",
                amountPaise = 2_000L,
                currencyCode = "USD",
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = nov15Millis,
            )
        vm.upsertManualCashExpense(usdCash)
        ShadowLooper.idleMainLooper()
        assertEquals(1_000_000L, cashWalletBalance(vm))
        assertEquals(0L, vm.uiState.value.summary.netSpendPaise)
        assertEquals(mapOf("USD" to 2_000L), vm.uiState.value.summary.foreignCurrencySpendByCode)

        // 1 USD = ₹83.50 -> $20.00 = 167_000 paise
        vm.setOfflineFxRate("USD", 83_500_000L)
        ShadowLooper.idleMainLooper()
        assertEquals(833_000L, cashWalletBalance(vm))
        assertEquals(167_000L, vm.uiState.value.summary.netSpendPaise)
        assertTrue(
            vm.uiState.value.summary.foreignCurrencySpendByCode
                .isEmpty(),
        )

        // 1 USD = ₹85.00 -> $20.00 = 170_000 paise
        vm.setOfflineFxRate("USD", 85_000_000L)
        ShadowLooper.idleMainLooper()
        assertEquals(830_000L, cashWalletBalance(vm))
        assertEquals(170_000L, vm.uiState.value.summary.netSpendPaise)

        // Per-transaction billed INR override (172_500 paise) takes precedence over table rate.
        vm.setTransactionBilledInrOverride(usdCash.id, 172_500L)
        ShadowLooper.idleMainLooper()
        assertEquals(827_500L, cashWalletBalance(vm))
        assertEquals(172_500L, vm.uiState.value.summary.netSpendPaise)

        // Clearing override falls back to active offline FX rate; removing rate reverts to unconverted.
        vm.setTransactionBilledInrOverride(usdCash.id, null)
        ShadowLooper.idleMainLooper()
        assertEquals(830_000L, cashWalletBalance(vm))

        vm.removeOfflineFxRate("USD")
        ShadowLooper.idleMainLooper()
        assertEquals(1_000_000L, cashWalletBalance(vm))
        assertEquals(0L, vm.uiState.value.summary.netSpendPaise)
        assertEquals(mapOf("USD" to 2_000L), vm.uiState.value.summary.foreignCurrencySpendByCode)
    }

    @Test
    fun `unrelated note tag and category edits do not trigger summary recomputations`() {
        val vm = newInMemoryViewModel()
        val adjustmentCalls = AtomicInteger(0)
        val originalRunner = vm.localAdjustmentRunner
        vm.localAdjustmentRunner = { base, expenses, hiddenIds, refTime, monthLabel, annotations, fxRates ->
            adjustmentCalls.incrementAndGet()
            originalRunner(base, expenses, hiddenIds, refTime, monthLabel, annotations, fxRates)
        }
        ShadowLooper.idleMainLooper()

        val foreignSmsTxnId = "sms-foreign-usd-1"

        val beforeOverride = adjustmentCalls.get()
        vm.setTransactionBilledInrOverride(foreignSmsTxnId, 126_000L)
        ShadowLooper.idleMainLooper()
        assertEquals(beforeOverride + 1, adjustmentCalls.get())

        val beforeNonFxEdits = adjustmentCalls.get()
        vm.setTransactionAnnotation(foreignSmsTxnId, "Airport ride", listOf("business", "travel"))
        vm.setCategoryOverride(foreignSmsTxnId, PassbookExpenseCategory.FOOD_AND_DINING)
        ShadowLooper.idleMainLooper()
        assertEquals(beforeNonFxEdits, adjustmentCalls.get())

        vm.setTransactionBilledInrOverride(foreignSmsTxnId, 130_000L)
        ShadowLooper.idleMainLooper()
        assertEquals(beforeNonFxEdits + 1, adjustmentCalls.get())
    }

    @Test
    fun `hidden account exclusion and monthly income enrichment preserve converted foreign INR totals`() {
        val visibleAcc = accountRef("hdfc_1234", last4 = "1234")
        val hiddenAcc = accountRef("icici_9999", institution = "ICICI Bank", last4 = "9999")
        val txns =
            listOf(
                sampleTransaction(id = "inr-deb", amountPaise = 50_000L, accountId = visibleAcc.accountId),
                sampleTransaction(id = "usd-deb", amountPaise = 2_000L, currencyCode = "USD", accountId = visibleAcc.accountId),
                sampleTransaction(id = "jpy-deb", amountPaise = 1_500L, currencyCode = "JPY", accountId = visibleAcc.accountId),
                sampleTransaction(id = "eur-deb", amountPaise = 3_000L, currencyCode = "EUR", accountId = visibleAcc.accountId),
                sampleTransaction(
                    id = "usd-inc",
                    amountPaise = 5_000L,
                    currencyCode = "USD",
                    accountId = visibleAcc.accountId,
                    direction = TransactionDirection.CREDIT,
                ),
                sampleTransaction(
                    id = "gbp-inc",
                    amountPaise = 4_000L,
                    currencyCode = "GBP",
                    accountId = visibleAcc.accountId,
                    direction = TransactionDirection.CREDIT,
                ),
                sampleTransaction(id = "hidden-usd", amountPaise = 9_000L, currencyCode = "USD", accountId = hiddenAcc.accountId),
            )
        val summary = baseSummary(accounts = listOf(visibleAcc, hiddenAcc), transactions = txns)
        val rates = mapOf("USD" to OfflineFxRate("USD", 83_500_000L))
        val annotations = mapOf("jpy-deb" to TransactionAnnotation("jpy-deb", billedInrOverridePaise = 85_000L))

        val (adjusted, hiddenAccounts) =
            applyLocalAdjustmentsToSummary(
                baseSummary = summary,
                manualExpenses = emptyList(),
                hiddenAccountIds = setOf(hiddenAcc.accountId),
                referenceTimeMillis = nov20Millis,
                monthLabelOverride = "Nov 2026",
                annotations = annotations,
                offlineFxRates = rates,
            )

        // Spend: 50_000 (INR) + 167_000 ($20 * 83.50) + 85_000 (JPY override) = 302_000 paise
        // Income: 417_500 ($50 * 83.50); unconverted GBP income excluded
        assertEquals(listOf(hiddenAcc), hiddenAccounts)
        assertEquals(302_000L, adjusted.netSpendPaise)
        assertEquals(3, adjusted.settledExpenseCount)
        assertEquals(417_500L, adjusted.totalIncomePaise)
        assertEquals(1, adjusted.settledIncomeCount)
        assertEquals(115_500L, adjusted.netCashflowPaise)
        assertEquals(mapOf("EUR" to 3_000L), adjusted.foreignCurrencySpendByCode)
        assertEquals(302_000L, adjusted.spendChartBuckets.sumOf { it.amountPaise })
        assertTrue(adjusted.spendChartBuckets.any { it.key == "direct_spend" && it.amountPaise == 302_000L })
    }

    @Test
    fun `excludeMergedDuplicatesFromSummary preserves FX-converted spend income and unconverted foreign buckets`() {
        val acc = accountRef("hdfc_1234")
        val txns =
            listOf(
                sampleTransaction(id = "usd-kept", amountPaise = 1_000L, currencyCode = "USD"),
                sampleTransaction(id = "usd-drop", amountPaise = 1_000L, currencyCode = "USD"),
                sampleTransaction(id = "eur-ovr", amountPaise = 1_000L, currencyCode = "EUR"),
                sampleTransaction(id = "cad-raw", amountPaise = 2_500L, currencyCode = "CAD"),
                sampleTransaction(
                    id = "usd-inc",
                    amountPaise = 4_000L,
                    currencyCode = "USD",
                    direction = TransactionDirection.CREDIT,
                ),
                sampleTransaction(
                    id = "gbp-inc",
                    amountPaise = 3_000L,
                    currencyCode = "GBP",
                    direction = TransactionDirection.CREDIT,
                ),
            )
        val summary = baseSummary(accounts = listOf(acc), transactions = txns)
        val rates = mapOf("USD" to OfflineFxRate("USD", 84_000_000L))
        val annotations = mapOf("eur-ovr" to TransactionAnnotation("eur-ovr", billedInrOverridePaise = 91_250L))

        val deduped =
            excludeMergedDuplicatesFromSummary(
                baseSummary = summary,
                mergedDroppedTransactionIds = setOf("usd-drop"),
                referenceTimeMillis = nov20Millis,
                monthLabelOverride = "Nov 2026",
                annotations = annotations,
                offlineFxRates = rates,
            )

        // Spend: 84_000 ($10 * 84.00) + 91_250 (EUR override) = 175_250 paise
        // Income: 336_000 ($40 * 84.00); unconverted GBP income excluded
        assertEquals(175_250L, deduped.netSpendPaise)
        assertEquals(2, deduped.settledExpenseCount)
        assertEquals(336_000L, deduped.totalIncomePaise)
        assertEquals(1, deduped.settledIncomeCount)
        assertEquals(160_750L, deduped.netCashflowPaise)
        assertEquals(mapOf("CAD" to 2_500L), deduped.foreignCurrencySpendByCode)
        assertEquals(175_250L, deduped.spendChartBuckets.sumOf { it.amountPaise })
    }

    @Test
    fun `mergeImportedCsvIntoSummary resolves foreign amounts and tracks unconverted foreign spend`() {
        val baseAcc = accountRef("hdfc_1234")
        val existingInr = sampleTransaction(id = "base-inr", amountPaise = 100_000L)
        val summary =
            baseSummary(
                accounts = listOf(baseAcc),
                transactions = listOf(existingInr),
                netSpendPaise = 100_000L,
                spendChartBuckets = listOf(SpendBreakdownBucket("direct_spend", "Direct Spend", 100_000L, 1.0f)),
            )
        val imported =
            listOf(
                sampleTransaction(id = "csv-usd-deb", amountPaise = 2_000L, currencyCode = "USD", accountId = "csv_bank_4321"),
                sampleTransaction(id = "csv-jpy-deb", amountPaise = 1_500L, currencyCode = "JPY", accountId = "csv_bank_4321"),
                sampleTransaction(id = "csv-eur-raw", amountPaise = 4_500L, currencyCode = "EUR", accountId = "csv_bank_4321"),
                sampleTransaction(
                    id = "csv-usd-inc",
                    amountPaise = 6_000L,
                    currencyCode = "USD",
                    accountId = "csv_bank_4321",
                    direction = TransactionDirection.CREDIT,
                ),
                sampleTransaction(
                    id = "csv-gbp-inc",
                    amountPaise = 2_000L,
                    currencyCode = "GBP",
                    accountId = "csv_bank_4321",
                    direction = TransactionDirection.CREDIT,
                ),
            )
        val rates = mapOf("USD" to OfflineFxRate("USD", 83_500_000L), "JPY" to OfflineFxRate("JPY", 562_500L))
        val annotations = mapOf("csv-jpy-deb" to TransactionAnnotation("csv-jpy-deb", billedInrOverridePaise = 86_000L))

        val merged =
            mergeImportedCsvIntoSummary(
                baseSummary = summary,
                importedTransactions = imported,
                hiddenAccountIds = emptySet(),
                referenceTimeMillis = nov20Millis,
                monthLabelOverride = "Nov 2026",
                annotations = annotations,
                offlineFxRates = rates,
            )

        // Spend: 100_000 (base) + 167_000 ($20 * 83.50) + 86_000 (JPY override) = 353_000 paise
        // Income: 501_000 ($60 * 83.50); unconverted GBP income excluded
        assertEquals(353_000L, merged.netSpendPaise)
        assertEquals(3, merged.settledExpenseCount)
        assertEquals(501_000L, merged.totalIncomePaise)
        assertEquals(1, merged.settledIncomeCount)
        assertEquals(148_000L, merged.netCashflowPaise)
        assertEquals(mapOf("EUR" to 4_500L), merged.foreignCurrencySpendByCode)
        assertEquals(353_000L, merged.spendChartBuckets.sumOf { it.amountPaise })
        assertTrue(merged.spendChartBuckets.any { it.key == "direct_spend" && it.amountPaise == 353_000L })
    }
}
