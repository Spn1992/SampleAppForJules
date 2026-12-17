package com.mysmsapp.privatesms.intelligence.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockRuleEvaluatorTest {
    private val evaluator = BlockRuleEvaluator()

    @Test
    fun `quarantines unknown sender when policy is enabled and sender is not a saved contact`() {
        val result =
            evaluator.evaluate(
                rules = emptyList(),
                senderAddress = "+919876543210",
                messageBody = "Hey, check out this amazing deal today!",
                isSavedContact = false,
                quarantinePolicy = UnknownSenderQuarantinePolicy(enabled = true),
            )

        assertTrue(result.isQuarantined)
        assertTrue(result.isBlockedOrQuarantined)
        assertTrue(result.quarantinedAsUnknownSender)
        assertFalse(result.protectedBySafetyGuard)
        assertEquals(RuleMatchAction.QUARANTINE, result.action)
    }

    @Test
    fun `does not quarantine saved contact even when unknown-sender quarantine is enabled`() {
        val result =
            evaluator.evaluate(
                rules = emptyList(),
                senderAddress = "+919876543210",
                messageBody = "Are we still on for dinner tonight?",
                isSavedContact = true,
                quarantinePolicy = UnknownSenderQuarantinePolicy(enabled = true),
            )

        assertFalse(result.isBlockedOrQuarantined)
        assertFalse(result.quarantinedAsUnknownSender)
        assertNull(result.action)
    }

    @Test
    fun `does not quarantine unknown sender when policy and unknown-sender rule are disabled`() {
        val disabledRule =
            BlockRuleSpec(
                ruleId = "u1",
                kind = BlockRuleKind.UNKNOWN_SENDER,
                enabled = false,
            )

        val result =
            evaluator.evaluate(
                rules = listOf(disabledRule),
                senderAddress = "+919876543210",
                messageBody = "Hello from an unknown number",
                isSavedContact = false,
                quarantinePolicy = UnknownSenderQuarantinePolicy(enabled = false),
            )

        assertFalse(result.isBlockedOrQuarantined)
        assertNull(result.action)
    }

    @Test
    fun `enabling UNKNOWN_SENDER rule in rule list triggers quarantine for non-contacts`() {
        val rule =
            BlockRuleSpec(
                ruleId = "quarantine-unknown",
                kind = BlockRuleKind.UNKNOWN_SENDER,
                action = RuleMatchAction.QUARANTINE,
                enabled = true,
            )

        val unknownResult =
            evaluator.evaluate(
                rules = listOf(rule),
                senderAddress = "+919800001111",
                messageBody = "Win a free voucher now!",
                isSavedContact = false,
            )
        assertTrue(unknownResult.isQuarantined)
        assertEquals(rule, unknownResult.matchedRule)

        val savedResult =
            evaluator.evaluate(
                rules = listOf(rule),
                senderAddress = "+919800001111",
                messageBody = "Win a free voucher now!",
                isSavedContact = true,
            )
        assertFalse(savedResult.isBlockedOrQuarantined)
    }

    @Test
    fun `explicit allow rule overrides both block rules and unknown-sender quarantine`() {
        val allowRule =
            BlockRuleSpec(
                ruleId = "allow-1",
                kind = BlockRuleKind.SENDER,
                pattern = "+91 98765-43210",
                action = RuleMatchAction.ALLOW,
            )
        val blockRule =
            BlockRuleSpec(
                ruleId = "block-1",
                kind = BlockRuleKind.KEYWORD,
                pattern = "voucher",
                action = RuleMatchAction.BLOCK,
            )

        val result =
            evaluator.evaluate(
                rules = listOf(blockRule, allowRule),
                senderAddress = "9876543210",
                messageBody = "Here is your voucher code",
                isSavedContact = false,
                quarantinePolicy = UnknownSenderQuarantinePolicy(enabled = true),
            )

        assertTrue(result.isExplicitlyAllowed)
        assertFalse(result.isBlockedOrQuarantined)
        assertEquals(allowRule, result.matchedRule)
    }

    @Test
    fun `explicit sender and header block rules override saved-contact status and OTP safety guard`() {
        val senderBlock =
            BlockRuleSpec(
                ruleId = "b-sender",
                kind = BlockRuleKind.SENDER,
                pattern = "+919811112222",
            )
        val headerBlock =
            BlockRuleSpec(
                ruleId = "b-header",
                kind = BlockRuleKind.HEADER,
                pattern = "HDFCBK",
            )
        val rules = listOf(senderBlock, headerBlock)

        val savedBlocked =
            evaluator.evaluate(
                rules = rules,
                senderAddress = "9811112222",
                messageBody = "Hi",
                isSavedContact = true,
                quarantinePolicy = UnknownSenderQuarantinePolicy(enabled = true),
            )
        assertTrue(savedBlocked.isBlocked)
        assertEquals(senderBlock, savedBlocked.matchedRule)

        val headerBlocked =
            evaluator.evaluate(
                rules = rules,
                senderAddress = "AX-HDFCBK-T",
                messageBody = "Your OTP is 849201",
                isSavedContact = false,
                quarantinePolicy = UnknownSenderQuarantinePolicy(enabled = true),
            )
        assertTrue(headerBlocked.isBlocked)
        assertEquals(headerBlock, headerBlocked.matchedRule)
    }

    @Test
    fun `explicit prefix and keyword block rules match telemarketers and blocked phrases`() {
        val prefixBlock =
            BlockRuleSpec(
                ruleId = "b-prefix",
                kind = BlockRuleKind.PREFIX,
                pattern = "140",
            )
        val keywordBlock =
            BlockRuleSpec(
                ruleId = "b-kw",
                kind = BlockRuleKind.KEYWORD,
                pattern = "guaranteed jackpot",
            )
        val rules = listOf(prefixBlock, keywordBlock)

        val prefixBlocked =
            evaluator.evaluate(
                rules = rules,
                senderAddress = "+911409988776",
                messageBody = "Special offer",
                isSavedContact = false,
            )
        assertTrue(prefixBlocked.isBlocked)
        assertEquals(prefixBlock, prefixBlocked.matchedRule)

        val keywordBlocked =
            evaluator.evaluate(
                rules = rules,
                senderAddress = "+919900112233",
                messageBody = "Claim your GUARANTEED JACKPOT today",
                isSavedContact = true,
            )
        assertTrue(keywordBlocked.isBlocked)
        assertEquals(keywordBlock, keywordBlocked.matchedRule)
    }

    @Test
    fun `protects OTP and verified TRAI transactional or government messages from unknown-sender quarantine`() {
        val policy = UnknownSenderQuarantinePolicy(enabled = true, protectOtpAndTransactional = true)

        val otpResult =
            evaluator.evaluate(
                rules = emptyList(),
                senderAddress = "+919876543210",
                messageBody = "Your verification code is 482910. Valid for 5 mins.",
                isSavedContact = false,
                quarantinePolicy = policy,
            )
        assertFalse(otpResult.isBlockedOrQuarantined)
        assertTrue(otpResult.protectedBySafetyGuard)

        val alphaOtpResult =
            evaluator.evaluate(
                rules = emptyList(),
                senderAddress = "+919876543210",
                messageBody = "Use passcode G7K9M2 to sign in.",
                isSavedContact = false,
                quarantinePolicy = policy,
            )
        assertFalse(alphaOtpResult.isBlockedOrQuarantined)
        assertTrue(alphaOtpResult.protectedBySafetyGuard)

        val traiTResult =
            evaluator.evaluate(
                rules = emptyList(),
                senderAddress = "VM-HDFCBK-T",
                messageBody = "Rs. 2500 debited from your account.",
                isSavedContact = false,
                quarantinePolicy = policy,
            )
        assertFalse(traiTResult.isBlockedOrQuarantined)
        assertTrue(traiTResult.protectedBySafetyGuard)

        val traiGResult =
            evaluator.evaluate(
                rules = emptyList(),
                senderAddress = "AD-UIDAIG-G",
                messageBody = "Your Aadhaar update request has been processed.",
                isSavedContact = false,
                quarantinePolicy = policy,
            )
        assertFalse(traiGResult.isBlockedOrQuarantined)
        assertTrue(traiGResult.protectedBySafetyGuard)

        // When safety guard is disabled, non-contact transactional messages are quarantined
        val strictPolicy = UnknownSenderQuarantinePolicy(enabled = true, protectOtpAndTransactional = false)
        val strictResult =
            evaluator.evaluate(
                rules = emptyList(),
                senderAddress = "VM-HDFCBK-T",
                messageBody = "Rs. 2500 debited from your account.",
                isSavedContact = false,
                quarantinePolicy = strictPolicy,
            )
        assertTrue(strictResult.isQuarantined)
        assertFalse(strictResult.protectedBySafetyGuard)
    }
}
