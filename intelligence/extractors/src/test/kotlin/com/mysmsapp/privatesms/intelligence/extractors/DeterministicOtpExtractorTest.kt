package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.IncomingSms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DeterministicOtpExtractorTest {

    private val extractor = DeterministicOtpExtractor()
    private val now = 1_765_000_000_000L

    @Test
    fun `extracts 6-digit numeric OTP and formats with space`() {
        val sms = IncomingSms(
            messageId = "otp-1",
            sender = "AX-HDFCBK-S",
            body = "482910 is your OTP for HDFC Bank NetBanking login. Valid for 10 mins. Do not share.",
            timestampEpochMs = now - 60_000L,
        )
        val extracted = extractor.extract(sms, rawSmsRowId = 42L)
        assertNotNull(extracted)
        assertEquals("482910", extracted!!.code)
        assertEquals("482 910", extracted.formattedCode)
        assertEquals(42L, extracted.rawSmsRowId)
        assertEquals("HDFC Bank", extracted.serviceName)
    }

    @Test
    fun `extracts 4-digit and 8-char alphanumeric OTP codes`() {
        val fourDigit = IncomingSms(
            messageId = "otp-4",
            sender = "AD-SWIGGY-S",
            body = "Your Swiggy delivery verification code is 7391.",
            timestampEpochMs = now,
        )
        val alphaNum = IncomingSms(
            messageId = "otp-6a",
            sender = "VM-GOOGIN-S",
            body = "G-48A9K2 is your Google verification code.",
            timestampEpochMs = now,
        )
        val eightChar = IncomingSms(
            messageId = "otp-8",
            sender = "VM-PORTAL-S",
            body = "Your login verification code is AB92K48X for secure access.",
            timestampEpochMs = now,
        )

        val e4 = extractor.extract(fourDigit)
        assertNotNull(e4)
        assertEquals("7391", e4!!.code)

        val e6a = extractor.extract(alphaNum)
        assertNotNull(e6a)
        assertEquals("48A9K2", e6a!!.code)

        val e8 = extractor.extract(eightChar)
        assertNotNull(e8)
        assertEquals("AB92K48X", e8!!.code)
    }

    @Test
    fun `deduplicates strictly by messageId and respects 10-minute recency window`() {
        val recent = IncomingSms(
            messageId = "dup-1",
            sender = "AD-AIRTEL-S",
            body = "Your OTP is 849201 for Airtel login.",
            timestampEpochMs = now - 120_000L,
        )
        val duplicateSameId = recent.copy(body = "Your OTP is 849201 for Airtel login.")
        val expired = IncomingSms(
            messageId = "old-1",
            sender = "AX-ICICIB-S",
            body = "OTP 619204 for ICICI Bank transaction.",
            timestampEpochMs = now - 15 * 60_000L,
        )

        val results = extractor.extractRecentDeduplicated(
            messages = listOf(recent, duplicateSameId, expired),
            nowEpochMs = now,
        )
        assertEquals(1, results.size)
        assertEquals("849201", results.single().code)
    }

    @Test
    fun `zero false positives on INR amounts, dates, 10-digit phones, masked accounts, PNRs, and RRNs`() {
        val nonOtpMessages = listOf(
            IncomingSms(
                messageId = "fp-amount",
                sender = "VM-HDFCBK-T",
                body = "Your OTP-verified UPI payment of Rs. 4829.00 from A/c XX4821 on 18-12-2026 succeeded. RRN 412345678901.",
                timestampEpochMs = now,
            ),
            IncomingSms(
                messageId = "fp-phone",
                sender = "AD-AIRTEL-S",
                body = "For verification help call 9820144120 or 1800-103-4444. Card ending 9012.",
                timestampEpochMs = now,
            ),
            IncomingSms(
                messageId = "fp-pnr",
                sender = "AD-IRCTCI-S",
                body = "IRCTC booking confirmation code PNR 4829104829 for 18/12/2026 confirmed.",
                timestampEpochMs = now,
            ),
            IncomingSms(
                messageId = "fp-plain-debit",
                sender = "VM-SBIBNK-T",
                body = "Rs 1450.00 debited from A/c XX5678 on 12/12/26 at Metro Mart. Avl Bal Rs 24500.00.",
                timestampEpochMs = now,
            ),
        )

        for (sms in nonOtpMessages) {
            val extracted = extractor.extract(sms)
            assertNull("Expected zero false positives for ${sms.messageId}, got ${extracted?.code}", extracted)
        }
    }
}
