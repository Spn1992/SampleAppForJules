package com.mysmsapp.privatesms.core.common

/**
 * Shared PDF 1.4 WinAnsi string-literal encoder and deterministic line-wrapping utility used by
 * backup and per-chat PDF exporters.
 */
object PdfTextEncoder {
    private const val WINANSI_BULLET_OCTAL = "\\225"
    private const val ASCII_PRINTABLE_MIN = 0x20
    private const val ASCII_PRINTABLE_MAX = 0x7E
    private const val LATIN1_EXTENDED_MIN = 0xA0
    private const val LATIN1_EXTENDED_MAX = 0xFF
    private const val OCTAL_RADIX = 8
    private const val OCTAL_DIGITS = 3
    private const val BUFFER_OVERHEAD = 16

    /**
     * Encodes [text] for a PDF literal string using `/WinAnsiEncoding`:
     * - Escapes `\`, `(`, and `)`
     * - Maps bullet `\u2022` to WinAnsi octal `\225`
     * - Normalizes `\r`, `\n`, and `\t` to spaces
     * - Preserves printable ASCII (`0x20..0x7E`)
     * - Encodes Latin-1 extended characters (`0xA0..0xFF`) as 3-digit octal escapes
     * - Replaces unsupported characters with `?`
     */
    fun encodeWinAnsiPdfLiteral(text: String): String {
        val sb = StringBuilder(text.length + BUFFER_OVERHEAD)
        for (ch in text) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '(' -> sb.append("\\(")
                ')' -> sb.append("\\)")
                '\u2022' -> sb.append(WINANSI_BULLET_OCTAL)
                '\r', '\n', '\t' -> sb.append(' ')
                else -> {
                    val code = ch.code
                    when {
                        code in ASCII_PRINTABLE_MIN..ASCII_PRINTABLE_MAX -> sb.append(ch)
                        code in LATIN1_EXTENDED_MIN..LATIN1_EXTENDED_MAX -> {
                            sb.append('\\')
                            sb.append(code.toString(OCTAL_RADIX).padStart(OCTAL_DIGITS, '0'))
                        }
                        else -> sb.append('?')
                    }
                }
            }
        }
        return sb.toString()
    }

    /**
     * Splits [text] on `\n`, trims trailing `\r` from each paragraph, and deterministically wraps
     * paragraphs exceeding [maxCharsPerLine] into fixed-width chunks.
     */
    fun wrapLines(
        text: String,
        maxCharsPerLine: Int,
    ): List<String> {
        require(maxCharsPerLine > 0) { "maxCharsPerLine must be positive" }
        if (text.isEmpty()) return listOf("")
        val lines = mutableListOf<String>()
        for (rawParagraph in text.split('\n')) {
            val paragraph = rawParagraph.trimEnd('\r')
            if (paragraph.length <= maxCharsPerLine) {
                lines += paragraph
            } else {
                var start = 0
                while (start < paragraph.length) {
                    val end = (start + maxCharsPerLine).coerceAtMost(paragraph.length)
                    lines += paragraph.substring(start, end)
                    start = end
                }
            }
        }
        return lines
    }
}
