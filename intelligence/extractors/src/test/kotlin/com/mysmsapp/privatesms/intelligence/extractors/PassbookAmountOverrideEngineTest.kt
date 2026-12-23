package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookAmountOverrideEngineTest {
    private val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())

    @Test
    fun applyUserOverrides_replacesAmountPreservesParsedAmountAndUpdatesMonthlyTotals() {
        val debitSms =
            PassbookSmsRecord(
                smsId = "SMS-AMT-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs.1200.00 debited from A/c XX4821 on 10 Nov 26 to Swiggy via UPI Ref 123456789012.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 12, 0),
            )
        val creditSms =
            PassbookSmsRecord(
                smsId = "SMS-AMT-2",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs.5000.00 credited to A/c XX4821 on 11 Nov 26 by NEFT from ACME Payroll.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 11, 10, 0),
            )

        val baseline =
            engine.processCorpus(
                messages = listOf(debitSms, creditSms),
                referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
        val debitTxn = baseline.allTransactions.first { it.sourceSmsId == "SMS-AMT-1" }
        val creditTxn = baseline.allTransactions.first { it.sourceSmsId == "SMS-AMT-2" }
        assertEquals(120_000L, debitTxn.amountPaise)
        assertNull(debitTxn.parsedAmountPaise)
        assertEquals(500_000L, creditTxn.amountPaise)
        assertNull(creditTxn.parsedAmountPaise)

        val overrides =
            mapOf(
                debitTxn.id to overrideFor(debitTxn.id, FinancialTransactionState.POSTED_EXPENSE, "Swiggy Dinner", 95_000L, 0),
                creditTxn.id to overrideFor(creditTxn.id, FinancialTransactionState.POSTED_EXPENSE, null, 525_000L, 5),
            )

        val overriddenSummary =
            engine.processCorpus(
                messages = listOf(debitSms, creditSms),
                userOverrides = overrides,
                referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )

        val overriddenDebit = overriddenSummary.allTransactions.first { it.id == debitTxn.id }
        val overriddenCredit = overriddenSummary.allTransactions.first { it.id == creditTxn.id }

        assertEquals(95_000L, overriddenDebit.amountPaise)
        assertEquals(120_000L, overriddenDebit.parsedAmountPaise)
        assertTrue(overriddenDebit.hasAmountOverride)

        assertEquals(525_000L, overriddenCredit.amountPaise)
        assertEquals(500_000L, overriddenCredit.parsedAmountPaise)
        assertTrue(overriddenCredit.hasAmountOverride)
        assertTrue(overriddenCredit.countsTowardMonthlyIncome)

        assertEquals(95_000L, overriddenSummary.netSpendPaise)
        assertEquals(
            525_000L,
            overriddenSummary.settledActivity.filter { it.countsTowardMonthlyIncome }.sumOf { it.amountPaise },
        )
    }

    @Test
    fun applyUserOverrides_clearingOverrideRestoresParsedAmount() {
        val debitSms =
            PassbookSmsRecord(
                smsId = "SMS-REVERT-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs.850.00 debited from A/c XX4821 on 12 Nov 26 to Zomato via UPI Ref 987654321012.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 13, 0),
            )

        val originalTxn =
            engine
                .processCorpus(
                    messages = listOf(debitSms),
                    referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                ).allTransactions
                .single()

        val firstPass =
            engine.applyUserOverrides(
                rows = listOf(originalTxn),
                userOverrides = mapOf(originalTxn.id to overrideFor(originalTxn.id, originalTxn.state, "Zomato", 60_000L, 0)),
            )
        assertEquals(60_000L, firstPass.single().amountPaise)
        assertEquals(85_000L, firstPass.single().parsedAmountPaise)

        // Second override preserves original parsed amount (85_000L), not 60_000L
        val secondPass =
            engine.applyUserOverrides(
                rows = firstPass,
                userOverrides = mapOf(originalTxn.id to overrideFor(originalTxn.id, originalTxn.state, "Zomato", 72_500L, 5)),
            )
        assertEquals(72_500L, secondPass.single().amountPaise)
        assertEquals(85_000L, secondPass.single().parsedAmountPaise)

        // Clearing overriddenAmountPaise restores original parsed amount and clears parsedAmountPaise
        val reverted =
            engine.applyUserOverrides(
                rows = secondPass,
                userOverrides = mapOf(originalTxn.id to overrideFor(originalTxn.id, originalTxn.state, "Zomato", null, 10)),
            )
        assertEquals(85_000L, reverted.single().amountPaise)
        assertNull(reverted.single().parsedAmountPaise)
        assertFalse(reverted.single().hasAmountOverride)
    }

    private fun overrideFor(
        transactionId: String,
        state: FinancialTransactionState,
        merchantName: String?,
        amountPaise: Long?,
        minute: Int,
    ): UserTransactionOverride =
        UserTransactionOverride(
            transactionId = transactionId,
            overriddenState = state,
            overriddenMerchantName = merchantName,
            overriddenAmountPaise = amountPaise,
            updatedAtEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 14, minute),
        )
}
