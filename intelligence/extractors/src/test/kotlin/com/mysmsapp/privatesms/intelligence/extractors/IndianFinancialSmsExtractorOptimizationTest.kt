package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class IndianFinancialSmsExtractorOptimizationTest {
    private val extractor = IndianFinancialSmsExtractor()
    private val scorer = JointSmsScorer()
    private val engine = PassbookLedgerEngine(extractor = extractor, scorer = scorer)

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

    @Test
    fun `shared pre-normalized context matches single-message gating and extraction across corpus and edge cases`() {
        val edgeCases = buildSharedContextEdgeCases()
        val allCases = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus() + edgeCases
        for (sms in allCases) {
            val headerInfo = TraiHeaderParser.parse(sms.senderAddress)
            val senderHeader = extractor.parseTraiHeader(sms.senderAddress)
            val trimmed = sms.body.trim()
            val lower = trimmed.lowercase(Locale.ROOT)
            val incoming = IncomingSms(sms.smsId, sms.senderAddress, sms.body, sms.timestampEpochMillis)

            assertEquals(
                "Gating mismatch for ${sms.smsId}",
                scorer.shouldExcludeFromPassbook(incoming),
                scorer.shouldExcludeFromPassbook(incoming, headerInfo, lower),
            )
            assertEquals(
                "Extraction mismatch for ${sms.smsId}",
                extractor.extract(sms),
                extractor.extract(sms, senderHeader, trimmed, lower),
            )
        }

        val pnbTxn = extractor.extract(edgeCases[1])
        assertNotNull(pnbTxn)
        assertEquals("PNB Bank", pnbTxn!!.institution)

        val bobTxn = extractor.extract(edgeCases[2])
        assertNotNull(bobTxn)
        assertEquals("Bank of Baroda", bobTxn!!.institution)
        assertTrue("Expected 10-digit run in merchantRaw to be redacted", bobTxn.merchantRaw.contains("··3210"))

        engine.clearExtractionCache()
        val coldSummary = engine.processCorpus(allCases, referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS)
        val warmSummary = engine.processCorpus(allCases, referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS)
        assertEquals(coldSummary, warmSummary)
    }

    private fun buildSharedContextEdgeCases(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "edge-ws",
                senderAddress = "  ad-hdfcbk-t  ",
                body = "  INR 750.00 debited from HDFC Bank A/c XX4321 to Swiggy via UPI. Avl Bal: INR 12,000.00.  ",
                timestampEpochMillis = 1_764_940_000_000L,
            ),
            PassbookSmsRecord(
                smsId = "edge-pnb-word",
                senderAddress = "QP-GPAYIN-S",
                body = "INR 1,200.00 debited from PNB A/c XX5566 to Bobbin Crafts via UPI. UPI Ref 634011223355.",
                timestampEpochMillis = 1_764_941_000_000L,
            ),
            PassbookSmsRecord(
                smsId = "edge-bob-word",
                senderAddress = "QP-GPAYIN-S",
                body = "INR 900.00 debited from BOB A/c XX7788 to Merchant 9876543210 via UPI.",
                timestampEpochMillis = 1_764_942_000_000L,
            ),
            PassbookSmsRecord(
                smsId = "edge-10char-code",
                senderAddress = "AX-1234567890-T",
                body = "INR 300.00 used for Amazon at A/c XX1122. Avl Bal: INR 4,000.00. Avl Bal: INR 3,700.00.",
                timestampEpochMillis = 1_764_943_000_000L,
            ),
            PassbookSmsRecord(
                smsId = "edge-promo",
                senderAddress = "AD-MYSHOP-P",
                body = "Flat 50% off up to Rs. 500! Use code SAVE50.",
                timestampEpochMillis = 1_764_944_000_000L,
            ),
        )

    @Test
    fun `cold 2000-SMS Passbook rebuild median stays under 200 ms latency target`() {
        val seedCorpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val batch =
            List(2_000) { idx ->
                val template = seedCorpus[idx % seedCorpus.size]
                template.copy(
                    smsId = "cold-bench-$idx",
                    timestampEpochMillis = template.timestampEpochMillis + idx * 1_000L,
                )
            }

        // 2 warmup runs
        repeat(2) {
            engine.clearExtractionCache()
            engine.processCorpus(
                messages = batch,
                referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                alreadyGated = false,
            )
        }

        // 3 cold extractionCache trials with alreadyGated = false
        val trialMillis = DoubleArray(3)
        val trialSummaries = ArrayList<Int>(3)
        for (trial in 0 until 3) {
            engine.clearExtractionCache()
            val startNanos = System.nanoTime()
            val summary =
                engine.processCorpus(
                    messages = batch,
                    referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                    alreadyGated = false,
                )
            trialMillis[trial] = (System.nanoTime() - startNanos) / 1_000_000.0
            trialSummaries.add(summary.allTransactions.size)
        }

        val sorted = trialMillis.sorted()
        val medianMs = sorted[1]
        println(
            "Cold 2000-SMS processCorpus trials (ms): ${trialMillis.joinToString { "%.2f".format(it) }} | " +
                "median=${"%.2f".format(medianMs)} ms | visibleTxns=${trialSummaries.first()}",
        )

        assertTrue("Expected extracted transactions from 2,000-SMS corpus", trialSummaries.first() > 0)
        assertEquals(trialSummaries[0], trialSummaries[1])
        assertEquals(trialSummaries[0], trialSummaries[2])
        assertTrue(
            "Expected cold 2,000-SMS Passbook rebuild median under 200 ms, got ${"%.2f".format(medianMs)} ms",
            medianMs < 200.0,
        )
    }
}
