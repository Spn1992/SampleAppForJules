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
        }
        assertEquals(samples.size, logger.entries().size)
    }
}
