package com.mysmsapp.privatesms.core.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtpCodeExtractorTest {

    @Test
    fun `extracts 4 to 8 digit numeric OTPs in common English and Indian formats`() {
        assertEquals("482916", OtpCodeExtractor.extractOtpCode("Your verification code is 482916. Do not share."))
        assertEquals("7391", OtpCodeExtractor.extractOtpCode("OTP: 7391 for your login."))
        assertEquals("84920192", OtpCodeExtractor.extractOtpCode("84920192 is your one-time password for NetBanking."))
        assertEquals("592014", OtpCodeExtractor.extractOtpCode("G-592014 is your Google verification code."))
        assertTrue(OtpCodeExtractor.isOtpMessage("Your OTP is 482916"))
    }

    @Test
    fun `extracts alphanumeric 4 to 8 character OTP codes`() {
        assertEquals("4K9P2M", OtpCodeExtractor.extractOtpCode("Your login code is 4K9P2M. Do not share with anyone."))
        assertEquals("A7B9C2", OtpCodeExtractor.extractOtpCode("Verification code: A7B9C2 for portal sign-in."))
    }

    @Test
    fun `excludes currency amounts, dates, phone numbers, account masks, and PNRs`() {
        // Pure banking transaction (no OTP keyword)
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Rs. 4500.00 debited from A/c XX4321 on 11/12/2026. Call 1800-123-4567 if not you.",
            ),
        )
        assertFalse(
            OtpCodeExtractor.isOtpMessage(
                "INR 15000 spent on card ending 9876 on 2026-12-11. PNR 4521896321.",
            ),
        )

        // Mixed message containing amount, card last4, date, helpline, AND real OTP
        val mixedSms =
            "Rs. 5000 txn on card ending 4321 on 11/12/2026. Your OTP is 849201. Do not share. Call 1800-202-6161."
        assertEquals("849201", OtpCodeExtractor.extractOtpCode(mixedSms))

        // Mixed message with PNR and train number alongside OTP
        val travelOtp = "PNR 4521896321 for train 12951. Use verification code 654321 to confirm."
        assertEquals("654321", OtpCodeExtractor.extractOtpCode(travelOtp))

        // Message with OTP keyword but only a currency amount and date (no valid OTP token)
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Do not share your card ending 4321. Amount Rs. 2500 valid till 2026.",
            ),
        )
    }
}
