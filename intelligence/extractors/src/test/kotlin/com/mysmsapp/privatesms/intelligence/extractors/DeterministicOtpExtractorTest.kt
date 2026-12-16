package com.mysmsapp.privatesms.intelligence.extractors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DeterministicOtpExtractorTest {
    private val extractor = DeterministicOtpExtractor()

    @Test
    fun `extracts 4 to 8 char numeric and alphanumeric OTPs with keyword context`() {
        val numeric6 = extractor.extract("Your OTP for HDFC NetBanking is 849201. Valid for 10 mins.")
        assertNotNull(numeric6)
        assertEquals("849201", numeric6!!.code)

        val numeric4 = extractor.extract("4821 is your verification code for Swiggy.")
        assertNotNull(numeric4)
        assertEquals("4821", numeric4!!.code)

        val alphaNum = extractor.extract("Use passcode G7K9M2 to sign in to your account.")
        assertNotNull(alphaNum)
        assertEquals("G7K9M2", alphaNum!!.code)
    }

    @Test
    fun `avoids false positives on INR amounts, dates, 10-digit phones, masked accounts, and PNRs`() {
        assertNull(extractor.extract("Rs. 1499 debited from your HDFC A/c XX4821 on 12-04-2026."))
        assertNull(extractor.extract("Call our support helpline 9876543210 for assistance."))
        assertNull(extractor.extract("IRCTC Ticket confirmed. PNR 2345678901 Train 12951 Date 2026-04-18."))
        assertNull(extractor.extract("Your bill of INR 2450.00 for account XXXX8899 is due on 20/05/2026."))
    }
}
