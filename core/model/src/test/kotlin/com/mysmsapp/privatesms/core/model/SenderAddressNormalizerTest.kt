package com.mysmsapp.privatesms.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.text.Normalizer

class SenderAddressNormalizerTest {
    @Test
    fun `normalizeForGrouping returns default unknown or custom empty fallback for blank input`() {
        assertEquals(10, SenderAddressNormalizer.GROUPING_PHONE_DIGITS)
        assertEquals("unknown", SenderAddressNormalizer.normalizeForGrouping(""))
        assertEquals("unknown", SenderAddressNormalizer.normalizeForGrouping("   \t\n  "))
        assertEquals("", SenderAddressNormalizer.normalizeForGrouping("", blankFallback = ""))
        assertEquals("", SenderAddressNormalizer.normalizeForGrouping("   ", blankFallback = ""))
    }

    @Test
    fun `normalizeForGrouping extracts last 10 digits for 10-digit and E164 phone numbers`() {
        assertEquals("9876543210", SenderAddressNormalizer.normalizeForGrouping("9876543210"))
        assertEquals("9876543210", SenderAddressNormalizer.normalizeForGrouping(" +91 98765-43210 "))
        assertEquals("5551234567", SenderAddressNormalizer.normalizeForGrouping("+1 (555) 123-4567"))
        assertEquals("9876543210", SenderAddressNormalizer.normalizeForGrouping("09876543210"))
    }

    @Test
    fun `normalizeForGrouping preserves short codes and uppercases alphanumeric headers with Locale ROOT`() {
        assertEquals("1909", SenderAddressNormalizer.normalizeForGrouping(" 1909 "))
        assertEquals("56767", SenderAddressNormalizer.normalizeForGrouping("56767"))
        assertEquals("VM-HDFCBK-T", SenderAddressNormalizer.normalizeForGrouping(" vm-hdfcbk-t "))
        assertEquals("AD-AIRTEL-S", SenderAddressNormalizer.normalizeForGrouping("AD-airtel-s"))
        assertEquals("ID-1234567890", SenderAddressNormalizer.normalizeForGrouping("id-1234567890"))
        assertEquals("BANK-INFO", SenderAddressNormalizer.normalizeForGrouping("bank-info"))
    }

