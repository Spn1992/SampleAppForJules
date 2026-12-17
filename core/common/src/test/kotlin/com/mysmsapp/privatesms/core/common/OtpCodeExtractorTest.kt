package com.mysmsapp.privatesms.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OtpCodeExtractorTest {
    @Test
    fun `extracts standard 4 to 8 digit OTP codes from authentication messages`() {
        assertEquals("482915", OtpCodeExtractor.extractOtpCode("Your HDFC Bank OTP is 482915. Valid for 5 mins."))
        assertEquals("8392", OtpCodeExtractor.extractOtpCode("8392 is your verification code for ExampleApp."))
        assertEquals("12345678", OtpCodeExtractor.extractOtpCode("Use security passcode 12345678 to confirm login."))
        assertEquals("604219", OtpCodeExtractor.extractOtpCode("G-604219 is your Google verification code."))
        assertEquals("849201", OtpCodeExtractor.extractOtpCode("Your OTP is 849201."))
        assertTrue(OtpCodeExtractor.isOtpMessage("Your login code is 482915"))
    }

    @Test
    fun `rejects currency amounts, dates, times, phone numbers, PNRs, and masked accounts`() {
        assertNull(OtpCodeExtractor.extractOtpCode("Rs 4500.00 debited from A/c XX4829 on 14/06/2026 at 10:30"))
        assertNull(OtpCodeExtractor.extractOtpCode("INR 12000 credited to account ending 9921."))
        assertNull(OtpCodeExtractor.extractOtpCode("Your flight PNR 684920 is confirmed for 2026-08-19."))
        assertNull(OtpCodeExtractor.extractOtpCode("Call customer care at +91 9820144110 for assistance."))
        assertNull(OtpCodeExtractor.extractOtpCode("Order #549201 shipped via courier."))
        assertFalse(OtpCodeExtractor.isOtpMessage("Rs 4500.00 debited from A/c XX4829"))
    }

    @Test
    fun `extracts OTP even when message also mentions an amount or masked account`() {
        val sms = "OTP for txn of Rs. 2500.00 on card XX4829 is 739104. Do not share with anyone."
        assertEquals("739104", OtpCodeExtractor.extractOtpCode(sms))
    }

    @Test
    fun `extracts alphanumeric OTP codes near OTP keywords`() {
        assertEquals("A7B9C2", OtpCodeExtractor.extractOtpCode("Your OTP is A7B9C2. Valid for 10 mins."))
        assertEquals("9K4M2P", OtpCodeExtractor.extractOtpCode("9K4M2P is your code to sign in to ExampleBank."))
        assertEquals("AB12CD", OtpCodeExtractor.extractOtpCode("Use confirmation code AB12CD. Do not share."))
        assertEquals("4X8Y2Z", OtpCodeExtractor.extractOtpCode("2FA code: 4X8Y2Z for your account."))
        assertTrue(OtpCodeExtractor.isOtpMessage("Your verification code is A7B9C2"))
    }

    @Test
    fun `guards against currency suffixes, masked cards, dates, reference numbers, durations, and URLs even with OTP keywords`() {
        assertEquals(
            "9K4M2P",
            OtpCodeExtractor.extractOtpCode(
                "OTP for txn of 2500 INR on card XX4829 dated 14/06/2026 Ref No: REF90812 is 9K4M2P valid for 10mins.",
            ),
        )
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Do not share OTP. 2500 INR spent on card ending 4829 on 14/06/2026 Ref: TXN98765.",
            ),
        )
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Your verification code was not requested for Rs2500 on A/c XX4829 dated 14Jun26.",
            ),
        )
        assertEquals(
            "7A8B9C",
            OtpCodeExtractor.extractOtpCode(
                "Sign-in code: 7A8B9C. Visit https://example.com/a1b2c3 or email ab12cd@okaxis for help.",
            ),
        )
    }

    @Test
    fun `prefers candidate closest to OTP keyword using symmetric edge-to-edge proximity`() {
        val smsBeforeKeyword = "Ref 991122 processed. 849201 is your verification code for login."
        assertEquals("849201", OtpCodeExtractor.extractOtpCode(smsBeforeKeyword))

        val smsAfterKeyword = "Order #549201 update: verification code is 614829 for delivery."
        assertEquals("614829", OtpCodeExtractor.extractOtpCode(smsAfterKeyword))
    }

    @Test
    fun `returns null for blank or non-OTP messages`() {
        assertNull(OtpCodeExtractor.extractOtpCode(""))
        assertNull(OtpCodeExtractor.extractOtpCode("   "))
        assertNull(OtpCodeExtractor.extractOtpCode("Hey, are we still meeting at 1234 Main Street?"))
    }
}
