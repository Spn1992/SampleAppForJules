package com.mysmsapp.privatesms.core.notifications

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MutedSenderKeyMatcherTest {
    @Test
    fun `rejects thread keys regardless of case or surrounding whitespace`() {
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "thread:123",
                lowerSender = "thread:123",
                normalizedSender = "THREAD:123",
            ),
        )
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "  THREAD:456  ",
                lowerSender = "456",
                normalizedSender = "456",
            ),
        )
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "\tThread:9876543210\n",
                lowerSender = "9876543210",
                normalizedSender = "+919876543210",
            ),
        )
    }

    @Test
    fun `strips sender prefix case-insensitively and trims whitespace`() {
        assertTrue(
            matchesMutedSenderKey(
                rawThreadKey = "sender:vm-hdfcbk-t",
                lowerSender = "vm-hdfcbk-t",
                normalizedSender = "VM-HDFCBK-T",
            ),
        )
        assertTrue(
            matchesMutedSenderKey(
                rawThreadKey = "  SENDER:  VM-HDFCBK-T  ",
                lowerSender = "vm-hdfcbk-t",
                normalizedSender = "VM-HDFCBK-T",
            ),
        )
        assertTrue(
            matchesMutedSenderKey(
                rawThreadKey = "Sender:+91 98765-43210",
                lowerSender = "9876543210",
                normalizedSender = "+919876543210",
            ),
        )
    }

    @Test
    fun `matches bare sender keys case-insensitively`() {
        assertTrue(
            matchesMutedSenderKey(
                rawThreadKey = "VM-HDFCBK-T",
                lowerSender = "vm-hdfcbk-t",
                normalizedSender = "",
            ),
        )
        assertTrue(
            matchesMutedSenderKey(
                rawThreadKey = "  alerts@example.com  ",
                lowerSender = "ALERTS@EXAMPLE.COM",
                normalizedSender = "",
            ),
        )
    }

    @Test
    fun `matches formatted and national phone numbers via SenderAddressNormalizer`() {
        assertTrue(
            matchesMutedSenderKey(
                rawThreadKey = "sender:09876543210",
                lowerSender = "+91 98765 43210",
                normalizedSender = "+919876543210",
            ),
        )
        assertTrue(
            matchesMutedSenderKey(
                rawThreadKey = "98765-43210",
                lowerSender = "+919876543210",
                normalizedSender = "+919876543210",
            ),
        )
        assertTrue(
            matchesMutedSenderKey(
                rawThreadKey = "sender:+91 (98765) 43210",
                lowerSender = "9876543210",
                normalizedSender = "+919876543210",
            ),
        )
    }

    @Test
    fun `returns false for blank keys or empty sender prefix payloads`() {
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "",
                lowerSender = "",
                normalizedSender = "",
            ),
        )
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "   ",
                lowerSender = "vm-hdfcbk-t",
                normalizedSender = "VM-HDFCBK-T",
            ),
        )
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "sender:",
                lowerSender = "",
                normalizedSender = "",
            ),
        )
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "  SENDER:   ",
                lowerSender = "vm-hdfcbk-t",
                normalizedSender = "VM-HDFCBK-T",
            ),
        )
    }

    @Test
    fun `skips normalization fallback when normalizedSender is empty`() {
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "sender:insert-address-token",
                lowerSender = "+0",
                normalizedSender = "",
            ),
        )
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "sender:+00",
                lowerSender = "insert-address-token",
                normalizedSender = "",
            ),
        )
    }

    @Test
    fun `returns false for non-matching senders`() {
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "sender:+919876543210",
                lowerSender = "+919876543211",
                normalizedSender = "+919876543211",
            ),
        )
        assertFalse(
            matchesMutedSenderKey(
                rawThreadKey = "VM-HDFCBK-T",
                lowerSender = "jd-zomato-s",
                normalizedSender = "JD-ZOMATO-S",
            ),
        )
    }
}
