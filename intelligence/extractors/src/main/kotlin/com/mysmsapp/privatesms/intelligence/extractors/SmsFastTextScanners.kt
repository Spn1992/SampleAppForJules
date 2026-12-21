package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import java.util.Locale
import kotlin.math.roundToLong

internal data class CurrencyAmountMatch(
    val currencyCode: String,
    val amountMinorUnits: Long,
)

/**
 * Stateless, allocation-minimal ASCII text scanners and currency-amount parsers used by
 * [IndianFinancialSmsExtractor] to avoid unnecessary regex passes on the Passbook hot loop.
 */
@Suppress("TooManyFunctions")
internal object SmsFastTextScanners {
    private const val MAX_SAFE_WHOLE_UNITS = 90_000_000_000_000L

    private val FOLLOWING_AMOUNT_VERBS =
        arrayOf(
            "will be debited",
            "shall be debited",
            "has been debited",
            "is debited",
            "debited",
            "spent",
            "paid",
            "sent",
            "received",
            "credited",
            "charged",
            "deducted",
            "withdrawn",
        )

    private val PRECEDING_AMOUNT_VERBS =
        arrayOf(
            "debited",
            "spent",
            "paid",
            "charged",
            "deducted",
            "withdrawn",
            "payment of",
            "auto-debit of",
            "amount of",
            "transaction of",
            "purchase of",
            "used for",
        )

    private val OPTIONAL_AMOUNT_PREPOSITIONS = arrayOf("by", "for", "with", "of")

    private data class CurrencyTokenSpan(
        val startIndex: Int,
        val endExclusive: Int,
        val currencyCode: String,
    )

    fun hasSupportedCurrencyToken(lower: String): Boolean = findNextCurrencyToken(lower, 0) != null

    fun normalizeCurrencyToken(rawToken: String): String {
        val cleaned = rawToken.trim().lowercase(Locale.ENGLISH)
        return when (cleaned) {
            "₹", "inr", "rs", "rs." -> InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
            "$", "us$" -> "USD"
            "s$" -> "SGD"
            "a$" -> "AUD"
            "c$" -> "CAD"
            "nz$" -> "NZD"
            "hk$" -> "HKD"
            "€" -> "EUR"
            "£" -> "GBP"
            "¥" -> "JPY"
            else -> cleaned.trimEnd('.').uppercase(Locale.ENGLISH)
        }
    }

    fun extractFastVerbAdjacentAmountPaise(lower: String): Long? = extractFastVerbAdjacentCurrencyAmount(lower)?.amountMinorUnits

    fun extractFastVerbAdjacentCurrencyAmount(lower: String): CurrencyAmountMatch? {
        var searchFrom = 0
        while (searchFrom < lower.length) {
            val token = findNextCurrencyToken(lower, searchFrom) ?: return null
            val numStart = skipWhitespace(lower, token.endExclusive)
            val numEnd = scanNumberEnd(lower, numStart)
            searchFrom = token.endExclusive
            if (numEnd <= numStart) continue
            val afterNum = skipWhitespace(lower, numEnd)
            val hasVerb =
                startsWithAnyPrefix(lower, afterNum, FOLLOWING_AMOUNT_VERBS) ||
                    hasPrecedingAmountVerb(lower, token.startIndex)
            if (!hasVerb) continue
            val amount = parseAmountToMinorUnits(lower.substring(numStart, numEnd), token.currencyCode)
            if (amount != null && amount > 0L) {
                return CurrencyAmountMatch(
                    currencyCode = token.currencyCode,
                    amountMinorUnits = amount,
                )
            }
        }
        return null
    }

