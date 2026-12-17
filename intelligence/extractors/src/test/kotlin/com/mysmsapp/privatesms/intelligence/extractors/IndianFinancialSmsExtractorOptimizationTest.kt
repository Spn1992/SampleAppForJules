package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IndianFinancialSmsExtractorOptimizationTest {
    private val extractor = IndianFinancialSmsExtractor()
    private val engine = PassbookLedgerEngine(extractor = extractor)

    @Test
    fun `pre-guarded lowercase matching preserves mixed-case UMN merchant and rupee extraction`() {
        val mandate =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "umn-case",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "UPI AutoPay mandate registered for BESCOM Power up to max amount INR 15,000.00 " +
                            "from HDFC Bank A/c XX1234. UMN: AbCdEf1234@okhdfcbank. Amt not debited now.",
                    timestampEpochMillis = 1_764_920_000_000L,
                ),
            )
        assertNotNull(mandate)
        assertEquals(FinancialTransactionState.MANDATE_REGISTRATION, mandate!!.state)
        assertEquals("AbCdEf1234@okhdfcbank", mandate.umnOrMandateRef)
        assertEquals(1_500_000L, mandate.amountPaise)
        assertEquals("1234", mandate.last4)

        val rupeeDebit =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "rupee-debit",
                    senderAddress = "VM-ICICIB-T",
                    body =
                        "₹2,499.50 DEBITED from ICICI Bank a/c ending 7788 to Zomato Media " +
                            "via UPI. UTR: 634011223344. AVAILABLE BALANCE is ₹18,500.25",
                    timestampEpochMillis = 1_764_925_000_000L,
                ),
            )
        assertNotNull(rupeeDebit)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, rupeeDebit!!.state)
        assertEquals(249_950L, rupeeDebit.amountPaise)
        assertEquals(1_850_025L, rupeeDebit.reportedBalanceAfterPaise)
        assertEquals("7788", rupeeDebit.last4)
        assertEquals("634011223344", rupeeDebit.rrn)
        assertEquals("Zomato Media", rupeeDebit.merchantRaw)
    }

    @Test
    fun `pre-guarded extractor rejects non-currency promotional and pure OTP messages`() {
        assertNull(
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "no-curr",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Your debit card XX4821 has been dispatched via BlueDart.",
                    timestampEpochMillis = 1_764_920_000_000L,
                ),
            ),
        )
        assertNull(
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "promo-copy",
                    senderAddress = "AX-SHOPPY-S",
                    body = "Flash sale! Flat 50% off up to Rs. 1,000. Use code SAVE50. Shop now! T&C Apply",
                    timestampEpochMillis = 1_764_930_000_000L,
                ),
            ),
        )
        assertNull(
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "otp-amt",
                    senderAddress = "VM-HDFCBK-T",
                    body = "839201 is your OTP for transaction of INR 5,000.00 on Card XX4821. Do not share.",
                    timestampEpochMillis = 1_764_935_000_000L,
                ),
            ),
        )
    }

    @Test
    fun `2000-SMS Passbook rebuild completes well under latency budget`() {
        val seedCorpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val nonFinancialNoise =
            listOf(
                PassbookSmsRecord("noise-1", "+919876543210", "Hey, are we meeting for lunch today?", 1_764_000_000_000L),
                PassbookSmsRecord("noise-2", "VM-HDFCBK-T", "482910 is your OTP for NetBanking login. Do not share.", 1_764_000_010_000L),
                PassbookSmsRecord("noise-3", "AD-MYSHOP-P", "Mega sale! Flat 50% off Rs. 999. Use code SAVE50!", 1_764_000_020_000L),
                PassbookSmsRecord("noise-4", "AX-HDFCBK-S", "Your e-statement email preference has been updated.", 1_764_000_030_000L),
                PassbookSmsRecord(
                    "noise-5",
                    "AX-HDFCBK-S",
                    "Pre-approved Personal Loan of Rs. 5,00,000. Visit hdfcbk.io/pl",
                    1_764_000_040_000L,
                ),
            )
        val combined = seedCorpus + nonFinancialNoise
        val batch =
            List(2_000) { idx ->
                val template = combined[idx % combined.size]
                template.copy(
                    smsId = "perf-pb-$idx",
                    timestampEpochMillis = template.timestampEpochMillis + idx * 1_000L,
                )
            }

        // Warm up JIT
        engine.processCorpus(batch.take(500), referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS)

        val startNanos = System.nanoTime()
        val summary = engine.processCorpus(batch, referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0

        assertTrue("Expected extracted transactions from 2,000-SMS batch", summary.allTransactions.isNotEmpty())
        assertTrue(
            "Expected 2,000-SMS Passbook rebuild under 500 ms on CI hardware, took ${"%.2f".format(elapsedMs)} ms",
            elapsedMs < 500.0,
        )
    }
}
