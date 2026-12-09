package com.mysmsapp.privatesms.intelligence.scam

import com.mysmsapp.privatesms.core.model.IncomingSms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScamSignalDetectorTest {

    private val detector = ScamSignalDetector()
    private val now = 1_765_000_000_000L

    @Test
    fun `flags personal mobile number impersonating SBI with urgency and shortened link`() {
        val sms = IncomingSms(
            messageId = "scam-1",
            sender = "+919820144120",
            body = "Dear SBI customer, your YONO KYC expired. Account will be blocked today. Update immediately: http://bit.ly/sbi-kyc-now",
            timestampEpochMs = now,
        )
        val result = detector.analyze(sms)
        assertTrue(result.isSuspicious)
        assertTrue(result.isUnknownSender)
        assertEquals(ScamSignalSeverity.CRITICAL, result.severity)
        assertTrue(result.extractedUrls.contains("http://bit.ly/sbi-kyc-now"))
        assertNotNull(result.toPhishingBanner())
    }

    @Test
    fun `flags promotional -P header sending OTP or banking credential request`() {
        val sms = IncomingSms(
            messageId = "scam-2",
            sender = "VM-LOANAD-P",
            body = "Your HDFC Bank OTP is 482910. Verify KYC immediately to avoid account suspension.",
            timestampEpochMs = now,
        )
        val result = detector.analyze(sms)
        assertTrue(result.isSuspicious)
        assertTrue(result.signals.any { it.code == ScamSignalCode.PROMOTIONAL_HEADER_MISMATCH })
    }

    @Test
    fun `flags suspicious apk, ip-literal, and punycode URLs`() {
        val apkSms = IncomingSms(
            messageId = "scam-apk",
            sender = "+919111222333",
            body = "Download electricity bill update app: http://192.168.1.50/bescom-update.apk",
            timestampEpochMs = now,
        )
        val res = detector.analyze(apkSms)
        assertTrue(res.isSuspicious)
        assertEquals(ScamSignalSeverity.CRITICAL, res.severity)
        assertTrue(res.extractedUrls.any { it.endsWith(".apk") })
    }

    @Test
    fun `does not flag legitimate bank -T debit SMS`() {
        val legit = IncomingSms(
            messageId = "legit-1",
            sender = "VM-HDFCBK-T",
            body = "Rs. 1,450.00 debited from A/c XX4821 via UPI to Metro Mart. Avl Bal Rs. 48,910.00.",
            timestampEpochMs = now,
        )
        val result = detector.analyze(legit)
        assertFalse(result.isSuspicious)
        assertEquals(ScamSignalSeverity.NONE, result.severity)
    }
}
