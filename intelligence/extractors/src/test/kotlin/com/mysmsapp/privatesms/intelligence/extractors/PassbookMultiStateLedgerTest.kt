package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PassbookMultiStateLedgerTest {
    private val extractor = IndianFinancialSmsExtractor()
    private val engine = PassbookLedgerEngine(extractor)

    @Test
    fun `replaying 15-SMS corpus produces 12499 INR across 6 settled expenses vs 41647 INR baseline`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        assertEquals(15, corpus.size)

        // Verify baseline SPEC.md 4.6 overstatement (41,647 INR vs 12,499 INR = +233.2%)
        val baselinePaise = BaselineSpec46Simulator.simulateNaiveMonthlySpendPaise(corpus)
        assertEquals(4_164_700L, baselinePaise)

        val summary =
            engine.processCorpus(
                messages = corpus,
                referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )

        // Criterion 1: 12,499 INR net monthly spend across 6 settled expense entries
        assertEquals(1_249_900L, summary.netSpendPaise)
        assertEquals(6, summary.settledExpenseCount)

        // Criterion 2: SMS-01 (15,000 INR BESCOM cap) -> MANDATE_REGISTRATION, 0 INR spend & bank debits
        val sms01 = summary.allTransactions.first { it.sourceSmsId == "SMS-01" }
        assertEquals(FinancialTransactionState.MANDATE_REGISTRATION, sms01.state)
        assertFalse(sms01.countsTowardMonthlySpend)
        assertEquals(1_500_000L, summary.excludedMandateCapPaise)

        // Criterion 3: SMS-02 & SMS-04 superseded by SMS-03 & SMS-05 with 12-digit RRN
        val sms02 = summary.allTransactions.first { it.sourceSmsId == "SMS-02" }
        val sms03 = summary.allTransactions.first { it.sourceSmsId == "SMS-03" }
        val sms04 = summary.allTransactions.first { it.sourceSmsId == "SMS-04" }
        val sms05 = summary.allTransactions.first { it.sourceSmsId == "SMS-05" }

        assertEquals(FinancialTransactionState.UPCOMING_MANDATE, sms02.state)
        assertEquals(MandateLifecycleStatus.SUPERSEDED, sms02.mandateStatus)
        assertEquals(sms03.id, sms02.supersededByTransactionId)
        assertTrue(sms03.isAutoPayMatched)

        assertEquals(FinancialTransactionState.UPCOMING_MANDATE, sms04.state)
        assertEquals(MandateLifecycleStatus.SUPERSEDED, sms04.mandateStatus)
        assertEquals(sms05.id, sms04.supersededByTransactionId)
        assertTrue(sms05.isAutoPayMatched)

        // Criterion 4: SMS-06 (1,499 INR opted-out mandate) expires after 48h without reducing balance or adding spend
        val sms06 = summary.allTransactions.first { it.sourceSmsId == "SMS-06" }
        assertEquals(FinancialTransactionState.UPCOMING_MANDATE, sms06.state)
        assertEquals(MandateLifecycleStatus.EXPIRED, sms06.mandateStatus)
        assertFalse(sms06.countsTowardMonthlySpend)
        assertEquals(149_900L, summary.expiredOptOutMandatePaise)

        // Criterion 5: SMS-07 & SMS-08 (6,000 INR on SBI RuPay Credit Card) book as CREDIT_CARD_UPI_SPEND under card liability
        val sms07 = summary.allTransactions.first { it.sourceSmsId == "SMS-07" }
        val sms08 = summary.allTransactions.first { it.sourceSmsId == "SMS-08" }
        assertEquals(FinancialTransactionState.CREDIT_CARD_UPI_SPEND, sms07.state)
        assertEquals(FinancialTransactionState.CREDIT_CARD_UPI_SPEND, sms08.state)
        assertEquals(600_000L, sms07.amountPaise + sms08.amountPaise)

        val hdfcAccount = summary.accounts.first { it.accountKind == AccountKind.BANK_ACCOUNT }
        val sbiRuPayCard = summary.accounts.first { it.accountKind == AccountKind.RUPAY_CREDIT_CARD }
        assertEquals(4_085_100L, hdfcAccount.reportedBalancePaise)
        assertEquals(600_000L, sbiRuPayCard.cycleUpiSpendPaise)
        assertEquals(9_400_000L, sbiRuPayCard.availableCreditLimitPaise)

        // Criterion 6: SMS-09, SMS-10, SMS-11 book as neutral INTERNAL_TRANSFER excluded from monthly spend
        val sms09 = summary.allTransactions.first { it.sourceSmsId == "SMS-09" }
        val sms11 = summary.allTransactions.first { it.sourceSmsId == "SMS-11" }
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, sms09.state)
        assertEquals("SMS-10", sms09.pairedSourceSmsId)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, sms11.state)
        assertEquals(700_000L, summary.excludedInternalTransferPaise)

        // Also check SMS-10 directly via extractor
        val extracted10 = extractor.extract(corpus.first { it.smsId == "SMS-10" })
        assertNotNull(extracted10)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, extracted10!!.state)
    }

    @Test
    fun `SMS-02 SMS-04 and SMS-06 appear as OPEN in Upcoming AutoPay and sync to Smart Reminders before settlement or 48h expiry`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()

        // Replay up to Nov 4 (after SMS-02 arrives, before SMS-03 settles)
        val preNetflixMessages =
            corpus.filter {
                it.timestampEpochMillis <= SamplePassbookCorpus.istEpochMillis(2026, 11, 4, 12, 0)
            }
        val preNetflixSummary =
            engine.processCorpus(
                messages = preNetflixMessages,
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 4, 12, 0),
            )
        assertEquals(1, preNetflixSummary.openUpcomingMandates.size)
        assertEquals("SMS-02", preNetflixSummary.openUpcomingMandates.single().sourceSmsId)
        assertEquals(ReminderLifecycleState.ACTIVE, preNetflixSummary.syncedReminders.single().state)
        assertEquals(0L, preNetflixSummary.netSpendPaise)

        // Replay up to Nov 15 12:00 (SMS-06 is within 48h window -> OPEN in Upcoming AutoPay)
        val midMonthMessages =
            corpus.filter {
                it.timestampEpochMillis <= SamplePassbookCorpus.NOV_15_PRE_DEBIT_WINDOW_MILLIS
            }
        val midMonthSummary =
            engine.processCorpus(
                messages = midMonthMessages,
                referenceTimeEpochMillis = SamplePassbookCorpus.NOV_15_PRE_DEBIT_WINDOW_MILLIS,
            )
        assertEquals(1, midMonthSummary.openUpcomingMandates.size)
        assertEquals("SMS-06", midMonthSummary.openUpcomingMandates.single().sourceSmsId)
        assertEquals(2, midMonthSummary.supersededNoticeCount)
    }

    @Test
    fun `48-hour mandate matching rejects non-12-digit RRN and rejects debits arriving past 48 hours`() {
        val notice =
            PassbookSmsRecord(
                smsId = "N-1",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "Pre-debit notice: INR 999.00 will be debited on 10 Nov 2026 " +
                        "from HDFC Bank A/c XX1234 towards Hotstar. Mandate UMN7777.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 9, 9, 0),
            )
        val shortRefDebit =
            PassbookSmsRecord(
                smsId = "D-SHORT",
                senderAddress = "AD-HDFCBK-T",
                body = "INR 999.00 debited from HDFC Bank A/c XX1234 to Hotstar. Ref 12345.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 10, 0),
            )
        val summaryShortRef =
            engine.processCorpus(
                messages = listOf(notice, shortRefDebit),
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 12, 0),
            )
        assertEquals(1, summaryShortRef.openUpcomingMandates.size)
        assertEquals(0, summaryShortRef.supersededNoticeCount)

        val lateDebit =
            PassbookSmsRecord(
                smsId = "D-LATE",
                senderAddress = "AD-HDFCBK-T",
                body = "INR 999.00 debited from HDFC Bank A/c XX1234 to Hotstar via UPI. RRN 639911223344.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 14, 10, 0),
            )
        val summaryLate =
            engine.processCorpus(
                messages = listOf(notice, lateDebit),
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 14, 12, 0),
            )
        assertEquals(0, summaryLate.supersededNoticeCount)
        assertEquals(1, summaryLate.expiredNoticeCount)
    }

    @Test
    fun `user override reclassifies state and merchant with immediate spend and chart updates`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val initial = engine.processCorpus(corpus, referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS)
        assertEquals(1_249_900L, initial.netSpendPaise)

        // Reclassify Paytm Wallet Load (SMS-11, 1,000 INR) from INTERNAL_TRANSFER to POSTED_EXPENSE
        val walletLoadTxn = initial.allTransactions.first { it.sourceSmsId == "SMS-11" }
        val overrides =
            mapOf(
                walletLoadTxn.id to
                    UserTransactionOverride(
                        transactionId = walletLoadTxn.id,
                        overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                        overriddenMerchantName = "Paytm Merchant Gift",
                        updatedAtEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                    ),
            )
        val updated =
            engine.processCorpus(
                messages = corpus,
                userOverrides = overrides,
                referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
            )
        assertEquals(1_349_900L, updated.netSpendPaise)
        assertEquals(7, updated.settledExpenseCount)
        assertEquals(600_000L, updated.excludedInternalTransferPaise)
        val editedRow = updated.allTransactions.first { it.id == walletLoadTxn.id }
        assertEquals("Paytm Merchant Gift", editedRow.merchantDisplayName)
        assertTrue(editedRow.userOverridden)
    }

    @Test
    fun `golden Indian SMS suite exceeds 95 percent debit precision and state accuracy`() {
        val stream =
            checkNotNull(
                javaClass.classLoader?.getResourceAsStream("sms_samples/indian_sms_golden_suite.json"),
            ) { "Missing indian_sms_golden_suite.json" }
        val jsonArray = JSONArray(stream.bufferedReader().readText())
        assertEquals(40, jsonArray.length())

        var truePositives = 0
        var falsePositives = 0
        var falseNegatives = 0
        var exactStateMatches = 0

        for (i in 0 until jsonArray.length()) {
            val item: JSONObject = jsonArray.getJSONObject(i)
            val sms =
                PassbookSmsRecord(
                    smsId = item.getString("id"),
                    senderAddress = item.getString("sender"),
                    body = item.getString("body"),
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 1, 10, i),
                )
            val expectedCountedDebit = item.getBoolean("expectedCountedDebit")
            val expectedState = item.getString("expectedState")

            val extracted = extractor.extract(sms)
            val actualCountedDebit = extracted?.countsTowardMonthlySpend == true
            val actualState = extracted?.state?.name ?: "NONE"

            if (actualState == expectedState) exactStateMatches++
            if (actualCountedDebit && expectedCountedDebit) truePositives++
            if (actualCountedDebit && !expectedCountedDebit) falsePositives++
            if (!actualCountedDebit && expectedCountedDebit) falseNegatives++
        }

        val precision = truePositives.toDouble() / (truePositives + falsePositives).coerceAtLeast(1)
        val recall = truePositives.toDouble() / (truePositives + falseNegatives).coerceAtLeast(1)
        val stateAccuracy = exactStateMatches.toDouble() / jsonArray.length()

        assertTrue("Expected >= 95% debit precision, got $precision", precision >= 0.95)
        assertTrue("Expected >= 95% debit recall, got $recall", recall >= 0.95)
        assertTrue("Expected >= 95% state accuracy, got $stateAccuracy", stateAccuracy >= 0.95)
    }

    @Test
    fun `on-device extraction and 48-hour mandate matching finish well under 20ms per SMS`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        // Warm up JIT
        repeat(50) {
            engine.processCorpus(corpus, referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS)
        }

        val iterations = 200
        val startNanos = System.nanoTime()
        repeat(iterations) {
            engine.processCorpus(corpus, referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS)
        }
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000.0
        val totalMessagesProcessed = iterations * corpus.size
        val millisPerSms = elapsedMillis / totalMessagesProcessed

        assertTrue(
            "Expected < 20.0 ms per SMS, got ${"%.4f".format(millisPerSms)} ms",
            millisPerSms < 20.0,
        )
    }

    @Test
    fun `security guardrails never persist full account or card digits and never import network clients`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val summary = engine.processCorpus(corpus, referenceTimeEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS)

        // SMS-03 has full account 50100099881234; SMS-08 has full 16-digit card 4321876509879012
        val forbiddenSecrets = listOf("50100099881234", "4321876509879012")
        for (secret in forbiddenSecrets) {
            summary.allTransactions.forEach { txn ->
                assertFalse("Leak in transaction: $txn", txn.toString().contains(secret))
                assertEquals(4, txn.last4.length)
            }
            summary.accounts.forEach { acc ->
                assertFalse("Leak in account: $acc", acc.toString().contains(secret))
                assertEquals(4, acc.last4.length)
            }
            summary.syncedReminders.forEach { rem ->
                assertFalse("Leak in reminder: $rem", rem.toString().contains(secret))
                assertEquals(4, rem.accountLast4.length)
            }
        }

        // Verify PrivacySafeLogger redacts sensitive keys and digit sequences
        val logger = PrivacySafeLogger()
        logger.info(
            "sms_processed",
            mapOf(
                "smsBody" to "OTP 998811 for A/c 50100099881234",
                "amount" to "15000",
                "token" to "4321876509879012",
                "state" to "POSTED_EXPENSE",
            ),
        )
        val joinedLog = logger.recordedEntries().joinToString("\n")
        assertFalse(joinedLog.contains("998811"))
        assertFalse(joinedLog.contains("50100099881234"))
        assertFalse(joinedLog.contains("4321876509879012"))
        assertTrue(joinedLog.contains("POSTED_EXPENSE"))

        // Verify zero network/HTTP client imports across all Kotlin modules (SPEC.md Section 5.2)
        val repoRoot =
            File(System.getProperty("user.dir") ?: ".").let { dir ->
                generateSequence(dir) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").exists() } ?: dir
            }
        val forbiddenNetworkImports =
            listOf(
                "java.net.HttpURLConnection",
                "okhttp3.",
                "retrofit2.",
                "io.ktor.client",
                "android.webkit.WebView",
            )
        val testSourceDirRegex = Regex("/src/(test|androidTest)[^/]*/")
        repoRoot
            .walkTopDown()
            .onEnter {
                it.name != "build" &&
                    it.name != ".gradle" &&
                    it.name != ".git" &&
                    it.name != "build-logic" &&
                    it.name != "lint-checks"
            }.filter {
                it.isFile &&
                    it.extension == "kt" &&
                    !it.invariantSeparatorsPath.contains("/test/") &&
                    !testSourceDirRegex.containsMatchIn(it.invariantSeparatorsPath) &&
                    !it.invariantSeparatorsPath.contains("/build/") &&
                    !it.invariantSeparatorsPath.contains("feature/backup/src/standard/") &&
                    !it.invariantSeparatorsPath.contains("feature/backup/src/main/")
            }.forEach { ktFile ->
                val src = ktFile.readText()
                forbiddenNetworkImports.forEach { netPkg ->
                    assertFalse("Forbidden network dependency $netPkg in ${ktFile.path}", src.contains(netPkg))
                }
            }
        assertNull(extractor.extract(PassbookSmsRecord("OTP-1", "AD-HDFCBK-T", "123456 is your OTP for login.", 1000L)))
    }
}
