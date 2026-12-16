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
}
