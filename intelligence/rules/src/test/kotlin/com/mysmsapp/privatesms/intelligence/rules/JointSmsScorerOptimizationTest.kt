package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.logging.ClassificationAuditLogEntry
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class JointSmsScorerOptimizationTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun referenceSha256Hex(input: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
            .joinToString(separator = "") { b -> String.format(Locale.ROOT, "%02x", b) }

    @Test
    fun `TraiHeaderParser handles DLT headers and strips phone punctuation for 140 personal and shortcode senders`() {
        val dlt = TraiHeaderParser.parse("  ax-hdfcbk-s ")
        assertEquals("AX-HDFCBK-S", dlt.normalizedSender)
        assertEquals(TraiSuffix.S, dlt.suffix)
        assertEquals(SenderKind.DLT_HEADER, dlt.senderKind)

        val promo140 = TraiHeaderParser.parse("+91 (140) 800-1234")
        assertEquals("1408001234", promo140.normalizedSender)
        assertEquals(TraiSuffix.P, promo140.suffix)
        assertEquals(SenderKind.PROMO_NUMERIC_140, promo140.senderKind)

        val personal = TraiHeaderParser.parse("+91 (987) 654-3210")
        assertEquals("+919876543210", personal.normalizedSender)
        assertEquals(TraiSuffix.NONE, personal.suffix)
        assertEquals(SenderKind.PERSONAL_NUMBER, personal.senderKind)

        val shortcode = TraiHeaderParser.parse("567-676")
        assertEquals("567676", shortcode.normalizedSender)
        assertEquals(SenderKind.SHORT_CODE, shortcode.senderKind)
    }

    @Test
    fun `SmsTemplateNormalizer produces identical lowercase SHA-256 hex digests across concurrent threads`() {
        val bodies =
            listOf(
                "Rs. 1,250.00 debited from A/c XX4821 on 05-Dec-2026 at 10:15 AM.",
                "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000. Visit hdfcbk.io/pl",
                "918273 is your OTP for NetBanking login. Do not share.",
                "",
            )
        val expectedHashes =
            bodies.map { body ->
                val normalized = SmsTemplateNormalizer.normalizeStructure(body)
                referenceSha256Hex(normalized)
            }

        for (i in bodies.indices) {
            val actual = SmsTemplateNormalizer.computeTemplateHash(bodies[i])
            assertEquals(64, actual.length)
            assertEquals(expectedHashes[i], actual)
            assertTrue(actual.all { it in '0'..'9' || it in 'a'..'f' })
        }

        val similarKey =
            SmsTemplateNormalizer.computeScopedSimilarKey(
                normalizedSender = "ax-hdfcbk-s",
                normalizedTemplateHash = expectedHashes.first(),
                intentLabels = setOf(MessageLabel.DEBIT, MessageLabel.BANKING),
            )
        assertEquals(
            referenceSha256Hex("AX-HDFCBK-S|${expectedHashes.first()}|BANKING,DEBIT"),
            similarKey,
        )

        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks =
                (0 until 400).map { idx ->
                    Callable {
                        val bodyIdx = idx % bodies.size
                        SmsTemplateNormalizer.computeTemplateHash(bodies[bodyIdx]) == expectedHashes[bodyIdx]
                    }
                }
            val results = executor.invokeAll(tasks).map { it.get(10, TimeUnit.SECONDS) }
            assertTrue("All concurrent SHA-256 hashes must match reference", results.all { it })
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `indexed scoped rules match case-insensitively prioritize SIMILAR_MESSAGES over ALL_NON_OTP and keep safety guard`() {
        val scorer = JointSmsScorer()
        val loanSms =
            IncomingSms(
                messageId = "loan-1",
                sender = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
            )
        val baseline = scorer.classify(loanSms)

        // Intentionally place ALL_NON_OTP before SIMILAR_MESSAGES and use lowercase sender
        val allNonOtp =
            ScopedMoveRule(
                ruleId = "rule-all-non-otp",
                normalizedSender = "ax-hdfcbk-s",
                displaySender = "AX-HDFCBK-S",
                scope = RuleScope.ALL_NON_OTP,
                targetCategory = SmsCategory.GENERAL,
                normalizedTemplateHash = baseline.normalizedTemplateHash,
                intentLabels = baseline.labels,
            )
        val similarRule =
            ScopedMoveRule(
                ruleId = "rule-similar-first",
                normalizedSender = "ax-hdfcbk-s",
                displaySender = "AX-HDFCBK-S",
                scope = RuleScope.SIMILAR_MESSAGES,
                targetCategory = SmsCategory.PROMOTIONS,
                normalizedTemplateHash = baseline.normalizedTemplateHash,
                intentLabels = baseline.labels,
            )

        val matched = scorer.classify(loanSms, scopedRules = listOf(allNonOtp, similarRule))
        assertEquals(SmsCategory.PROMOTIONS, matched.category)
        assertEquals("rule-similar-first", matched.winningRuleId)

        val otpSms =
            IncomingSms(
                messageId = "otp-protected",
                sender = "AX-HDFCBK-S",
                body = "918273 is your OTP for NetBanking login on 06-Dec-2026. Do not share.",
            )
        val guarded = scorer.classify(otpSms, scopedRules = listOf(allNonOtp, similarRule))
        assertEquals(SmsCategory.TRANSACTIONS, guarded.category)
        assertTrue(guarded.whyIsThisHere.safetyGuardTriggered)
        assertNull(guarded.whyIsThisHere.appliedScopedRule)
    }

    @Test
    fun `classifyBatch produces identical decisions to single-message classify across golden dataset`() {
        val raw =
            javaClass.classLoader!!
                .getResourceAsStream("sms_samples/trai_dlt_golden_samples.json")!!
                .bufferedReader()
                .use { it.readText() }
        val samples: List<GoldenSmsSample> = json.decodeFromString(raw)
        val messages = samples.map { IncomingSms(messageId = it.id, sender = it.sender, body = it.body) }

        val scorer = JointSmsScorer()
        val scopedRule =
            ScopedMoveRule(
                ruleId = "batch-all-non-otp",
                normalizedSender = "ax-hdfcbk-s",
                displaySender = "AX-HDFCBK-S",
                scope = RuleScope.ALL_NON_OTP,
                targetCategory = SmsCategory.PROMOTIONS,
                normalizedTemplateHash = SmsTemplateNormalizer.computeTemplateHash("template"),
                intentLabels = emptySet(),
            )

        val singleResults = messages.map { scorer.classify(it, scopedRules = listOf(scopedRule)) }
        val batchResults = scorer.classifyBatch(messages, scopedRules = listOf(scopedRule))
        assertEquals(singleResults, batchResults)
        assertTrue(scorer.classifyBatch(emptyList()).isEmpty())
    }

    @Test
    fun `lazy templateHash skips hashing even with logger attached unless includeTemplateHash or SIMILAR_MESSAGES needs it`() {
        val sms =
            IncomingSms(
                messageId = "lazy-1",
                sender = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
            )
        val expectedHash = SmsTemplateNormalizer.computeTemplateHash(sms.body)

        val scorerWithoutLogger = JointSmsScorer(diagnosticLogger = null)
        val defaultDecision = scorerWithoutLogger.classify(sms)
        assertEquals(expectedHash, defaultDecision.normalizedTemplateHash)

        val skippedDecision = scorerWithoutLogger.classify(sms, includeTemplateHash = false)
        assertEquals("", skippedDecision.normalizedTemplateHash)
        assertEquals(defaultDecision.category, skippedDecision.category)
        assertEquals(defaultDecision.winningRuleId, skippedDecision.winningRuleId)

        val logger = PrivacySafeLogger()
        val scorerWithLogger = JointSmsScorer(diagnosticLogger = logger)
        val loggedDecision = scorerWithLogger.classify(sms, includeTemplateHash = false)
        assertEquals("", loggedDecision.normalizedTemplateHash)
        assertEquals(1, logger.entries().size)
        assertEquals(ClassificationAuditLogEntry.OMITTED_TEMPLATE_HASH, logger.entries().single().normalizedTemplateHash)
        assertTrue(logger.formattedLines().single().contains("tplHash=omitted"))

        val similarRule =
            ScopedMoveRule(
                ruleId = "rule-lazy-similar",
                normalizedSender = "AX-HDFCBK-S",
                displaySender = "AX-HDFCBK-S",
                scope = RuleScope.SIMILAR_MESSAGES,
                targetCategory = SmsCategory.PROMOTIONS,
                normalizedTemplateHash = expectedHash,
                intentLabels = defaultDecision.labels,
            )
        val matchedSimilarDecision =
            scorerWithoutLogger.classify(
                sms,
                scopedRules = listOf(similarRule),
                includeTemplateHash = false,
            )
        assertEquals(expectedHash, matchedSimilarDecision.normalizedTemplateHash)
        assertEquals("rule-lazy-similar", matchedSimilarDecision.winningRuleId)
        assertFalse(matchedSimilarDecision.normalizedTemplateHash.isEmpty())
    }

    @Test
    fun `classifyBatch records only trailing entries within logger capacity and preserves FIFO order`() {
        val logger = PrivacySafeLogger(maxClassificationEntries = 3)
        val scorer = JointSmsScorer(diagnosticLogger = logger)
        val messages =
            (1..5).map { idx ->
                IncomingSms(
                    messageId = "batch-$idx",
                    sender = if (idx % 2 == 0) "AX-HDFCBK-S" else "AD-MYSHOP-P",
                    body =
                        if (idx % 2 == 0) {
                            "Rs. $idx,000.00 debited from A/c XX1234 on 05-Dec-2026."
                        } else {
                            "Mega sale #$idx! Flat 50% off today."
                        },
                )
            }
        val decisions = scorer.classifyBatch(messages, includeTemplateHash = false)
        assertEquals(5, decisions.size)
        assertTrue(decisions.all { it.normalizedTemplateHash.isEmpty() })

        val entries = logger.entries()
        assertEquals(3, entries.size)
        assertEquals(decisions.takeLast(3).map { it.winningRuleId }, entries.map { it.winningRuleId })
        assertTrue(entries.all { it.normalizedTemplateHash == ClassificationAuditLogEntry.OMITTED_TEMPLATE_HASH })
    }

    @Test
    fun `SmsTemplateNormalizer fast guards match full regex normalization across diverse SMS templates`() {
        val cases =
            listOf(
                "Hello there, are we still meeting for lunch?" to "hello there are we still meeting for lunch",
                "Visit https://example.com/pay or hdfcbk.io/pl now!" to "visit <URL> or <URL> now",
                "Rs. 1,250.00 debited from A/c XX4821 on 05-Dec-2026 at 10:15 AM." to
                    "<AMT> debited from a c <ACCT> on <DATE> at <TIME>",
                "INR 500 credited on 12/05/2026 23:45:10 ref TXN998877" to
                    "<AMT> credited on <DATE> <TIME> ref <NUM>",
                "Your OTP is 482910 for login. Do not share." to "your otp is <NUM> for login do not share",
                "Check http://localhost/test for details" to "check <URL> for details",
            )
        for ((raw, expected) in cases) {
            assertEquals("Mismatch for: $raw", expected, SmsTemplateNormalizer.normalizeStructure(raw))
        }
    }

    @Test
    fun `shouldExcludeFromPassbook matches classify gating for promo service transactional phishing and anchor messages`() {
        val samples =
            listOf(
                IncomingSms("p-1", "AD-MYSHOP-P", "Flat 50% off! Use code SAVE50. Shop now!"),
                IncomingSms("p-phish", "AD-LOANIT-P", "Urgent: Your KYC is suspended, click bit.ly/kyc to verify OTP now."),
                IncomingSms("s-debit", "AX-HDFCBK-S", "Rs. 1,250.00 debited from A/c XX4821 at SWIGGY on 05-Dec-2026. EMI T&C Apply"),
                IncomingSms("t-otp", "VM-HDFCBK-T", "671209 is your OTP for NetBanking login."),
                IncomingSms("s-loan", "AX-HDFCBK-S", "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000. Check hdfcbk.io/pl"),
                IncomingSms("personal", "+919876543210", "Hey, can you send Rs 500 when free?"),
            )
        val scorerNoLogger = JointSmsScorer(diagnosticLogger = null)
        val logger = PrivacySafeLogger()
        val scorerWithLogger = JointSmsScorer(diagnosticLogger = logger)

        for (sms in samples) {
            val decision = scorerNoLogger.classify(sms, includeTemplateHash = false)
            val expectedExcluded =
                decision.category == SmsCategory.PROMOTIONS ||
                    decision.category == SmsCategory.SPAM ||
                    decision.phishingBanner != null
            assertEquals("No-logger mismatch for ${sms.messageId}", expectedExcluded, scorerNoLogger.shouldExcludeFromPassbook(sms))
            assertEquals("With-logger mismatch for ${sms.messageId}", expectedExcluded, scorerWithLogger.shouldExcludeFromPassbook(sms))

            val header = TraiHeaderParser.parse(sms.sender)
            val lowerBody = sms.body.trim().lowercase(Locale.ROOT)
            assertEquals(
                "Pre-normalized no-logger mismatch for ${sms.messageId}",
                expectedExcluded,
                scorerNoLogger.shouldExcludeFromPassbook(sms, header, lowerBody),
            )
            assertEquals(
                "Pre-normalized with-logger mismatch for ${sms.messageId}",
                expectedExcluded,
                scorerWithLogger.shouldExcludeFromPassbook(sms, header, lowerBody),
            )
        }
        assertEquals(samples.size * 2, logger.entries().size)
    }

    private fun referenceEightPassNormalizeStructure(rawBody: String): String {
        val urlRegex =
            Regex(
                "(?:https?://\\S+|\\b[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.(?:in|com|io|co|org|net|gov|me|ly|gl|link|page|app)(?:/\\S*)?)",
            )
        val dateRegex =
            Regex(
                "(?:\\b\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4}\\b|\\b\\d{1,2}[\\s-](?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*[\\s,-]*\\d{2,4}\\b|\\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\s+\\d{1,2},?\\s+\\d{2,4}\\b)",
            )
        val timeRegex = Regex("\\b\\d{1,2}:\\d{2}(?::\\d{2})?(?:\\s*(?:am|pm|hrs|ist))?\\b")
        val amountRegex =
            Regex("(?:(?:rs\\.?|inr|₹)\\s*[\\d,]+(?:\\.\\d{1,2})?|[\\d,]+(?:\\.\\d{1,2})?\\s*(?:rs\\.?|inr|₹))")
        val maskedAccountRegex = Regex("\\b(?:[x*]{1,8}\\d{2,6}|\\d{2}[x*]{2,8}\\d{2,4})\\b")
        val digitTokenRegex = Regex("\\b[a-z]*\\d+[a-z0-9]*%?\\b")
        val whitespaceRegex = Regex("\\s+")
        val punctCleanupRegex = Regex("[^a-zA-Z0-9<>\\s&*-]")

        var step = rawBody.lowercase(Locale.ROOT).trim()
        step = urlRegex.replace(step, " <URL> ")
        step = dateRegex.replace(step, " <DATE> ")
        step = timeRegex.replace(step, " <TIME> ")
        step = amountRegex.replace(step, " <AMT> ")
        step = maskedAccountRegex.replace(step, " <ACCT> ")
        step = digitTokenRegex.replace(step, " <NUM> ")
        step = punctCleanupRegex.replace(step, " ")
        return whitespaceRegex.replace(step, " ").trim()
    }

    @Test
    fun `single-pass SmsTemplateNormalizer matches reference eight-pass regex across golden dataset and edge cases`() {
        val raw =
            javaClass.classLoader!!
                .getResourceAsStream("sms_samples/trai_dlt_golden_samples.json")!!
                .bufferedReader()
                .use { it.readText() }
        val goldenBodies = json.decodeFromString<List<GoldenSmsSample>>(raw).map { it.body }
        val edgeCases =
            listOf(
                "",
                "   \t\n  ",
                "Visit sbi.co.in/topup or https://example.com/pay?id=99&ref=abc now!",
                "Check a.info and a-b.com/path and 123456.in today",
                "Dates: 05-12-2026, 5/1/26, 05-Dec-2026, 5 December, 2026, Dec 05, 2026, 05-12-20267",
                "Times: 10:14 AM, 23:45:10, 9:05pm, 10:15 IST, 10:15 amsterdam",
                "Amounts: Rs. 5,00,000, INR 18,450.00, ₹999, 500 Rs., Rs. 5,00,000.123, Rs. 05-12-2026, Rs. 10:15",
                "Masked: XX4821, xx1902, **4321, a**4321, 12**4321, XXXXX1234, xx1234567",
                "Tokens: TXN998877 50% a_123 OTP1234 e-statement *T&C <url> A/c",
            )

        for (body in goldenBodies + edgeCases) {
            val expected = referenceEightPassNormalizeStructure(body)
            val actual = SmsTemplateNormalizer.normalizeStructure(body)
            assertEquals("Normalization mismatch for: $body", expected, actual)
        }
    }

    @Test
    fun `CompiledPatternMatcher matches raw IGNORE_CASE regexes across golden dataset`() {
        val raw =
            javaClass.classLoader!!
                .getResourceAsStream("sms_samples/trai_dlt_golden_samples.json")!!
                .bufferedReader()
                .use { it.readText() }
        val samples = json.decodeFromString<List<GoldenSmsSample>>(raw)
        val rulePack = RulePackLoader.loadDefault()
        val testBodies =
            samples.map { it.body } +
                listOf(
                    "SPEND Rs. 5000 on your card and GET 10% cashback voucher!",
                    "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. Convert to EMI *T&C",
                    "Rs. 1,250.00 debited from A/c XX4821 at SWIGGY on 05-Dec-2026.",
                    "Plain personal message with no keywords at all.",
                    "UPI payment of INR 650.00 from A/c XX4321 timed out and could not be processed.",
                    "Rs. 500.00 credited to A/c XX1234 as reversal for failed UPI txn Ref 634011223344.",
                    "Amount of INR 750.00 debited for failed UPI txn has been reversed to A/c XX1234.",
                    "Refund of Rs. 1,499.00 from MYNTRA to Card XX4821 has failed.",
                    "Reversal of Rs. 750.00 to A/c XX1234 was unsuccessful.",
                    "UPI txn of Rs. 500.00 failed. Any amount debited will be refunded within 3 working days.",
                )

        for (body in testBodies) {
            assertRulePackMatcherParity(rulePack, body)
        }
    }

    private fun assertRulePackMatcherParity(
        rulePack: CompiledRulePack,
        body: String,
    ) {
        val lower = body.lowercase(Locale.ROOT)
        assertEquals(rulePack.failedTxnRegex.containsMatchIn(body), rulePack.failedTxnMatcher.matchesLower(lower))
        assertEquals(
            rulePack.completedRefundReversalCreditRegex.containsMatchIn(body),
            rulePack.completedRefundReversalCreditMatcher.matchesLower(lower),
        )
        assertEquals(
            rulePack.negatedRefundReversalRegex.containsMatchIn(body),
            rulePack.negatedRefundReversalMatcher.matchesLower(lower),
        )
        assertEquals(
            rulePack.conditionalOfferExclusionRegex.containsMatchIn(body),
            rulePack.conditionalOfferExclusionMatcher.matchesLower(lower),
        )
        for (anchor in rulePack.compiledPositiveAnchors) {
            assertEquals("Anchor ${anchor.rule.id}", anchor.regex.containsMatchIn(body), anchor.matcher.matchesLower(lower))
        }
        for (service in rulePack.compiledServiceRules) {
            assertEquals("Service ${service.rule.id}", service.regex.containsMatchIn(body), service.matcher.matchesLower(lower))
        }
        for (bfsi in rulePack.compiledBfsiRules) {
            assertEquals("BFSI ${bfsi.rule.id}", bfsi.regex.containsMatchIn(body), bfsi.matcher.matchesLower(lower))
        }
        for (promo in rulePack.compiledGeneralPromoRules) {
            assertEquals("Promo ${promo.rule.id}", promo.regex.containsMatchIn(body), promo.matcher.matchesLower(lower))
        }
        for (phish in rulePack.compiledPhishingRules) {
            assertEquals("Phishing ${phish.rule.id}", phish.regex.containsMatchIn(body), phish.matcher.matchesLower(lower))
        }
        assertEquals(
            rulePack.compiledGeneralPromoRules.any { it.regex.containsMatchIn(body) },
            rulePack.hasGeneralPromoMatch(lower),
        )
    }

    @Test
    fun `JointSmsScorer preserves anchor footer summary semantics`() {
        val scorer = JointSmsScorer()
        val withFooter =
            scorer.classify(
                IncomingSms(
                    messageId = "footer-yes",
                    sender = "AX-HDFCBK-S",
                    body =
                        "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. " +
                            "To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
                ),
            )
        assertTrue(withFooter.anchorLocked)
        assertTrue(withFooter.whyIsThisHere.compactCardSummary.contains("(EMI/T&C footer ignored)"))

        val withoutFooter =
            scorer.classify(
                IncomingSms(
                    messageId = "footer-no",
                    sender = "AX-HDFCBK-S",
                    body = "Rs. 1,250.00 debited from A/c XX4821 at SWIGGY on 05-Dec-2026.",
                ),
            )
        assertTrue(withoutFooter.anchorLocked)
        assertTrue(withoutFooter.whyIsThisHere.compactCardSummary.contains("verified by"))
        assertFalse(withoutFooter.whyIsThisHere.compactCardSummary.contains("EMI/T&C footer ignored"))
    }

    @Test
    fun `5000-SMS classification and single-pass normalization beat eight-pass baseline under latency budget`() {
        val raw =
            javaClass.classLoader!!
                .getResourceAsStream("sms_samples/trai_dlt_golden_samples.json")!!
                .bufferedReader()
                .use { it.readText() }
        val samples = json.decodeFromString<List<GoldenSmsSample>>(raw)
        val batch =
            List(5_000) { idx ->
                val sample = samples[idx % samples.size]
                IncomingSms(
                    messageId = "perf-$idx",
                    sender = sample.sender,
                    body = sample.body,
                )
            }

        val scorer = JointSmsScorer()
        // Warm up JIT across both classification and reference normalization
        scorer.classifyBatch(batch.take(1_000), includeTemplateHash = true)
        batch.take(1_000).forEach { referenceEightPassNormalizeStructure(it.body) }

        val refStart = System.nanoTime()
        batch.forEach { referenceEightPassNormalizeStructure(it.body) }
        val refNormMs = (System.nanoTime() - refStart) / 1_000_000.0

        val optNormStart = System.nanoTime()
        batch.forEach { SmsTemplateNormalizer.normalizeStructure(it.body) }
        val optNormMs = (System.nanoTime() - optNormStart) / 1_000_000.0

        val classifyStart = System.nanoTime()
        val decisions = scorer.classifyBatch(batch, includeTemplateHash = true)
        val classifyMs = (System.nanoTime() - classifyStart) / 1_000_000.0

        assertEquals(5_000, decisions.size)
        assertTrue(decisions.all { it.normalizedTemplateHash.length == 64 })
        assertTrue(
            "Expected single-pass normalizer (${"%.2f".format(optNormMs)} ms) to be at least 3x faster than " +
                "8-pass regex (${"%.2f".format(refNormMs)} ms)",
            optNormMs * 3.0 < refNormMs,
        )
        assertTrue(
            "Expected 5,000-SMS classifyBatch under 1000 ms on CI hardware, took ${"%.2f".format(classifyMs)} ms",
            classifyMs < 1_000.0,
        )
    }
}
