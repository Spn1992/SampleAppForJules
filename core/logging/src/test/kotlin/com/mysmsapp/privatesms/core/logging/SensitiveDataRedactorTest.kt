package com.mysmsapp.privatesms.core.logging

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SensitiveDataRedactorTest {
    @Test
    fun `redactor strips OTPs phone numbers amounts and emails from log messages`() {
        val unsafeMessage =
            "OTP 482910 sent to +91 9876543210 for Rs. 12,450.50 alert user@example.com"
        val scrubbed = SensitiveDataRedactor.redact(unsafeMessage)

        assertFalse(scrubbed.contains("482910"))
        assertFalse(scrubbed.contains("9876543210"))
        assertFalse(scrubbed.contains("12,450.50"))
        assertFalse(scrubbed.contains("user@example.com"))
        assertTrue(scrubbed.contains("[REDACTED_CODE]"))
        assertTrue(scrubbed.contains("[REDACTED_NUMBER]"))
        assertTrue(scrubbed.contains("[REDACTED_AMOUNT]"))
        assertTrue(scrubbed.contains("[REDACTED_EMAIL]"))
    }
}
