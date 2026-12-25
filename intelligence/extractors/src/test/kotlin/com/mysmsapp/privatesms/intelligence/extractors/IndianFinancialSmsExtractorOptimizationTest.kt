package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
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

    @Test
    fun `aho-corasick institution resolver outperforms legacy linear scan on fallback and non-matching inputs`() {
        val noHeader = TraiSenderHeader(dltPrefix = null, principalCode = "", categorySuffix = null)
        val samples =
            listOf(
                "inr 450.00 debited from local cooperative society a/c xx1234 to chai point via upi ref 641000000099.",
                "rs. 1,250.00 debited from a/c xx8811 to bobbin crafts store via upi ref 641000000100. avl bal rs 14,500.00.",
                "inr 8,000.00 debited from a/c xx5678 to cred.club@axisb for credit card bill payment. rrn 642000000002.",
                "inr 3,200.00 paid towards sbi card bill from unknown cooperative a/c xx9012 via upi ref 642000000005.",
                "inr 600.00 debited from india post payments bank a/c xx3311 to local grocer via upi ref 642000000009.",
                "rs. 920.00 debited from digibank a/c xx7744 to metro rail via upi ref 642000000010.",
                "inr 1,100.00 debited from kvb a/c xx4455 to fresh mart via upi ref 642000000011.",
                "inr 2,400.00 spent on bajaj finserv credit card xx6677 at croma electronics. avl limit inr 50,000.00.",
            )
        val expected = samples.map { legacyResolveBankByText(it) ?: IndianInstitutionResolver.UNKNOWN_BANK_LABEL }
        for (idx in samples.indices) {
            assertEquals(
                expected[idx],
                IndianInstitutionResolver.resolveInstitution(noHeader, samples[idx], AccountKind.BANK_ACCOUNT, isRuPay = false),
            )
        }
        val iterations = 1_500
        repeat(2) {
            runLegacyBankScan(samples, iterations)
            runOptimizedBankScan(noHeader, samples, iterations)
        }
        val legacyTrials = DoubleArray(5)
        val optimizedTrials = DoubleArray(5)
        for (t in 0 until 5) {
            val legacyStart = System.nanoTime()
            val legacyHits = runLegacyBankScan(samples, iterations)
            legacyTrials[t] = (System.nanoTime() - legacyStart) / 1_000_000.0

            val optStart = System.nanoTime()
            val optHits = runOptimizedBankScan(noHeader, samples, iterations)
            optimizedTrials[t] = (System.nanoTime() - optStart) / 1_000_000.0
            assertEquals(legacyHits, optHits)
        }
        val legacyMedian = legacyTrials.sorted()[2]
        val optimizedMedian = optimizedTrials.sorted()[2]
        println(
            "Institution resolver fallback benchmark (ms): legacyMedian=${"%.2f".format(legacyMedian)} | " +
                "ahoCorasickMedian=${"%.2f".format(optimizedMedian)} | speedup=${"%.2f".format(legacyMedian / optimizedMedian)}x",
        )
        assertTrue(
            "Expected Aho-Corasick median (${"%.2f".format(
                optimizedMedian,
            )} ms) < legacy linear median (${"%.2f".format(legacyMedian)} ms)",
            optimizedMedian < legacyMedian,
        )
    }

    private fun runLegacyBankScan(
        samples: List<String>,
        iterations: Int,
    ): Int {
        var resolvedCount = 0
        repeat(iterations) {
            for (body in samples) {
                if (legacyResolveBankByText(body) != null) resolvedCount++
            }
        }
        return resolvedCount
    }

    private fun runOptimizedBankScan(
        header: TraiSenderHeader,
        samples: List<String>,
        iterations: Int,
    ): Int {
        var resolvedCount = 0
        repeat(iterations) {
            for (body in samples) {
                val res = IndianInstitutionResolver.resolveInstitution(header, body, AccountKind.BANK_ACCOUNT, isRuPay = false)
                if (res != IndianInstitutionResolver.UNKNOWN_BANK_LABEL) resolvedCount++
            }
        }
        return resolvedCount
    }

    private fun legacyResolveBankByText(lower: String): String? {
        for (rule in legacyBankRules) {
            if (rule.matches(lower)) return rule.value
        }
        return null
    }

    private data class LegacyBankRule(
        val value: String,
        val tokens: List<String>,
        val wordRegex: Regex? = null,
        val exclusions: List<String> = emptyList(),
        val unconditionalToken: String? = null,
    ) {
        fun matches(lower: String): Boolean {
            if (unconditionalToken != null && lower.contains(unconditionalToken)) return true
            val tokenMatched = tokens.any { lower.contains(it) }
            if (!tokenMatched) return false
            if (wordRegex != null && !wordRegex.containsMatchIn(lower)) return false
            return exclusions.none { lower.contains(it) }
        }
    }

    private val legacyBankRules =
        listOf(
            LegacyBankRule("HDFC Bank", listOf("hdfc")),
            LegacyBankRule("ICICI Bank", listOf("icici")),
            LegacyBankRule("Kotak Bank", listOf("kotak")),
            LegacyBankRule("Axis Bank", listOf("axis"), exclusions = listOf("cred.club@axis")),
            LegacyBankRule("SBI Bank", listOf("sbi"), exclusions = listOf("sbicard@", "sbi card"), unconditionalToken = "state bank"),
            LegacyBankRule("PNB Bank", listOf("pnb"), wordRegex = Regex("\\bpnb\\b"), unconditionalToken = "punjab national"),
            LegacyBankRule("Bank of Baroda", listOf("bob"), wordRegex = Regex("\\bbob\\b"), unconditionalToken = "bank of baroda"),
            LegacyBankRule("Canara Bank", listOf("canara")),
            LegacyBankRule("Union Bank of India", listOf("union bank")),
            LegacyBankRule("Bank of India", listOf("bank of india")),
            LegacyBankRule("Indian Bank", listOf("indian bank")),
            LegacyBankRule("Central Bank of India", listOf("central bank")),
            LegacyBankRule("Indian Overseas Bank", listOf("iob"), wordRegex = Regex("\\biob\\b"), unconditionalToken = "indian overseas"),
            LegacyBankRule("UCO Bank", listOf("uco bank")),
            LegacyBankRule("Bank of Maharashtra", listOf("bank of maharashtra")),
            LegacyBankRule("IndusInd Bank", listOf("indusind")),
            LegacyBankRule("Yes Bank", listOf("yes bank")),
            LegacyBankRule("IDFC First Bank", listOf("idfc")),
            LegacyBankRule("Federal Bank", listOf("federal bank")),
            LegacyBankRule("RBL Bank", listOf("rbl bank")),
            LegacyBankRule("Bandhan Bank", listOf("bandhan")),
            LegacyBankRule("South Indian Bank", listOf("south indian bank")),
            LegacyBankRule("Karnataka Bank", listOf("karnataka bank")),
            LegacyBankRule("Karur Vysya Bank", listOf("kvb"), wordRegex = Regex("\\bkvb\\b"), unconditionalToken = "karur vysya"),
            LegacyBankRule("City Union Bank", listOf("city union bank")),
            LegacyBankRule("IDBI Bank", listOf("idbi")),
            LegacyBankRule("AU Small Finance Bank", listOf("au small finance", "au bank")),
            LegacyBankRule("Equitas Small Finance Bank", listOf("equitas")),
            LegacyBankRule("Ujjivan Small Finance Bank", listOf("ujjivan")),
            LegacyBankRule("Standard Chartered", listOf("standard chartered", "stanchart")),
            LegacyBankRule("HSBC", listOf("hsbc")),
            LegacyBankRule("Citibank", listOf("citibank", "citi bank")),
            LegacyBankRule("DBS Bank", listOf("dbs bank", "digibank")),
            LegacyBankRule("Airtel Payments Bank", listOf("airtel payments bank")),
            LegacyBankRule("Jio Payments Bank", listOf("jio payments bank")),
            LegacyBankRule("Paytm Payments Bank", listOf("paytm payments bank")),
            LegacyBankRule("India Post Payments Bank", listOf("india post payments", "ippb")),
        )
}
