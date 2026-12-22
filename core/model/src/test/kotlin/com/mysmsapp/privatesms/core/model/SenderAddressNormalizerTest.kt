package com.mysmsapp.privatesms.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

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
}
