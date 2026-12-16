package com.mysmsapp.privatesms.core.common

import kotlin.math.abs

/**
 * Shared on-device OTP extractor with false-positive guards for currency amounts, dates/times,
 * phone numbers, PNRs, and masked account/card digits.
 */
object OtpCodeExtractor {
    private val otpKeywordRegex =
        Regex(
            pattern =
                "\\b(otp|one[-\\s]?time\\s+password|verification\\s+code|login\\s+code|" +
                    "passcode|security\\s+code|auth(?:entication)?\\s+code|sign[-\\s]?in\\s+code)\\b",
            option = RegexOption.IGNORE_CASE,
        )

    // Matches standalone 4-to-8 digit numeric tokens that are not adjacent to other digits.
    private val candidateDigitsRegex = Regex("(?<!\\d)\\d{4,8}(?!\\d)")

    private val currencyPrefixRegex =
        Regex(
            pattern = "(?:rs\\.?|inr|usd|eur|gbp|₹|\\$|€|£)\\s*$",
            option = RegexOption.IGNORE_CASE,
        )

    private val accountOrPnrPrefixRegex =
        Regex(
            pattern =
                "(?:a/c|acct|account|card|ending|xx+|x{2,}|\\*{2,}|pnr|ref(?:erence)?|order|txn|utr|rrn|call|helpline|toll[-\\s]?free)\\s*[:#.-]?\\s*$",
            option = RegexOption.IGNORE_CASE,
        )

    private val dateOrTimeAdjacentRegex = Regex("^[/:.-]\\d|\\d[/:.-]$")

    private const val PREFIX_LOOKBEHIND_CHARS = 20

    fun isOtpMessage(body: String): Boolean = extractOtpCode(body) != null

    fun extractOtpCode(body: String): String? {
        if (body.isBlank()) return null
        val keywordMatches = otpKeywordRegex.findAll(body).toList()
        if (keywordMatches.isEmpty()) return null

        val validCandidates =
            candidateDigitsRegex
                .findAll(body)
                .filter { match -> !isFalsePositiveMatch(body, match) }
                .toList()
        if (validCandidates.isEmpty()) return null

        return validCandidates
            .minByOrNull { candidate ->
                keywordMatches.minOf { keyword ->
                    abs(candidate.range.first - keyword.range.first)
                }
            }?.value
    }

    private fun isFalsePositiveMatch(
        body: String,
        match: MatchResult,
    ): Boolean {
        val start = match.range.first
        val endExclusive = match.range.last + 1
        val prefixStart = (start - PREFIX_LOOKBEHIND_CHARS).coerceAtLeast(0)
        val prefix = body.substring(prefixStart, start)
        val prevChar = if (start > 0) body[start - 1] else null
        val nextChar = if (endExclusive < body.length) body[endExclusive] else null

        if (isCurrencyAmount(prefix, nextChar, body, endExclusive)) return true
        if (isDateOrTimeToken(prevChar, nextChar, body, start, endExclusive)) return true
        if (isPhoneNumberFragment(prevChar, nextChar, prefix)) return true
        if (accountOrPnrPrefixRegex.containsMatchIn(prefix)) return true
        return false
    }

    private fun isCurrencyAmount(
        prefix: String,
        nextChar: Char?,
        body: String,
        endExclusive: Int,
    ): Boolean {
        if (currencyPrefixRegex.containsMatchIn(prefix)) return true
        // Reject comma-grouped or decimal amounts such as 1,250 or 1250.00
        val hasDecimalDigit = nextChar == '.' && endExclusive + 1 < body.length && body[endExclusive + 1].isDigit()
        if (nextChar == ',' || hasDecimalDigit) {
            return true
        }
        val prevNonDigit = prefix.lastOrNull()
        if (prevNonDigit == ',' || prevNonDigit == '.') return true
        return false
    }

    private fun isDateOrTimeToken(
        prevChar: Char?,
        nextChar: Char?,
        body: String,
        start: Int,
        endExclusive: Int,
    ): Boolean {
        if (prevChar != null && prevChar in charArrayOf('/', '-', ':')) {
            val beforePrev = if (start >= 2) body[start - 2] else null
            if (beforePrev != null && beforePrev.isDigit()) return true
        }
        if (nextChar != null && nextChar in charArrayOf('/', '-', ':')) {
            val afterNext = if (endExclusive + 1 < body.length) body[endExclusive + 1] else null
            if (afterNext != null && afterNext.isDigit()) return true
        }
        val window =
            body.substring(
                (start - 2).coerceAtLeast(0),
                (endExclusive + 2).coerceAtMost(body.length),
            )
        if (dateOrTimeAdjacentRegex.containsMatchIn(window)) return true
        return false
    }

    private fun isPhoneNumberFragment(
        prevChar: Char?,
        nextChar: Char?,
        prefix: String,
    ): Boolean {
        if (prevChar == '+') return true
        if (prefix.trimEnd().endsWith("+91")) return true
        if (prevChar == '-' && nextChar == '-') return true
        return false
    }
}
