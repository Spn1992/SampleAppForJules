package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.model.MessageLabel
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Deterministically normalizes SMS body templates by masking URLs, dates, times,
 * currency amounts, masked account/card numbers, and digit sequences, then hashes
 * the normalized template structure for privacy-safe scoped rule matching.
 */
@Suppress("TooManyFunctions", "CyclomaticComplexMethod")
object SmsTemplateNormalizer {
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val SHA256_DIGEST = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    // Ordered to preserve exact alternation precedence (e.g. "com" before "co").
    private val URL_TLDS =
        arrayOf(
            "in",
            "com",
            "io",
            "co",
            "org",
            "net",
            "gov",
            "me",
            "ly",
            "gl",
            "link",
            "page",
            "app",
        )

    private val TIME_SUFFIXES = arrayOf("am", "pm", "hrs", "ist")

    private class InputFlags(
        val hasDot: Boolean,
        val hasColon: Boolean,
        val hasDigit: Boolean,
    )

    private class TokenMatch(
        val tag: String,
        val endIndex: Int,
    )

    fun normalizeStructure(rawBody: String): String {
        val n = rawBody.length
        if (n == 0) return ""
        val flags = scanInputFlags(rawBody, n)
        val sb = StringBuilder(n)
        var pendingSpace = false
        var i = 0

        while (i < n) {
            val lc = lowerAscii(rawBody[i])
            val atBoundary = isWordBoundary(rawBody, i, n)
            val plainEnd = if (atBoundary) tryScanPlainWordEnd(rawBody, i, n, lc, flags.hasDigit) else -1
            if (plainEnd > i) {
                if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                pendingSpace = false
                appendLowerAsciiRange(sb, rawBody, i, plainEnd)
                i = plainEnd
                continue
            }

            val token = matchTokenAt(rawBody, i, n, lc, atBoundary, flags)
            if (token != null) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(token.tag)
                pendingSpace = true
                i = token.endIndex
                continue
            }

            if (isRetainedChar(lc)) {
                if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                pendingSpace = false
                sb.append(lc)
            } else {
                pendingSpace = true
            }
            i++
        }
        return sb.toString()
    }

    /**
     * Computes a deterministic 64-char SHA-256 hex digest of the normalized template structure.
     */
    fun computeTemplateHash(rawBody: String): String {
        val normalized = normalizeStructure(rawBody)
        return sha256Hex(normalized)
    }

    /**
     * Computes a composite scoped-rule key combining sender, normalized template structure,
     * and sorted intent labels (Requirement 9).
     */
    fun computeScopedSimilarKey(
        normalizedSender: String,
        normalizedTemplateHash: String,
        intentLabels: Set<MessageLabel>,
    ): String {
        val canonicalLabels = intentLabels.map { it.name }.sorted().joinToString(",")
        return sha256Hex("${normalizedSender.uppercase(Locale.ROOT)}|$normalizedTemplateHash|$canonicalLabels")
    }

    private fun scanInputFlags(
        rawBody: String,
        n: Int,
    ): InputFlags {
        var hasDot = false
        var hasColon = false
        var hasDigit = false
        for (k in 0 until n) {
            when (rawBody[k]) {
                '.' -> hasDot = true
                ':' -> hasColon = true
                in '0'..'9' -> hasDigit = true
            }
        }
        return InputFlags(hasDot = hasDot, hasColon = hasColon, hasDigit = hasDigit)
    }

    private fun tryScanPlainWordEnd(
        rawBody: String,
        start: Int,
        n: Int,
        firstLower: Char,
        hasDigit: Boolean,
    ): Int {
        if (!isPlainWordStart(firstLower)) return -1
        var j = start + 1
        while (j < n && lowerAscii(rawBody[j]) in 'a'..'z') j++
        if (hasDigit && endsWithCurrencySuffix(rawBody, start, j)) return -1
        val nextChar = if (j < n) rawBody[j] else ' '
        if (nextChar == '.' || nextChar == '-' || nextChar in '0'..'9') return -1
        return j
    }

    private fun isPlainWordStart(lc: Char): Boolean {
        if (lc !in 'a'..'z') return false
        return when (lc) {
            'h', 'r', 'i', 'x', 'j', 'f', 'm', 'a', 's', 'o', 'n', 'd' -> false
            else -> true
        }
    }

    private fun endsWithCurrencySuffix(
        s: String,
        start: Int,
        end: Int,
    ): Boolean {
        val len = end - start
        val endsRs = len >= 2 && lowerAscii(s[end - 2]) == 'r' && lowerAscii(s[end - 1]) == 's'
        if (endsRs) return true
        return len >= 3 &&
            lowerAscii(s[end - 3]) == 'i' &&
            lowerAscii(s[end - 2]) == 'n' &&
            lowerAscii(s[end - 1]) == 'r'
    }

    private fun appendLowerAsciiRange(
        sb: StringBuilder,
        s: String,
        start: Int,
        end: Int,
    ) {
        for (k in start until end) {
            sb.append(lowerAscii(s[k]))
        }
    }

    @Suppress("LongParameterList")
    private fun matchTokenAt(
        rawBody: String,
        i: Int,
        n: Int,
        lc: Char,
        atBoundary: Boolean,
        flags: InputFlags,
    ): TokenMatch? {
        if (flags.hasColon && lc == 'h') {
            val urlEnd = matchHttpUrl(rawBody, i, n)
            if (urlEnd > i) return TokenMatch("<URL>", urlEnd)
        }
        if (atBoundary && flags.hasDot && isAsciiAlphaNum(lc)) {
            val domainEnd = matchBareDomainUrl(rawBody, i, n)
            if (domainEnd > i) return TokenMatch("<URL>", domainEnd)
        }
        if (!flags.hasDigit) return null

        return matchDigitBearingTokenAt(rawBody, i, n, lc, atBoundary, flags.hasColon)
    }

    @Suppress("LongParameterList")
    private fun matchDigitBearingTokenAt(
        rawBody: String,
        i: Int,
        n: Int,
        lc: Char,
        atBoundary: Boolean,
        hasColon: Boolean,
    ): TokenMatch? {
        if (atBoundary) {
            val dateEnd = matchDate(rawBody, i, n)
            if (dateEnd > i) return TokenMatch("<DATE>", dateEnd)
            if (hasColon && lc in '0'..'9') {
                val timeEnd = matchTime(rawBody, i, n)
                if (timeEnd > i) return TokenMatch("<TIME>", timeEnd)
            }
        }
        if (isAmountStartChar(lc)) {
            val amtEnd = matchAmount(rawBody, i, n)
            if (amtEnd > i) return TokenMatch("<AMT>", amtEnd)
        }
        if (!atBoundary) return null

        if (lc == 'x' || lc == '*' || lc in '0'..'9') {
            val acctEnd = matchMaskedAccount(rawBody, i, n)
            if (acctEnd > i) return TokenMatch("<ACCT>", acctEnd)
        }
        if (isAsciiAlphaNum(lc)) {
            val numEnd = matchDigitToken(rawBody, i, n)
            if (numEnd > i) return TokenMatch("<NUM>", numEnd)
        }
        return null
    }

    private fun isAmountStartChar(lc: Char): Boolean =
        when (lc) {
            'r', 'i', '₹', ',', in '0'..'9' -> true
            else -> false
        }

    private fun sha256Hex(input: String): String {
        val digest = SHA256_DIGEST.get() ?: MessageDigest.getInstance("SHA-256")
        digest.reset()
        val bytes = digest.digest(input.toByteArray(StandardCharsets.UTF_8))
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val unsigned = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[unsigned ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[unsigned and 0x0F]
        }
        return String(chars)
    }

    private fun matchHttpUrl(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        val prefixLen =
            when {
                startsWithIgnoreCaseAscii(s, start, n, "https://") -> 8
                startsWithIgnoreCaseAscii(s, start, n, "http://") -> 7
                else -> return -1
            }
        var j = start + prefixLen
        if (j >= n || isRegexWhitespace(s[j])) return -1
        while (j < n && !isRegexWhitespace(s[j])) j++
        return j
    }

    private fun matchBareDomainUrl(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        var j = start
        val maxLabelEnd = minOf(n, start + 63)
        while (j < maxLabelEnd) {
            val c = lowerAscii(s[j])
            if (isAsciiAlphaNum(c) || c == '-') {
                j++
            } else {
                break
            }
        }
        if (j == start || j >= n || s[j] != '.') return -1
        if (s[j - 1] == '-') return -1

        val tldStart = j + 1
        var tldEnd = -1
        for (tld in URL_TLDS) {
            if (startsWithIgnoreCaseAscii(s, tldStart, n, tld)) {
                tldEnd = tldStart + tld.length
                break
            }
        }
        if (tldEnd < 0) return -1

        if (tldEnd < n && s[tldEnd] == '/') {
            var k = tldEnd + 1
            while (k < n && !isRegexWhitespace(s[k])) k++
            return k
        }
        return tldEnd
    }

    private fun matchDate(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        val first = lowerAscii(s[start])
        if (first in '0'..'9') {
            val numericEnd = matchNumericDate(s, start, n)
            if (numericEnd > start) return numericEnd
            return matchDayMonthYearDate(s, start, n)
        }
        if (first in 'a'..'z') {
            return matchMonthDayYearDate(s, start, n)
        }
        return -1
    }

    private fun matchNumericDate(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        var j = scanDigits(s, start, n, 1, 2)
        if (j < 0 || j >= n) return -1
        val sep1 = s[j]
        if (sep1 != '/' && sep1 != '-') return -1
        j = scanDigits(s, j + 1, n, 1, 2)
        if (j < 0 || j >= n) return -1
        val sep2 = s[j]
        if (sep2 != '/' && sep2 != '-') return -1
        val end = scanDigits(s, j + 1, n, 2, 4)
        if (end < 0 || !isWordBoundary(s, end, n)) return -1
        return end
    }

    private fun matchDayMonthYearDate(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        var j = scanDigits(s, start, n, 1, 2)
        if (j < 0 || j >= n) return -1
        val sep = s[j]
        if (sep != '-' && !isRegexWhitespace(sep)) return -1
        j++
        val monthEnd = matchMonthWord(s, j, n)
        if (monthEnd < 0) return -1
        j = monthEnd
        while (j < n && isDayMonthSeparator(s[j])) j++
        val end = scanDigits(s, j, n, 2, 4)
        if (end < 0 || !isWordBoundary(s, end, n)) return -1
        return end
    }

    private fun matchMonthDayYearDate(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        val monthEnd = matchMonthWord(s, start, n)
        if (monthEnd < 0) return -1
        var j = monthEnd
        if (j >= n || !isRegexWhitespace(s[j])) return -1
        while (j < n && isRegexWhitespace(s[j])) j++
        j = scanDigits(s, j, n, 1, 2)
        if (j < 0) return -1
        if (j < n && s[j] == ',') j++
        if (j >= n || !isRegexWhitespace(s[j])) return -1
        while (j < n && isRegexWhitespace(s[j])) j++
        val end = scanDigits(s, j, n, 2, 4)
        if (end < 0 || !isWordBoundary(s, end, n)) return -1
        return end
    }

    private fun matchMonthWord(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        if (start + 3 > n) return -1
        val c0 = lowerAscii(s[start])
        val c1 = lowerAscii(s[start + 1])
        val c2 = lowerAscii(s[start + 2])
        val matched =
            when (c0) {
                'j' -> isJanJunJul(c1, c2)
                'f' -> c1 == 'e' && c2 == 'b'
                'm' -> c1 == 'a' && (c2 == 'r' || c2 == 'y')
                'a' -> (c1 == 'p' && c2 == 'r') || (c1 == 'u' && c2 == 'g')
                's' -> c1 == 'e' && c2 == 'p'
                'o' -> c1 == 'c' && c2 == 't'
                'n' -> c1 == 'o' && c2 == 'v'
                'd' -> c1 == 'e' && c2 == 'c'
                else -> false
            }
        if (!matched) return -1
        var j = start + 3
        while (j < n && lowerAscii(s[j]) in 'a'..'z') j++
        return j
    }

    private fun isDayMonthSeparator(c: Char): Boolean = isRegexWhitespace(c) || c == ',' || c == '-'

    private fun isJanJunJul(
        c1: Char,
        c2: Char,
    ): Boolean = (c1 == 'a' && c2 == 'n') || (c1 == 'u' && (c2 == 'n' || c2 == 'l'))

    private fun matchTime(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        var j = scanDigits(s, start, n, 1, 2)
        if (j < 0 || j >= n || s[j] != ':') return -1
        j++
        if (!hasTwoDigitsAt(s, j, n)) return -1
        j += 2
        if (j < n && s[j] == ':' && hasTwoDigitsAt(s, j + 1, n)) {
            j += 3
        }
        val baseEnd = j
        var k = baseEnd
        while (k < n && isRegexWhitespace(s[k])) k++
        for (suffix in TIME_SUFFIXES) {
            if (startsWithIgnoreCaseAscii(s, k, n, suffix)) {
                val suffixEnd = k + suffix.length
                if (isWordBoundary(s, suffixEnd, n)) return suffixEnd
            }
        }
        return if (isWordBoundary(s, baseEnd, n)) baseEnd else -1
    }

    private fun hasTwoDigitsAt(
        s: String,
        offset: Int,
        n: Int,
    ): Boolean = offset + 2 <= n && s[offset] in '0'..'9' && s[offset + 1] in '0'..'9'

    private fun matchAmount(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        val currEnd = matchCurrencySymbol(s, start, n)
        if (currEnd > start) {
            return matchPrefixedAmount(s, currEnd, n)
        }
        val numEnd = scanAmountNumber(s, start, n)
        if (numEnd <= start) return -1
        var j = numEnd
        while (j < n && isRegexWhitespace(s[j])) j++
        val suffixEnd = matchCurrencySymbol(s, j, n)
        return if (suffixEnd > j) suffixEnd else -1
    }

    private fun matchPrefixedAmount(
        s: String,
        afterCurrency: Int,
        n: Int,
    ): Int {
        var j = afterCurrency
        while (j < n && isRegexWhitespace(s[j])) j++
        if (j >= n || (s[j] !in '0'..'9' && s[j] != ',')) return -1
        if (startsHigherPriorityTokenAt(s, j, n)) return -1
        return scanAmountNumber(s, j, n)
    }

    private fun startsHigherPriorityTokenAt(
        s: String,
        index: Int,
        n: Int,
    ): Boolean {
        if (s[index] !in '0'..'9' || !isWordBoundary(s, index, n)) return false
        return matchBareDomainUrl(s, index, n) > index ||
            matchDate(s, index, n) > index ||
            matchTime(s, index, n) > index
    }

    private fun matchCurrencySymbol(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        if (start >= n) return -1
        val c0 = lowerAscii(s[start])
        if (c0 == '₹') return start + 1
        if (c0 == 'r' && start + 1 < n && lowerAscii(s[start + 1]) == 's') {
            return if (start + 2 < n && s[start + 2] == '.') start + 3 else start + 2
        }
        if (c0 == 'i' && startsWithIgnoreCaseAscii(s, start, n, "inr")) {
            return start + 3
        }
        return -1
    }

    private fun scanAmountNumber(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        var j = start
        while (j < n && (s[j] in '0'..'9' || s[j] == ',')) j++
        if (j == start) return -1
        if (j + 1 < n && s[j] == '.' && s[j + 1] in '0'..'9') {
            j += 2
            if (j < n && s[j] in '0'..'9') j++
        }
        return j
    }

    private fun matchMaskedAccount(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        var j = start
        while (j < n && j - start < 8 && isMaskChar(s[j])) j++
        if (j > start) {
            val end = scanDigits(s, j, n, 2, 6)
            return if (end > j && isWordBoundary(s, end, n)) end else -1
        }
        if (!hasTwoDigitsAt(s, start, n)) return -1
        var k = start + 2
        while (k < n && k - (start + 2) < 8 && isMaskChar(s[k])) k++
        if (k - (start + 2) < 2) return -1
        val end = scanDigits(s, k, n, 2, 4)
        return if (end > k && isWordBoundary(s, end, n)) end else -1
    }

    private fun isMaskChar(c: Char): Boolean = c == 'x' || c == 'X' || c == '*'

    private fun matchDigitToken(
        s: String,
        start: Int,
        n: Int,
    ): Int {
        var j = start
        while (j < n && lowerAscii(s[j]) in 'a'..'z') j++
        if (j >= n || s[j] !in '0'..'9') return -1
        while (j < n && isAsciiAlphaNum(lowerAscii(s[j]))) j++
        if (j < n && s[j] == '%' && isWordBoundary(s, j + 1, n)) {
            return j + 1
        }
        return if (isWordBoundary(s, j, n)) j else -1
    }

    private fun scanDigits(
        s: String,
        start: Int,
        n: Int,
        minCount: Int,
        maxCount: Int,
    ): Int {
        var j = start
        val limit = minOf(n, start + maxCount)
        while (j < limit && s[j] in '0'..'9') j++
        return if (j - start >= minCount) j else -1
    }

    private fun startsWithIgnoreCaseAscii(
        s: String,
        offset: Int,
        n: Int,
        targetLower: String,
    ): Boolean {
        val len = targetLower.length
        if (offset + len > n) return false
        for (k in 0 until len) {
            if (lowerAscii(s[offset + k]) != targetLower[k]) return false
        }
        return true
    }

    private fun isWordBoundary(
        s: String,
        index: Int,
        n: Int,
    ): Boolean {
        val leftIsWord = index > 0 && isRegexWordChar(s[index - 1])
        val rightIsWord = index < n && isRegexWordChar(s[index])
        return leftIsWord != rightIsWord
    }

    private fun isRegexWordChar(c: Char): Boolean =
        when (c) {
            in 'a'..'z', in 'A'..'Z', in '0'..'9', '_' -> true
            else -> false
        }

    private fun isRegexWhitespace(c: Char): Boolean =
        when (c) {
            ' ', '\t', '\n', '\r', '\u000B', '\u000C' -> true
            else -> false
        }

    private fun isAsciiAlphaNum(lc: Char): Boolean = lc in 'a'..'z' || lc in '0'..'9'

    private fun isRetainedChar(lc: Char): Boolean =
        when (lc) {
            in 'a'..'z', in '0'..'9', '<', '>', '&', '*', '-' -> true
            else -> false
        }

    private fun lowerAscii(c: Char): Char = if (c in 'A'..'Z') (c.code + 32).toChar() else c
}
