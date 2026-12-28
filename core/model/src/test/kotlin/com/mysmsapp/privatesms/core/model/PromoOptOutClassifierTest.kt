package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromoOptOutClassifierTest {
    @Test
    fun `classifySenderReplyCapability distinguishes reply-capable numeric and short-code senders from one-way alphanumeric headers`() {
        assertEquals(
            PromoSenderReplyCapability.REPLY_CAPABLE_NUMERIC,
            PromoOptOutClassifier.classifySenderReplyCapability("+15551234567"),
        )
        assertEquals(
            PromoSenderReplyCapability.REPLY_CAPABLE_NUMERIC,
            PromoOptOutClassifier.classifySenderReplyCapability("+91 98765-43210"),
        )
        assertEquals(
            PromoSenderReplyCapability.REPLY_CAPABLE_SHORT_CODE,
            PromoOptOutClassifier.classifySenderReplyCapability("56161"),
        )
        assertEquals(
            PromoSenderReplyCapability.REPLY_CAPABLE_SHORT_CODE,
            PromoOptOutClassifier.classifySenderReplyCapability("778899"),
        )

        assertEquals(
            PromoSenderReplyCapability.ONE_WAY_ALPHANUMERIC,
            PromoOptOutClassifier.classifySenderReplyCapability("VM-SWIGGY-P"),
        )
        assertEquals(
            PromoSenderReplyCapability.ONE_WAY_ALPHANUMERIC,
            PromoOptOutClassifier.classifySenderReplyCapability("AD-MYNTRA-P"),
        )
        assertEquals(
            PromoSenderReplyCapability.ONE_WAY_ALPHANUMERIC,
            PromoOptOutClassifier.classifySenderReplyCapability("AX-HDFCBK-S"),
        )
        assertEquals(
            PromoSenderReplyCapability.ONE_WAY_ALPHANUMERIC,
            PromoOptOutClassifier.classifySenderReplyCapability("SWIGGY"),
        )

        assertEquals(
            PromoSenderReplyCapability.UNKNOWN_NON_REPLYABLE,
            PromoOptOutClassifier.classifySenderReplyCapability(""),
        )
        assertEquals(
            PromoSenderReplyCapability.UNKNOWN_NON_REPLYABLE,
            PromoOptOutClassifier.classifySenderReplyCapability("   "),
        )
        assertEquals(
            PromoSenderReplyCapability.UNKNOWN_NON_REPLYABLE,
            PromoOptOutClassifier.classifySenderReplyCapability("---"),
        )
        assertEquals(
            PromoSenderReplyCapability.UNKNOWN_NON_REPLYABLE,
            PromoOptOutClassifier.classifySenderReplyCapability("12"),
        )
    }

    @Test
    fun `containsOptOutCue matches explicit opt-out instructions without false positives on personal messages`() {
        assertTrue(PromoOptOutClassifier.containsOptOutCue("Flat 20% off today! Reply STOP to unsubscribe."))
        assertTrue(PromoOptOutClassifier.containsOptOutCue("Flash sale ends tonight. Text UNSUBSCRIBE to opt out."))
        assertTrue(PromoOptOutClassifier.containsOptOutCue("Send STOP to 56161 to opt-out of promo alerts."))
        assertTrue(PromoOptOutClassifier.containsOptOutCue("Reply END to cancel marketing messages."))
        assertTrue(PromoOptOutClassifier.containsOptOutCue("To opt out of future offers, reply STOP."))

        assertFalse(PromoOptOutClassifier.containsOptOutCue("Let's stop by the coffee shop later!"))
        assertFalse(PromoOptOutClassifier.containsOptOutCue("Your OTP is 849201 for login. Do not share."))
        assertFalse(PromoOptOutClassifier.containsOptOutCue("Can you send me the notes before the end of day?"))
        assertFalse(PromoOptOutClassifier.containsOptOutCue(""))
    }

    @Test
    fun `normalizeSenderKey canonicalizes TRAI DLT headers to principal entity code and preserves non-DLT senders`() {
        // Suffixed TRAI DLT headers across operator prefixes and separators
        assertEquals("SWIGGY", PromoOptOutClassifier.normalizeSenderKey("  vm-swiggy-p "))
        assertEquals("SWIGGY", PromoOptOutClassifier.normalizeSenderKey("AD-SWIGGY-P"))
        assertEquals("SWIGGY", PromoOptOutClassifier.normalizeSenderKey("VM SWIGGY-P"))
        assertEquals("SWIGGY", PromoOptOutClassifier.normalizeSenderKey("VMSWIGGY-P"))
        assertEquals("HDFCBK", PromoOptOutClassifier.normalizeSenderKey("AX-HDFCBK-S"))
        assertEquals("123456", PromoOptOutClassifier.normalizeSenderKey("JD-123456-P"))

        // Legacy prefixed and plain alphanumeric TRAI DLT headers
        assertEquals("SWIGGY", PromoOptOutClassifier.normalizeSenderKey("VM-SWIGGY"))
        assertEquals("SWIGGY", PromoOptOutClassifier.normalizeSenderKey("swiggy"))

        // Non-DLT senders keep SenderAddressNormalizer behavior
        assertEquals("+15551234567", PromoOptOutClassifier.normalizeSenderKey(" +15551234567 "))
        assertEquals("+919876543210", PromoOptOutClassifier.normalizeSenderKey("9876543210"))
        assertEquals("56161", PromoOptOutClassifier.normalizeSenderKey(" 56161 "))
        assertEquals("promo@example.com", PromoOptOutClassifier.normalizeSenderKey("Promo@Example.COM"))
        assertEquals("PROMO-CO", PromoOptOutClassifier.normalizeSenderKey("promo-co"))
        assertEquals("VM-SWIGGY-X", PromoOptOutClassifier.normalizeSenderKey("vm-swiggy-x"))
        assertEquals("", PromoOptOutClassifier.normalizeSenderKey("   "))
    }
}
