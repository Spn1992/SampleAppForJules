package com.mysmsapp.privatesms.intelligence.scam

import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligencePluginKind
import com.mysmsapp.privatesms.core.model.ScamSeverity
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScamSignalBoundaryTest {
    private val scorer = JointSmsScorer()
    private val plugin = RulePackScamShieldPlugin(RulePackScamShieldPlugin.loadConfig())

    @Test
    fun `scam shield flags personal impersonation, shortened links, header mismatch, and urgency threats`() {
        assertEquals(IntelligencePluginKind.SCAM_DETECTOR, plugin.kind)
        assertEquals("2.4.0", plugin.rulePackVersion)

        // 1. Personal 10-digit number impersonating SBI KYC + bit.ly shortener + urgency
        val kycScam = IncomingSms(
            messageId = "scam-1",
            sender = "+91 98201 44120",
            body = "Your SBI KYC expires tonight, click bit.ly/kyc-now or account will be blocked.",
            timestampEpochMs = 1_765_000_000_000L,
        )
        val kycResult = plugin.evaluate(kycScam, scorer.classify(kycScam))
        assertNotNull(kycResult)
        assertEquals(ScamSeverity.HIGH, kycResult?.severity)
        assertTrue(kycResult!!.unknownSenderLinksDisabled)
        assertTrue(kycResult.extractedUrls.any { it.contains("bit.ly/kyc-now") })
        assertTrue(kycResult.matchedRuleIds.contains("scam.personal_number_impersonation"))
        assertEquals("2.4.0", kycResult.rulePackVersion)

        // 2. Promotional -P header sending fake OTP/KYC alert
        val promoMismatch = IncomingSms(
            messageId = "scam-2",
            sender = "AD-FAKEBK-P",
            body = "Urgent: Your OTP is 491200 to verify PAN and prevent account blocked.",
            timestampEpochMs = 1_765_000_000_000L,
        )
        val mismatchResult = plugin.evaluate(promoMismatch, scorer.classify(promoMismatch))
        assertNotNull(mismatchResult)
        assertEquals(ScamSeverity.HIGH, mismatchResult?.severity)

        // 3. APK / raw IP link
        val apkScam = IncomingSms(
            messageId = "scam-3",
            sender = "9876543210",
            body = "Electricity will be disconnected tonight. Install http://192.168.1.50/billpay.apk now.",
            timestampEpochMs = 1_765_000_000_000L,
        )
        val apkResult = plugin.evaluate(apkScam, scorer.classify(apkScam))
        assertNotNull(apkResult)
        assertTrue(apkResult!!.unknownSenderLinksDisabled)
        assertTrue(apkResult.matchedRuleIds.contains("scam.shortened_or_suspicious_url"))
    }

    @Test
    fun `scam shield produces zero false positives on legitimate Indian bank and personal SMS`() {
        val legitBank = IncomingSms(
            messageId = "legit-1",
            sender = "AX-HDFCBK-S",
            body = "Debited INR 1,450.00 via UPI to Swiggy on 09-Dec-2026. Avl Bal INR 48,910.00.",
            timestampEpochMs = 1_765_000_000_000L,
        )
        assertNull(plugin.evaluate(legitBank, scorer.classify(legitBank)))

        val legitPersonal = IncomingSms(
            messageId = "legit-2",
            sender = "+91 98201 44120",
            body = "Hey, reached the station safely! Call me when you are free.",
            timestampEpochMs = 1_765_000_000_000L,
        )
        assertNull(plugin.evaluate(legitPersonal, scorer.classify(legitPersonal)))
    }
}