    @Test
    fun `buildCandidateThreadKeys in ingestion mode returns only thread key when threadId is positive`() {
        assertEquals(
            listOf("thread:42"),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 42L,
                senderAddress = "+91 98765-43210",
                includeSenderKeysWithThreadId = false,
                includeLowercaseRawSender = false,
            ),
        )
        assertEquals(
            listOf("thread:7"),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 7L,
                senderAddress = "",
                includeSenderKeysWithThreadId = false,
                includeLowercaseRawSender = false,
            ),
        )
    }

    @Test
    fun `buildCandidateThreadKeys in ingestion mode emits grouping and canonical sender keys when threadId is non-positive`() {
        assertEquals(
            listOf("sender:9876543210", "sender:+919876543210"),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 0L,
                senderAddress = " +91 98765-43210 ",
                includeSenderKeysWithThreadId = false,
                includeLowercaseRawSender = false,
            ),
        )
        assertEquals(
            listOf("sender:VM-HDFCBK-T"),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = -1L,
                senderAddress = "vm-hdfcbk-t",
                includeSenderKeysWithThreadId = false,
                includeLowercaseRawSender = false,
            ),
        )
        assertEquals(
            listOf("sender:1909"),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 0L,
                senderAddress = "1909",
                includeSenderKeysWithThreadId = false,
                includeLowercaseRawSender = false,
            ),
        )
        assertEquals(
            emptyList<String>(),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 0L,
                senderAddress = "   ",
                includeSenderKeysWithThreadId = false,
                includeLowercaseRawSender = false,
            ),
        )
    }

    @Test
    fun `buildCandidateThreadKeys in live inbox mode combines thread, grouping, canonical, and lowercase raw keys`() {
        assertEquals(
            listOf(
                "thread:42",
                "sender:9876543210",
                "sender:+919876543210",
                "sender:+91 98765-43210",
            ),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 42L,
                senderAddress = " +91 98765-43210 ",
                includeSenderKeysWithThreadId = true,
                includeLowercaseRawSender = true,
            ),
        )
        assertEquals(
            listOf(
                "thread:12",
                "sender:VM-HDFCBK-T",
                "sender:vm-hdfcbk-t",
            ),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 12L,
                senderAddress = " VM-HDFCBK-T ",
                includeSenderKeysWithThreadId = true,
                includeLowercaseRawSender = true,
            ),
        )
        assertEquals(
            listOf("thread:12"),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 12L,
                senderAddress = "   ",
                includeSenderKeysWithThreadId = true,
                includeLowercaseRawSender = true,
            ),
        )
        assertEquals(
            listOf(
                "sender:1909",
            ),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 0L,
                senderAddress = "1909",
                includeSenderKeysWithThreadId = true,
                includeLowercaseRawSender = true,
            ),
        )
        assertEquals(
            emptyList<String>(),
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = 0L,
                senderAddress = "",
                includeSenderKeysWithThreadId = true,
                includeLowercaseRawSender = true,
            ),
        )
    }

    @Test
    fun `UnicodeNfcFastPath matches Normalizer NFC across ASCII, Devanagari, NFD combining marks, fullwidth, and bidi controls`() {
        val samples =
            listOf(
                "",
                "+91 98765-43210",
                "09876543210",
                "1909",
                "  vm-hdfcbk-t  ",
                "JD-ZOMATO-S",
                "Alerts+OTP@Bank.Example.COM",
                "Rs. 1,250.00 debited from A/c XX1234",
                "आपका ओटीपी 123456 है",
                "\u0915\u093C\u092E\u0932", // Devanagari ka + nukta (NFD -> NFC U+0958)
                "Cafe\u0301 receipt",
                "e\u0301@example.com",
                "A\u030A n\u0303",
                "\uFF0B\uFF19\uFF11\uFF19\uFF18\uFF17\uFF16\uFF15\uFF14\uFF13\uFF12\uFF11\uFF10",
                "\u202A+91 98765-43210\u202C",
                "\u200B\u200C\u200D\u200E\u200FVM-HDFCBK-T\u2066\u2067\u2068\u2069\uFEFF",
            )

        for (sample in samples) {
            val expected = Normalizer.normalize(sample, Normalizer.Form.NFC)
            val actual = UnicodeNfcFastPath.normalizeNfc(sample)
            assertEquals(expected, actual, "NFC mismatch for sample '$sample'")
        }
    }

    @Test
    fun `UnicodeNfcFastPath returns pure ASCII strings by reference identity without allocation`() {
        val asciiInputs =
            listOf(
                String(charArrayOf()),
                String("+91 98765-43210".toCharArray()),
                String("vm-hdfcbk-t".toCharArray()),
                String("user@example.com".toCharArray()),
                String("OTP 482910 for UPI payment of Rs 500.00".toCharArray()),
                String(charArrayOf('\u0000', 'A', 'z', '0', '9', '\u007F')),
            )

        for (input in asciiInputs) {
            assertTrue(UnicodeNfcFastPath.isAscii(input), "Expected pure ASCII for '$input'")
            assertSame(input, UnicodeNfcFastPath.normalizeNfc(input))
        }

        // Code point 0x80 is the first non-ASCII character
        val boundaryNonAscii = String(charArrayOf('a', '\u0080', 'z'))
        assertFalse(UnicodeNfcFastPath.isAscii(boundaryNonAscii))
        assertEquals(Normalizer.normalize(boundaryNonAscii, Normalizer.Form.NFC), UnicodeNfcFastPath.normalizeNfc(boundaryNonAscii))
    }

    @Test
    fun `stripFormattingAndBidiControls avoids allocation for non-ASCII strings without bidi controls and strips all control ranges`() {
        val normalizer = SenderAddressNormalizer.DEFAULT
        val nonAsciiWithoutControls =
            listOf(
                String("आपका बैंक अलर्ट".toCharArray()),
                String("Caf\u00E9-Support".toCharArray()),
                String("९८७६५४३२१०".toCharArray()),
                String("bank\u00A0alert".toCharArray()),
            )

        for (input in nonAsciiWithoutControls) {
            assertSame(
                input,
                normalizer.stripFormattingAndBidiControls(input),
                "Expected zero-allocation reference identity for '$input'",
            )
        }

        val controlChars =
            listOf(
                '\u200B',
                '\u200C',
                '\u200D',
                '\u200E',
                '\u200F',
                '\u202A',
                '\u202B',
                '\u202C',
                '\u202D',
                '\u202E',
                '\u2066',
                '\u2067',
                '\u2068',
                '\u2069',
                '\uFEFF',
            )
        for (control in controlChars) {
            assertEquals("Caf\u00E9", normalizer.stripFormattingAndBidiControls("${control}Caf${control}\u00E9$control"))
            assertEquals("", normalizer.stripFormattingAndBidiControls(control.toString()))
        }
    }

    @Test
    fun `SenderAddressNormalizer preserves exact output parity across ASCII, Devanagari, NFD, fullwidth, and bidi addresses`() {
        val normalizer = SenderAddressNormalizer.DEFAULT

        val cases =
            listOf(
                "+91 98765-43210" to "+919876543210",
                "  vm-hdfcbk-t  " to "VM-HDFCBK-T",
                "Alerts@Bank.Example.COM" to "alerts@bank.example.com",
                "Cafe\u0301@Example.COM" to "caf\u00E9@example.com",
                "  Cafe\u0301  Bank  " to "CAF\u00C9 BANK",
                "  \u0958\u092E\u0932  " to "\u0915\u093C\u092E\u0932",
                "९८७६५४३२१०" to "+919876543210",
                "\uFF19\uFF18\uFF17\uFF16\uFF15\uFF14\uFF13\uFF12\uFF11\uFF10" to "+919876543210",
                "\u202A+91 98765-43210\u202C" to "+919876543210",
                "\u200B\uFEFF  \u2066vm-hdfcbk-t\u2069  \u200F" to "VM-HDFCBK-T",
                "\u200B\u202A\u202C\uFEFF" to "",
            )

        for ((raw, expected) in cases) {
            assertEquals(expected, normalizer.normalize(raw), "Unexpected normalize() result for '$raw'")
        }
    }
}
