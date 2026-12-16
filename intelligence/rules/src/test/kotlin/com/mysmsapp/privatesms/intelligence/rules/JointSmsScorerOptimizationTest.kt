package com.mysmsapp.privatesms.intelligence.rules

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
    fun `lazy templateHash skips hashing only when includeTemplateHash is false no SIMILAR_MESSAGES rule matches and logger is null`() {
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
        assertEquals(expectedHash, loggedDecision.normalizedTemplateHash)
        assertEquals(1, logger.entries().size)
        assertEquals(expectedHash, logger.entries().single().normalizedTemplateHash)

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
}
