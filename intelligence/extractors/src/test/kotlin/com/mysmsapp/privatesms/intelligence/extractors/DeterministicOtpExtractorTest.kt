package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeterministicOtpExtractorTest {
    private val extractor = DeterministicOtpExtractor()

    @Test
    fun `extracts 4 to 8 char numeric and alphanumeric OTPs with keyword context`() {
        val numeric6 = extractor.extract("Your OTP for HDFC NetBanking is 849201. Valid for 10 mins.")
        assertNotNull(numeric6)
        assertEquals("849201", numeric6!!.code)
        assertFalse(numeric6.isAlphanumeric)

        val numeric4 = extractor.extract("4821 is your verification code for Swiggy.")
        assertNotNull(numeric4)
        assertEquals("4821", numeric4!!.code)
        assertFalse(numeric4.isAlphanumeric)

        val alphaNum = extractor.extract("Use passcode G7K9M2 to sign in to your account.")
        assertNotNull(alphaNum)
        assertEquals("G7K9M2", alphaNum!!.code)
        assertTrue(alphaNum.isAlphanumeric)
    }

    @Test
    fun `extracts non-adjacent alphanumeric and prefixed verification codes`() {
        val separatedAlpha = extractor.extract("Your verification code for ExampleApp is K9M2P4. Valid for 10 mins.")
        assertNotNull(separatedAlpha)
        assertEquals("K9M2P4", separatedAlpha!!.code)
        assertTrue(separatedAlpha.isAlphanumeric)

        val bankAlpha = extractor.extract("Your OTP for HDFC NetBanking is A8B9C2. Do not share.")
        assertNotNull(bankAlpha)
        assertEquals("A8B9C2", bankAlpha!!.code)
        assertTrue(bankAlpha.isAlphanumeric)

        val googlePrefixed = extractor.extract("G-604219 is your Google verification code.")
        assertNotNull(googlePrefixed)
        assertEquals("604219", googlePrefixed!!.code)
        assertFalse(googlePrefixed.isAlphanumeric)

        val standaloneAlpha = extractor.extract("Sign-in code for CloudVault — enter 9X4K2P within 5 minutes.")
        assertNotNull(standaloneAlpha)
        assertEquals("9X4K2P", standaloneAlpha!!.code)
        assertTrue(standaloneAlpha.isAlphanumeric)
    }

    @Test
    fun `avoids false positives on INR amounts, dates, 10-digit phones, masked accounts, and PNRs`() {
        assertNull(extractor.extract("Rs. 1499 debited from your HDFC A/c XX4821 on 12-04-2026."))
        assertNull(extractor.extract("Call our support helpline 9876543210 for assistance."))
        assertNull(extractor.extract("IRCTC Ticket confirmed. PNR 2345678901 Train 12951 Date 2026-04-18."))
        assertNull(extractor.extract("Your bill of INR 2450.00 for account XXXX8899 is due on 20/05/2026."))
    }

    @Test
    fun `rejects false positives even when message contains OTP warning text`() {
        assertNull(
            extractor.extract(
                "Never share your OTP with anyone. Rs. 1500 debited from A/c XX1234 on 12/04/2026 at 10:30 AM. Ref 894512.",
            ),
        )
        assertNull(
            extractor.extract(
                "Security alert: Do not share verification code. Card *5678 ending 4321 charged INR 4999. Txn ID 778899.",
            ),
        )
        assertNull(
            extractor.extract(
                "Protect your passcode! Order #456789 for $1234.00 on 12 Apr 2026 via https://bank.in/3xY9z2.",
            ),
        )
        assertNull(
            extractor.extract(
                "Your OTP is valid for 10mins only. Visit https://example.com/A1B2C3 for help.",
            ),
        )
        assertNull(
            extractor.extract(
                "Never share your login code with callers. Payment of ₹2500 completed. UTR 99887766.",
            ),
        )
    }

    @Test
    fun `extracts real OTP accurately alongside amounts, card masks, dates, and reference IDs`() {
        val mixedTxnOtp =
            extractor.extract(
                "Your OTP for transaction of Rs. 1500 on Card ending 4321 (A/c XX1234) is 849201. Ref 894512.",
            )
        assertEquals(ExtractedOtp("849201", isAlphanumeric = false), mixedTxnOtp)

        val usdCardOtp =
            extractor.extract(
                "Use security code X9K2M4 to approve $1234.00 on card *5678 on 12/04/2026 at 09:45 AM.",
            )
        assertEquals(ExtractedOtp("X9K2M4", isAlphanumeric = true), usdCardOtp)

        val rupeeSymbolOtp =
            extractor.extract(
                "INR 4999 / ₹2500 purchase alert: 739104 is your OTP. Helpline 1800-123-4567.",
            )
        assertEquals(ExtractedOtp("739104", isAlphanumeric = false), rupeeSymbolOtp)
    }

    @Test
    fun `uses proximity to OTP keyword when multiple numeric tokens exist`() {
        val result = extractor.extract("Branch 5555 alert: Your verification code for login — 774411 valid 5 mins.")
        assertEquals(ExtractedOtp("774411", isAlphanumeric = false), result)
    }

    @Test
    fun `exposes reusable static and boundary convenience APIs`() {
        val msg = "Your login code for MyApp is B4N8Q2."
        assertTrue(DeterministicOtpExtractor.isOtpMessage(msg))
        assertEquals("B4N8Q2", DeterministicOtpExtractor.extractOtpCode(msg))
        assertTrue(extractor.isOtpMessage(msg))
        assertEquals("B4N8Q2", extractor.extractCode(msg))

        val nonOtp = "Rs. 1500 credited to A/c XX1234."
        assertFalse(DeterministicOtpExtractor.isOtpMessage(nonOtp))
        assertNull(DeterministicOtpExtractor.extractOtpCode(nonOtp))
    }

    @Test
    fun `maintains exact parity with OtpCodeExtractor across edge cases`() {
        val samples =
            listOf(
                "Your verification code for Mac: 482915",
                "We are sending 482915 as your verification code.",
                "Airtel5G OTP is 482915. Do not share.",
                "Jio5G verification code is 739104.",
                "OAuth2 login code is 849201.",
                "iPhone15 sign-in code is K9M2P4.",
                "Do not share your Airtel5G OTP with anyone.",
                "Do not share OTP. Visit https://example.com/very/long/support/path/exceeding/chars/482915 for help.",
                "Your verification code was not requested. Visit app123.example.com/help for support.",
                "Your verification code request dated 14-Jun-2026 expired.",
                "Your OTP request on 14 Jun 2026 was cancelled.",
                "Your OTP on 14-Jun-2026 is 482915. Valid for 5 mins.",
                "Alert: Card ending 4829 used. SMS BLOCK 4829 to 567676. Do not share PIN/CVV.",
                "Security alert: Do not share OTP. SMS BLOCK 4829 to 567676 immediately.",
                "Delivery update: Never share your OTP. AWB 98451234 for PIN code 560001.",
                "Mandate notice: Never share your OTP. UMN AB123456 registered.",
                "Your one-time PIN: 482915 for NetBanking login.",
                "Never share your OTP with anyone. Your bank account security reminder is active " +
                    "for all domestic and international channels. Branch 849201.",
                "Your WhatsApp verification code is 123-456.",
                "Use security code 1234-5678 to sign in.",
                "G-604219 is your Google verification code.",
                "Your verification code request dated 2026-08-19 expired.",
                "Your verification code applies to term 2025-2026.",
                "Do not share your OTP. Support helpline 1800-123-4567.",
                "Your OTP was not requested. Number 1234-5678-9012.",
            )

        for (sms in samples) {
            val sharedCode = OtpCodeExtractor.extractOtpCode(sms)
            val extracted = extractor.extract(sms)
            assertEquals("Parity mismatch for: $sms", sharedCode, extracted?.code)
            assertEquals("isOtpMessage mismatch for: $sms", sharedCode != null, extractor.isOtpMessage(sms))
            if (extracted != null) {
                assertEquals(sharedCode!!.any(Char::isLetter), extracted.isAlphanumeric)
            }
        }
    }

    @Test
    fun `extracts normalized hyphenated OTPs and rejects dates, year ranges, and multi-segment numbers`() {
        assertEquals(
            ExtractedOtp("123456", isAlphanumeric = false),
            extractor.extract("Your WhatsApp verification code is 123-456."),
        )
        assertEquals(
            ExtractedOtp("12345678", isAlphanumeric = false),
            extractor.extract("Use security code 1234-5678 to sign in."),
        )
        assertEquals(
            ExtractedOtp("604219", isAlphanumeric = false),
            extractor.extract("G-604219 is your Google verification code."),
        )
        assertNull(extractor.extract("Your verification code request dated 2026-08-19 expired."))
        assertNull(extractor.extract("Your verification code applies to term 2025-2026."))
        assertNull(extractor.extract("Do not share your OTP. Support helpline 1800-123-4567."))
        assertNull(extractor.extract("Your OTP was not requested. Number 1234-5678-9012."))
    }
}
