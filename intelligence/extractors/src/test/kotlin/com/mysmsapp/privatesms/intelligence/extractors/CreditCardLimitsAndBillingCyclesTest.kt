package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.CreditCardCycleCalculator
import com.mysmsapp.privatesms.core.common.CreditCardUtilizationCalculator
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CreditCardLimitsAndBillingCyclesTest {
    private val extractor = IndianFinancialSmsExtractor()
    private val ledgerEngine = PassbookLedgerEngine()

    @Test
    fun `standard credit card alerts classify as CREDIT_CARD while RuPay UPI remains RUPAY_CREDIT_CARD`() {
        val visaSpend =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "CC-VISA-1",
                    senderAddress = "AX-HDFCBK-T",
                    body =
                        "INR 4,999.00 spent on HDFC Visa Credit Card XX4821 at Amazon. " +
                            "Avl Limit: INR 1,45,001.00. Total Credit Limit: INR 1,50,000.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 3, 20, 10, 0),
                ),
            )
        assertNotNull(visaSpend)
        assertEquals(AccountKind.CREDIT_CARD, visaSpend!!.accountKind)
        assertEquals("credit_card_hdfc_credit_card_4821", visaSpend.accountId)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, visaSpend.state)
        assertEquals(499_900L, visaSpend.amountPaise)
        assertEquals(14_500_100L, visaSpend.availableLimitAfterPaise)
        assertEquals(15_000_000L, visaSpend.totalLimitAfterPaise)

        val rupayUpiSpend =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "CC-RUPAY-1",
                    senderAddress = "VM-SBICRD-T",
                    body =
                        "INR 680.00 spent on SBI RuPay Credit Card XX9012 via UPI at Starbucks. " +
                            "RRN 640000000040. Avl Limit: INR 96,120.00. Total Limit: INR 1,00,000.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 3, 20, 11, 0),
                ),
            )
        assertNotNull(rupayUpiSpend)
        assertEquals(AccountKind.RUPAY_CREDIT_CARD, rupayUpiSpend!!.accountKind)
        assertEquals("rupay_credit_card_sbi_rupay_card_9012", rupayUpiSpend.accountId)
        assertEquals(FinancialTransactionState.CREDIT_CARD_UPI_SPEND, rupayUpiSpend.state)
        assertEquals(68_000L, rupayUpiSpend.amountPaise)
        assertEquals(9_612_000L, rupayUpiSpend.availableLimitAfterPaise)
        assertEquals(10_000_000L, rupayUpiSpend.totalLimitAfterPaise)
    }

    @Test
    fun `total credit limit regex does not collide with available credit limit`() {
        val smsWithoutTotal =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "CC-AVL-ONLY",
                    senderAddress = "BZ-ICICIB-T",
                    body =
                        "Rs.7,450.00 spent on ICICI Mastercard Credit Card XX2290 at Croma. " +
                            "Available Credit Limit: INR 82,550.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 3, 22, 14, 0),
                ),
            )
        assertNotNull(smsWithoutTotal)
        assertEquals(AccountKind.CREDIT_CARD, smsWithoutTotal!!.accountKind)
        assertEquals(745_000L, smsWithoutTotal.amountPaise)
        assertEquals(8_255_000L, smsWithoutTotal.availableLimitAfterPaise)
        assertNull(smsWithoutTotal.totalLimitAfterPaise)
    }

    @Test
    @Suppress("LongMethod")
    fun `ledger engine aggregates credit card spend over custom billing cycle window and falls back to calendar month`() {
        val beforeCycle =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "CC-CYCLE-0",
                    senderAddress = "AX-HDFCBK-T",
                    body = "INR 2,500.00 spent on HDFC Visa Credit Card XX4821 at Uber. Avl Limit: INR 1,47,500.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 3, 10, 9, 0),
                ),
            )!!
        val inCycleMarch =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "CC-CYCLE-1",
                    senderAddress = "AX-HDFCBK-T",
                    body = "INR 5,000.00 spent on HDFC Visa Credit Card XX4821 at Amazon. Avl Limit: INR 1,42,500.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 3, 18, 12, 0),
                ),
            )!!
        val inCycleApril =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "CC-CYCLE-2",
                    senderAddress = "AX-HDFCBK-T",
                    body = "INR 3,000.00 spent on HDFC Visa Credit Card XX4821 at Flipkart. Avl Limit: INR 1,39,500.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 16, 0),
                ),
            )!!

        val persistedWithCycleDay15 =
            FinancialAccountRef(
                accountId = beforeCycle.accountId,
                institution = beforeCycle.institution,
                displayName = "HDFC Credit Card ··4821",
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "4821",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 14_750_000L,
                totalCreditLimitPaise = 15_000_000L,
                cycleUpiSpendPaise = 0L,
                cycleTotalSpendPaise = 0L,
                billingCycleDay = 15,
                lastSmsTimestampMillis = beforeCycle.occurredAtEpochMillis,
                lastSmsId = beforeCycle.sourceSmsId,
            )

        // Reference time is 5 Apr 2026; cycle day 15 means active cycle is 15 Mar – 14 Apr.
        // Only inCycleMarch (5,000) + inCycleApril (3,000) = 8,000 should be counted; beforeCycle (10 Mar) is excluded.
        val deltaWithCycle =
            ledgerEngine.reconcileIncrementalDelta(
                extractedTransactions = listOf(inCycleApril),
                reconciliationCandidates = listOf(beforeCycle, inCycleMarch),
                existingAccountTransactions = listOf(beforeCycle, inCycleMarch),
                existingAccounts = listOf(persistedWithCycleDay15),
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 18, 0),
            )
        val card = deltaWithCycle.upsertedAccounts.single { it.accountId == beforeCycle.accountId }
        assertEquals(800_000L, card.cycleTotalSpendPaise)
        assertEquals(0L, card.cycleUpiSpendPaise)
        assertEquals(15_000_000L, card.totalCreditLimitPaise)
        assertEquals(15, card.billingCycleDay)

        // Calendar month fallback (billingCycleDay == null) at 5 Apr 2026 includes only April spend (3,000).
        val deltaCalendarMonth =
            ledgerEngine.reconcileIncrementalDelta(
                extractedTransactions = listOf(beforeCycle, inCycleMarch, inCycleApril),
                reconciliationCandidates = emptyList(),
                existingAccountTransactions = emptyList(),
                existingAccounts = emptyList(),
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 18, 0),
            )
        val calendarCard = deltaCalendarMonth.upsertedAccounts.single { it.accountId == beforeCycle.accountId }
        assertEquals(300_000L, calendarCard.cycleTotalSpendPaise)
        assertNull(calendarCard.billingCycleDay)
    }

    @Test
    fun `cycle calculator and utilization calculator cover explicit and inferred limits`() {
        val windowBeforeCycleDay =
            CreditCardCycleCalculator.activeCycleWindow(
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 10, 0),
                billingCycleDay = 15,
            )
        assertEquals(LocalDate.of(2026, 3, 15), windowBeforeCycleDay.startDate)
        assertEquals(LocalDate.of(2026, 4, 14), windowBeforeCycleDay.endInclusiveDate)
        assertTrue(windowBeforeCycleDay.isCustomCycle)

        val windowOnCycleDay =
            CreditCardCycleCalculator.activeCycleWindow(
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 4, 15, 10, 0),
                billingCycleDay = 15,
            )
        assertEquals(LocalDate.of(2026, 4, 15), windowOnCycleDay.startDate)
        assertEquals(LocalDate.of(2026, 5, 14), windowOnCycleDay.endInclusiveDate)

        // Explicit total limit + available limit: 30k used of 150k = 20%
        val explicit =
            CreditCardUtilizationCalculator.compute(
                totalCreditLimitPaise = 15_000_000L,
                availableCreditLimitPaise = 12_000_000L,
                cycleTotalSpendPaise = 1_500_000L,
            )!!
        assertEquals(20, explicit.utilizationPercent)
        assertFalse(explicit.isInferredTotalLimit)

        // Explicit total limit without available limit falls back to cycle spend: 45k of 150k = 30%
        val explicitCycleFallback =
            CreditCardUtilizationCalculator.compute(
                totalCreditLimitPaise = 15_000_000L,
                availableCreditLimitPaise = null,
                cycleTotalSpendPaise = 4_500_000L,
            )!!
        assertEquals(30, explicitCycleFallback.utilizationPercent)
        assertFalse(explicitCycleFallback.isInferredTotalLimit)

        // Inferred total limit when only available limit (80k) + cycle spend (20k) exist -> 20%
        val inferred =
            CreditCardUtilizationCalculator.compute(
                totalCreditLimitPaise = null,
                availableCreditLimitPaise = 8_000_000L,
                cycleTotalSpendPaise = 2_000_000L,
            )!!
        assertEquals(10_000_000L, inferred.effectiveTotalLimitPaise)
        assertEquals(20, inferred.utilizationPercent)
        assertTrue(inferred.isInferredTotalLimit)
    }
}
