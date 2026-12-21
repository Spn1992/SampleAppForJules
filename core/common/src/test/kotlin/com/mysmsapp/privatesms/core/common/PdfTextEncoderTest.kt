package com.mysmsapp.privatesms.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PdfTextEncoderTest {
    @Test
    fun `encodeWinAnsiPdfLiteral escapes PDF delimiters, bullets, control whitespace, and Latin-1 characters`() {
        assertEquals("Hello \\(world\\) \\\\ test", PdfTextEncoder.encodeWinAnsiPdfLiteral("Hello (world) \\ test"))
        assertEquals("OTP \\225\\225\\225\\225", PdfTextEncoder.encodeWinAnsiPdfLiteral("OTP \u2022\u2022\u2022\u2022"))
        assertEquals("a b c d", PdfTextEncoder.encodeWinAnsiPdfLiteral("a\tb\rc\nd"))
        // Latin-1 extended: é (0xE9 -> 351), £ (0xA3 -> 243), ñ (0xF1 -> 361), NBSP (0xA0 -> 240)
        assertEquals(
            "Caf\\351 \\24350 ni\\361o\\240ok",
            PdfTextEncoder.encodeWinAnsiPdfLiteral("Caf\u00E9 \u00A350 ni\u00F1o\u00A0ok"),
        )
        // Unsupported non-Latin-1 characters map to '?'
        assertEquals("price ? ?", PdfTextEncoder.encodeWinAnsiPdfLiteral("price \u20AC \u2603"))
    }

    @Test
    fun `wrapLines trims trailing carriage returns and wraps long lines deterministically`() {
        assertEquals(listOf(""), PdfTextEncoder.wrapLines("", maxCharsPerLine = 10))
        assertEquals(listOf("hello", "world", ""), PdfTextEncoder.wrapLines("hello\r\nworld\r\n", maxCharsPerLine = 10))
        assertEquals(listOf("trailing"), PdfTextEncoder.wrapLines("trailing\r", maxCharsPerLine = 10))
        assertEquals(
            listOf("12345", "67890", "ab", "cd"),
            PdfTextEncoder.wrapLines("1234567890ab\r\ncd\r", maxCharsPerLine = 5),
        )
    }

    @Test
    fun `wrapLines rejects non-positive maxCharsPerLine`() {
        assertThrows(IllegalArgumentException::class.java) {
            PdfTextEncoder.wrapLines("abc", maxCharsPerLine = 0)
        }
    }
}
