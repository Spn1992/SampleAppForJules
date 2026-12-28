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
    fun `normalizeSenderKey trims and uppercases sender identifiers`() {
        assertEquals("VM-SWIGGY-P", PromoOptOutClassifier.normalizeSenderKey("  vm-swiggy-p "))
        assertEquals("+15551234567", PromoOptOutClassifier.normalizeSenderKey(" +15551234567 "))
        assertEquals("", PromoOptOutClassifier.normalizeSenderKey("   "))
    }
}
