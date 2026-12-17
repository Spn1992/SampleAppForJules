package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordSortingRuleMatcherTest {
    private val scorer = JointSmsScorer()

    @Test
    fun `matches keywords case-insensitively across distinct senders in CONTAINS and WHOLE_WORD modes`() {
        val containsRule =
            KeywordRuleMatchSpec(
                ruleId = "kw-parcel",
                keyword = "  Parcel  ",
                targetCategory = SmsCategory.CUSTOM_FOLDER,
                customFolderName = "Deliveries",
                matchMode = KeywordMatchMode.CONTAINS,
            )
        val wholeWordRule =
            KeywordRuleMatchSpec(
                ruleId = "kw-tax",
                keyword = "tax",
                targetCategory = SmsCategory.CUSTOM_FOLDER,
                customFolderName = "Taxes",
                matchMode = KeywordMatchMode.WHOLE_WORD,
            )

        val smsFromSenderA = IncomingSms("m1", "+919876543210", "Your PARCEL reached the lobby.")
        val smsFromSenderB = IncomingSms("m2", "AD-COURIER", "Reminder: pick up your parcelBox today.")
        val smsWithSubstringTax = IncomingSms("m3", "+919811112222", "Taking a taxi to the airport.")
        val smsWithWholeWordTax = IncomingSms("m4", "+919811112222", "Please review the TAX filing draft.")

        val d1 = scorer.classify(smsFromSenderA, keywordRules = listOf(containsRule, wholeWordRule))
        val d2 = scorer.classify(smsFromSenderB, keywordRules = listOf(containsRule, wholeWordRule))
        val d3 = scorer.classify(smsWithSubstringTax, keywordRules = listOf(wholeWordRule))
        val d4 = scorer.classify(smsWithWholeWordTax, keywordRules = listOf(wholeWordRule))

        assertEquals(SmsCategory.CUSTOM_FOLDER, d1.category)
        assertEquals("Deliveries", d1.customFolderName)
        assertEquals("kw-parcel", d1.winningRuleId)
        assertTrue(d1.whyIsThisHere.winningSignalSummary.contains("Keyword sorting rule"))
        assertFalse(d1.whyIsThisHere.winningSignalSummary.contains("parcel", ignoreCase = true))

        assertEquals(SmsCategory.CUSTOM_FOLDER, d2.category)
        assertEquals("kw-parcel", d2.winningRuleId)

        assertEquals(SmsCategory.PERSONAL, d3.category)
        assertEquals(SmsCategory.CUSTOM_FOLDER, d4.category)
        assertEquals("Taxes", d4.customFolderName)
        assertEquals("kw-tax", d4.winningRuleId)
    }

    @Test
    fun `enforces minimum keyword length validation and deterministic priority and enabled ordering`() {
        assertFalse(KeywordRuleMatchSpec.isValidKeyword(""))
        assertFalse(KeywordRuleMatchSpec.isValidKeyword(" a "))
        assertTrue(KeywordRuleMatchSpec.isValidKeyword("hi"))

        val invalidRejected =
            runCatching {
                KeywordRuleMatchSpec(
                    ruleId = "kw-too-short",
                    keyword = " x ",
                    targetCategory = SmsCategory.PROMOTIONS,
                )
            }.isFailure
        assertTrue("Expected KeywordRuleMatchSpec to reject <2 char trimmed keyword", invalidRejected)

        val disabledHighPriority =
            KeywordRuleMatchSpec(
                ruleId = "kw-disabled",
                keyword = "rent",
                targetCategory = SmsCategory.SPAM,
                isEnabled = false,
                priority = 100,
            )
        val lowPriority =
            KeywordRuleMatchSpec(
                ruleId = "kw-low",
                keyword = "rent",
                targetCategory = SmsCategory.GENERAL,
                priority = 1,
            )
        val highPriority =
            KeywordRuleMatchSpec(
                ruleId = "kw-high",
                keyword = "rent",
                targetCategory = SmsCategory.CUSTOM_FOLDER,
                customFolderName = "Housing",
                priority = 10,
            )

        val matcher = KeywordSortingRuleMatcher.compile(listOf(disabledHighPriority, lowPriority, highPriority))
        assertEquals("kw-high", matcher.findFirstMatch("Monthly RENT due Friday")?.ruleId)
    }

    @Test
    fun `evaluates keyword rules strictly below single-message overrides and sender-scoped rules`() {
        val sms = IncomingSms("m-prec", "AX-MYCLUB-S", "Monthly clubhouse newsletter and event schedule.")
        val baseline = scorer.classify(sms)

        val keywordRule =
            KeywordRuleMatchSpec(
                ruleId = "kw-newsletter",
                keyword = "newsletter",
                targetCategory = SmsCategory.PROMOTIONS,
            )
        val senderRule =
            ScopedMoveRule(
                ruleId = "sender-all-non-otp",
                normalizedSender = "AX-MYCLUB-S",
                displaySender = "AX-MYCLUB-S",
                scope = RuleScope.ALL_NON_OTP,
                targetCategory = SmsCategory.GENERAL,
                normalizedTemplateHash = baseline.normalizedTemplateHash,
                intentLabels = baseline.labels,
            )
        val singleOverride =
            SingleMessageOverride(
                messageId = "m-prec",
                targetCategory = SmsCategory.PERSONAL,
            )

        val withKeywordOnly = scorer.classify(sms, keywordRules = listOf(keywordRule))
        assertEquals(SmsCategory.PROMOTIONS, withKeywordOnly.category)
        assertEquals("kw-newsletter", withKeywordOnly.winningRuleId)

        val withSenderAndKeyword =
            scorer.classify(sms, scopedRules = listOf(senderRule), keywordRules = listOf(keywordRule))
        assertEquals(SmsCategory.GENERAL, withSenderAndKeyword.category)
        assertEquals("sender-all-non-otp", withSenderAndKeyword.winningRuleId)

        val withSingleSenderAndKeyword =
            scorer.classify(
                sms,
                scopedRules = listOf(senderRule),
                singleMessageOverrides = mapOf(sms.messageId to singleOverride),
                keywordRules = listOf(keywordRule),
            )
        assertEquals(SmsCategory.PERSONAL, withSingleSenderAndKeyword.category)
        assertEquals("user.single_message_override", withSingleSenderAndKeyword.winningRuleId)
    }

    @Test
    fun `protects OTP verified bank debit anchors and -P promotional cap from keyword rules`() {
        val demoteToPromo =
            KeywordRuleMatchSpec(
                ruleId = "kw-demote-all",
                keyword = "hdfc",
                targetCategory = SmsCategory.PROMOTIONS,
            )
        val promoteToTx =
            KeywordRuleMatchSpec(
                ruleId = "kw-promote-sale",
                keyword = "sale",
                targetCategory = SmsCategory.TRANSACTIONS,
            )

        val otpSms =
            IncomingSms(
                messageId = "otp-1",
                sender = "VM-HDFCBK-T",
                body = "482910 is your OTP for HDFC NetBanking login. Do not share.",
            )
        val debitSms =
            IncomingSms(
                messageId = "debit-1",
                sender = "AX-HDFCBK-S",
                body = "Rs. 1,250.00 debited from HDFC A/c XX4821 at SWIGGY on 05-Dec-2026.",
            )
        val promoCapSms =
            IncomingSms(
                messageId = "promo-p-1",
                sender = "AD-MYSHOP-P",
                body = "Mega sale! Flat 50% off today.",
            )

        val otpDecision = scorer.classify(otpSms, keywordRules = listOf(demoteToPromo))
        assertEquals(SmsCategory.TRANSACTIONS, otpDecision.category)
        assertTrue(otpDecision.whyIsThisHere.safetyGuardTriggered)
        assertTrue(otpDecision.whyIsThisHere.winningSignalSummary.contains("protected from keyword rule"))
        assertNull(otpDecision.whyIsThisHere.appliedScopedRule)

        val debitDecision = scorer.classify(debitSms, keywordRules = listOf(demoteToPromo))
        assertEquals(SmsCategory.TRANSACTIONS, debitDecision.category)
        assertTrue(debitDecision.whyIsThisHere.safetyGuardTriggered)
        assertTrue(debitDecision.passbookEligible)

        val promoDecision = scorer.classify(promoCapSms, keywordRules = listOf(promoteToTx))
        assertEquals(SmsCategory.PROMOTIONS, promoDecision.category)
        assertFalse(promoDecision.whyIsThisHere.safetyGuardTriggered)
    }

    @Test
    fun `classifyBatch pre-normalizes keyword rules with single-message parity and stays backwards-compatible`() {
        val rules =
            listOf(
                KeywordRuleMatchSpec(
                    ruleId = "kw-gym",
                    keyword = "gym",
                    targetCategory = SmsCategory.CUSTOM_FOLDER,
                    customFolderName = "Fitness",
                ),
                KeywordRuleMatchSpec(
                    ruleId = "kw-club",
                    keyword = "clubhouse",
                    targetCategory = SmsCategory.GENERAL,
                ),
            )
        val batch =
            listOf(
                IncomingSms("b1", "+919876543210", "Heading to the GYM at 7pm"),
                IncomingSms("b2", "+919800001111", "Clubhouse meeting tomorrow"),
                IncomingSms("b3", "AX-HDFCBK-S", "Rs. 500.00 debited from A/c XX1234 at GYM on 05-Dec-2026."),
                IncomingSms("b4", "+919811112222", "Regular chat message"),
            )

        val singleResults = batch.map { scorer.classify(it, keywordRules = rules) }
        val batchResults = scorer.classifyBatch(batch, keywordRules = rules)
        assertEquals(singleResults, batchResults)

        // Backwards compatibility: existing callers omit keywordRules completely
        val legacySingle = scorer.classify(batch.first())
        val legacyBatch = scorer.classifyBatch(batch)
        assertEquals(SmsCategory.PERSONAL, legacySingle.category)
        assertEquals(batch.size, legacyBatch.size)
    }
}
