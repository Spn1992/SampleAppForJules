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
    fun `returns null for blank or non-OTP messages`() {
        assertNull(OtpCodeExtractor.extractOtpCode(""))
        assertNull(OtpCodeExtractor.extractOtpCode("   "))
        assertNull(OtpCodeExtractor.extractOtpCode("Hey, are we still meeting at 1234 Main Street?"))
    }
}
