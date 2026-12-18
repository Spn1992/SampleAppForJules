package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookIncrementalLedgerTest {
    @Test
    fun `processIncrementalSms matches full processCorpus output across 15-SMS benchmark corpus`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS

        val fullEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val expected =
            fullEngine.processCorpus(
                messages = corpus,
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )

        val incrementalEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        var runningSummary =
            incrementalEngine.processCorpus(
                messages = corpus.take(1),
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
        for (i in 1 until corpus.size) {
            runningSummary =
                incrementalEngine.processIncrementalSms(
                    previousSummary = runningSummary,
                    newMessages = listOf(corpus[i]),
                    referenceTimeEpochMillis = refTime,
                    monthLabelOverride = "Nov 2026",
                )
        }

        assertEquals(expected.netSpendPaise, runningSummary.netSpendPaise)
        assertEquals(expected.settledExpenseCount, runningSummary.settledExpenseCount)
        assertEquals(expected.excludedMandateCapPaise, runningSummary.excludedMandateCapPaise)
        assertEquals(expected.expiredOptOutMandatePaise, runningSummary.expiredOptOutMandatePaise)
        assertEquals(expected.allTransactions.size, runningSummary.allTransactions.size)

        val expectedBySource = expected.allTransactions.associateBy { it.sourceSmsId }
        val actualBySource = runningSummary.allTransactions.associateBy { it.sourceSmsId }
        assertEquals(expectedBySource.keys, actualBySource.keys)
        for ((smsId, expectedTx) in expectedBySource) {
            val actualTx = requireNotNull(actualBySource[smsId])
            assertEquals("State mismatch for $smsId", expectedTx.state, actualTx.state)
            assertEquals("Amount mismatch for $smsId", expectedTx.amountPaise, actualTx.amountPaise)
            assertEquals("Mandate status mismatch for $smsId", expectedTx.mandateStatus, actualTx.mandateStatus)
            assertEquals("Spend flag mismatch for $smsId", expectedTx.countsTowardMonthlySpend, actualTx.countsTowardMonthlySpend)
        }

        val expectedBank = expected.accounts.first { it.accountKind == AccountKind.BANK_ACCOUNT }
        val actualBank = runningSummary.accounts.first { it.accountKind == AccountKind.BANK_ACCOUNT }
        assertEquals(expectedBank.reportedBalancePaise, actualBank.reportedBalancePaise)

        val expectedCard = expected.accounts.first { it.accountKind == AccountKind.RUPAY_CREDIT_CARD }
        val actualCard = runningSummary.accounts.first { it.accountKind == AccountKind.RUPAY_CREDIT_CARD }
        assertEquals(expectedCard.cycleUpiSpendPaise, actualCard.cycleUpiSpendPaise)
        assertEquals(expectedCard.availableCreditLimitPaise, actualCard.availableCreditLimitPaise)
    }

    @Test
    fun `processIncrementalSms applies user overrides consistently with processCorpus`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS
        val baseEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val initialFull =
            baseEngine.processCorpus(
                messages = corpus,
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
        val sms03TxId = initialFull.allTransactions.first { it.sourceSmsId == "SMS-03" }.id
        val overrides =
            mapOf(
                sms03TxId to
                    UserTransactionOverride(
                        transactionId = sms03TxId,
                        overriddenState = FinancialTransactionState.INTERNAL_TRANSFER,
                        overriddenMerchantName = "Manual Transfer",
                        updatedAtEpochMillis = refTime,
                    ),
            )

        val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val expected =
            engine.processCorpus(
                messages = corpus,
                referenceTimeEpochMillis = refTime,
                userOverrides = overrides,
                monthLabelOverride = "Nov 2026",
            )

        val base =
            engine.processCorpus(
                messages = corpus.dropLast(3),
                referenceTimeEpochMillis = refTime,
                userOverrides = overrides,
                monthLabelOverride = "Nov 2026",
            )
        val incremental =
            engine.processIncrementalSms(
                existingTransactions = base.allTransactions,
                newMessages = corpus.takeLast(3),
                referenceTimeEpochMillis = refTime,
                userOverrides = overrides,
                monthLabelOverride = "Nov 2026",
            )

        assertEquals(expected.netSpendPaise, incremental.netSpendPaise)
        assertEquals(expected.settledExpenseCount, incremental.settledExpenseCount)
    }

    @Test
    fun `extraction memoization cache populates per-SMS entries and resets on clearExtractionCache`() {
        val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS

        assertEquals(0, engine.extractionCacheSize())

        engine.processCorpus(corpus.take(14), referenceTimeEpochMillis = refTime)
        assertEquals(14, engine.extractionCacheSize())

        // Appending 1 new SMS adds only 1 entry to the cache
        engine.processCorpus(corpus, referenceTimeEpochMillis = refTime)
        assertEquals(15, engine.extractionCacheSize())

        // Clearing cache empties it cleanly
        engine.clearExtractionCache()
        assertEquals(0, engine.extractionCacheSize())

        val extraRecord =
            PassbookSmsRecord(
                smsId = "SMS-CACHE-CHECK",
                senderAddress = "VM-HDFCBK",
                body = "Rs.250.00 debited from A/c XX4321 on 28-11-26 to SWIGGY. UPI Ref 999888777666.",
                timestampEpochMillis = refTime - 60_000L,
            )
        val singleSummary = engine.processCorpus(listOf(extraRecord), referenceTimeEpochMillis = refTime)
        assertEquals(1, engine.extractionCacheSize())
        assertTrue(singleSummary.allTransactions.isNotEmpty())
    }
}
