package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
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
}
