package com.mysmsapp.privatesms.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SmsInlineQuoteParserTest {
    @Test
    fun `parses and strips straight and curly inline quote prefixes`() {
        val straight = "> \"Your OTP is 482915\"\nDid you request this?"
        assertEquals(
            ParsedInlineQuote(quotedText = "Your OTP is 482915", replyBody = "Did you request this?"),
            SmsInlineQuoteParser.parseInlineQuotedMessage(straight),
        )
        assertEquals("Did you request this?", SmsInlineQuoteParser.stripInlineQuotePrefix(straight))

        val curly = "> \u201CRs.1,250.00 debited from A/c XX1234\u201D\r\nYes, that was groceries."
        assertEquals(
            ParsedInlineQuote(quotedText = "Rs.1,250.00 debited from A/c XX1234", replyBody = "Yes, that was groceries."),
            SmsInlineQuoteParser.parseInlineQuotedMessage(curly),
        )
        assertEquals("Yes, that was groceries.", SmsInlineQuoteParser.stripInlineQuotePrefix(curly))
    }

    @Test
    fun `strips quote-only and stacked inline quotes to authored reply`() {
        assertEquals("", SmsInlineQuoteParser.stripInlineQuotePrefix("> \"Attachment\""))
        assertEquals(
            "Confirmed",
            SmsInlineQuoteParser.stripInlineQuotePrefix("  > \"First quote\"\n> \u201CSecond quote\u201D\nConfirmed"),
        )
    }

    @Test
    fun `preserves non-quote lines starting with greater-than sign`() {
        val bankLine = "> 100 INR debited from A/c XX1234"
        assertNull(SmsInlineQuoteParser.parseInlineQuotedMessage(bankLine))
        assertEquals(bankLine, SmsInlineQuoteParser.stripInlineQuotePrefix(bankLine))

        val unquotedRegular = "Regular SMS without quote"
        assertNull(SmsInlineQuoteParser.parseInlineQuotedMessage(unquotedRegular))
        assertEquals(unquotedRegular, SmsInlineQuoteParser.stripInlineQuotePrefix(unquotedRegular))
    }

    @Test
    fun `formats inline quote prefix with normalized whitespace and truncation`() {
        val longText = "Hello   world\n" + "a".repeat(140)
        val formatted = SmsInlineQuoteParser.formatInlineQuotePrefix(longText)
        assertEquals(
            "> \"${("Hello world " + "a".repeat(140)).take(SmsInlineQuoteParser.MAX_INLINE_QUOTE_LENGTH).trimEnd()}...\"",
            formatted,
        )
        assertEquals("", SmsInlineQuoteParser.formatInlineQuotePrefix("   \n\t  "))
    }
}