    fun parseAmountToMinorUnits(
        rawNumber: String,
        currencyCode: String,
    ): Long? {
        if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) {
            return parseWholeUnits(rawNumber)
        }
        return parseRupeeStringToPaise(rawNumber)
    }

    @Suppress("CyclomaticComplexMethod")
    fun parseRupeeStringToPaise(rawNumber: String): Long? {
        var rupees = 0L
        var paise = 0L
        var decimalDigits = 0
        var seenDot = false
        var seenDigit = false
        for (i in rawNumber.indices) {
            val c = rawNumber[i]
            if (c == ',' || c == ' ') continue
            if (c == '.') {
                if (seenDot) return parseRupeeFallback(rawNumber)
                seenDot = true
                continue
            }
            if (c !in '0'..'9') return parseRupeeFallback(rawNumber)
            seenDigit = true
            val digit = (c - '0').toLong()
            if (!seenDot) {
                if (rupees > MAX_SAFE_WHOLE_UNITS) return parseRupeeFallback(rawNumber)
                rupees = rupees * 10L + digit
            } else if (decimalDigits < 2) {
                paise = paise * 10L + digit
                decimalDigits++
            } else {
                return parseRupeeFallback(rawNumber)
            }
        }
        if (!seenDigit) return null
        if (decimalDigits == 1) paise *= 10L
        return rupees * 100L + paise
    }

    private fun parseWholeUnits(rawNumber: String): Long? {
        val clean = rawNumber.replace(",", "").trim()
        if (clean.isEmpty()) return null
        if ('.' !in clean) {
            return clean.toLongOrNull()
        }
        val doubleVal = clean.toDoubleOrNull() ?: return null
        return doubleVal.roundToLong()
    }

    fun minPositiveIndex(
        a: Int,
        b: Int,
    ): Int =
        when {
            a < 0 -> b
            b < 0 -> a
            else -> minOf(a, b)
        }

    fun findTokenWindowStart(
        text: String,
        tokenIdx: Int,
        maxPrefixChars: Int,
    ): Int {
        var i = tokenIdx
        while (i > 0 && text[i - 1].isWhitespace()) i--
        return (i - maxPrefixChars).coerceAtLeast(0)
    }

    fun containsUpToToken(lower: String): Boolean {
        var idx = lower.indexOf("up")
        while (idx >= 0) {
            var next = idx + 2
            while (next < lower.length && lower[next].isWhitespace()) {
                next++
            }
            if (next + 1 < lower.length && lower[next] == 't' && lower[next + 1] == 'o') {
                return true
            }
            idx = lower.indexOf("up", idx + 2)
        }
        return false
    }

    fun containsAsciiWord(
        text: String,
        word: String,
    ): Boolean {
        var idx = text.indexOf(word)
        val wordLen = word.length
        val textLen = text.length
        while (idx >= 0) {
            val beforeOk = idx == 0 || !isAsciiWordChar(text[idx - 1])
            val afterIdx = idx + wordLen
            val afterOk = afterIdx == textLen || !isAsciiWordChar(text[afterIdx])
            if (beforeOk && afterOk) return true
            idx = text.indexOf(word, idx + 1)
        }
        return false
    }

    fun containsUsedForPhrase(lower: String): Boolean {
        var idx = lower.indexOf("used")
        val len = lower.length
        while (idx >= 0) {
            val beforeOk = idx == 0 || !isAsciiWordChar(lower[idx - 1])
            var p = idx + 4
            if (beforeOk && p < len && lower[p].isWhitespace()) {
                while (p < len && lower[p].isWhitespace()) p++
                if (matchesForWordAt(lower, p)) return true
            }
            idx = lower.indexOf("used", idx + 4)
        }
        return false
    }

    private fun findNextCurrencyToken(
        lower: String,
        fromIndex: Int,
    ): CurrencyTokenSpan? {
        val len = lower.length
        var i = fromIndex
        while (i < len) {
            matchCurrencyTokenAt(lower, i)?.let { return it }
            i++
        }
        return null
    }

    private fun matchCurrencyTokenAt(
        lower: String,
        index: Int,
    ): CurrencyTokenSpan? {
        val c = lower[index]
        val singleSymbolCode =
            when (c) {
                '₹' -> InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
                '€' -> "EUR"
                '£' -> "GBP"
                '¥' -> "JPY"
                else -> null
            }
        if (singleSymbolCode != null) {
            return if (isFollowedByOptionalSpaceAndDigit(lower, index + 1)) {
                CurrencyTokenSpan(index, index + 1, singleSymbolCode)
            } else {
                null
            }
        }
        if (c == '$') {
            return if (isFollowedByOptionalSpaceAndDigit(lower, index + 1)) {
                resolveDollarSymbolSpan(lower, index)
            } else {
                null
            }
        }
        if (c in 'a'..'z' && (index == 0 || !isAsciiWordChar(lower[index - 1]))) {
            return matchAlphaCurrencyAt(lower, index)
        }
        return null
    }

    private fun resolveDollarSymbolSpan(
        lower: String,
        dollarIdx: Int,
    ): CurrencyTokenSpan? {
        if (dollarIdx == 0) return CurrencyTokenSpan(0, 1, "USD")
        val prev = lower[dollarIdx - 1]
        if (prev == '$') return null
        if (!isAsciiWordChar(prev)) return CurrencyTokenSpan(dollarIdx, dollarIdx + 1, "USD")
        return resolveTwoCharDollarPrefix(lower, dollarIdx, prev)
            ?: resolveOneCharDollarPrefix(lower, dollarIdx, prev)
    }

    private fun resolveTwoCharDollarPrefix(
        lower: String,
        dollarIdx: Int,
        prev: Char,
    ): CurrencyTokenSpan? {
        if (dollarIdx < 2) return null
        if (dollarIdx > 2 && isAsciiWordChar(lower[dollarIdx - 3])) return null
        val p2 = lower[dollarIdx - 2]
        val code =
            when {
                p2 == 'u' && prev == 's' -> "USD"
                p2 == 'n' && prev == 'z' -> "NZD"
                p2 == 'h' && prev == 'k' -> "HKD"
                else -> null
            } ?: return null
        return CurrencyTokenSpan(dollarIdx - 2, dollarIdx + 1, code)
    }

    private fun resolveOneCharDollarPrefix(
        lower: String,
        dollarIdx: Int,
        prev: Char,
    ): CurrencyTokenSpan? {
        if (dollarIdx > 1 && isAsciiWordChar(lower[dollarIdx - 2])) return null
        val code =
            when (prev) {
                's' -> "SGD"
                'a' -> "AUD"
                'c' -> "CAD"
                else -> null
            } ?: return null
        return CurrencyTokenSpan(dollarIdx - 1, dollarIdx + 1, code)
    }

    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private fun matchAlphaCurrencyAt(
        lower: String,
        start: Int,
    ): CurrencyTokenSpan? {
        val len = lower.length
        val c0 = lower[start]
        // Check "rs" / "rs."
        if (c0 == 'r' && start + 2 <= len && lower[start + 1] == 's') {
            val end = if (start + 2 < len && lower[start + 2] == '.') start + 3 else start + 2
            val afterOk = end == len || !isAsciiLetter(lower[end])
            if (afterOk && isFollowedByOptionalSpaceAndDigit(lower, end)) {
                return CurrencyTokenSpan(start, end, InrCurrencyFormatter.DEFAULT_CURRENCY_CODE)
            }
        }
        // Zero-allocation 3-letter ISO-4217 lookup
        if (start + 3 <= len) {
            val end = start + 3
            val afterOk = end == len || !isAsciiLetter(lower[end])
            if (afterOk) {
                val code = resolveThreeLetterIsoCode(c0, lower[start + 1], lower[start + 2])
                if (code != null && isFollowedByOptionalSpaceAndDigit(lower, end)) {
                    return CurrencyTokenSpan(start, end, code)
                }
            }
        }
        return null
    }

    private fun resolveThreeLetterIsoCode(
        c0: Char,
        c1: Char,
        c2: Char,
    ): String? =
        if (c0 <= 'm') {
            resolveThreeLetterIsoCodeAtoM(c0, c1, c2)
        } else {
            resolveThreeLetterIsoCodeNtoZ(c0, c1, c2)
        }

    @Suppress("CyclomaticComplexMethod")
    private fun resolveThreeLetterIsoCodeAtoM(
        c0: Char,
        c1: Char,
        c2: Char,
    ): String? =
        when (c0) {
            'a' ->
                if (c1 == 'e' && c2 == 'd') {
                    "AED"
                } else if (c1 == 'u' && c2 == 'd') {
                    "AUD"
                } else {
                    null
                }
            'b' ->
                if (c1 == 'h' && c2 == 'd') {
                    "BHD"
                } else if (c1 == 'r' && c2 == 'l') {
                    "BRL"
                } else {
                    null
                }
            'c' ->
                when {
                    c1 == 'a' && c2 == 'd' -> "CAD"
                    c1 == 'h' && c2 == 'f' -> "CHF"
                    c1 == 'n' && c2 == 'y' -> "CNY"
                    else -> null
                }
            'd' -> if (c1 == 'k' && c2 == 'k') "DKK" else null
            'e' -> if (c1 == 'u' && c2 == 'r') "EUR" else null
            'g' -> if (c1 == 'b' && c2 == 'p') "GBP" else null
            'h' -> if (c1 == 'k' && c2 == 'd') "HKD" else null
            'i' ->
                if (c1 == 'n' && c2 == 'r') {
                    "INR"
                } else if (c1 == 'd' && c2 == 'r') {
                    "IDR"
                } else {
                    null
                }
            'j' -> if (c1 == 'p' && c2 == 'y') "JPY" else null
            'k' ->
                if (c1 == 'w' && c2 == 'd') {
                    "KWD"
                } else if (c1 == 'r' && c2 == 'w') {
                    "KRW"
                } else {
                    null
                }
            'm' ->
                if (c1 == 'y' && c2 == 'r') {
                    "MYR"
                } else if (c1 == 'x' && c2 == 'n') {
                    "MXN"
                } else {
                    null
                }
            else -> null
        }

    @Suppress("CyclomaticComplexMethod")
    private fun resolveThreeLetterIsoCodeNtoZ(
        c0: Char,
        c1: Char,
        c2: Char,
    ): String? =
        when (c0) {
            'n' ->
                if (c1 == 'z' && c2 == 'd') {
                    "NZD"
                } else if (c1 == 'o' && c2 == 'k') {
                    "NOK"
                } else {
                    null
                }
            'o' -> if (c1 == 'm' && c2 == 'r') "OMR" else null
            'p' ->
                if (c1 == 'h' && c2 == 'p') {
                    "PHP"
                } else if (c1 == 'l' && c2 == 'n') {
                    "PLN"
                } else {
                    null
                }
            'q' -> if (c1 == 'a' && c2 == 'r') "QAR" else null
            's' ->
                when {
                    c1 == 'g' && c2 == 'd' -> "SGD"
                    c1 == 'e' && c2 == 'k' -> "SEK"
                    c1 == 'a' && c2 == 'r' -> "SAR"
                    else -> null
                }
            't' ->
                if (c1 == 'h' && c2 == 'b') {
                    "THB"
                } else if (c1 == 'r' && c2 == 'y') {
                    "TRY"
                } else {
                    null
                }
            'u' -> if (c1 == 's' && c2 == 'd') "USD" else null
            'v' -> if (c1 == 'n' && c2 == 'd') "VND" else null
            'z' -> if (c1 == 'a' && c2 == 'r') "ZAR" else null
            else -> null
        }

    private fun isFollowedByOptionalSpaceAndDigit(
        text: String,
        offset: Int,
    ): Boolean {
        val numStart = skipWhitespace(text, offset)
        return numStart < text.length && text[numStart] in '0'..'9'
    }

    private fun skipWhitespace(
        text: String,
        start: Int,
    ): Int {
        var i = start
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }

    private fun scanNumberEnd(
        text: String,
        start: Int,
    ): Int {
        var i = start
        val len = text.length
        while (i < len && (text[i] in '0'..'9' || text[i] == ',')) i++
        if (i == start) return start
        if (i + 1 < len && text[i] == '.' && text[i + 1] in '0'..'9') {
            i += 2
            if (i < len && text[i] in '0'..'9') i++
        }
        return i
    }

    private fun startsWithAnyPrefix(
        text: String,
        offset: Int,
        prefixes: Array<String>,
    ): Boolean {
        for (prefix in prefixes) {
            if (text.startsWith(prefix, offset)) return true
        }
        return false
    }

    private fun hasPrecedingAmountVerb(
        lower: String,
        currIdx: Int,
    ): Boolean {
        var end = currIdx
        while (end > 0 && lower[end - 1].isWhitespace()) end--
        if (end == 0) return false
        for (prep in OPTIONAL_AMOUNT_PREPOSITIONS) {
            if (endsWithToken(lower, end, prep)) {
                var beforePrep = end - prep.length
                while (beforePrep > 0 && lower[beforePrep - 1].isWhitespace()) beforePrep--
                end = beforePrep
                break
            }
        }
        for (verb in PRECEDING_AMOUNT_VERBS) {
            if (endsWithToken(lower, end, verb)) return true
        }
        return false
    }

    private fun endsWithToken(
        text: String,
        endExclusive: Int,
        token: String,
    ): Boolean {
        val start = endExclusive - token.length
        return start >= 0 && text.regionMatches(start, token, 0, token.length)
    }

    private fun parseRupeeFallback(rawNumber: String): Long? {
        val clean = rawNumber.replace(",", "").trim()
        val doubleVal = clean.toDoubleOrNull() ?: return null
        return (doubleVal * 100.0).roundToLong()
    }

    private fun isAsciiLetter(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z')

    private fun isAsciiWordChar(c: Char): Boolean = isAsciiLetter(c) || (c in '0'..'9') || c == '_'

    private fun matchesForWordAt(
        lower: String,
        offset: Int,
    ): Boolean =
        offset + 3 <= lower.length &&
            lower.regionMatches(offset, "for", 0, 3) &&
            (offset + 3 == lower.length || !isAsciiWordChar(lower[offset + 3]))
}
