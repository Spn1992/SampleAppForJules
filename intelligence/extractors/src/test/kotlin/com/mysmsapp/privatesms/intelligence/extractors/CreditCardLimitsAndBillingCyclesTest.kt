package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.CreditCardCycleCalculator
import com.mysmsapp.privatesms.core.common.CreditCardUtilizationCalculator
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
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

    @Test
    @Suppress("LongMethod")
    fun `processCorpus preserves persisted card config recomputes custom cycle spend and drops absent accounts`() {
        val beforeCycleVisa =
            PassbookSmsRecord(
                smsId = "CC-FULL-0",
                senderAddress = "AX-HDFCBK-T",
                body =
                    "INR 2,500.00 spent on HDFC Visa Credit Card XX4821 at Uber. " +
                        "Avl Limit: INR 1,47,500.00. Total Credit Limit: INR 1,50,000.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 3, 10, 9, 0),
            )
        val inCycleMarchVisa =
            PassbookSmsRecord(
                smsId = "CC-FULL-1",
                senderAddress = "AX-HDFCBK-T",
                body =
                    "INR 5,000.00 spent on HDFC Visa Credit Card XX4821 at Amazon. " +
                        "Avl Limit: INR 1,42,500.00. Total Credit Limit: INR 1,50,000.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 3, 18, 12, 0),
            )
        val inCycleAprilVisa =
            PassbookSmsRecord(
                smsId = "CC-FULL-2",
                senderAddress = "AX-HDFCBK-T",
                body =
                    "INR 3,000.00 spent on HDFC Visa Credit Card XX4821 at Flipkart. " +
                        "Avl Limit: INR 1,39,500.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 16, 0),
            )
        val inCycleMarchRupayUpi =
            PassbookSmsRecord(
                smsId = "CC-FULL-RUPAY-1",
                senderAddress = "VM-SBICRD-T",
                body =
                    "INR 700.00 spent on SBI RuPay Credit Card XX9012 via UPI at Starbucks. " +
                        "RRN 640000000041. Avl Limit: INR 99,300.00. Total Limit: INR 1,00,000.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 3, 20, 11, 0),
            )
        val inCycleAprilRupayUpi =
            PassbookSmsRecord(
                smsId = "CC-FULL-RUPAY-2",
                senderAddress = "VM-SBICRD-T",
                body =
                    "INR 300.00 spent on SBI RuPay Credit Card XX9012 via UPI at BlueTokai. " +
                        "RRN 640000000042. Avl Limit: INR 99,000.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 4, 4, 10, 0),
            )

        val refTime = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 18, 0)
        val messages =
            listOf(
                beforeCycleVisa,
                inCycleMarchVisa,
                inCycleAprilVisa,
                inCycleMarchRupayUpi,
                inCycleAprilRupayUpi,
            )

        val visaPersisted =
            FinancialAccountRef(
                accountId = "credit_card_hdfc_credit_card_4821",
                institution = "HDFC Credit Card",
                displayName = "HDFC Credit Card ··4821",
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "4821",
                reportedBalancePaise = 99_999_900L, // Stale balance must not leak into full rebuild
                availableCreditLimitPaise = 1_000_000L, // Stale available limit must be recomputed from corpus
                totalCreditLimitPaise = 20_000_000L, // Manual override should win over SMS-extracted 15,000,000
                cycleUpiSpendPaise = 999_900L, // Stale spend must be recomputed, not maxOf'd
                cycleTotalSpendPaise = 999_900L,
                billingCycleDay = 15,
                lastSmsTimestampMillis = refTime + 10_000L, // Stale newer anchor must not override corpus anchor
                lastSmsId = "STALE-SMS",
            )
        val rupayPersistedWithoutManualLimit =
            FinancialAccountRef(
                accountId = "rupay_credit_card_sbi_rupay_card_9012",
                institution = "SBI RuPay Card",
                displayName = "SBI RuPay Card ··9012",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                last4 = "9012",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 5_000_000L,
                totalCreditLimitPaise = null, // Absent manual limit should fall back to SMS-extracted 10,000,000
                cycleUpiSpendPaise = 500_000L,
                cycleTotalSpendPaise = 500_000L,
                billingCycleDay = 15,
                lastSmsTimestampMillis = refTime + 10_000L,
                lastSmsId = "STALE-RUPAY",
            )
        val removedPersistedAccount =
            FinancialAccountRef(
                accountId = "credit_card_icici_credit_card_2290",
                institution = "ICICI Credit Card",
                displayName = "ICICI Credit Card ··2290",
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "2290",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 8_000_000L,
                totalCreditLimitPaise = 10_000_000L,
                cycleUpiSpendPaise = 0L,
                cycleTotalSpendPaise = 200_000L,
                billingCycleDay = 10,
                lastSmsTimestampMillis = refTime,
                lastSmsId = "REMOVED-SMS",
            )

        val rebuilt =
            ledgerEngine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = refTime,
                alreadyGated = true,
                persistedAccounts = listOf(visaPersisted, rupayPersistedWithoutManualLimit, removedPersistedAccount),
            )

        // Removed account absent from corpus must NOT be retained
        assertEquals(2, rebuilt.accounts.size)
        assertTrue(rebuilt.accounts.none { it.accountId == removedPersistedAccount.accountId })

        val visa = rebuilt.accounts.single { it.accountId == visaPersisted.accountId }
        assertEquals(15, visa.billingCycleDay)
        assertEquals(20_000_000L, visa.totalCreditLimitPaise)
        assertNull(visa.reportedBalancePaise)
        assertEquals(13_950_000L, visa.availableCreditLimitPaise)
        assertEquals(800_000L, visa.cycleTotalSpendPaise) // 5,000 (18 Mar) + 3,000 (5 Apr)
        assertEquals(0L, visa.cycleUpiSpendPaise)
        assertEquals("CC-FULL-2", visa.lastSmsId)

        val rupay = rebuilt.accounts.single { it.accountId == rupayPersistedWithoutManualLimit.accountId }
        assertEquals(15, rupay.billingCycleDay)
        assertEquals(10_000_000L, rupay.totalCreditLimitPaise) // Falls back to SMS-extracted limit
        assertEquals(9_900_000L, rupay.availableCreditLimitPaise)
        assertEquals(100_000L, rupay.cycleUpiSpendPaise) // 700 (20 Mar) + 300 (4 Apr)
        assertEquals(100_000L, rupay.cycleTotalSpendPaise)
        assertEquals("CC-FULL-RUPAY-2", rupay.lastSmsId)

        // Default behavior when persistedAccounts is omitted stays unchanged (calendar month, null cycle day, SMS limit)
        val defaultRebuilt =
            ledgerEngine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = refTime,
                alreadyGated = true,
            )
        val defaultVisa = defaultRebuilt.accounts.single { it.accountId == visaPersisted.accountId }
        assertNull(defaultVisa.billingCycleDay)
        assertEquals(15_000_000L, defaultVisa.totalCreditLimitPaise)
        assertEquals(300_000L, defaultVisa.cycleTotalSpendPaise) // April-only spend
    }

    @Test
    fun `recomputeAccountsFromPersistedRows preserves card config, rolls back anchors without maxOf, and applies overrides`() {
        val march18 = SamplePassbookCorpus.istEpochMillis(2026, 3, 18, 10, 0)
        val april05 = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 11, 0)
        val april06 = SamplePassbookCorpus.istEpochMillis(2026, 4, 6, 12, 0)
        val messages =
            listOf(
                hdfcVisaSms("CC-REC-1", "5,000.00", "Amazon", "1,45,000.00", march18),
                hdfcVisaSms("CC-REC-2", "3,000.00", "Flipkart", "1,42,000.00", april05),
                hdfcVisaSms("CC-REC-3", "2,000.00", "Swiggy", "1,40,000.00", april06),
            )
        val initialSummary = ledgerEngine.processCorpus(messages = messages, referenceTimeEpochMillis = april06, alreadyGated = true)
        val persistedCard =
            initialSummary.accounts.single().copy(
                totalCreditLimitPaise = 20_000_000L,
                billingCycleDay = 15,
                cycleTotalSpendPaise = 1_000_000L,
            )
        val remainingTxns = initialSummary.allTransactions.filter { it.sourceSmsId != "CC-REC-3" }
        val marchTxn = remainingTxns.single { it.sourceSmsId == "CC-REC-1" }
        val amountOverride =
            UserTransactionOverride(
                transactionId = marchTxn.id,
                overriddenState = null,
                overriddenMerchantName = null,
                updatedAtEpochMillis = april06 + 1_000L,
                overriddenAmountPaise = 450_000L,
            )

        val recomputed =
            ledgerEngine.recomputeAccountsFromPersistedRows(
                transactions = remainingTxns,
                persistedAccounts = listOf(persistedCard),
                userOverrides = mapOf(marchTxn.id to amountOverride),
                referenceTimeEpochMillis = april06 + 2_000L,
            )

        val card = recomputed.single()
        assertEquals(20_000_000L, card.totalCreditLimitPaise)
        assertEquals(15, card.billingCycleDay)
        // 4,500 (overridden March) + 3,000 (April) = 7,500; pruned 2,000 not retained via maxOf
        assertEquals(750_000L, card.cycleTotalSpendPaise)
        assertEquals("CC-REC-2", card.lastSmsId)
        assertEquals(april05, card.lastSmsTimestampMillis)
        assertEquals(14_200_000L, card.availableCreditLimitPaise)
        assertTrue(ledgerEngine.recomputeAccountsFromPersistedRows(emptyList(), listOf(persistedCard)).isEmpty())
    }

    @Test
    @Suppress("LongMethod")
    fun `buildSummaryFromPersistedRows allows cycle spend to decrease on cycle rollover and billing cycle day edit`() {
        val march18 = SamplePassbookCorpus.istEpochMillis(2026, 3, 18, 10, 0)
        val april05 = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 11, 0)
        val april16 = SamplePassbookCorpus.istEpochMillis(2026, 4, 16, 12, 0)
        val messages =
            listOf(
                hdfcVisaSms("CC-ROLL-1", "5,000.00", "Amazon", "1,45,000.00", march18),
                hdfcVisaSms("CC-ROLL-2", "3,000.00", "Flipkart", "1,42,000.00", april05),
                hdfcVisaSms("CC-ROLL-3", "1,200.00", "Swiggy", "1,40,800.00", april16),
            )
        val fullSummary = ledgerEngine.processCorpus(messages = messages, referenceTimeEpochMillis = april05, alreadyGated = true)
        val stalePersistedCard =
            fullSummary.accounts.single().copy(
                totalCreditLimitPaise = 15_000_000L,
                billingCycleDay = 15,
                cycleTotalSpendPaise = 800_000L, // March 18 + April 5
            )

        // Advance reference date to April 16 (past billingCycleDay 15): active cycle is 15 Apr – 14 May.
        // Spend must drop cleanly from 8,000 to 1,200 (not locked at 8,000 by maxOf).
        val rolledOverSummary =
            ledgerEngine.buildSummaryFromPersistedRows(
                transactions = fullSummary.allTransactions,
                accounts = listOf(stalePersistedCard),
                referenceTimeEpochMillis = april16,
            )
        val rolledOverCard = rolledOverSummary.accounts.single()
        assertEquals(120_000L, rolledOverCard.cycleTotalSpendPaise)

        // Edit billingCycleDay from 15 to 1 (calendar month April) while at April 5:
        // March 18 (5,000) falls outside 1 Apr – 30 Apr, so spend drops from 8,000 to 3,000.
        val editedCycleCard = stalePersistedCard.copy(billingCycleDay = 1)
        val editedCycleSummary =
            ledgerEngine.buildSummaryFromPersistedRows(
                transactions = fullSummary.allTransactions.filter { it.sourceSmsId != "CC-ROLL-3" },
                accounts = listOf(editedCycleCard),
                referenceTimeEpochMillis = april05,
            )
        assertEquals(300_000L, editedCycleSummary.accounts.single().cycleTotalSpendPaise)
    }

    @Test
    @Suppress("LongMethod")
    fun `buildSummaryFromPersistedRows uses live activeCycleTransactions over historical UI window and applies overrides`() {
        val jan10 = SamplePassbookCorpus.istEpochMillis(2026, 1, 10, 10, 0)
        val april05 = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 11, 0)
        val april08 = SamplePassbookCorpus.istEpochMillis(2026, 4, 8, 14, 0)
        val messages =
            listOf(
                hdfcVisaSms("CC-LIVE-JAN", "9,000.00", "Apple", "1,41,000.00", jan10),
                hdfcVisaSms("CC-LIVE-APR1", "4,000.00", "Amazon", "1,46,000.00", april05),
                PassbookSmsRecord(
                    smsId = "CC-LIVE-RUPAY",
                    senderAddress = "VM-SBICRD-T",
                    body =
                        "INR 750.00 spent on SBI RuPay Credit Card XX9012 via UPI at Starbucks. " +
                            "RRN 640000000088. Avl Limit: INR 99,250.00. Total Limit: INR 1,00,000.00.",
                    timestampEpochMillis = april08,
                ),
            )
        val fullSummary = ledgerEngine.processCorpus(messages = messages, referenceTimeEpochMillis = april08, alreadyGated = true)
        val janWindowOnly = fullSummary.allTransactions.filter { it.sourceSmsId == "CC-LIVE-JAN" }
        val activeCycleTxns = fullSummary.allTransactions.filter { it.sourceSmsId != "CC-LIVE-JAN" }
        val usdDebitInActiveCycle =
            activeCycleTxns.first { it.sourceSmsId == "CC-LIVE-APR1" }.copy(
                id = "txn_usd_active",
                sourceSmsId = "CC-LIVE-USD",
                amountPaise = 250_000L,
                currencyCode = "USD",
            )
        val janTxn = janWindowOnly.single()
        val aprTxn = activeCycleTxns.single { it.sourceSmsId == "CC-LIVE-APR1" }
        val overrides =
            mapOf(
                janTxn.id to
                    UserTransactionOverride(
                        transactionId = janTxn.id,
                        overriddenState = FinancialTransactionState.INTERNAL_TRANSFER,
                        overriddenMerchantName = null,
                        updatedAtEpochMillis = april08 + 1_000L,
                    ),
                aprTxn.id to
                    UserTransactionOverride(
                        transactionId = aprTxn.id,
                        overriddenState = null,
                        overriddenMerchantName = null,
                        updatedAtEpochMillis = april08 + 2_000L,
                        overriddenAmountPaise = 350_000L,
                    ),
            )

        val summary =
            ledgerEngine.buildSummaryFromPersistedRows(
                transactions = janWindowOnly,
                accounts = fullSummary.accounts,
                reminders = emptyList(),
                userOverrides = overrides,
                referenceTimeEpochMillis = april08,
                monthLabelOverride = "Jan 2026",
                activeCycleTransactions = activeCycleTxns + usdDebitInActiveCycle,
            )

        val hdfcCard = summary.accounts.single { it.last4 == "4821" }
        val sbiRupay = summary.accounts.single { it.last4 == "9012" }
        // Active cycle HDFC spend reflects overridden 3,500 INR (excluding Jan 9,000 and USD 2,500)
        assertEquals(350_000L, hdfcCard.cycleTotalSpendPaise)
        assertEquals(0L, hdfcCard.cycleUpiSpendPaise)
        // SBI RuPay has no transactions in Jan window, yet live active-cycle spend is 750 INR
        assertEquals(75_000L, sbiRupay.cycleTotalSpendPaise)
        assertEquals(75_000L, sbiRupay.cycleUpiSpendPaise)
    }

    private fun hdfcVisaSms(
        smsId: String,
        amount: String,
        merchant: String,
        avlLimit: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "AX-HDFCBK-T",
            body = "INR $amount spent on HDFC Visa Credit Card XX4821 at $merchant. Avl Limit: INR $avlLimit.",
            timestampEpochMillis = timestampEpochMillis,
        )
}
