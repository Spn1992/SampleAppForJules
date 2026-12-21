package com.mysmsapp.privatesms.core.logging

import org.junit.jupiter.api.Assertions.assertEquals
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

    @Test
    fun `redactor strips 52-char Crockford Base32 RecoveryKey values before numeric and OTP rules`() {
        // Includes pure-digit groups (0123-4567) and mixed alnum groups (89AB-CDEF) to verify
        // RecoveryKey redaction runs before phoneOrLongDigitsRegex and otpAlphanumericRegex.
        val groupedKey = "0123-4567-89AB-CDEF-GHJK-MNPQ-RSTV-WXYZ-0123-4567-89AB-CDEF-G000"
        val spaceSeparatedAliasedKey = "o123 4567 89ab cdef ghjk mnpq rstv wxyz i123 l567 89ab cdef g000"
        val contiguousKey = "0123456789ABCDEFGHJKMNPQRSTVWXYZ0123456789ABCDEFG000"

        val scrubbedGrouped = SensitiveDataRedactor.redact("Unlock failed for key $groupedKey on slot 2")
        assertEquals("Unlock failed for key [REDACTED_RECOVERY_KEY] on slot 2", scrubbedGrouped)
        assertFalse(scrubbedGrouped.contains("0123"))
        assertFalse(scrubbedGrouped.contains("89AB"))
        assertFalse(scrubbedGrouped.contains("G000"))

        val scrubbedAliased = SensitiveDataRedactor.redact("Input key=$spaceSeparatedAliasedKey rejected")
        assertEquals("Input key=[REDACTED_RECOVERY_KEY] rejected", scrubbedAliased)

        val scrubbedContiguous = SensitiveDataRedactor.redact("Raw Base32 $contiguousKey")
        assertEquals("Raw Base32 [REDACTED_RECOVERY_KEY]", scrubbedContiguous)

        val legacyWithU = "ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-6789"
        assertEquals(
            "Archive key [REDACTED_RECOVERY_KEY]",
            SensitiveDataRedactor.redact("Archive key $legacyWithU"),
        )

        val plainFourLetterProse = "this test will pass with zero leak logs from safe code here okay"
        assertEquals(plainFourLetterProse, SensitiveDataRedactor.redact(plainFourLetterProse))
    }

    @Test
    fun `redactor strips mobile and merchant UPI handles without leaving trailing handle suffix`() {
        val logLine =
            "UPI transfer from 9876543210@ibl and +919845012345@upi to grocerystore@okaxis and rahul.sharma@oksbi (merchant_01@ybl)"
        val scrubbed = SensitiveDataRedactor.redact(logLine)

        assertFalse(scrubbed.contains("9876543210"))
        assertFalse(scrubbed.contains("@ibl"))
        assertFalse(scrubbed.contains("9845012345"))
        assertFalse(scrubbed.contains("@upi"))
        assertFalse(scrubbed.contains("grocerystore"))
        assertFalse(scrubbed.contains("@okaxis"))
        assertFalse(scrubbed.contains("rahul.sharma"))
        assertFalse(scrubbed.contains("@oksbi"))
        assertFalse(scrubbed.contains("merchant_01"))
        assertFalse(scrubbed.contains("@ybl"))
        assertEquals(
            "UPI transfer from [REDACTED_UPI] and [REDACTED_UPI] to [REDACTED_UPI] and [REDACTED_UPI] ([REDACTED_UPI])",
            scrubbed,
        )
    }

    @Test
    fun `redactor strips Indian lakh and crore balances and trailing INR or Rs amounts`() {
        val logLine =
            "Loan Rs. 25,00,000 approved; spent 18,450.00 INR; Avl Bal 1,37,510.50; " +
                "corpus 1,25,00,000.00; limit 2.5 lakhs; cap 1.25 crore; fee 450 Rs.; cashback 999 ₹; voucher Rs.1,25,000/-"
        val scrubbed = SensitiveDataRedactor.redact(logLine)

        assertFalse(scrubbed.contains("25,00,000"))
        assertFalse(scrubbed.contains("18,450.00"))
        assertFalse(scrubbed.contains("1,37,510.50"))
        assertFalse(scrubbed.contains("1,25,00,000.00"))
        assertFalse(scrubbed.contains("2.5 lakhs"))
        assertFalse(scrubbed.contains("1.25 crore"))
        assertFalse(scrubbed.contains("450 Rs"))
        assertFalse(scrubbed.contains("999"))
        assertFalse(scrubbed.contains("1,25,000"))
        assertTrue(scrubbed.contains("[REDACTED_AMOUNT]"))
    }

    @Test
    fun `redactor strips masked Indian bank accounts and cards across common formats`() {
        val logLine =
            "Debited A/C X1902 and Bank AC X4421, A/c no. XX7712, A/c ending 4821, " +
                "Card ending with 9012, tokens XX4821, xx1902, **4321, **** 9012, pan 4111XXXXXXXX1234"
        val scrubbed = SensitiveDataRedactor.redact(logLine)

        for (leakedFragment in listOf("1902", "4421", "7712", "4821", "9012", "4321", "1234")) {
            assertFalse(scrubbed.contains(leakedFragment), "Expected account fragment $leakedFragment to be redacted: $scrubbed")
        }
        assertTrue(scrubbed.contains("[REDACTED_ACCOUNT]"))
    }

    @Test
    fun `redactor strips Indian TRAI DLT suffixed and legacy sender headers`() {
        val logLine =
            "Headers AX-HDFCBK-S, VM-SBIINB-T, TN-SBI-T, GJ-MEESHO-P, AD-UIDAIG-G, AD-IRCTCi-T, VM-HDFCBK, AD-6EINDG"
        val scrubbed = SensitiveDataRedactor.redact(logLine)

        for (header in listOf("HDFCBK", "SBIINB", "SBI-T", "MEESHO", "UIDAIG", "IRCTCi", "6EINDG")) {
            assertFalse(scrubbed.contains(header), "Expected TRAI header $header to be redacted: $scrubbed")
        }
        assertEquals(
            "Headers [REDACTED_HEADER], [REDACTED_HEADER], [REDACTED_HEADER], [REDACTED_HEADER], " +
                "[REDACTED_HEADER], [REDACTED_HEADER], [REDACTED_HEADER], [REDACTED_HEADER]",
            scrubbed,
        )
        assertEquals("in-between co-workers re-created", SensitiveDataRedactor.redact("in-between co-workers re-created"))
    }

    @Test
    fun `redactor strips numeric and alphanumeric Indian OTPs while preserving plain English diagnostic words and SHA256 hashes`() {
        val sha256Hash = "a3f5c8d90123456789abcdef0123456789abcdef0123456789abcdef01234567"
        val logLine =
            "NetBanking Argon2 sha256 Base32 check for codes 849201, A7B9K2, a7b9k2, 94k2m1, 48A9, otp4829, G-482910 " +
                "rule=anchor_otp_verification tplHash=$sha256Hash status=completed"
        val scrubbed = SensitiveDataRedactor.redact(logLine)

        for (otp in listOf("849201", "A7B9K2", "a7b9k2", "94k2m1", "48A9", "otp4829", "G-482910", "482910")) {
            assertFalse(scrubbed.contains(otp), "Expected OTP $otp to be redacted: $scrubbed")
        }
        // Plain English words, technical words, underscore rule IDs, and 64-char SHA-256 hex hashes must be preserved intact
        assertTrue(scrubbed.contains("NetBanking Argon2 sha256 Base32 check for codes"))
        assertTrue(scrubbed.contains("rule=anchor_otp_verification"))
        assertTrue(scrubbed.contains("tplHash=$sha256Hash"))
        assertTrue(scrubbed.contains("status=completed"))
    }

    @Test
    fun `golden Indian SMS fixtures have all PII scrubbed`() {
        val goldenLines =
            listOf(
                "From AX-HDFCBK-S: HDFC Bank Credit Card XX4821 used for 18,450.00 INR at AMAZON. Avl Limit: INR 1,57,001.00.",
                "From JD-SBIBNK-S: Dear UPI user A/C X1902 debited by Rs. 650.00 trf to grocerystore@okaxis Refno 634019283746. Avl Bal 1,24,110.50.",
                "From VM-ICICIB-T: OTP for online purchase of INR 3,299.00 on Card XX9012 is K8M2QP / 553910.",
                "From AD-UIDAIG-G: Aadhaar update SRN 092837461928 linked to 9876543210@ibl.",
            )

        val joinedScrubbed = goldenLines.joinToString("\n") { SensitiveDataRedactor.redact(it) }
        val forbiddenSubstrings =
            listOf(
                "AX-HDFCBK-S",
                "JD-SBIBNK-S",
                "VM-ICICIB-T",
                "AD-UIDAIG-G",
                "XX4821",
                "X1902",
                "XX9012",
                "18,450.00",
                "1,57,001.00",
                "650.00",
                "1,24,110.50",
                "3,299.00",
                "grocerystore@okaxis",
                "9876543210@ibl",
                "@okaxis",
                "@ibl",
                "634019283746",
                "092837461928",
                "K8M2QP",
                "553910",
            )
        for (secret in forbiddenSubstrings) {
            assertFalse(joinedScrubbed.contains(secret), "Leaked '$secret' in:\n$joinedScrubbed")
        }
    }

    @Test
    fun `diagnostic export line scrubber strips free-text body query and secret suffixes while preserving audit lines`() {
        val validAuditLine =
            "rule=anchor.otp.verification_code pack=1.0.0 suffix=S cat=TRANSACTIONS " +
                "txScore=0.92 promoScore=0.05 " +
                "tplHash=a3f5c8d90123456789abcdef0123456789abcdef0123456789abcdef01234567 " +
                "phishing=false passbook=false latencyUs=320"
        assertEquals(validAuditLine, SensitiveDataRedactor.scrubDiagnosticLine(validAuditLine))

        val rawLines =
            listOf(
                "InboxTrace sender=AX-HDFCBK-S body=Hey, are we still meeting at Indiranagar metro station?",
                "SearchTrace count=3 query=electricity bill bangalore apartment",
                "SearchTrace searchQuery=\"HDFC home loan\" latencyMs=14",
                "{\"sender\":\"VM-SBIINB-T\",\"body\":\"Reached home safely, call me!\",\"cat\":\"PERSONAL\"}",
                "BackupTrace slot=2 printableCode=ABCD-EFGH-JKLM-NPQR-STVW-XYZ0-1234-5678-9ABC-DEFG-HJKM-NPQR-S000",
            )

        val scrubbedExport = rawLines.joinToString("\n", transform = SensitiveDataRedactor::scrubDiagnosticLine)
        for (leaked in listOf(
            "Indiranagar",
            "meeting",
            "electricity bill",
            "bangalore",
            "HDFC home loan",
            "Reached home safely",
            "AX-HDFCBK-S",
            "VM-SBIINB-T",
            "ABCD-EFGH",
        )) {
            assertFalse(scrubbedExport.contains(leaked), "Diagnostic export leaked '$leaked':\n$scrubbedExport")
        }
        assertTrue(scrubbedExport.contains("body=[REDACTED_TEXT]"))
        assertTrue(scrubbedExport.contains("query=[REDACTED_TEXT]"))
        assertTrue(scrubbedExport.contains("searchQuery=[REDACTED_TEXT] latencyMs=14"))
        assertTrue(scrubbedExport.contains("\"body\":\"[REDACTED_TEXT]\""))
    }

    @Test
    fun `redactor executes in linear time on large adversarial payloads`() {
        val adversarial =
            buildString(60_000) {
                repeat(1_500) {
                    append("9876543210@ibl Rs. 1,25,000.50 AX-HDFCBK-S XX4821 A7B9K2 123456789   ")
                }
            }
        val startNanos = System.nanoTime()
        val scrubbed = SensitiveDataRedactor.redact(adversarial)
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L

        assertFalse(scrubbed.contains("@ibl"))
        assertFalse(scrubbed.contains("1,25,000.50"))
        assertFalse(scrubbed.contains("AX-HDFCBK-S"))
        assertTrue(elapsedMillis < 2_000L, "Expected linear-time redaction < 2000ms, took ${elapsedMillis}ms")
    }
}
