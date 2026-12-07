package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookReviewCandidateKind
import com.mysmsapp.privatesms.core.model.PassbookReviewStatus
import com.mysmsapp.privatesms.core.model.PassbookTagRule
import com.mysmsapp.privatesms.core.model.PassbookTagRuleAction
import com.mysmsapp.privatesms.core.model.SettledAccountKind
import com.mysmsapp.privatesms.core.model.SettledLedgerClassification
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettledRrnPassbookExtractorTest {

    private val extractor = SettledRrnPassbookExtractor()
    private val engine = SettledRrnLedgerEngine(extractor)
    private val scorer = JointSmsScorer()

    @Test
    fun `extractor reports SETTLED_RRN_PASSBOOK_READY boundary status`() {
        assertEquals(ExtractorKind.SETTLED_RRN_PASSBOOK_READY, extractor.moduleStatus)
    }

    @Test
    fun `acceptance criteria 1 and 2 - excludes SMS-01 SMS-02 SMS-04 SMS-06 at extraction while booking SMS-03 SMS-05 SMS-12 SMS-14 immediately`() {
        val corpus = SettledRrnBenchmarkCorpus.novemberFifteenSmsCorpus()
        assertEquals(15, corpus.size)

        val summary = engine.summarize(corpus, savedRules = emptyMap(), monthLabelOverride = "Nov 2026")

        // AC 1: SMS-01, SMS-02, SMS-04, and SMS-06 are excluded at extraction time and create zero Passbook debit rows
        val droppedIds = setOf("SMS-01", "SMS-02", "SMS-04", "SMS-06")
        assertEquals(4, summary.ignoredPreDebitAndMandateCount)
        assertEquals(droppedIds, summary.droppedMandateSmsIds.toSet())
        for (id in droppedIds) {
            assertNull(
                "Expected zero Passbook rows for $id",
                summary.allLedgerRows.firstOrNull { it.sourceSmsId == id },
            )
            // Constraint 2: Dropped pre-debit and mandate SMS remain visible in Transactions and All Messages
            val sms = corpus.first { it.messageId == id }
            val decision = scorer.classify(sms)
            assertEquals(
                "Dropped mandate/pre-debit $id must remain visible in Transactions",
                SmsCategory.TRANSACTIONS,
                decision.category,
            )
        }

        // AC 2: SMS-03, SMS-05, SMS-12, and SMS-14 book immediately as confirmed settled expenses
        val immediateIds = summary.confirmedTransactions
            .filter { it.classification == SettledLedgerClassification.SETTLED_EXPENSE }
            .map { it.sourceSmsId }
            .toSet()
        assertEquals(setOf("SMS-03", "SMS-05", "SMS-12", "SMS-14"), immediateIds)

        val amountsById = summary.confirmedTransactions.associate { it.sourceSmsId to it.amountPaise }
        assertEquals(64_900L, amountsById["SMS-03"])
        assertEquals(500_000L, amountsById["SMS-05"])
        assertEquals(35_000L, amountsById["SMS-12"])
        assertEquals(50_000L, amountsById["SMS-14"])

        // SMS-15 (GPay duplicate sharing RRN 633311112222) is deduplicated onto SMS-14; SMS-13 (failed) is dropped
        assertNull(summary.allLedgerRows.firstOrNull { it.sourceSmsId == "SMS-13" })
        val dmartRow = summary.confirmedTransactions.first { it.sourceSmsId == "SMS-14" }
        assertEquals("SMS-15", dmartRow.pairedSourceSmsId)
    }

    @Test
    fun `acceptance criteria 3 4 and 5 - flags transfers and RuPay UPI cards in Needs Review removes 7000 INR to reach 12499 INR and auto-classifies future alerts`() {
        val corpus = SettledRrnBenchmarkCorpus.novemberFifteenSmsCorpus()

        // Initial pass before any saved rules:
        // Spend includes confirmed expenses (649 + 5000 + 350 + 500 = 6499) + RuPay spends (2400 + 3600 = 6000)
        // + unconfirmed candidate transfers (6000 + 1000 = 7000) = 19,499 INR
        val initial = engine.summarize(corpus, savedRules = emptyMap(), monthLabelOverride = "Nov 2026")
        assertEquals(1_949_900L, initial.netSpendPaise)

        val reviewById = initial.needsReviewItems.associateBy { it.sourceSmsId }
        assertEquals(setOf("SMS-07", "SMS-08", "SMS-09", "SMS-11"), reviewById.keys)
        assertEquals(PassbookReviewCandidateKind.RUPAY_CARD_LINK, reviewById.getValue("SMS-07").reviewCandidateKind)
        assertEquals(PassbookReviewCandidateKind.RUPAY_CARD_LINK, reviewById.getValue("SMS-08").reviewCandidateKind)
        assertEquals(PassbookReviewCandidateKind.TRANSFER_VPA, reviewById.getValue("SMS-09").reviewCandidateKind)
        assertEquals(PassbookReviewCandidateKind.TRANSFER_VPA, reviewById.getValue("SMS-11").reviewCandidateKind)

        // AC 3: Confirm "Link RuPay Card" once on SMS-07 (last4 = 9012) -> tracks both SMS-07 & SMS-08 under
        // SBI RuPay Card ··9012 liability without reducing HDFC ··1234 bank balance (40,851 INR)
        val ruPayRule = PassbookTagRule.createCardLast4Rule(
            last4 = "9012",
            action = PassbookTagRuleAction.LINK_RUPAY_CARD,
            targetInstitutionLabel = "SBI RuPay Card",
            nowEpochMillis = 1_764_500_000_000L,
        )
        val afterRuPayLink = engine.summarize(
            messages = corpus,
            savedRules = mapOf(ruPayRule.ruleKey to ruPayRule),
            monthLabelOverride = "Nov 2026",
        )
        assertEquals(setOf("SMS-09", "SMS-11"), afterRuPayLink.needsReviewItems.map { it.sourceSmsId }.toSet())

        val hdfcBank = afterRuPayLink.accounts.first { it.accountKind == SettledAccountKind.BANK_ACCOUNT }
        val sbiCard = afterRuPayLink.accounts.first { it.accountKind == SettledAccountKind.RUPAY_CREDIT_CARD }
        assertEquals(4_085_100L, hdfcBank.reportedBalancePaise)
        assertEquals(600_000L, sbiCard.cycleCardSpendPaise)
        assertEquals(10_000_000L, sbiCard.availableCreditLimitPaise)

        // AC 4: Confirming "Mark as Transfer" on SMS-09 (6,000 INR) and SMS-11 (1,000 INR) removes 7,000 INR
        // from spend to reach 12,499 INR
        val sbiCardTransferRule = PassbookTagRule.createVpaRule(
            vpaHandle = "sbicard.9012@sbi",
            action = PassbookTagRuleAction.MARK_AS_TRANSFER,
            nowEpochMillis = 1_764_500_001_000L,
        )
        val paytmWalletTransferRule = PassbookTagRule.createVpaRule(
            vpaHandle = "paytmaddmoney@paytm",
            action = PassbookTagRuleAction.MARK_AS_TRANSFER,
            nowEpochMillis = 1_764_500_002_000L,
        )
        val allRules = mapOf(
            ruPayRule.ruleKey to ruPayRule,
            sbiCardTransferRule.ruleKey to sbiCardTransferRule,
            paytmWalletTransferRule.ruleKey to paytmWalletTransferRule,
        )

        val confirmedSummary = engine.summarize(corpus, savedRules = allRules, monthLabelOverride = "Nov 2026")
        assertTrue(confirmedSummary.needsReviewItems.isEmpty())
        assertEquals(1_249_900L, confirmedSummary.netSpendPaise)
        assertEquals(700_000L, confirmedSummary.excludedTransferPaise)
        assertEquals(6, confirmedSummary.confirmedExpenseCount)
        assertEquals(
            4_085_100L,
            confirmedSummary.accounts.first { it.accountKind == SettledAccountKind.BANK_ACCOUNT }.reportedBalancePaise,
        )

        // AC 5: Saved VPA and last4 rules auto-classify subsequent December settlements without prompting again
        val decemberSummary = engine.summarize(
            messages = SettledRrnBenchmarkCorpus.decemberFollowUpCorpus(),
            savedRules = allRules,
            monthLabelOverride = "Dec 2026",
        )
        assertTrue(
            "Expected zero Needs Review prompts on subsequent month with saved rules",
            decemberSummary.needsReviewItems.isEmpty(),
        )
        assertEquals(180_000L, decemberSummary.netSpendPaise)
        assertEquals(230_000L, decemberSummary.excludedTransferPaise)
        assertEquals(1, decemberSummary.confirmedExpenseCount)
    }

    @Test
    fun `requirement 3 - rejects debit alerts missing a settled RRN or Txn ID reference or past-tense settled verb`() {
        val noRefDebit = IncomingSms(
            messageId = "no-ref-1",
            sender = "AD-HDFCBK-T",
            body = "INR 950.00 debited from HDFC Bank A/c XX1234 at Blue Tokai Coffee. Avl Bal: INR 40,000.00.",
            timestampEpochMs = 1_764_000_000_000L,
        )
        assertTrue(extractor.extract(noRefDebit) is SettledExtractionResult.DroppedNonSettled)

        val unsettledUmn = IncomingSms(
            messageId = "umn-only-1",
            sender = "AD-HDFCBK-T",
            body = "Mandate for INR 799.00 on HDFC Bank A/c XX1234 active. UMN: HOTSTAR22@okhdfcbank.",
            timestampEpochMs = 1_764_000_010_000L,
        )
        assertTrue(extractor.extract(unsettledUmn) is SettledExtractionResult.DroppedMandateOrPreDebit)
    }

    @Test
    fun `never persists full account or card numbers and finishes stateless extraction well under 5ms per SMS`() {
        val corpus = SettledRrnBenchmarkCorpus.novemberFifteenSmsCorpus()

        // Warm up JIT
        repeat(40) {
            engine.summarize(corpus)
        }

        val runs = 200
        val startNanos = System.nanoTime()
        repeat(runs) {
            engine.summarize(corpus)
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
        val msPerSms = elapsedMs / (runs * corpus.size)
        assertTrue("Expected stateless extraction < 5.0 ms/SMS, got $msPerSms ms", msPerSms < 5.0)

        val summary = engine.summarize(corpus)
        val rawSecrets = listOf("50100099881234", "4321876509879012")
        for (secret in rawSecrets) {
            summary.allLedgerRows.forEach { row ->
                assertFalse("Full account/card leaked in $row", row.toString().contains(secret))
                assertEquals(4, row.last4.length)
            }
            summary.accounts.forEach { acc ->
                assertFalse("Full account/card leaked in $acc", acc.toString().contains(secret))
                assertEquals(4, acc.last4.length)
            }
        }
    }

    @Test
    fun `golden Indian SMS suite achieves at least 95 percent debit precision with saved transfer rules`() {
        val stream = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("sms_samples/indian_sms_golden_suite.json"),
        ) { "Missing indian_sms_golden_suite.json" }
        val array = JSONArray(stream.bufferedReader().readText())

        val transferRules = listOf(
            "sbicard@sbi",
            "cred.club@axisb",
            "paytmaddmoney@paytm",
            "amazonpay.wallet@amazon",
            "phonepe.wallet@ybl",
        ).associate { vpa ->
            val r = PassbookTagRule.createVpaRule(vpa, PassbookTagRuleAction.MARK_AS_TRANSFER, nowEpochMillis = 1L)
            r.ruleKey to r
        }

        var truePositives = 0
        var falsePositives = 0

        for (i in 0 until array.length()) {
            val item: JSONObject = array.getJSONObject(i)
            val sms = IncomingSms(
                messageId = item.getString("id"),
                sender = item.getString("sender"),
                body = item.getString("body"),
                timestampEpochMs = 1_764_600_000_000L + i * 1000L,
            )
            val expectedCountedDebit = item.getBoolean("expectedCountedDebit")
            val result = extractor.extract(sms, transferRules)
            val actualCountedDebit = (result as? SettledExtractionResult.Extracted)
                ?.transaction
                ?.countsTowardMonthlySpend == true

            if (actualCountedDebit && expectedCountedDebit) truePositives++
            if (actualCountedDebit && !expectedCountedDebit) falsePositives++
        }

        val precision = truePositives.toDouble() / (truePositives + falsePositives).coerceAtLeast(1)
        assertTrue("Expected >= 95% debit precision on golden suite, got $precision", precision >= 0.95)
    }

    @Test
    fun `json benchmark fixture settled_rrn_15_sms_corpus matches exact per-message outcomes and 12499 INR post-confirmation spend`() {
        val stream = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("sms_samples/settled_rrn_15_sms_corpus.json"),
        ) { "Missing settled_rrn_15_sms_corpus.json" }
        val root = JSONObject(stream.bufferedReader().readText())
        val messagesJson = root.getJSONArray("messages")

        val corpus = (0 until messagesJson.length()).map { idx ->
            val obj = messagesJson.getJSONObject(idx)
            IncomingSms(
                messageId = obj.getString("smsId"),
                sender = obj.getString("sender"),
                body = obj.getString("body"),
                timestampEpochMs = 1_762_000_000_000L + idx * 60_000L,
            )
        }

        for (idx in 0 until messagesJson.length()) {
            val obj = messagesJson.getJSONObject(idx)
            val sms = corpus[idx]
            val expectedOutcome = obj.getString("expectedOutcome")
            val result = extractor.extract(sms)
            when (expectedOutcome) {
                "DROPPED_MANDATE_OR_PRE_DEBIT" ->
                    assertTrue("Expected DroppedMandateOrPreDebit for ${sms.messageId}", result is SettledExtractionResult.DroppedMandateOrPreDebit)
                "DROPPED_NON_SETTLED" ->
                    assertTrue("Expected DroppedNonSettled for ${sms.messageId}", result is SettledExtractionResult.DroppedNonSettled)
                "CONFIRMED_SETTLED_EXPENSE", "DEDUPLICATED_SAME_RRN" -> {
                    val txn = (result as SettledExtractionResult.Extracted).transaction
                    assertEquals(PassbookReviewStatus.CONFIRMED, txn.reviewStatus)
                    assertEquals(SettledLedgerClassification.SETTLED_EXPENSE, txn.classification)
                }
                "NEEDS_REVIEW_RUPAY_CARD_LINK" -> {
                    val txn = (result as SettledExtractionResult.Extracted).transaction
                    assertEquals(PassbookReviewStatus.NEEDS_REVIEW, txn.reviewStatus)
                    assertEquals(PassbookReviewCandidateKind.RUPAY_CARD_LINK, txn.reviewCandidateKind)
                }
                "NEEDS_REVIEW_TRANSFER_VPA" -> {
                    val txn = (result as SettledExtractionResult.Extracted).transaction
                    assertEquals(PassbookReviewStatus.NEEDS_REVIEW, txn.reviewStatus)
                    assertEquals(PassbookReviewCandidateKind.TRANSFER_VPA, txn.reviewCandidateKind)
                }
                "CARD_REPAYMENT_RECEIPT" -> {
                    val txn = (result as SettledExtractionResult.Extracted).transaction
                    assertEquals(SettledLedgerClassification.CARD_REPAYMENT_RECEIPT, txn.classification)
                }
            }
        }

        val preConfirm = engine.summarize(corpus)
        assertEquals(root.getInt("expectedIgnoredPreDebitAndMandateCount"), preConfirm.ignoredPreDebitAndMandateCount)
        assertEquals(root.getLong("expectedPreConfirmationSpendInr") * 100L, preConfirm.netSpendPaise)

        val rules = listOf(
            PassbookTagRule.createCardLast4Rule("9012", PassbookTagRuleAction.LINK_RUPAY_CARD, "SBI RuPay Card", 1L),
            PassbookTagRule.createVpaRule("sbicard.9012@sbi", PassbookTagRuleAction.MARK_AS_TRANSFER, nowEpochMillis = 1L),
            PassbookTagRule.createVpaRule("paytmaddmoney@paytm", PassbookTagRuleAction.MARK_AS_TRANSFER, nowEpochMillis = 1L),
        ).associateBy { it.ruleKey }

        val postConfirm = engine.summarize(corpus, savedRules = rules)
        assertEquals(root.getLong("expectedPostConfirmationSpendInr") * 100L, postConfirm.netSpendPaise)
        assertEquals(root.getLong("expectedRemovedTransferSpendInr") * 100L, postConfirm.excludedTransferPaise)
    }
}
