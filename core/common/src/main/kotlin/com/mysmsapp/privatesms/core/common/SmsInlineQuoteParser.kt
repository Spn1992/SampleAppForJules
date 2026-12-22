package com.mysmsapp.privatesms.core.common

/**
 * Statelessly parsed representation of an inline quoted SMS/MMS message body.
 */
data class ParsedInlineQuote(
    val quotedText: String,
    val replyBody: String,
)

/**
 * Shared pure inline quote grammar (`> "..."` / curly-quote `> “...”`) for formatting, parsing,
 * and stripping leading inline quote prefixes across UI and on-device intelligence modules.
 */
object SmsInlineQuoteParser {
    const val MAX_INLINE_QUOTE_LENGTH = 120
    private const val TRUNCATION_ELLIPSIS = "..."
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val QUOTE_LINE_REGEX = Regex("^>\\s*[\"\u201C](.+)[\"\u201D]\\s*$")

    fun normalizeInlineWhitespace(text: String): String = text.trim().replace(WHITESPACE_REGEX, " ")

    fun formatInlineQuotePrefix(previewText: String): String {
        val cleaned = normalizeInlineWhitespace(previewText)
        if (cleaned.isEmpty()) return ""
        val bounded =
            if (cleaned.length > MAX_INLINE_QUOTE_LENGTH) {
                cleaned.take(MAX_INLINE_QUOTE_LENGTH).trimEnd() + TRUNCATION_ELLIPSIS
            } else {
                cleaned
            }
        return "> \"$bounded\""
    }

    fun parseInlineQuotedMessage(body: String): ParsedInlineQuote? {
        if (!body.startsWith(">")) return null
        val newlineIndex = body.indexOf('\n')
        val firstLine =
            if (newlineIndex >= 0) {
                body.substring(0, newlineIndex).trimEnd('\r')
            } else {
                body.trimEnd('\r')
            }
        val match = QUOTE_LINE_REGEX.matchEntire(firstLine) ?: return null
        val quotedText = normalizeInlineWhitespace(match.groupValues[1])
        if (quotedText.isEmpty()) return null
        val replyBody =
            if (newlineIndex >= 0) {
                body.substring(newlineIndex + 1).trimStart('\r', '\n')
            } else {
                ""
            }
        return ParsedInlineQuote(
            quotedText = quotedText,
            replyBody = replyBody,
        )
    }

    /**
     * Strips any leading inline quote prefix matching `> "..."` (straight or curly quotes) and
     * returns the authored reply body. Returns [body] unchanged when no valid inline quote prefix
     * is present (e.g., genuine lines like `> 100 INR debited`).
     */
    fun stripInlineQuotePrefix(body: String): String {
        if (body.isEmpty()) return body
        var current = body.trimStart()
        if (!current.startsWith(">")) return body
        var strippedAny = false
        while (current.startsWith(">")) {
            val parsed = parseInlineQuotedMessage(current) ?: break
            strippedAny = true
            current = parsed.replyBody.trimStart()
        }
        return if (strippedAny) current else body
    }
}
