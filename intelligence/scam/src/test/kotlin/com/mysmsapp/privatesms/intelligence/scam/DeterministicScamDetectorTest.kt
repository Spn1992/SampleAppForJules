package com.mysmsapp.privatesms.intelligence.scam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeterministicScamDetectorTest {
    private val detector = DeterministicScamDetector()

    @Test
    fun `flags personal-number bank impersonation with shortener and urgency threat as HIGH risk`() {
        val result =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "+919876543210",
                    body = "Dear HDFC customer, your account will be blocked today! Update KYC immediately at https://bit.ly/hdfc-kyc-now",
                ),
            )
        assertTrue(result.isSuspicious)
        assertTrue(result.isHighRisk)
        assertEquals(ScamSignalSeverity.HIGH, result.severity)
        val types = result.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.PERSONAL_NUMBER_IMPERSONATION in types)
        assertTrue(ScamSignalType.RISKY_URL_SHORTENER in types)
        assertTrue(ScamSignalType.URGENCY_COERCION_THREAT in types)
    }

    @Test
    fun `flags APK download, IP literal, punycode, and header-content mismatch`() {
        val apkResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "+919811112222",
                    body = "Your electricity power will be disconnected tonight. Install http://192.168.1.44/bescom-bill.apk immediately.",
                ),
            )
        assertTrue(apkResult.isHighRisk)
        val apkTypes = apkResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.RISKY_URL_APK_DOWNLOAD in apkTypes)
        assertTrue(ScamSignalType.RISKY_URL_IP_LITERAL in apkTypes)
        assertTrue(ScamSignalType.RISKY_URL_INSECURE_HTTP in apkTypes)

        val mismatchResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "VM-ZOMATO-P",
                    body = "Urgent SBI YONO KYC suspended! Verify at https://xn--sbi-verify-9a.com/login now.",
                ),
            )
        assertTrue(mismatchResult.isSuspicious)
        val mismatchTypes = mismatchResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.HEADER_CONTENT_MISMATCH in mismatchTypes)
        assertTrue(ScamSignalType.RISKY_URL_PUNYCODE in mismatchTypes)
    }

    @Test
    fun `produces zero false positives on legitimate Indian bank, UPI, and utility SMS`() {
        val legitSamples =
            listOf(
                ScamEvaluationInput(
                    sender = "AD-HDFCBK-S",
                    body = "Rs.1,250.00 debited from A/c XX1234 on 12-04-26 to VPA swiggy@axisbank (UPI Ref No 610293847561).",
                ),
                ScamEvaluationInput(
                    sender = "AX-SBIINB-S",
                    body = "Your OTP for SBI NetBanking transaction is 849201. Do not share with anyone.",
                ),
                ScamEvaluationInput(
                    sender = "JM-BESCOM-S",
                    body = "Your BESCOM electricity bill of Rs 1,450 for Account 1234567890 is due on 25-04-2026.",
                ),
                ScamEvaluationInput(
                    sender = "+919820144120",
                    body = "Hey! Are we still meeting for dinner at 8 PM tonight?",
                ),
            )
        for (sample in legitSamples) {
            val result = detector.evaluate(sample)
            assertFalse("Unexpected scam flag on legitimate message: ${sample.body}", result.isSuspicious)
        }
    }

    @Test
    fun `evaluates under 20ms per message deterministically`() {
        val sample =
            ScamEvaluationInput(
                sender = "+919876543210",
                body = "Your SBI account KYC suspended! Click https://tinyurl.com/fake-sbi immediately.",
            )
        // Warm up regex compilation
        repeat(10) { detector.evaluate(sample) }

        val startNanos = System.nanoTime()
        repeat(200) { detector.evaluate(sample) }
        val avgMillis = (System.nanoTime() - startNanos) / 1_000_000.0 / 200.0
        assertTrue("Expected < 20ms per message, was ${avgMillis}ms", avgMillis < 20.0)
    }

    @Test
    fun `flags at-userinfo URLs wrapping IP literal, shortener, punycode, and plain domains`() {
        val ipSpoofResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "AD-HDFCBK-S",
                    body = "Review statement at https://hdfcbank.com@192.168.1.50/kyc",
                ),
            )
        assertTrue(ipSpoofResult.isHighRisk)
        val ipSpoofTypes = ipSpoofResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.RISKY_URL_USERINFO_SPOOF in ipSpoofTypes)
        assertTrue(ScamSignalType.RISKY_URL_IP_LITERAL in ipSpoofTypes)

        val shortenerSpoofResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "AX-SBIINB-S",
                    body = "Check details at https://sbi.co.in@bit.ly/x",
                ),
            )
        assertTrue(shortenerSpoofResult.isHighRisk)
        val shortenerSpoofTypes = shortenerSpoofResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.RISKY_URL_USERINFO_SPOOF in shortenerSpoofTypes)
        assertTrue(ScamSignalType.RISKY_URL_SHORTENER in shortenerSpoofTypes)

        val punycodeSpoofResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "AD-HDFCBK-S",
                    body = "Sign in at https://hdfcbank.com:443@xn--sbi-verify-9a.com/login",
                ),
            )
        assertTrue(punycodeSpoofResult.isHighRisk)
        val punycodeSpoofTypes = punycodeSpoofResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.RISKY_URL_USERINFO_SPOOF in punycodeSpoofTypes)
        assertTrue(ScamSignalType.RISKY_URL_PUNYCODE in punycodeSpoofTypes)

        val plainSpoofResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "AD-HDFCBK-S",
                    body = "Confirm details at https://hdfcbank.com@evil-verify.example/login",
                ),
            )
        assertTrue(plainSpoofResult.isSuspicious)
        assertEquals(ScamSignalSeverity.MEDIUM, plainSpoofResult.severity)
        val plainSpoofTypes = plainSpoofResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.RISKY_URL_USERINFO_SPOOF in plainSpoofTypes)
    }

    @Test
    fun `flags raw Unicode lookalike domains as RISKY_URL_PUNYCODE`() {
        // Cyrillic small letter 'а' (U+0430) in place of ASCII 'a'
        val result =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "AD-HDFCBK-S",
                    body = "Open https://hdfcb\u0430nk.com/kyc to review your statement.",
                ),
            )
        assertTrue(result.isSuspicious)
        assertEquals(ScamSignalSeverity.MEDIUM, result.severity)
        val types = result.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.RISKY_URL_PUNYCODE in types)
        assertTrue(
            result.signals
                .first { it.type == ScamSignalType.RISKY_URL_PUNYCODE }
                .reason
                .contains("non-ASCII", ignoreCase = true),
        )
    }

    @Test
    fun `flags single-trigger 140-series bank and urgency lures as promotional mismatch`() {
        val bankLureResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "1408800123",
                    body = "Dear customer, your HDFC Bank account has a pending KYC update.",
                ),
            )
        assertTrue(bankLureResult.isSuspicious)
        assertEquals(ScamSignalSeverity.MEDIUM, bankLureResult.severity)
        val bankLureTypes = bankLureResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.HEADER_CONTENT_MISMATCH in bankLureTypes)
        assertFalse(ScamSignalType.PERSONAL_NUMBER_IMPERSONATION in bankLureTypes)
        assertTrue(
            bankLureResult.signals
                .first { it.type == ScamSignalType.HEADER_CONTENT_MISMATCH }
                .reason
                .contains("140-series", ignoreCase = true),
        )

        val urgencyLureResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "+91 140-8800123",
                    body = "Urgent action required: avoid disconnection tonight by replying immediately.",
                ),
            )
        assertTrue(urgencyLureResult.isHighRisk)
        val urgencyLureTypes = urgencyLureResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.HEADER_CONTENT_MISMATCH in urgencyLureTypes)
        assertTrue(ScamSignalType.URGENCY_COERCION_THREAT in urgencyLureTypes)
        assertFalse(ScamSignalType.PERSONAL_NUMBER_IMPERSONATION in urgencyLureTypes)
    }

    @Test
    fun `does not falsely flag 160-series transactional senders, UPI VPAs, or ASCII URLs with trailing punctuation`() {
        val legitSamples =
            listOf(
                ScamEvaluationInput(
                    sender = "1600123456",
                    body = "Dear customer, your HDFC Bank account statement for April is ready.",
                ),
                ScamEvaluationInput(
                    sender = "+91 160-0123456",
                    body = "Your SBI credit card statement is generated. Visit https://sbi.co.in for details.",
                ),
                ScamEvaluationInput(
                    sender = "AD-HDFCBK-S",
                    body = "Paid Rs.420.00 to swiggy@axisbank via UPI. Receipt at https://hdfcbank.com/help?ref=user@domain.com",
                ),
                ScamEvaluationInput(
                    sender = "AX-SBIINB-S",
                    body =
                        "Read the official notice at \u201Chttps://sbi.co.in\u201D, " +
                            "or check https://hdfcbank.com\u2019 and [https://rbi.org.in].",
                ),
            )
        for (sample in legitSamples) {
            val result = detector.evaluate(sample)
            assertFalse("Unexpected scam flag on legitimate message: ${sample.body}", result.isSuspicious)
            assertEquals("Expected zero signals for legitimate message: ${sample.body}", emptyList<ScamSignalHit>(), result.signals)
        }
    }

    @Test
    fun `ignores inline-quoted bank or KYC text from personal numbers while flagging unquoted impersonation`() {
        val quotedStraight =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "+919876543210",
                    body =
                        "> \"Dear HDFC customer, your account will be blocked today! Update KYC immediately.\"\n" +
                            "Is this message you got a scam?",
                ),
            )
        assertFalse(quotedStraight.isSuspicious)
        assertEquals(ScamSignalSeverity.NONE, quotedStraight.severity)
        assertFalse(quotedStraight.signals.any { it.type == ScamSignalType.PERSONAL_NUMBER_IMPERSONATION })

        val quotedCurly =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "+919876543210",
                    body =
                        "> \u201CYour SBI YONO KYC is suspended, verify today.\u201D\n" +
                            "Please ignore that forwarded text.",
                ),
            )
        assertFalse(quotedCurly.isSuspicious)
        assertEquals(ScamSignalSeverity.NONE, quotedCurly.severity)

        val unquotedLure =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "+919876543210",
                    body = "Dear HDFC customer, your account will be blocked today! Update KYC immediately.",
                ),
            )
        assertTrue(unquotedLure.isSuspicious)
        assertTrue(unquotedLure.signals.any { it.type == ScamSignalType.PERSONAL_NUMBER_IMPERSONATION })

        // Non-quote '>' line must NOT be stripped.
        val nonQuoteGreaterThan =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "+919876543210",
                    body = "> Dear HDFC customer, your account will be blocked today! Update KYC immediately.",
                ),
            )
        assertTrue(nonQuoteGreaterThan.isSuspicious)
        assertTrue(nonQuoteGreaterThan.signals.any { it.type == ScamSignalType.PERSONAL_NUMBER_IMPERSONATION })
    }

    @Test
    fun `does not flag urgent bank or KYC notices from 160-series, legacy DLT, or unhyphenated non-promo headers`() {
        val officialSenders =
            listOf(
                "1600123456",
                "+911600123456",
                "91-1600123456",
                "AX-HDFCBK",
                "AX HDFCBK-S",
                "AXHDFCBK-T",
            )
        val urgentBody =
            "Dear HDFC Bank customer, urgent action required: update your KYC today to avoid account suspension."

        for (sender in officialSenders) {
            val result =
                detector.evaluate(
                    ScamEvaluationInput(
                        sender = sender,
                        body = urgentBody,
                    ),
                )
            val types = result.signals.map { it.type }.toSet()
            assertFalse("Did not expect HEADER_CONTENT_MISMATCH for $sender", ScamSignalType.HEADER_CONTENT_MISMATCH in types)
            assertFalse("Did not expect HIGH severity for $sender", result.severity == ScamSignalSeverity.HIGH)
            assertFalse("Did not expect suspicious flag for $sender without risky URLs", result.isSuspicious)
        }
    }

    @Test
    fun `flags urgent institutional notices from unhyphenated, space-separated, hyphenated -P, and 140-series promo senders`() {
        val promoSenders =
            listOf(
                "GJMEESHO-P",
                "GJ MEESHO-P",
                "GJ-MEESHO-P",
                "1401234567",
            )
        val urgentBody =
            "Dear HDFC Bank customer, your account will be blocked today! Update your KYC immediately."

        for (sender in promoSenders) {
            val result =
                detector.evaluate(
                    ScamEvaluationInput(
                        sender = sender,
                        body = urgentBody,
                    ),
                )
            val types = result.signals.map { it.type }.toSet()
            assertTrue("Expected HEADER_CONTENT_MISMATCH for $sender", ScamSignalType.HEADER_CONTENT_MISMATCH in types)
            assertTrue("Expected suspicious flag for $sender", result.isSuspicious)
        }
    }

    @Test
    fun `still flags urgent institutional notices from bare unprefixed alphanumeric headers and personal mobile numbers`() {
        val bareAlphaResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "VERIFY",
                    body = "Dear HDFC Bank customer, your account will be blocked today! Update your KYC immediately.",
                ),
            )
        val bareAlphaTypes = bareAlphaResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.HEADER_CONTENT_MISMATCH in bareAlphaTypes)
        assertEquals(ScamSignalSeverity.HIGH, bareAlphaResult.severity)

        val mobileResult =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "+919876543210",
                    body = "Dear HDFC Bank customer, your account will be blocked today! Update your KYC immediately.",
                ),
            )
        val mobileTypes = mobileResult.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.PERSONAL_NUMBER_IMPERSONATION in mobileTypes)
        assertEquals(ScamSignalSeverity.HIGH, mobileResult.severity)
    }

    @Test
    fun `keeps high-risk URL checks active even on 160-series and legacy DLT headers`() {
        val apkFrom160 =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "1600123456",
                    body = "Install update at https://example.com/update.apk immediately.",
                ),
            )
        assertTrue(apkFrom160.isHighRisk)
        assertTrue(apkFrom160.signals.any { it.type == ScamSignalType.RISKY_URL_APK_DOWNLOAD })

        val ipFromLegacy =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "AX-HDFCBK",
                    body = "Verify your HDFC Bank KYC at https://192.168.1.44/kyc now.",
                ),
            )
        assertTrue(ipFromLegacy.isSuspicious)
        assertTrue(ipFromLegacy.signals.any { it.type == ScamSignalType.RISKY_URL_IP_LITERAL })

        val insecureShortenerFromLegacy =
            detector.evaluate(
                ScamEvaluationInput(
                    sender = "VM-SCAMTX",
                    body = "URGENT: Your KYC is blocked! Click http://bit.ly/fake-kyc-999 now to verify account.",
                ),
            )
        assertTrue(insecureShortenerFromLegacy.isSuspicious)
        val legacyUrlTypes = insecureShortenerFromLegacy.signals.map { it.type }.toSet()
        assertTrue(ScamSignalType.RISKY_URL_SHORTENER in legacyUrlTypes)
        assertTrue(ScamSignalType.RISKY_URL_INSECURE_HTTP in legacyUrlTypes)
    }
}
