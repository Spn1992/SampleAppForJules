package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.TransactionDirection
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
import java.time.YearMonth

@Suppress("LargeClass")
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
        assertEquals(149_900L, summary.expiredMandates.sumOf { it.amountPaise })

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
        assertEquals(2, midMonthSummary.allTransactions.count { it.mandateStatus == MandateLifecycleStatus.SUPERSEDED })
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
        assertEquals(0, summaryShortRef.allTransactions.count { it.mandateStatus == MandateLifecycleStatus.SUPERSEDED })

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
        assertEquals(0, summaryLate.allTransactions.count { it.mandateStatus == MandateLifecycleStatus.SUPERSEDED })
        assertEquals(1, summaryLate.expiredMandates.size)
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
    @Suppress("LongMethod")
    fun `merchant rename on POSTED_EXPENSE credit row preserves CREDIT direction and does not inflate net spend`() {
        val refTime = SamplePassbookCorpus.istEpochMillis(2026, 11, 20, 12, 0)
        val debitSms =
            PassbookSmsRecord(
                smsId = "CREDIT-REG-DEBIT",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 1,500.00 debited from HDFC Bank A/c XX1234 to Swiggy via UPI. " +
                        "UPI Ref 631099887766. Avl Bal: INR 48,500.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 10, 0),
            )
        val creditSms =
            PassbookSmsRecord(
                smsId = "CREDIT-REG-SALARY",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 50,000.00 credited to HDFC Bank A/c XX1234 from ACME CORP PAYROLL. " +
                        "Avl Bal: INR 98,500.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 9, 0),
            )
        val messages = listOf(debitSms, creditSms)
        val initial = engine.processCorpus(messages = messages, referenceTimeEpochMillis = refTime)
        val creditTxn = initial.allTransactions.first { it.sourceSmsId == "CREDIT-REG-SALARY" }
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, creditTxn.state)
        assertEquals(TransactionDirection.CREDIT, creditTxn.direction)
        assertEquals(150_000L, initial.netSpendPaise)

        // Rename merchant while keeping POSTED_EXPENSE state
        val renameOverrides =
            mapOf(
                creditTxn.id to
                    UserTransactionOverride(
                        transactionId = creditTxn.id,
                        overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                        overriddenMerchantName = "Acme Monthly Salary",
                        updatedAtEpochMillis = refTime,
                    ),
            )
        val renamed =
            engine.processCorpus(
                messages = messages,
                userOverrides = renameOverrides,
                referenceTimeEpochMillis = refTime,
            )
        val renamedCredit = renamed.allTransactions.first { it.id == creditTxn.id }
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, renamedCredit.state)
        assertEquals(TransactionDirection.CREDIT, renamedCredit.direction)
        assertEquals("Acme Monthly Salary", renamedCredit.merchantDisplayName)
        assertFalse(renamedCredit.countsTowardMonthlySpend)
        assertEquals(150_000L, renamed.netSpendPaise)
        assertEquals(1, renamed.settledExpenseCount)

        // Round-trip CREDIT row through INTERNAL_TRANSFER and back to POSTED_EXPENSE
        val transferOverride =
            mapOf(
                creditTxn.id to
                    UserTransactionOverride(
                        transactionId = creditTxn.id,
                        overriddenState = FinancialTransactionState.INTERNAL_TRANSFER,
                        overriddenMerchantName = "Acme Monthly Salary",
                        updatedAtEpochMillis = refTime,
                    ),
            )
        val asTransfer = engine.processCorpus(messages, userOverrides = transferOverride, referenceTimeEpochMillis = refTime)
        val transferCredit = asTransfer.allTransactions.first { it.id == creditTxn.id }
        assertEquals(TransactionDirection.CREDIT, transferCredit.direction)
        val backToPosted =
            engine.buildSummaryFromPersistedRows(
                transactions = asTransfer.allTransactions,
                accounts = asTransfer.accounts,
                reminders = asTransfer.syncedReminders,
                userOverrides = renameOverrides,
                referenceTimeEpochMillis = refTime,
            )
        val restoredCredit = backToPosted.allTransactions.first { it.id == creditTxn.id }
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, restoredCredit.state)
        assertEquals(TransactionDirection.CREDIT, restoredCredit.direction)
        assertEquals(150_000L, backToPosted.netSpendPaise)

        // Explicit reclassification to CREDIT_CARD_UPI_SPEND maps to DEBIT, and mandate states map to NOTICE
        val cardOverride =
            mapOf(
                creditTxn.id to
                    UserTransactionOverride(
                        transactionId = creditTxn.id,
                        overriddenState = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                        overriddenMerchantName = null,
                        updatedAtEpochMillis = refTime,
                    ),
            )
        val asCard = engine.processCorpus(messages, userOverrides = cardOverride, referenceTimeEpochMillis = refTime)
        assertEquals(TransactionDirection.DEBIT, asCard.allTransactions.first { it.id == creditTxn.id }.direction)

        val mandateOverride =
            mapOf(
                creditTxn.id to
                    UserTransactionOverride(
                        transactionId = creditTxn.id,
                        overriddenState = FinancialTransactionState.UPCOMING_MANDATE,
                        overriddenMerchantName = null,
                        updatedAtEpochMillis = refTime,
                    ),
            )
        val asMandate = engine.processCorpus(messages, userOverrides = mandateOverride, referenceTimeEpochMillis = refTime)
        assertEquals(TransactionDirection.NOTICE, asMandate.allTransactions.first { it.id == creditTxn.id }.direction)
    }

    @Test
    fun `golden Indian SMS suite exceeds 95 percent debit precision and state accuracy`() {
        val stream =
            checkNotNull(
                javaClass.classLoader?.getResourceAsStream("sms_samples/indian_sms_golden_suite.json"),
            ) { "Missing indian_sms_golden_suite.json" }
        val jsonArray = JSONArray(stream.bufferedReader().readText())
        assertEquals(52, jsonArray.length())

        var truePositives = 0
        var falsePositives = 0
        var falseNegatives = 0
        var exactStateMatches = 0

        for (i in 0 until jsonArray.length()) {
            val item: JSONObject = jsonArray.getJSONObject(i)
            val id = item.getString("id")
            val sms =
                PassbookSmsRecord(
                    smsId = id,
                    senderAddress = item.getString("sender"),
                    body = item.getString("body"),
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 1, 10, i % 60),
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

            assertGoldenCaseAttribution(item, id, extracted)
        }

        val precision = truePositives.toDouble() / (truePositives + falsePositives).coerceAtLeast(1)
        val recall = truePositives.toDouble() / (truePositives + falseNegatives).coerceAtLeast(1)
        val stateAccuracy = exactStateMatches.toDouble() / jsonArray.length()

        assertTrue("Expected >= 95% debit precision, got $precision", precision >= 0.95)
        assertTrue("Expected >= 95% debit recall, got $recall", recall >= 0.95)
        assertTrue("Expected >= 95% state accuracy, got $stateAccuracy", stateAccuracy >= 0.95)
    }

    private fun assertGoldenCaseAttribution(
        item: JSONObject,
        id: String,
        extracted: com.mysmsapp.privatesms.core.model.FinancialTransaction?,
    ) {
        if (item.has("expectedInstitution")) {
            assertEquals("Institution mismatch for $id", item.getString("expectedInstitution"), extracted?.institution)
        }
        if (item.has("expectedCounterpartyAccountId")) {
            assertEquals(
                "Counterparty account mismatch for $id",
                item.getString("expectedCounterpartyAccountId"),
                extracted?.counterpartyAccountId,
            )
        }
        if (item.has("expectedMerchantDisplayName")) {
            assertEquals(
                "Merchant display name mismatch for $id",
                item.getString("expectedMerchantDisplayName"),
                extracted?.merchantDisplayName,
            )
        }
        if (item.has("expectedPaymentRail")) {
            assertEquals(
                "Payment rail mismatch for $id",
                item.getString("expectedPaymentRail"),
                extracted?.paymentRail?.name,
            )
        }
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

    @Test
    fun `monthly net spend and paired summary totals filter strictly to target month across multi-month and boundary timestamps`() {
        val messages = buildMultiMonthBoundaryCorpus()
        val decRefTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 15, 18, 0)
        val decSummary = engine.processCorpus(messages = messages, referenceTimeEpochMillis = decRefTime)

        assertEquals("Dec 2026", decSummary.monthLabel)
        assertEquals(450_000L, decSummary.netSpendPaise)
        assertEquals(3, decSummary.settledExpenseCount)
        assertEquals(300_000L, decSummary.excludedInternalTransferPaise)
        assertEquals(1_500_000L, decSummary.excludedMandateCapPaise)
        assertEquals(11, decSummary.allTransactions.size)
        assertEquals(2, decSummary.accounts.size)

        val bucketByKey = decSummary.spendChartBuckets.associateBy { it.key }
        assertEquals(0L, bucketByKey.getValue("autopay_settled").amountPaise)
        assertEquals(250_000L, bucketByKey.getValue("rupay_credit_upi").amountPaise)
        assertEquals(200_000L, bucketByKey.getValue("direct_bank_wallet").amountPaise)

        val persistedDecSummary =
            engine.buildSummaryFromPersistedRows(
                transactions = decSummary.allTransactions,
                accounts = decSummary.accounts,
                reminders = decSummary.syncedReminders,
                referenceTimeEpochMillis = decRefTime,
            )
        assertEquals(decSummary, persistedDecSummary)

        val novSummary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 12, 0),
            )
        assertEquals("Nov 2026", novSummary.monthLabel)
        assertEquals(225_000L, novSummary.netSpendPaise)
        assertEquals(2, novSummary.settledExpenseCount)
        assertEquals(400_000L, novSummary.excludedInternalTransferPaise)
        assertEquals(1_000_000L, novSummary.excludedMandateCapPaise)

        val janSummary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2027, 1, 5, 12, 0),
            )
        assertEquals("Jan 2027", janSummary.monthLabel)
        assertEquals(60_000L, janSummary.netSpendPaise)
        assertEquals(1, janSummary.settledExpenseCount)
        assertEquals(0L, janSummary.excludedInternalTransferPaise)
        assertEquals(0L, janSummary.excludedMandateCapPaise)

        val overrideNovSummary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = decRefTime,
                monthLabelOverride = "Nov 2026",
            )
        assertEquals("Nov 2026", overrideNovSummary.monthLabel)
        assertEquals(225_000L, overrideNovSummary.netSpendPaise)
        assertEquals(2, overrideNovSummary.settledExpenseCount)
    }

    private fun buildMultiMonthBoundaryCorpus(): List<PassbookSmsRecord> {
        val (decStart, janStart) = SmsDateFormatter.monthEpochBounds(YearMonth.of(2026, 12))
        return listOf(
            hdfcDebitSms(
                "DEC25-EXP",
                "900.00",
                "Swiggy",
                "535011110001",
                "50,000.00",
                SamplePassbookCorpus.istEpochMillis(2025, 12, 15, 10, 0),
            ),
            hdfcDebitSms(
                "NOV26-EXP",
                "1,500.00",
                "DMart",
                "631511110002",
                "48,500.00",
                SamplePassbookCorpus.istEpochMillis(2026, 11, 15, 10, 0),
            ),
            hdfcWalletLoadSms(
                "NOV26-XFER",
                "4,000.00",
                "631611110003",
                "44,500.00",
                SamplePassbookCorpus.istEpochMillis(2026, 11, 16, 11, 0),
            ),
            hdfcMandateCapSms("NOV26-CAP", "10,000.00", "BESCOM1111", SamplePassbookCorpus.istEpochMillis(2026, 11, 17, 12, 0)),
            hdfcDebitSms("NOV26-END-BOUNDARY", "750.00", "BigBasket", "633411110004", "43,750.00", decStart - 1L),
            hdfcDebitSms("DEC26-START-BOUNDARY", "1,200.00", "Swiggy", "633511110005", "42,550.00", decStart),
            PassbookSmsRecord(
                smsId = "DEC26-RUPAY",
                senderAddress = "VM-SBICRD-T",
                body =
                    "INR 2,500.00 spent on SBI RuPay Credit Card XX9012 via UPI at DMart. " +
                        "UPI Ref 634911110006. Avl Limit: INR 97,500.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 15, 14, 30),
            ),
            hdfcWalletLoadSms(
                "DEC26-XFER",
                "3,000.00",
                "635011110007",
                "39,550.00",
                SamplePassbookCorpus.istEpochMillis(2026, 12, 16, 15, 0),
            ),
            hdfcMandateCapSms("DEC26-CAP", "15,000.00", "BESCOM2222", SamplePassbookCorpus.istEpochMillis(2026, 12, 17, 16, 0)),
            hdfcDebitSms("DEC26-END-BOUNDARY", "800.00", "Namma Metro", "636511110008", "38,750.00", janStart - 1L),
            hdfcDebitSms("JAN27-START-BOUNDARY", "600.00", "BigBasket", "700111110009", "38,150.00", janStart),
        )
    }

    @Suppress("LongParameterList")
    private fun hdfcDebitSms(
        smsId: String,
        amount: String,
        merchant: String,
        rrn: String,
        balance: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "AD-HDFCBK-T",
            body = "INR $amount debited from HDFC Bank A/c XX1234 to $merchant via UPI. UPI Ref $rrn. Avl Bal: INR $balance.",
            timestampEpochMillis = timestampEpochMillis,
        )

    private fun hdfcWalletLoadSms(
        smsId: String,
        amount: String,
        rrn: String,
        balance: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "AD-HDFCBK-T",
            body =
                "INR $amount debited from HDFC Bank A/c XX1234 to paytmaddmoney@paytm " +
                    "for Paytm Wallet Load. UPI Ref $rrn. Avl Bal: INR $balance.",
            timestampEpochMillis = timestampEpochMillis,
        )

    private fun hdfcMandateCapSms(
        smsId: String,
        capAmount: String,
        umnPrefix: String,
        timestampEpochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "AD-HDFCBK-T",
            body =
                "UPI AutoPay mandate registered for BESCOM up to max amount INR $capAmount " +
                    "from HDFC Bank A/c XX1234. UMN: $umnPrefix@okhdfcbank. Amt not debited now.",
            timestampEpochMillis = timestampEpochMillis,
        )

    @Test
    fun `cross-month 48-hour AutoPay notice on Nov 30 matches Dec 1 debit and counts in Dec 2026 AutoPay spend`() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "NOV30-NOTICE",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "Pre-debit notification: INR 649.00 will be debited on 01 Dec 2026 " +
                            "from HDFC Bank A/c XX1234 towards Netflix AutoPay. Mandate Ref: UMN1122@okhdfcbank.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 9, 0),
                ),
                PassbookSmsRecord(
                    smsId = "DEC01-DEBIT",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "INR 649.00 debited from HDFC Bank A/c XX1234 to Netflix Entertainment Pvt Ltd " +
                            "via UPI AutoPay. UPI Ref 633599887766. Avl Bal: INR 52,000.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 1, 9, 30),
                ),
            )

        val decSummary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 2, 12, 0),
            )
        assertEquals("Dec 2026", decSummary.monthLabel)
        assertEquals(64_900L, decSummary.netSpendPaise)
        assertEquals(1, decSummary.settledExpenseCount)
        assertEquals(1, decSummary.allTransactions.count { it.mandateStatus == MandateLifecycleStatus.SUPERSEDED })
        val autoPayBucket = decSummary.spendChartBuckets.first { it.key == "autopay_settled" }
        assertEquals(64_900L, autoPayBucket.amountPaise)
    }

    @Test
    @Suppress("LongMethod")
    fun `pairs UPI IMPS and NEFT bank self-transfers updates both balances and excludes spend and income`() {
        val baseTime = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 10, 0)
        val hourMs = 60L * 60L * 1000L
        val messages =
            listOf(
                // 1. UPI self-transfer matched by exact 12-digit RRN (HDFC -> SBI)
                PassbookSmsRecord(
                    smsId = "SELF-UPI-DEBIT",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "INR 12,500.00 debited from HDFC Bank A/c XX1234 to Self SBI via UPI. " +
                            "UPI Ref 631011223344. Avl Bal: INR 87,500.00.",
                    timestampEpochMillis = baseTime,
                ),
                PassbookSmsRecord(
                    smsId = "SELF-UPI-CREDIT",
                    senderAddress = "VM-SBIINB-T",
                    body =
                        "INR 12,500.00 credited to SBI A/c XX5678 via UPI. " +
                            "UPI Ref 631011223344. Avl Bal: INR 42,500.00.",
                    timestampEpochMillis = baseTime + 2 * 60_000L,
                ),
                // 2. IMPS self-transfer matched by 24h time window fallback (no RRN, ICICI -> Axis)
                PassbookSmsRecord(
                    smsId = "SELF-IMPS-DEBIT",
                    senderAddress = "AD-ICICIB-T",
                    body =
                        "INR 8,000.00 debited from ICICI Bank A/c XX3344 via IMPS to Self Axis. " +
                            "Avl Bal: INR 32,000.00.",
                    timestampEpochMillis = baseTime + 2 * hourMs,
                ),
                PassbookSmsRecord(
                    smsId = "SELF-IMPS-CREDIT",
                    senderAddress = "AD-AXISBK-T",
                    body =
                        "INR 8,000.00 credited to Axis Bank A/c XX7788 via IMPS from Self ICICI. " +
                            "Avl Bal: INR 18,000.00.",
                    timestampEpochMillis = baseTime + 3 * hourMs,
                ),
                // 3. NEFT self-transfer arriving in reverse order (credit before debit within 24h)
                PassbookSmsRecord(
                    smsId = "SELF-NEFT-CREDIT",
                    senderAddress = "VM-SBIINB-T",
                    body =
                        "INR 25,000.00 credited to SBI A/c XX5678 via NEFT from HDFC Self. " +
                            "Avl Bal: INR 67,500.00.",
                    timestampEpochMillis = baseTime + 6 * hourMs,
                ),
                PassbookSmsRecord(
                    smsId = "SELF-NEFT-DEBIT",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "INR 25,000.00 debited from HDFC Bank A/c XX1234 via NEFT to SBI Self. " +
                            "Avl Bal: INR 62,500.00.",
                    timestampEpochMillis = baseTime + 6 * hourMs + 5 * 60_000L,
                ),
            )

        val summary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = baseTime + 12 * hourMs,
                monthLabelOverride = "Nov 2026",
            )

        // Zero net spend, zero income credits, and only 3 visible primary rows (secondary credit legs hidden)
        assertEquals(0L, summary.netSpendPaise)
        assertEquals(0, summary.settledExpenseCount)
        assertEquals(0, summary.allTransactions.count { it.countsTowardMonthlyIncome })
        assertEquals(3, summary.allTransactions.size)
        assertEquals(4_550_000L, summary.excludedInternalTransferPaise)

        val upiPrimary = summary.allTransactions.first { it.sourceSmsId == "SELF-UPI-DEBIT" }
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, upiPrimary.state)
        assertEquals("SELF-UPI-CREDIT", upiPrimary.pairedSourceSmsId)
        assertEquals("5678", upiPrimary.counterpartyLast4)
        assertNotNull(upiPrimary.counterpartyAccountId)

        val impsPrimary = summary.allTransactions.first { it.sourceSmsId == "SELF-IMPS-DEBIT" }
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, impsPrimary.state)
        assertEquals("SELF-IMPS-CREDIT", impsPrimary.pairedSourceSmsId)
        assertEquals("7788", impsPrimary.counterpartyLast4)

        val neftPrimary = summary.allTransactions.first { it.sourceSmsId == "SELF-NEFT-DEBIT" }
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, neftPrimary.state)
        assertEquals("SELF-NEFT-CREDIT", neftPrimary.pairedSourceSmsId)
        assertEquals("5678", neftPrimary.counterpartyLast4)

        // All 4 bank accounts retain their latest reportedBalancePaise even though secondary credit rows are hidden
        val balancesByLast4 = summary.accounts.associate { it.last4 to it.reportedBalancePaise }
        assertEquals(6_250_000L, balancesByLast4["1234"])
        assertEquals(6_750_000L, balancesByLast4["5678"])
        assertEquals(3_200_000L, balancesByLast4["3344"])
        assertEquals(1_800_000L, balancesByLast4["7788"])
    }

    @Test
    @Suppress("LongMethod")
    fun `bank self-transfer pairing rejects false-positive boundaries`() {
        val baseTime = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 10, 0)
        val hourMs = 60L * 60L * 1000L

        // 1. Different amount
        val diffAmount =
            engine.processCorpus(
                messages =
                    listOf(
                        PassbookSmsRecord(
                            smsId = "FP-AMT-D",
                            senderAddress = "AD-HDFCBK-T",
                            body = "INR 5,000.00 debited from HDFC Bank A/c XX1234 via UPI. Avl Bal: INR 45,000.00.",
                            timestampEpochMillis = baseTime,
                        ),
                        PassbookSmsRecord(
                            smsId = "FP-AMT-C",
                            senderAddress = "VM-SBIINB-T",
                            body = "INR 5,001.00 credited to SBI A/c XX5678 via UPI. Avl Bal: INR 55,001.00.",
                            timestampEpochMillis = baseTime + 60_000L,
                        ),
                    ),
                referenceTimeEpochMillis = baseTime + hourMs,
            )
        assertEquals(2, diffAmount.allTransactions.size)
        assertEquals(500_000L, diffAmount.netSpendPaise)
        assertTrue(diffAmount.allTransactions.all { it.state == FinancialTransactionState.POSTED_EXPENSE })

        // 2. Different currency
        val diffCurrency =
            engine.processCorpus(
                messages =
                    listOf(
                        PassbookSmsRecord(
                            smsId = "FP-CUR-D",
                            senderAddress = "AD-HDFCBK-T",
                            body = "USD 100.00 debited from HDFC Bank A/c XX1234 via UPI.",
                            timestampEpochMillis = baseTime,
                        ),
                        PassbookSmsRecord(
                            smsId = "FP-CUR-C",
                            senderAddress = "VM-SBIINB-T",
                            body = "INR 100.00 credited to SBI A/c XX5678 via UPI.",
                            timestampEpochMillis = baseTime + 60_000L,
                        ),
                    ),
                referenceTimeEpochMillis = baseTime + hourMs,
            )
        assertEquals(2, diffCurrency.allTransactions.size)
        assertTrue(diffCurrency.allTransactions.all { it.state == FinancialTransactionState.POSTED_EXPENSE })

        // 3. > 24 hours apart without shared 12-digit RRN
        val over24h =
            engine.processCorpus(
                messages =
                    listOf(
                        PassbookSmsRecord(
                            smsId = "FP-24H-D",
                            senderAddress = "AD-HDFCBK-T",
                            body = "INR 4,000.00 debited from HDFC Bank A/c XX1234 via IMPS.",
                            timestampEpochMillis = baseTime,
                        ),
                        PassbookSmsRecord(
                            smsId = "FP-24H-C",
                            senderAddress = "VM-SBIINB-T",
                            body = "INR 4,000.00 credited to SBI A/c XX5678 via IMPS.",
                            timestampEpochMillis = baseTime + 24 * hourMs + 60_000L,
                        ),
                    ),
                referenceTimeEpochMillis = baseTime + 30 * hourMs,
            )
        assertEquals(2, over24h.allTransactions.size)
        assertEquals(400_000L, over24h.netSpendPaise)
        assertTrue(over24h.allTransactions.all { it.state == FinancialTransactionState.POSTED_EXPENSE })

        // 4. Same bank account debit and credit
        val sameAccount =
            engine.processCorpus(
                messages =
                    listOf(
                        PassbookSmsRecord(
                            smsId = "FP-SAME-D",
                            senderAddress = "AD-HDFCBK-T",
                            body = "INR 3,000.00 debited from HDFC Bank A/c XX1234 via UPI. UPI Ref 631022334455.",
                            timestampEpochMillis = baseTime,
                        ),
                        PassbookSmsRecord(
                            smsId = "FP-SAME-C",
                            senderAddress = "AD-HDFCBK-T",
                            body = "INR 3,000.00 credited to HDFC Bank A/c XX1234 via UPI. UPI Ref 631022334455.",
                            timestampEpochMillis = baseTime + 60_000L,
                        ),
                    ),
                referenceTimeEpochMillis = baseTime + hourMs,
            )
        assertEquals(2, sameAccount.allTransactions.size)
        assertEquals(300_000L, sameAccount.netSpendPaise)
        assertTrue(sameAccount.allTransactions.all { it.state == FinancialTransactionState.POSTED_EXPENSE })

        // 5. Refund / reversal credit must never pair as self-transfer
        val refundCredit =
            engine.processCorpus(
                messages =
                    listOf(
                        PassbookSmsRecord(
                            smsId = "FP-REF-D",
                            senderAddress = "AD-HDFCBK-T",
                            body = "INR 1,500.00 debited from HDFC Bank A/c XX1234 to Amazon via UPI.",
                            timestampEpochMillis = baseTime,
                        ),
                        PassbookSmsRecord(
                            smsId = "FP-REF-C",
                            senderAddress = "VM-SBIINB-T",
                            body = "INR 1,500.00 credited to SBI A/c XX5678 from Amazon Refund via UPI.",
                            timestampEpochMillis = baseTime + 10 * 60_000L,
                        ),
                    ),
                referenceTimeEpochMillis = baseTime + hourMs,
            )
        assertEquals(2, refundCredit.allTransactions.size)
        assertEquals(150_000L, refundCredit.netSpendPaise)
        assertTrue(refundCredit.allTransactions.all { it.state == FinancialTransactionState.POSTED_EXPENSE })

        // 6. Conflicting 12-digit RRNs within 24h must not pair
        val conflictingRrns =
            engine.processCorpus(
                messages =
                    listOf(
                        PassbookSmsRecord(
                            smsId = "FP-RRN-D",
                            senderAddress = "AD-HDFCBK-T",
                            body = "INR 2,000.00 debited from HDFC Bank A/c XX1234 via UPI. UPI Ref 631099001122.",
                            timestampEpochMillis = baseTime,
                        ),
                        PassbookSmsRecord(
                            smsId = "FP-RRN-C",
                            senderAddress = "VM-SBIINB-T",
                            body = "INR 2,000.00 credited to SBI A/c XX5678 via UPI. UPI Ref 631099009999.",
                            timestampEpochMillis = baseTime + 5 * 60_000L,
                        ),
                    ),
                referenceTimeEpochMillis = baseTime + hourMs,
            )
        assertEquals(2, conflictingRrns.allTransactions.size)
        assertEquals(200_000L, conflictingRrns.netSpendPaise)
        assertTrue(conflictingRrns.allTransactions.all { it.state == FinancialTransactionState.POSTED_EXPENSE })
    }

    @Test
    @Suppress("LongMethod")
    fun `user override reclassifying paired bank self-transfer unlinks pair and restores spend and income`() {
        val baseTime = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 11, 0)
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "OVR-SELF-D",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "INR 7,500.00 debited from HDFC Bank A/c XX1234 to Self SBI via UPI. " +
                            "UPI Ref 631255667788. Avl Bal: INR 42,500.00.",
                    timestampEpochMillis = baseTime,
                ),
                PassbookSmsRecord(
                    smsId = "OVR-SELF-C",
                    senderAddress = "VM-SBIINB-T",
                    body =
                        "INR 7,500.00 credited to SBI A/c XX5678 via UPI. " +
                            "UPI Ref 631255667788. Avl Bal: INR 27,500.00.",
                    timestampEpochMillis = baseTime + 60_000L,
                ),
            )

        val pairedSummary = engine.processCorpus(messages = messages, referenceTimeEpochMillis = baseTime + 3_600_000L)
        assertEquals(0L, pairedSummary.netSpendPaise)
        assertEquals(1, pairedSummary.allTransactions.size)
        val pairedTxn = pairedSummary.allTransactions.single()
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, pairedTxn.state)
        assertEquals("OVR-SELF-C", pairedTxn.pairedSourceSmsId)
        assertEquals("5678", pairedTxn.counterpartyLast4)

        val overrides =
            mapOf(
                pairedTxn.id to
                    UserTransactionOverride(
                        transactionId = pairedTxn.id,
                        overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                        overriddenMerchantName = null,
                        updatedAtEpochMillis = baseTime + 3_600_000L,
                    ),
            )
        val unlinkedSummary =
            engine.processCorpus(
                messages = messages,
                userOverrides = overrides,
                referenceTimeEpochMillis = baseTime + 3_600_000L,
            )

        assertEquals(750_000L, unlinkedSummary.netSpendPaise)
        assertEquals(1, unlinkedSummary.settledExpenseCount)
        assertEquals(0L, unlinkedSummary.excludedInternalTransferPaise)
        assertEquals(2, unlinkedSummary.allTransactions.size)

        val restoredDebit = unlinkedSummary.allTransactions.first { it.sourceSmsId == "OVR-SELF-D" }
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, restoredDebit.state)
        assertEquals(TransactionDirection.DEBIT, restoredDebit.direction)
        assertNull(restoredDebit.pairedSourceSmsId)
        assertNull(restoredDebit.counterpartyAccountId)
        assertNull(restoredDebit.counterpartyLast4)
        assertTrue(restoredDebit.userOverridden)
        assertTrue(restoredDebit.countsTowardMonthlySpend)

        val restoredCredit = unlinkedSummary.allTransactions.first { it.sourceSmsId == "OVR-SELF-C" }
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, restoredCredit.state)
        assertEquals(TransactionDirection.CREDIT, restoredCredit.direction)
        assertNull(restoredCredit.pairedSourceSmsId)
        assertNull(restoredCredit.counterpartyAccountId)
        assertNull(restoredCredit.counterpartyLast4)
        assertTrue(restoredCredit.countsTowardMonthlyIncome)
    }

    @Test
    fun `open upcoming mandates filter strictly to target month across historical months and month-boundary pre-debit notices`() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "NOV30-NOTICE-DEC01",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "Pre-debit notification: INR 649.00 will be debited on 01 Dec 2026 " +
                            "from HDFC Bank A/c XX1234 towards Netflix AutoPay. Mandate Ref: UMN8801@okhdfcbank.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 9, 0),
                ),
                PassbookSmsRecord(
                    smsId = "DEC01-NOTICE-DEC02",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "Pre-debit notification: INR 499.00 will be debited on 02 Dec 2026 " +
                            "from HDFC Bank A/c XX1234 towards Spotify AutoPay. Mandate Ref: UMN8802@okhdfcbank.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 1, 9, 0),
                ),
            )
        val novMonthEndRef = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 22, 0)
        val novCurrentSummary =
            engine.processCorpus(messages, referenceTimeEpochMillis = novMonthEndRef, monthLabelOverride = null)
        assertEquals(listOf("NOV30-NOTICE-DEC01"), novCurrentSummary.openUpcomingMandates.map { it.sourceSmsId })

        val refTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 1, 12, 0)

        val novSummary = engine.processCorpus(messages, referenceTimeEpochMillis = refTime, monthLabelOverride = "Nov 2026")
        assertTrue(novSummary.openUpcomingMandates.isEmpty())
        assertEquals(2, novSummary.syncedReminders.size)

        val decSummary = engine.processCorpus(messages, referenceTimeEpochMillis = refTime, monthLabelOverride = "Dec 2026")
        assertEquals(listOf("NOV30-NOTICE-DEC01", "DEC01-NOTICE-DEC02"), decSummary.openUpcomingMandates.map { it.sourceSmsId })

        val fallbackMandate =
            decSummary.allTransactions.first { it.sourceSmsId == "NOV30-NOTICE-DEC01" }.copy(
                scheduledDebitEpochMillis = null,
            )
        val novFallback =
            engine.buildSummaryFromPersistedRows(
                transactions = listOf(fallbackMandate),
                accounts = decSummary.accounts,
                reminders = decSummary.syncedReminders,
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
        val decFallback =
            engine.buildSummaryFromPersistedRows(
                transactions = listOf(fallbackMandate),
                accounts = decSummary.accounts,
                reminders = decSummary.syncedReminders,
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Dec 2026",
            )
        assertEquals(listOf("NOV30-NOTICE-DEC01"), novFallback.openUpcomingMandates.map { it.sourceSmsId })
        assertTrue(decFallback.openUpcomingMandates.isEmpty())
    }

    @Test
    fun `ledger records failed-txn reversal as CREDIT without inflating spend while excluding failed debits and refunds`() {
        val baseTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 10, 10, 0)
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "SETTLED-DEBIT",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "INR 1,200.00 debited from HDFC Bank A/c XX1234 to Swiggy via UPI. " +
                            "UPI Ref 641000000001. Avl Bal: INR 38,800.00.",
                    timestampEpochMillis = baseTime,
                ),
                PassbookSmsRecord(
                    smsId = "FAILED-TXN-REVERSAL",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "Amount of INR 750.00 debited for failed UPI txn has been reversed to HDFC Bank A/c XX1234. " +
                            "UPI Ref 641000000002. Avl Bal: INR 39,550.00.",
                    timestampEpochMillis = baseTime + 5 * 60_000L,
                ),
                PassbookSmsRecord(
                    smsId = "DECLINED-SWIPE",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Txn of INR 4,500.00 on Card XX4821 at SWIGGY declined due to incorrect PIN.",
                    timestampEpochMillis = baseTime + 10 * 60_000L,
                ),
                PassbookSmsRecord(
                    smsId = "FAILED-REFUND",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Refund of Rs. 900.00 to HDFC Bank A/c XX1234 has failed.",
                    timestampEpochMillis = baseTime + 15 * 60_000L,
                ),
            )

        val summary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = baseTime + 60 * 60_000L,
                monthLabelOverride = "Dec 2026",
            )

        assertEquals(2, summary.allTransactions.size)
        assertEquals(120_000L, summary.netSpendPaise)
        assertEquals(1, summary.settledExpenseCount)

        val reversalTxn = summary.allTransactions.first { it.sourceSmsId == "FAILED-TXN-REVERSAL" }
        assertEquals(TransactionDirection.CREDIT, reversalTxn.direction)
        assertEquals(75_000L, reversalTxn.amountPaise)
        assertFalse(reversalTxn.countsTowardMonthlySpend)
    }

    @Test
    fun `ledger keeps credit card refunds eligible for refund linking while pairing genuine card bill receipts`() {
        val baseTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 12, 10, 0)
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "CC-AMAZON-DEBIT",
                    senderAddress = "AX-HDFCBK-T",
                    body =
                        "INR 2,500.00 spent on HDFC Credit Card XX1234 at Amazon. " +
                            "Avl Limit: INR 1,47,500.00.",
                    timestampEpochMillis = baseTime,
                ),
                PassbookSmsRecord(
                    smsId = "CC-AMAZON-REFUND",
                    senderAddress = "AX-HDFCBK-T",
                    body =
                        "Refund of Rs. 2,500.00 has been credited to your Credit Card XX1234 from Amazon. " +
                            "Avl Limit: INR 1,50,000.00.",
                    timestampEpochMillis = baseTime + 24 * 60 * 60_000L,
                ),
                PassbookSmsRecord(
                    smsId = "CC-BILL-DEBIT",
                    senderAddress = "AD-ICICIB-T",
                    body =
                        "INR 6,000.00 debited from ICICI Bank A/c XX5678 to hdfccard@hdfcbank " +
                            "towards HDFC Credit Card XX1234 bill payment. UPI Ref 641299887766.",
                    timestampEpochMillis = baseTime + 48 * 60 * 60_000L,
                ),
                PassbookSmsRecord(
                    smsId = "CC-BILL-RECEIPT",
                    senderAddress = "AX-HDFCBK-T",
                    body =
                        "Payment of INR 6,000.00 received towards HDFC Credit Card XX1234. " +
                            "UPI Ref 641299887766. Avl Limit: INR 1,56,000.00.",
                    timestampEpochMillis = baseTime + 48 * 60 * 60_000L + 60_000L,
                ),
            )

        val summary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = baseTime + 72 * 60 * 60_000L,
                monthLabelOverride = "Dec 2026",
            )

        val amazonRefund = summary.allTransactions.first { it.sourceSmsId == "CC-AMAZON-REFUND" }
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, amazonRefund.state)
        assertEquals(TransactionDirection.CREDIT, amazonRefund.direction)
        assertEquals(PaymentRail.CARD, amazonRefund.paymentRail)
        assertEquals(AccountKind.CREDIT_CARD, amazonRefund.accountKind)
        assertEquals("Amazon Refund", amazonRefund.merchantDisplayName)
        assertTrue(amazonRefund.state.countsTowardNetSpend)
        assertFalse(amazonRefund.countsTowardMonthlyIncome)
        assertFalse(amazonRefund.countsTowardMonthlySpend)

        val billDebit = summary.allTransactions.first { it.sourceSmsId == "CC-BILL-DEBIT" }
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, billDebit.state)
        assertEquals("CC-BILL-RECEIPT", billDebit.pairedSourceSmsId)
        assertEquals(600_000L, summary.excludedInternalTransferPaise)
        assertEquals(250_000L, summary.netSpendPaise)
    }

    @Test
    fun `extractor parses 2-digit year scheduled dates in dash slash and space formats to 09 00 IST`() {
        val receiptMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 30, 10, 0)
        val cases =
            listOf(
                "02-Jan-27" to SamplePassbookCorpus.istEpochMillis(2027, 1, 2, 9, 0),
                "05 Jan 27" to SamplePassbookCorpus.istEpochMillis(2027, 1, 5, 9, 0),
                "02/01/27" to SamplePassbookCorpus.istEpochMillis(2027, 1, 2, 9, 0),
                "02-01-27" to SamplePassbookCorpus.istEpochMillis(2027, 1, 2, 9, 0),
            )
        cases.forEachIndexed { idx, (dateToken, expectedScheduledEpoch) ->
            val sms =
                PassbookSmsRecord(
                    smsId = "SHORT-YEAR-$idx",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "Pre-debit notice: INR 649.00 will be debited on $dateToken " +
                            "from HDFC Bank A/c XX1234 towards Netflix. Mandate UMN8822$idx.",
                    timestampEpochMillis = receiptMillis,
                )
            val extracted = extractor.extract(sms)
            assertNotNull("Expected extraction for $dateToken", extracted)
            assertEquals(FinancialTransactionState.UPCOMING_MANDATE, extracted!!.state)
            assertEquals(
                "Scheduled epoch mismatch for $dateToken",
                expectedScheduledEpoch,
                extracted.scheduledDebitEpochMillis,
            )
        }
    }

    @Test
    fun `extractor rolls over late-December year-less dates and isolates scheduledDateCache across months`() {
        val localExtractor = IndianFinancialSmsExtractor()
        val jan1Y26 = SamplePassbookCorpus.istEpochMillis(2026, 1, 1, 10, 0)
        val dec30Y26 = SamplePassbookCorpus.istEpochMillis(2026, 12, 30, 10, 0)

        val janNotice =
            PassbookSmsRecord(
                smsId = "CACHE-JAN-02",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "Pre-debit notice: INR 499.00 will be debited on 02-Jan " +
                        "from HDFC Bank A/c XX1234 towards Spotify. Mandate UMN1001.",
                timestampEpochMillis = jan1Y26,
            )
        val decDashNotice =
            PassbookSmsRecord(
                smsId = "CACHE-DEC-02",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "Pre-debit notice: INR 499.00 will be debited on 02-Jan " +
                        "from HDFC Bank A/c XX1234 towards Spotify. Mandate UMN1002.",
                timestampEpochMillis = dec30Y26,
            )
        val decSpaceNotice =
            PassbookSmsRecord(
                smsId = "CACHE-DEC-05",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "Pre-debit notice: INR 799.00 will be debited on 05 Jan " +
                        "from HDFC Bank A/c XX1234 towards Hotstar. Mandate UMN1003.",
                timestampEpochMillis = dec30Y26,
            )

        val janExtracted = localExtractor.extract(janNotice)
        val decDashExtracted = localExtractor.extract(decDashNotice)
        val decSpaceExtracted = localExtractor.extract(decSpaceNotice)

        assertEquals(
            SamplePassbookCorpus.istEpochMillis(2026, 1, 2, 9, 0),
            janExtracted?.scheduledDebitEpochMillis,
        )
        assertEquals(
            SamplePassbookCorpus.istEpochMillis(2027, 1, 2, 9, 0),
            decDashExtracted?.scheduledDebitEpochMillis,
        )
        assertEquals(
            SamplePassbookCorpus.istEpochMillis(2027, 1, 5, 9, 0),
            decSpaceExtracted?.scheduledDebitEpochMillis,
        )
    }

    @Test
    fun `ledger keeps year-end and short-year mandates OPEN as ACTIVE reminders and matches January settlement`() {
        val dec30Y26 = SamplePassbookCorpus.istEpochMillis(2026, 12, 30, 11, 0)
        val dec31Y26 = SamplePassbookCorpus.istEpochMillis(2026, 12, 31, 18, 0)
        val jan2Y27Debit = SamplePassbookCorpus.istEpochMillis(2027, 1, 2, 10, 30)

        val yearLessNotice =
            PassbookSmsRecord(
                smsId = "YE-YEARLESS-NOTICE",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "Pre-debit notice: INR 649.00 will be debited on 02-Jan " +
                        "from HDFC Bank A/c XX1234 towards Netflix. Mandate UMN9101.",
                timestampEpochMillis = dec30Y26,
            )
        val shortYearNotice =
            PassbookSmsRecord(
                smsId = "YE-SHORTYEAR-NOTICE",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "Pre-debit notice: INR 299.00 will be debited on 05/01/27 " +
                        "from HDFC Bank A/c XX1234 towards YouTube. Mandate UMN9102.",
                timestampEpochMillis = dec30Y26 + 60_000L,
            )

        val preSettlementSummary =
            engine.processCorpus(
                messages = listOf(yearLessNotice, shortYearNotice),
                referenceTimeEpochMillis = dec31Y26,
                monthLabelOverride = "Dec 2026",
            )

        assertEquals(2, preSettlementSummary.openUpcomingMandates.size)
        assertEquals(0, preSettlementSummary.expiredMandates.size)
        assertTrue(preSettlementSummary.openUpcomingMandates.all { it.mandateStatus == MandateLifecycleStatus.OPEN })
        assertEquals(2, preSettlementSummary.syncedReminders.size)
        assertTrue(preSettlementSummary.syncedReminders.all { it.state == ReminderLifecycleState.ACTIVE })

        val janSettledDebit =
            PassbookSmsRecord(
                smsId = "YE-JAN-DEBIT",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 649.00 debited from HDFC Bank A/c XX1234 to Netflix via UPI AutoPay. " +
                        "UPI Ref 700112233445. Avl Bal: INR 49,351.00.",
                timestampEpochMillis = jan2Y27Debit,
            )

        val postSettlementSummary =
            engine.processCorpus(
                messages = listOf(yearLessNotice, shortYearNotice, janSettledDebit),
                referenceTimeEpochMillis = SamplePassbookCorpus.istEpochMillis(2027, 1, 2, 12, 0),
                monthLabelOverride = "Jan 2027",
            )

        val matchedNotice = postSettlementSummary.allTransactions.first { it.sourceSmsId == "YE-YEARLESS-NOTICE" }
        val settledTxn = postSettlementSummary.allTransactions.first { it.sourceSmsId == "YE-JAN-DEBIT" }
        assertEquals(MandateLifecycleStatus.SUPERSEDED, matchedNotice.mandateStatus)
        assertEquals(settledTxn.id, matchedNotice.supersededByTransactionId)
        assertTrue(settledTxn.isAutoPayMatched)
        assertEquals(1, postSettlementSummary.allTransactions.count { it.mandateStatus == MandateLifecycleStatus.SUPERSEDED })
        assertEquals(1, postSettlementSummary.openUpcomingMandates.size)
        assertEquals("YE-SHORTYEAR-NOTICE", postSettlementSummary.openUpcomingMandates.single().sourceSmsId)
    }
}
