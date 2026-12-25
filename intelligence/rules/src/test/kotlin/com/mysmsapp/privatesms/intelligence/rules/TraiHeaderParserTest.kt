package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TraiHeaderParserTest {
    @Test
    fun `parses international E164 phone numbers with plus or 00 prefixes and separators as personal numbers`() {
        val cases =
            listOf(
                "+14155551234" to "+14155551234",
                "+1 (415) 555-1234" to "+14155551234",
                "+14085551234" to "+14085551234",
                "+14045551234" to "+14045551234",
                "+16045551234" to "+16045551234",
                "+1 (604) 555-1234" to "+16045551234",
                "+44 7911 123456" to "+447911123456",
                "0044 7911 123456" to "+447911123456",
                "00-44-7911-123456" to "+447911123456",
                "+971501234567" to "+971501234567",
                "+6591234567" to "+6591234567",
                "+1234567" to "+1234567",
                "001234567" to "+1234567",
                "00441234567" to "+441234567",
                "+123456789012345" to "+123456789012345",
            )

        for ((raw, expectedNormalized) in cases) {
            val parsed = TraiHeaderParser.parse(raw)
            assertEquals("Expected PERSONAL_NUMBER for $raw", SenderKind.PERSONAL_NUMBER, parsed.senderKind)
            assertEquals("Expected normalized sender for $raw", expectedNormalized, parsed.normalizedSender)
            assertEquals("Expected TraiSuffix.NONE for $raw", TraiSuffix.NONE, parsed.suffix)
            assertEquals("Expected Personal number subtitle for $raw", "Personal number", parsed.displaySubtitle)
        }
    }

    @Test
    fun `rejects out of range international digit counts from personal numbers`() {
        val tooShort = TraiHeaderParser.parse("+123456")
        assertEquals(SenderKind.UNKNOWN, tooShort.senderKind)

        val tooLong = TraiHeaderParser.parse("+1234567890123456")
        assertEquals(SenderKind.UNKNOWN, tooLong.senderKind)

        val zeroCountryCode = TraiHeaderParser.parse("+0123456789")
        assertEquals(SenderKind.UNKNOWN, zeroCountryCode.senderKind)
    }

    @Test
    fun `parses Indian STD landline numbers with plus 91 or leading 0 as personal numbers`() {
        val cases =
            listOf(
                "+912212345678" to "+912212345678",
                "+91 22 1234 5678" to "+912212345678",
                "+91-11-2345-6789" to "+911123456789",
                "022-12345678" to "+912212345678",
                "011 2345 6789" to "+911123456789",
                "00912212345678" to "+912212345678",
            )

        for ((raw, expectedNormalized) in cases) {
            val parsed = TraiHeaderParser.parse(raw)
            assertEquals("Expected PERSONAL_NUMBER for $raw", SenderKind.PERSONAL_NUMBER, parsed.senderKind)
            assertEquals("Expected normalized sender for $raw", expectedNormalized, parsed.normalizedSender)
            assertEquals("Expected TraiSuffix.NONE for $raw", TraiSuffix.NONE, parsed.suffix)
            assertEquals("Expected Personal number subtitle for $raw", "Personal number", parsed.displaySubtitle)
        }
    }

    @Test
    fun `preserves Indian mobile normalization to plus 91`() {
        val cases =
            listOf(
                "9876543210",
                "09876543210",
                "919876543210",
                "+91 (987) 654-3210",
            )

        for (raw in cases) {
            val parsed = TraiHeaderParser.parse(raw)
            assertEquals(SenderKind.PERSONAL_NUMBER, parsed.senderKind)
            assertEquals("+919876543210", parsed.normalizedSender)
            assertEquals(TraiSuffix.NONE, parsed.suffix)
            assertEquals("Personal number", parsed.displaySubtitle)
        }
    }

    @Test
    fun `parses TRAI 160-series service numbers with optional plus 91 or 91 prefixes`() {
        val service160Cases =
            listOf(
                "1600123456",
                "+911600123456",
                "+91 160 012 3456",
                "91-1600123456",
            )

        for (raw in service160Cases) {
            val parsed = TraiHeaderParser.parse(raw)
            assertEquals("Expected SERVICE_NUMERIC_160 for $raw", SenderKind.SERVICE_NUMERIC_160, parsed.senderKind)
            assertEquals("Expected normalized 10-digit sender for $raw", "1600123456", parsed.normalizedSender)
            assertEquals("Expected TraiSuffix.S for $raw", TraiSuffix.S, parsed.suffix)
            assertEquals("Expected Service (-S) subtitle for $raw", TraiSuffix.S.subtitle, parsed.displaySubtitle)
        }
    }

    @Test
    fun `excludes TRAI 140 and 160 numeric series from personal numbers`() {
        val promo140 = TraiHeaderParser.parse("1408001234")
        assertEquals(SenderKind.PROMO_NUMERIC_140, promo140.senderKind)
        assertEquals("1408001234", promo140.normalizedSender)
        assertEquals(TraiSuffix.P, promo140.suffix)

        val promo140WithCc = TraiHeaderParser.parse("+91-140-800-1234")
        assertEquals(SenderKind.PROMO_NUMERIC_140, promo140WithCc.senderKind)
        assertEquals("1408001234", promo140WithCc.normalizedSender)
        assertEquals(TraiSuffix.P, promo140WithCc.suffix)

        val excludedSeries =
            listOf(
                "01408001234",
                "00911408001234",
                "+1408001234",
                "01600123456",
                "00911600123456",
                "+1600123456",
            )

        for (raw in excludedSeries) {
            val parsed = TraiHeaderParser.parse(raw)
            assertNotEquals("Expected $raw to be excluded from PERSONAL_NUMBER", SenderKind.PERSONAL_NUMBER, parsed.senderKind)
            assertEquals("Expected $raw to fall through to UNKNOWN", SenderKind.UNKNOWN, parsed.senderKind)
        }
    }

    @Test
    fun `excludes Indian 1800 and 1860 toll-free numbers from personal numbers while preserving landlines and international E164`() {
        val tollFreeNumbers =
            listOf(
                "+911800123456",
                "+9118001234567",
                "+91 1800 123 4567",
                "+911860123456",
                "+9118601234567",
                "+91-1860-123-4567",
                "01800123456",
                "018001234567",
                "01860123456",
                "018601234567",
                "00911800123456",
                "009118001234567",
                "00911860123456",
                "009118601234567",
                "1800123456",
                "18001234567",
                "1860123456",
                "18601234567",
                "911800123456",
                "9118001234567",
                "911860123456",
                "9118601234567",
            )

        for (raw in tollFreeNumbers) {
            val parsed = TraiHeaderParser.parse(raw)
            assertNotEquals("Expected $raw to be excluded from PERSONAL_NUMBER", SenderKind.PERSONAL_NUMBER, parsed.senderKind)
            assertEquals("Expected $raw to fall through to UNKNOWN", SenderKind.UNKNOWN, parsed.senderKind)
        }

        val personalNumbers =
            listOf(
                "+919876543210",
                "+912212345678",
                "022-12345678",
                "+14085551234",
                "+16045551234",
                "+18005551234",
            )

        for (raw in personalNumbers) {
            val parsed = TraiHeaderParser.parse(raw)
            assertEquals("Expected $raw to remain PERSONAL_NUMBER", SenderKind.PERSONAL_NUMBER, parsed.senderKind)
        }
    }

    @Test
    fun `preserves shortcodes DLT headers legacy headers and plain alphanumeric headers`() {
        for (raw in listOf("1909", "567676", "567-676", "001234")) {
            val parsed = TraiHeaderParser.parse(raw)
            assertEquals("Expected SHORT_CODE for $raw", SenderKind.SHORT_CODE, parsed.senderKind)
        }

        val dltService = TraiHeaderParser.parse("AX-HDFCBK-S")
        assertEquals(SenderKind.DLT_HEADER, dltService.senderKind)
        assertEquals(TraiSuffix.S, dltService.suffix)
        assertEquals("AX-HDFCBK-S", dltService.normalizedSender)

        val dltTransactional = TraiHeaderParser.parse("VM-SBIINB-T")
        assertEquals(SenderKind.DLT_HEADER, dltTransactional.senderKind)
        assertEquals(TraiSuffix.T, dltTransactional.suffix)

        val dltPromo = TraiHeaderParser.parse("GJ-MEESHO-P")
        assertEquals(SenderKind.DLT_HEADER, dltPromo.senderKind)
        assertEquals(TraiSuffix.P, dltPromo.suffix)

        val dltGov = TraiHeaderParser.parse("AD-UIDAIG-G")
        assertEquals(SenderKind.DLT_HEADER, dltGov.senderKind)
        assertEquals(TraiSuffix.G, dltGov.suffix)

        val legacy = TraiHeaderParser.parse("VM-HDFCBK")
        assertEquals(SenderKind.DLT_HEADER, legacy.senderKind)
        assertEquals(TraiSuffix.NONE, legacy.suffix)
        assertEquals("Legacy header", legacy.displaySubtitle)

        val alpha = TraiHeaderParser.parse("HDFCBK")
        assertEquals(SenderKind.DLT_HEADER, alpha.senderKind)
        assertEquals(TraiSuffix.NONE, alpha.suffix)
        assertEquals("Standard Sender", alpha.displaySubtitle)
    }

    @Test
    fun `JointSmsScorer routes unsaved international and Indian landline personal SMS to Personal`() {
        val scorer = JointSmsScorer()
        val senders =
            listOf(
                "+14155551234",
                "+44 7911 123456",
                "+971501234567",
                "+6591234567",
                "0044 7911 123456",
                "+912212345678",
                "022-12345678",
            )

        for ((idx, sender) in senders.withIndex()) {
            val decision =
                scorer.classify(
                    IncomingSms(
                        messageId = "intl-personal-$idx",
                        sender = sender,
                        body = "Hey, just landed safely! Call me when you are free.",
                        isSavedContact = false,
                    ),
                )
            assertEquals("Expected PERSONAL for unsaved sender $sender", SmsCategory.PERSONAL, decision.category)
        }

        val service160Decision =
            scorer.classify(
                IncomingSms(
                    messageId = "trai-160-non-personal",
                    sender = "+911600123456",
                    body = "Hello, please call back regarding your inquiry.",
                    isSavedContact = false,
                ),
            )
        assertNotEquals(SmsCategory.PERSONAL, service160Decision.category)
        assertEquals(SmsCategory.TRANSACTIONS, service160Decision.category)
    }
}
