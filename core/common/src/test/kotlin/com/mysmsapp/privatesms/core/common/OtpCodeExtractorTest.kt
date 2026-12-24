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

    @Test
    fun `does not reject OTPs preceded by ordinary words ending in ac, ending, or inv`() {
        assertEquals("482915", OtpCodeExtractor.extractOtpCode("Your verification code for Mac: 482915"))
        assertEquals("482915", OtpCodeExtractor.extractOtpCode("We are sending 482915 as your verification code."))
        assertEquals("614829", OtpCodeExtractor.extractOtpCode("Your login code for Calvin: 614829"))
        assertEquals("739104", OtpCodeExtractor.extractOtpCode("Use passcode for Isaac: 739104 to sign in."))
    }

    @Test
    fun `ignores mixed-case brand, service, and device tokens preceding OTP keywords`() {
        assertEquals("482915", OtpCodeExtractor.extractOtpCode("Airtel5G OTP is 482915. Do not share."))
        assertEquals("739104", OtpCodeExtractor.extractOtpCode("Jio5G verification code is 739104."))
        assertEquals("849201", OtpCodeExtractor.extractOtpCode("OAuth2 login code is 849201."))
        assertEquals("K9M2P4", OtpCodeExtractor.extractOtpCode("iPhone15 sign-in code is K9M2P4."))
        assertNull(OtpCodeExtractor.extractOtpCode("Do not share your Airtel5G OTP with anyone."))
        assertNull(OtpCodeExtractor.extractOtpCode("Your OAuth2 verification code was not requested."))
    }

    @Test
    fun `rejects tokens inside long URLs exceeding 28-char lookbehind and schemeless domains`() {
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Do not share OTP. Visit https://example.com/very/long/support/path/exceeding/chars/482915 for help.",
            ),
        )
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Your verification code was not requested. Visit app123.example.com/help for support.",
            ),
        )
        assertEquals(
            "739104",
            OtpCodeExtractor.extractOtpCode(
                "Visit https://example.com/very/long/support/path/exceeding/chars/482915 — your OTP is 739104.",
            ),
        )
        assertEquals(
            "9K4M2P",
            OtpCodeExtractor.extractOtpCode(
                "Visit app123.example.com/help after entering verification code 9K4M2P.",
            ),
        )
    }

    @Test
    fun `rejects 4-digit years in month-name dates such as 14-Jun-2026 or 14 Jun 2026`() {
        assertNull(OtpCodeExtractor.extractOtpCode("Your verification code request dated 14-Jun-2026 expired."))
        assertNull(OtpCodeExtractor.extractOtpCode("Your OTP request on 14 Jun 2026 was cancelled."))
        assertNull(OtpCodeExtractor.extractOtpCode("Do not share your passcode. Notice dated June 14, 2026."))
        assertNull(OtpCodeExtractor.extractOtpCode("Security code alert for 2026-Jun-14."))
        assertEquals(
            "482915",
            OtpCodeExtractor.extractOtpCode("Your OTP on 14-Jun-2026 is 482915. Valid for 5 mins."),
        )
    }

    @Test
    fun `extracts valid OTP codes adjacent to commas or periods in natural prose`() {
        assertEquals("123456", OtpCodeExtractor.extractOtpCode("Your OTP is 123456, do not share it"))
        assertEquals("482910", OtpCodeExtractor.extractOtpCode("Use verification code 482910, valid for 5 mins"))
        assertEquals("123456", OtpCodeExtractor.extractOtpCode("Your verification code is, 123456."))
        assertEquals("123456", OtpCodeExtractor.extractOtpCode("Alert,123456 is your OTP."))
        assertEquals("482910", OtpCodeExtractor.extractOtpCode("Notice.482910 is your verification code."))
        assertEquals("A7B9C2", OtpCodeExtractor.extractOtpCode("Your OTP is A7B9C2, valid for 10 mins."))
        assertEquals("123456", OtpCodeExtractor.extractOtpCode("OTP: 123456,"))
        assertEquals("123456", OtpCodeExtractor.extractOtpCode(",123456 is your OTP"))
    }

    @Test
    fun `rejects comma-grouped and decimal numeric amounts with adjacent digits across punctuation`() {
        assertNull(OtpCodeExtractor.extractOtpCode("Your OTP request for 12,3456 failed."))
        assertNull(OtpCodeExtractor.extractOtpCode("Do not share OTP. Amount 1234,567 debited."))
        assertNull(OtpCodeExtractor.extractOtpCode("Your verification code for 1,2345 was cancelled."))
        assertNull(OtpCodeExtractor.extractOtpCode("Do not share OTP. Balance 1250.00 updated."))
        assertNull(OtpCodeExtractor.extractOtpCode("Your verification code alert: 12.3456 units."))
        assertEquals(
            "482910",
            OtpCodeExtractor.extractOtpCode("OTP for transfer of 1,2345.00 is 482910, valid for 5 mins."),
        )
    }

    @Test
    fun `ignores OTPs appearing only inside inline quote prefixes while extracting OTPs in the reply body`() {
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "> \"Your HDFC Bank OTP is 482915. Valid for 5 mins.\"\nDid you just get this too?",
            ),
        )
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "> \u201C8392 is your verification code for ExampleApp.\u201D\nWait, why did I get that?",
            ),
        )
        assertFalse(
            OtpCodeExtractor.isOtpMessage(
                "> \"Use security passcode 12345678 to confirm login.\"\nIgnoring it.",
            ),
        )
        assertEquals(
            "739104",
            OtpCodeExtractor.extractOtpCode(
                "> \"Your old OTP is 482915\"\nYour new verification code is 739104.",
            ),
        )
        assertEquals(
            "482915",
            OtpCodeExtractor.extractOtpCode("> Your HDFC Bank OTP is 482915. Valid for 5 mins."),
        )
    }

    @Test
    fun `rejects bank disclaimers with do not share, shortcodes, BLOCK, AWB, UMN, and postal PIN codes`() {
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Alert: Card ending 4829 was used. If not you, SMS BLOCK 4829 to 567676. Do not share PIN/CVV.",
            ),
        )
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Do not share your debit card details with anyone. Call 1800123456 or SMS BLOCKCARD 4829 to 567676.",
            ),
        )
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Security alert: Do not share OTP. If unrecognized, SMS BLOCK 4829 to 567676 immediately.",
            ),
        )
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Delivery update: Your verification code was not requested. Track AWB 98451234 for PIN code 560001.",
            ),
        )
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Mandate notice: Never share your OTP with anyone. UMN AB123456 registered for AutoPay.",
            ),
        )
        assertNull(
            OtpCodeExtractor.extractOtpCode(
                "Never share your passcode. Package arriving at postal PIN: 400001 via AWB No: 778899.",
            ),
        )
        assertEquals(
            "482915",
            OtpCodeExtractor.extractOtpCode("Your one-time PIN: 482915 for NetBanking login."),
        )
        assertEquals(
            "739104",
            OtpCodeExtractor.extractOtpCode("Your OTP for delivery to PIN 560001 is 739104."),
        )
    }

    @Test
    fun `rejects candidate tokens beyond maximum keyword proximity distance`() {
        val distantTokenSms =
            "Never share your OTP with anyone. " +
                "Your bank account security reminder is active for all domestic and international card channels. " +
                "Branch code 849201 confirmed."
        assertNull(OtpCodeExtractor.extractOtpCode(distantTokenSms))
        assertFalse(OtpCodeExtractor.isOtpMessage(distantTokenSms))
    }

    @Test
    fun `extracts and normalizes hyphenated 3+3 and 4+4 OTP codes while preserving prefixed codes`() {
        assertEquals("123456", OtpCodeExtractor.extractOtpCode("Your WhatsApp verification code is 123-456."))
        assertTrue(OtpCodeExtractor.isOtpMessage("123-456 is your login code."))
        assertEquals("12345678", OtpCodeExtractor.extractOtpCode("Use security code 1234-5678 to sign in."))
        assertTrue(OtpCodeExtractor.isOtpMessage("Your OTP is 1234-5678."))
        assertEquals("604219", OtpCodeExtractor.extractOtpCode("G-604219 is your Google verification code."))
    }

    @Test
    fun `rejects ISO dates, 4-4 year ranges, and multi-segment hyphenated numbers even with OTP keywords`() {
        assertNull(OtpCodeExtractor.extractOtpCode("Your verification code request dated 2026-08-19 expired."))
        assertNull(OtpCodeExtractor.extractOtpCode("Your verification code applies to term 2025-2026."))
        assertNull(OtpCodeExtractor.extractOtpCode("Do not share your OTP. Support helpline 1800-123-4567."))
        assertNull(OtpCodeExtractor.extractOtpCode("Your OTP was not requested. Number 1234-5678-9012."))
        assertEquals(
            "123456",
            OtpCodeExtractor.extractOtpCode("Your OTP for 2025-2026 is 123-456. Helpline 1800-123-4567."),
        )
    }
}
