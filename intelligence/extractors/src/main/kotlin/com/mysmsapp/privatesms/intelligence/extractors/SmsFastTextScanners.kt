package com.mysmsapp.privatesms.intelligence.extractors

import kotlin.math.roundToLong

/**
 * Stateless, allocation-minimal ASCII text scanners and rupee-amount parsers used by
 * [IndianFinancialSmsExtractor] to avoid unnecessary regex passes on the Passbook hot loop.
 */
@Suppress("TooManyFunctions")
internal object SmsFastTextScanners {
    private const val MAX_SAFE_RUPEES = 90_000_000_000_000L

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
        )

    private val PRECEDING_AMOUNT_VERBS =
        arrayOf(
            "debited",
            "spent",
            "paid",
            "payment of",
            "auto-debit of",
            "amount of",
            "used for",
        )

    private val OPTIONAL_AMOUNT_PREPOSITIONS = arrayOf("by", "for", "with")

    @Suppress("CyclomaticComplexMethod")
    fun extractFastVerbAdjacentAmountPaise(lower: String): Long? {
        val currIdx = findFirstCurrencyIndex(lower)
        if (currIdx < 0) return null
        val afterCurr = advancePastCurrencyToken(lower, currIdx)
        val numStart = skipWhitespace(lower, afterCurr)
        val numEnd = scanRupeeNumberEnd(lower, numStart)
        if (numEnd <= numStart) return null

        val afterNum = skipWhitespace(lower, numEnd)
        val hasFollowingVerb = startsWithAnyPrefix(lower, afterNum, FOLLOWING_AMOUNT_VERBS)
        val hasPrecedingVerb = !hasFollowingVerb && hasPrecedingAmountVerb(lower, currIdx)
        if (!hasFollowingVerb && !hasPrecedingVerb) return null
        return parseRupeeStringToPaise(lower.substring(numStart, numEnd))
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
                if (rupees > MAX_SAFE_RUPEES) return parseRupeeFallback(rawNumber)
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

    private fun findFirstCurrencyIndex(lower: String): Int =
        minPositiveIndex(
            minPositiveIndex(lower.indexOf("inr"), lower.indexOf("rs")),
            lower.indexOf('₹'),
        )

    private fun advancePastCurrencyToken(
        lower: String,
        currIdx: Int,
    ): Int =
        when (lower[currIdx]) {
            '₹' -> currIdx + 1
            'i' -> currIdx + 3
            else -> {
                val afterRs = currIdx + 2
                if (afterRs < lower.length && lower[afterRs] == '.') afterRs + 1 else afterRs
            }
        }

    private fun skipWhitespace(
        text: String,
        start: Int,
    ): Int {
        var i = start
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }

    private fun scanRupeeNumberEnd(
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

    private fun isAsciiWordChar(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '_'

    private fun matchesForWordAt(
        lower: String,
        offset: Int,
    ): Boolean =
        offset + 3 <= lower.length &&
            lower.regionMatches(offset, "for", 0, 3) &&
            (offset + 3 == lower.length || !isAsciiWordChar(lower[offset + 3]))
}
