package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class PassbookActivitySortUnitTest {
    @Test
    fun sortPassbookTransactions_handlesDateModesWithDeterministicTieBreakers() {
        val t1 = sampleTxn(id = "txn-b", occurredAtEpochMillis = DAY_2, merchant = "Beta", amountPaise = 20_000L)
        val t2 = sampleTxn(id = "txn-a", occurredAtEpochMillis = DAY_2, merchant = "Alpha", amountPaise = 10_000L)
        val t3 = sampleTxn(id = "txn-c", occurredAtEpochMillis = DAY_1, merchant = "Gamma", amountPaise = 30_000L)
        val input = listOf(t3, t1, t2)

        assertEquals(
            listOf("txn-a", "txn-b", "txn-c"),
            sortPassbookTransactions(input, PassbookActivitySortOrder.NEWEST_FIRST).map { it.id },
        )
        assertEquals(
            listOf("txn-c", "txn-a", "txn-b"),
            sortPassbookTransactions(input, PassbookActivitySortOrder.OLDEST_FIRST).map { it.id },
        )
    }

    @Test
    fun sortPassbookTransactions_amountModesUseAmountPaiseForCreditsTransfersAndTieBreakers() {
        val debit = sampleTxn(id = "txn-debit", occurredAtEpochMillis = DAY_1, amountPaise = 50_000L)
        val credit =
            sampleTxn(id = "txn-credit", occurredAtEpochMillis = DAY_2, amountPaise = 90_000L)
                .copy(direction = TransactionDirection.CREDIT)
        val transfer =
            sampleTxn(id = "txn-transfer", occurredAtEpochMillis = DAY_2, amountPaise = 90_000L)
                .copy(state = FinancialTransactionState.INTERNAL_TRANSFER)
        val olderSameAmount =
            sampleTxn(id = "txn-older", occurredAtEpochMillis = DAY_1, amountPaise = 90_000L)
        val input = listOf(debit, olderSameAmount, transfer, credit)

        assertEquals(
            listOf("txn-credit", "txn-transfer", "txn-older", "txn-debit"),
            sortPassbookTransactions(input, PassbookActivitySortOrder.AMOUNT_HIGH_TO_LOW).map { it.id },
        )
        assertEquals(
            listOf("txn-debit", "txn-credit", "txn-transfer", "txn-older"),
            sortPassbookTransactions(input, PassbookActivitySortOrder.AMOUNT_LOW_TO_HIGH).map { it.id },
        )
    }

    @Test
    fun sortPassbookTransactions_amountModesGroupByCurrencyInrFirstThenCodeAscending() {
        val usdLarge = sampleTxn(id = "usd-2", occurredAtEpochMillis = DAY_2, amountPaise = 50_000L, currencyCode = "USD")
        val usdSmall = sampleTxn(id = "usd-1", occurredAtEpochMillis = DAY_1, amountPaise = 10_000L, currencyCode = "usd")
        val eurOnly = sampleTxn(id = "eur-1", occurredAtEpochMillis = DAY_2, amountPaise = 80_000L, currencyCode = "EUR")
        val inrLarge = sampleTxn(id = "inr-2", occurredAtEpochMillis = DAY_2, amountPaise = 40_000L, currencyCode = "INR")
        val inrSmall = sampleTxn(id = "inr-1", occurredAtEpochMillis = DAY_1, amountPaise = 5_000L, currencyCode = "INR")
        val input = listOf(usdSmall, eurOnly, inrSmall, usdLarge, inrLarge)

        assertEquals(
            listOf("inr-2", "inr-1", "eur-1", "usd-2", "usd-1"),
            sortPassbookTransactions(input, PassbookActivitySortOrder.AMOUNT_HIGH_TO_LOW).map { it.id },
        )
        assertEquals(
            listOf("inr-1", "inr-2", "eur-1", "usd-1", "usd-2"),
            sortPassbookTransactions(input, PassbookActivitySortOrder.AMOUNT_LOW_TO_HIGH).map { it.id },
        )
    }

    @Test
    fun sortPassbookTransactions_merchantAToZIsCaseInsensitiveAndPlacesBlankLast() {
        val blankOlder = sampleTxn(id = "blank-old", occurredAtEpochMillis = DAY_1, merchant = "")
        val blankNewer = sampleTxn(id = "blank-new", occurredAtEpochMillis = DAY_2, merchant = "   ")
        val zeta = sampleTxn(id = "z-1", occurredAtEpochMillis = DAY_1, merchant = "Zeta Store")
        val alphaOld = sampleTxn(id = "a-old", occurredAtEpochMillis = DAY_1, merchant = "alpha cafe")
        val alphaNew = sampleTxn(id = "a-new", occurredAtEpochMillis = DAY_2, merchant = " Alpha Cafe ")
        val input = listOf(blankOlder, zeta, blankNewer, alphaOld, alphaNew)

        assertEquals(
            listOf("a-new", "a-old", "z-1", "blank-new", "blank-old"),
            sortPassbookTransactions(input, PassbookActivitySortOrder.MERCHANT_A_TO_Z).map { it.id },
        )
    }

    @Test
    fun derivedCache_sortsSettledAndMandateCapsWithFastPathAndPreservesCalendarBaseIndex() {
        val cache = PassbookDerivedCache()
        val initialState = sampleUiState(cache)

        initialState.activityCalendarMonth
        val initialCalendarComputes = cache.calendarBaseIndexComputeCount.get()
        assertEquals(1, initialCalendarComputes)
        assertSame(initialState.calendarBaseSettledActivity, initialState.filteredSettledActivity)
        assertFalse(initialState.hasActiveActivityFilters)

        val amountSortedState = initialState.copy(activitySortOrder = PassbookActivitySortOrder.AMOUNT_HIGH_TO_LOW)
        assertEquals(
            listOf("day1-large", "day2-mid", "day1-small"),
            amountSortedState.filteredSettledActivity.map { it.id },
        )
        assertEquals(
            listOf("m-large", "m-small"),
            amountSortedState.filteredMandateCaps.map { it.id },
        )
        amountSortedState.activityCalendarMonth
        assertEquals(initialCalendarComputes, cache.calendarBaseIndexComputeCount.get())
        assertFalse(amountSortedState.hasActiveActivityFilters)
    }

    @Test
    fun derivedCache_combinesCalendarDayFilterWithSortOrderWithoutRecomputingCalendarIndex() {
        val cache = PassbookDerivedCache()
        val initialState = sampleUiState(cache)
        initialState.activityCalendarMonth
        val initialCalendarComputes = cache.calendarBaseIndexComputeCount.get()

        val day1Date = PassbookActivityCalendarCalculator.localDateOf(DAY_1)
        val day1MerchantSorted =
            initialState.copy(
                selectedCalendarDate = day1Date,
                activitySortOrder = PassbookActivitySortOrder.MERCHANT_A_TO_Z,
            )
        assertEquals(
            listOf("day1-large", "day1-small"),
            day1MerchantSorted.filteredSettledActivity.map { it.id },
        )

        val day1OldestSorted = day1MerchantSorted.copy(activitySortOrder = PassbookActivitySortOrder.OLDEST_FIRST)
        assertEquals(
            listOf("day1-small", "day1-large"),
            day1OldestSorted.filteredSettledActivity.map { it.id },
        )
        day1OldestSorted.activityCalendarMonth
        assertEquals(initialCalendarComputes, cache.calendarBaseIndexComputeCount.get())
    }

    private fun sampleUiState(cache: PassbookDerivedCache): PassbookUiState {
        val day1Small = sampleTxn(id = "day1-small", occurredAtEpochMillis = DAY_1, merchant = "Zebra", amountPaise = 10_000L)
        val day1Large = sampleTxn(id = "day1-large", occurredAtEpochMillis = DAY_1 + 1_000L, merchant = "Alpha", amountPaise = 90_000L)
        val day2Mid = sampleTxn(id = "day2-mid", occurredAtEpochMillis = DAY_2, merchant = "Mango", amountPaise = 50_000L)
        val mandateSmall =
            sampleTxn(id = "m-small", occurredAtEpochMillis = DAY_1, merchant = "Zebra Mandate", amountPaise = 15_000L)
                .copy(state = FinancialTransactionState.MANDATE_REGISTRATION)
        val mandateLarge =
            sampleTxn(id = "m-large", occurredAtEpochMillis = DAY_2, merchant = "Alpha Mandate", amountPaise = 50_000L)
                .copy(state = FinancialTransactionState.MANDATE_REGISTRATION)
        val summary =
            MonthlyPassbookSummary(
                monthLabel = "Nov 2026",
                netSpendPaise = 150_000L,
                settledExpenseCount = 3,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 65_000L,
                expiredOptOutMandatePaise = 0L,
                supersededNoticeCount = 0,
                expiredNoticeCount = 0,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = listOf(mandateLarge, mandateSmall),
                settledActivity = listOf(day2Mid, day1Large, day1Small),
                allTransactions = listOf(day2Mid, day1Large, day1Small, mandateLarge, mandateSmall),
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        return PassbookUiState(
            messages = emptyList(),
            summary = summary,
            referenceTimeMillis = DAY_2,
            derivedCache = cache,
        )
    }

    private fun sampleTxn(
        id: String,
        occurredAtEpochMillis: Long,
        merchant: String = "Merchant",
        amountPaise: Long = 10_000L,
        currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            currencyCode = currencyCode,
        )

    private companion object {
        const val DAY_1 = 1_794_480_000_000L // 2026-11-12T10:40:00Z
        const val DAY_2 = 1_794_998_400_000L // 2026-11-18T10:40:00Z
    }
}
