package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class WaveAr7PassbookFilterCacheTest {
    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
    ): Long = Instant.parse("%04d-%02d-%02dT10:00:00Z".format(year, month, day)).toEpochMilli()

    private val tx1 =
        FinancialTransaction(
            id = "tx-1",
            sourceSmsId = "sms-1",
            accountId = "acct-hdfc",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = 50_000L,
            occurredAtEpochMillis = epochMillis(2026, 3, 10),
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            rrn = "REF1",
        )

    private val tx2 =
        FinancialTransaction(
            id = "tx-2",
            sourceSmsId = "sms-2",
            accountId = "acct-hdfc",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "REFUND CORP",
            merchantNormalized = "refund corp",
            merchantDisplayName = "Refund Corp",
            amountPaise = 200_000L,
            occurredAtEpochMillis = epochMillis(2026, 3, 12),
            paymentRail = PaymentRail.NEFT,
            direction = TransactionDirection.CREDIT,
            rrn = "REF2",
        )

    private val tx3 =
        FinancialTransaction(
            id = "tx-3",
            sourceSmsId = "sms-3",
            accountId = "acct-icici",
            institution = "ICICI Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "5678",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "UBER",
            merchantNormalized = "uber",
            merchantDisplayName = "Uber",
            amountPaise = 120_000L,
            occurredAtEpochMillis = epochMillis(2026, 3, 15),
            paymentRail = PaymentRail.CARD,
            direction = TransactionDirection.DEBIT,
            rrn = "REF3",
        )

    private val tx4 =
        FinancialTransaction(
            id = "tx-4",
            sourceSmsId = "sms-4",
            accountId = "acct-hdfc",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "ZOMATO",
            merchantNormalized = "zomato",
            merchantDisplayName = "Zomato",
            amountPaise = 80_000L,
            occurredAtEpochMillis = epochMillis(2026, 2, 18),
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            rrn = "REF4",
        )

    private val summary =
        MonthlyPassbookSummary(
            monthLabel = SmsDateFormatter.formatMonthYear(epochMillis(2026, 3, 10)),
            netSpendPaise = 170_000L,
            settledExpenseCount = 3,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = emptyList(),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = listOf(tx1, tx2, tx3, tx4),
            allTransactions = listOf(tx1, tx2, tx3, tx4),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    @Test
    fun `copying unrelated UI fields preserves derived cache and structural equality`() {
        val fixedReferenceTime = epochMillis(2026, 3, 20)
        val initial =
            PassbookUiState(
                messages = emptyList(),
                summary = summary,
                referenceTimeMillis = fixedReferenceTime,
            )

        val filteredBefore = initial.filteredSettledActivity
        val categoryTotalsBefore = initial.categoryTotalsPaise
        val budgetSummaryBefore = initial.budgetSummary

        // Copying an unrelated UI field (e.g. csvExportFeedbackMessage / hideBalances) retains cached derived lists.
        val copied = initial.copy(csvExportFeedbackMessage = "Exported 3 transactions", hideBalances = true)
        assertSame(filteredBefore, copied.filteredSettledActivity)
        assertSame(categoryTotalsBefore, copied.categoryTotalsPaise)
        assertSame(budgetSummaryBefore, copied.budgetSummary)

        // Structural equality ignores internal cache state.
        val freshEquivalent =
            PassbookUiState(
                messages = emptyList(),
                summary = summary,
                referenceTimeMillis = fixedReferenceTime,
                csvExportFeedbackMessage = "Exported 3 transactions",
                hideBalances = true,
            )
        assertEquals(copied, freshEquivalent)
        assertEquals(copied.hashCode(), freshEquivalent.hashCode())
    }

    @Test
    fun `cheap filters short-circuit before category matching and return accurate filtered results`() {
        val base =
            PassbookUiState(
                messages = emptyList(),
                summary = summary,
            )

        // Month filter alone excludes February tx-4
        assertEquals(listOf("tx-1", "tx-2", "tx-3"), base.filteredSettledActivity.map { it.id })

        // Account + direction filter
        val accountADebits =
            base.copy(
                selectedAccountId = "acct-hdfc",
                directionFilter = PassbookDirectionFilter.DEBIT,
            )
        assertEquals(listOf("tx-1"), accountADebits.filteredSettledActivity.map { it.id })

        // Category filter matches Swiggy under Food & Dining
        val byCategory = base.copy(selectedCategory = PassbookExpenseCategory.FOOD_AND_DINING)
        assertEquals(listOf("tx-1"), byCategory.filteredSettledActivity.map { it.id })

        // Search query matching RRN works via cheap search fields
        val byRrn = base.copy(searchQuery = "REF3")
        assertEquals(listOf("tx-3"), byRrn.filteredSettledActivity.map { it.id })

        // Search query matching category label works
        val byCategorySearch = base.copy(searchQuery = PassbookExpenseCategory.FOOD_AND_DINING.label)
        assertTrue(byCategorySearch.filteredSettledActivity.any { it.id == "tx-1" })
    }

    private fun buildRichState(): PassbookUiState {
        val creditTx =
            tx2.copy(
                merchantRaw = "ACME CORP",
                merchantNormalized = "acme corp",
                merchantDisplayName = "Acme Corp",
            )
        val richSummary =
            summary.copy(
                settledActivity = listOf(tx1, creditTx, tx3, tx4),
                allTransactions = listOf(tx1, creditTx, tx3, tx4),
            )
        val smsRecords =
            listOf(
                PassbookSmsRecord("sms-1", "HDFCBK", "Rs 500 debited for Swiggy", epochMillis(2026, 3, 10)),
                PassbookSmsRecord("sms-2", "HDFCBK", "Rs 2000 refund credited from Acme Corp", epochMillis(2026, 3, 12)),
                PassbookSmsRecord("sms-3", "ICICIB", "Rs 1200 spent at Uber", epochMillis(2026, 3, 15)),
            )
        val cashExpense =
            ManualCashExpense(
                id = "manual_cash_1",
                merchantName = "Local Cafe",
                amountPaise = 25_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = epochMillis(2026, 3, 11),
            )
        return PassbookUiState(
            messages = smsRecords,
            summary = richSummary,
            referenceTimeMillis = epochMillis(2026, 3, 20),
            categoryOverrides = mapOf("tx-3" to PassbookExpenseCategory.TRAVEL),
            manualCashExpenses = listOf(cashExpense),
            refundLinks = listOf(RefundLink("tx-2", "tx-1", 50_000L)),
            transactionAnnotations = mapOf("tx-1" to TransactionAnnotation("tx-1", note = "Lunch")),
        )
    }

    @Test
    fun `unrelated UI copies reuse all five moved selectors with single compute count`() {
        val initial = buildRichState()
        val excludedBefore = initial.derivedCache.excludedIncomeSmsIds(initial.messages)
        val refundInfoBefore = initial.refundDisplayInfoByTxnId
        val currenciesBefore = initial.availableCurrencyCodes
        val manualCatsBefore = initial.manualCashCategories
        val keyOverridesBefore = initial.effectiveCategoryKeyOverrides

        val copied =
            initial.copy(
                hideBalances = true,
                selectedTransactionId = "tx-1",
                showExportCsvDialog = true,
            )

        assertSame(excludedBefore, copied.derivedCache.excludedIncomeSmsIds(copied.messages))
        assertSame(refundInfoBefore, copied.refundDisplayInfoByTxnId)
        assertSame(currenciesBefore, copied.availableCurrencyCodes)
        assertSame(manualCatsBefore, copied.manualCashCategories)
        assertSame(keyOverridesBefore, copied.effectiveCategoryKeyOverrides)

        assertEquals(1, copied.derivedCache.excludedIncomeSmsIdsComputeCount.get())
        assertEquals(1, copied.derivedCache.refundDisplayInfoComputeCount.get())
        assertEquals(1, copied.derivedCache.availableCurrencyCodesComputeCount.get())
        assertEquals(1, copied.derivedCache.manualCashCategoriesComputeCount.get())
        assertEquals(1, copied.derivedCache.effectiveCategoryKeyOverridesComputeCount.get())
    }

    @Test
    fun `excludedIncomeSmsIds computes once across periodTotals analytics and refundDisplayInfoByTxnId`() {
        val state = buildRichState()
        assertEquals(0L, state.activePeriodTotalIncomePaise)
        assertTrue(state.cashflowTrendSummary.points.isNotEmpty())
        assertTrue(state.refundDisplayInfoByTxnId.isNotEmpty())
        assertEquals(1, state.derivedCache.excludedIncomeSmsIdsComputeCount.get())

        val scoped = state.copy(selectedAccountId = "acct-hdfc", periodScope = PassbookPeriodScope.Year(2026))
        assertEquals(0L, scoped.activePeriodTotalIncomePaise)
        assertTrue(scoped.cashflowTrendSummary.points.isNotEmpty())
        assertEquals(1, scoped.derivedCache.excludedIncomeSmsIdsComputeCount.get())
    }

    @Test
    fun `messages refundLinks and annotations changes invalidate refund and income caches`() {
        val base = buildRichState().copy(refundLinks = emptyList())
        assertEquals(0L, base.activePeriodTotalIncomePaise)
        assertEquals(
            0L,
            base.cashflowTrendSummary.points
                .last()
                .incomePaise,
        )
        val refundBefore = base.refundDisplayInfoByTxnId

        val locked = base.copy(messages = emptyList())
        assertEquals(200_000L, locked.activePeriodTotalIncomePaise)
        assertEquals(
            200_000L,
            locked.cashflowTrendSummary.points
                .last()
                .incomePaise,
        )

        val unlockedWithNewMessages =
            locked.copy(
                messages =
                    listOf(
                        PassbookSmsRecord("sms-2", "HDFCBK", "Rs 2000 reversal credited", epochMillis(2026, 3, 12)),
                    ),
            )
        assertEquals(0L, unlockedWithNewMessages.activePeriodTotalIncomePaise)
        assertEquals(
            0L,
            unlockedWithNewMessages.cashflowTrendSummary.points
                .last()
                .incomePaise,
        )
        assertEquals(2, unlockedWithNewMessages.derivedCache.excludedIncomeSmsIdsComputeCount.get())

        val withLink = unlockedWithNewMessages.copy(refundLinks = listOf(RefundLink("tx-2", "tx-1", 50_000L)))
        assertNotSame(refundBefore, withLink.refundDisplayInfoByTxnId)
        assertEquals(2, withLink.derivedCache.refundDisplayInfoComputeCount.get())

        val withAnnotation =
            withLink.copy(transactionAnnotations = mapOf("tx-1" to TransactionAnnotation("tx-1", note = "Updated")))
        assertNotSame(withLink.refundDisplayInfoByTxnId, withAnnotation.refundDisplayInfoByTxnId)
        assertEquals(3, withAnnotation.derivedCache.refundDisplayInfoComputeCount.get())
    }

    @Test
    fun `summary manualCashExpenses and categoryOverrides changes invalidate selector caches`() {
        val base = buildRichState()
        val currenciesBefore = base.availableCurrencyCodes
        val manualBefore = base.manualCashCategories
        val overridesBefore = base.effectiveCategoryKeyOverrides

        val usdTx = tx1.copy(id = "tx-usd", currencyCode = "USD")
        val updatedSummary = base.summary.copy(settledActivity = base.summary.settledActivity + usdTx)
        val withSummary = base.copy(summary = updatedSummary)
        assertNotSame(currenciesBefore, withSummary.availableCurrencyCodes)
        assertEquals(listOf("INR", "USD"), withSummary.availableCurrencyCodes)
        assertEquals(2, withSummary.derivedCache.availableCurrencyCodesComputeCount.get())

        val withManual =
            withSummary.copy(
                manualCashExpenses =
                    listOf(
                        ManualCashExpense(
                            id = "manual_cash_2",
                            merchantName = "Bookstore",
                            amountPaise = 40_000L,
                            category = PassbookExpenseCategory.SHOPPING,
                            occurredAtEpochMillis = epochMillis(2026, 3, 14),
                        ),
                    ),
            )
        assertNotSame(manualBefore, withManual.manualCashCategories)
        assertEquals(2, withManual.derivedCache.manualCashCategoriesComputeCount.get())

        val withOverrides = withManual.copy(categoryOverrides = mapOf("tx-3" to PassbookExpenseCategory.SHOPPING))
        assertNotSame(overridesBefore, withOverrides.effectiveCategoryKeyOverrides)
        assertEquals(2, withOverrides.derivedCache.effectiveCategoryKeyOverridesComputeCount.get())
    }

    private fun buildBenchmarkState(): PassbookUiState {
        val baseMillis = epochMillis(2026, 3, 1)
        val txns =
            List(2_000) { idx ->
                val isCredit = idx % 10 == 0
                FinancialTransaction(
                    id = "bench-tx-$idx",
                    sourceSmsId = "bench-sms-$idx",
                    accountId = if (idx % 2 == 0) "acct-hdfc" else "acct-icici",
                    institution = if (idx % 2 == 0) "HDFC Bank" else "ICICI Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = if (idx % 2 == 0) "1234" else "5678",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    merchantRaw = if (isCredit) "MERCHANT CREDIT $idx" else "MERCHANT $idx",
                    merchantNormalized = if (isCredit) "merchant credit $idx" else "merchant $idx",
                    merchantDisplayName = "Merchant $idx",
                    amountPaise = ((idx % 50) + 1) * 10_000L,
                    currencyCode = if (idx % 20 == 0) "USD" else "INR",
                    occurredAtEpochMillis = baseMillis + (idx * 60_000L),
                    paymentRail = PaymentRail.UPI,
                    direction = if (isCredit) TransactionDirection.CREDIT else TransactionDirection.DEBIT,
                    rrn = "RRN$idx",
                )
            }
        val messages =
            List(2_000) { idx ->
                val body =
                    if (idx % 10 == 0) {
                        "Rs 500 refund credited for order $idx"
                    } else {
                        "Rs 500 debited at Merchant $idx via UPI"
                    }
                PassbookSmsRecord("bench-sms-$idx", "HDFCBK", body, baseMillis + (idx * 60_000L))
            }
        val benchSummary = summary.copy(settledActivity = txns, allTransactions = txns)
        val manualExpenses =
            List(20) { idx ->
                ManualCashExpense("manual_cash_$idx", "Cash $idx", 10_000L, PassbookExpenseCategory.OTHER, baseMillis)
            }
        return PassbookUiState(
            messages = messages,
            summary = benchSummary,
            referenceTimeMillis = epochMillis(2026, 3, 25),
            categoryOverrides = mapOf("bench-tx-1" to PassbookExpenseCategory.SHOPPING),
            manualCashExpenses = manualExpenses,
            refundLinks = listOf(RefundLink("bench-tx-0", "bench-tx-1", 10_000L)),
        )
    }

    @Test
    fun `benchmark 2000 transactions and 2000 sms across 50 UI state copies reuses memoized selectors`() {
        var state = buildBenchmarkState()
        val initialRefundMap = state.refundDisplayInfoByTxnId
        val initialCurrencies = state.availableCurrencyCodes
        val startNanos = System.nanoTime()
        repeat(50) { step ->
            state =
                state.copy(
                    hideBalances = step % 2 == 0,
                    selectedTransactionId = "bench-tx-$step",
                    csvExportFeedbackMessage = "Step $step",
                )
            assertSame(initialRefundMap, state.refundDisplayInfoByTxnId)
            assertSame(initialCurrencies, state.availableCurrencyCodes)
            state.manualCashCategories
            state.effectiveCategoryKeyOverrides
            state.activePeriodTotalIncomePaise
            state.cashflowTrendSummary
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
        println("PassbookDerivedCache 2000-txn/2000-SMS 50-copy benchmark: %.2f ms".format(elapsedMs))

        assertEquals(1, state.derivedCache.excludedIncomeSmsIdsComputeCount.get())
        assertEquals(1, state.derivedCache.refundDisplayInfoComputeCount.get())
        assertEquals(1, state.derivedCache.availableCurrencyCodesComputeCount.get())
        assertEquals(1, state.derivedCache.manualCashCategoriesComputeCount.get())
        assertEquals(1, state.derivedCache.effectiveCategoryKeyOverridesComputeCount.get())
    }
}
