package com.mysmsapp.privatesms.core.common

/**
 * Shared on-device OTP extractor with false-positive guards for currency amounts, dates/times,
 * phone numbers, PNRs, reference numbers, URLs/handles, and masked account/card digits.
 *
 * Supports both numeric (4-8 digits) and alphanumeric (4-8 chars with at least one letter and
 * one digit) verification codes near OTP keywords (`SPEC.md` Section 4.4).
 */
object OtpCodeExtractor {
    private val otpKeywordRegex =
        Regex(
            pattern =
                "\\b(otp|one[-\\s]?time\\s+(?:password|passcode|pin|code)|verification\\s+code|" +
                    "login\\s+code|passcode|security\\s+code|auth(?:entication)?\\s+code|" +
                    "sign[-\\s]?in\\s+code|confirm(?:ation)?\\s+code|access\\s+code|" +
                    "(?:2fa|mfa)\\s+code|is\\s+your\\s+code|your\\s+code|do\\s+not\\s+share)\\b",
            option = RegexOption.IGNORE_CASE,
        )

    // Matches standalone 4-to-8 character numeric OR mixed-alphanumeric tokens.
    private val candidateTokenRegex =
        Regex(
            "(?<![A-Za-z0-9])(?:\\d{4,8}|(?=[A-Za-z0-9]*\\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{4,8})(?![A-Za-z0-9])",
        )

    private val maskedAccountTokenRegex = Regex("^x{1,4}\\d{2,6}$", RegexOption.IGNORE_CASE)

    private val attachedCurrencyTokenRegex = Regex("^(?:rs|inr|usd|eur|gbp)\\d+$", RegexOption.IGNORE_CASE)

    private val durationOrUnitTokenRegex =
        Regex("^\\d+(?:am|pm|hrs?|mins?|secs?|days?|kb|mb|gb|st|nd|rd|th)$", RegexOption.IGNORE_CASE)

    private val dateMonthTokenRegex =
        Regex(
            "^(?:\\d{1,2}(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)\\d{0,4}|" +
                "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)\\d{2,4})$",
            RegexOption.IGNORE_CASE,
        )

    private val currencyPrefixRegex =
        Regex(
            pattern = "(?:rs\\.?|inr|usd|eur|gbp|₹|\\$|€|£)\\s*$",
            option = RegexOption.IGNORE_CASE,
        )

    private val currencySuffixRegex =
        Regex(
            pattern = "^\\s*(?:inr\\b|rs\\.?(?!\\w)|rupees?\\b|usd\\b|eur\\b|gbp\\b|₹|/-)",
            option = RegexOption.IGNORE_CASE,
        )

    private val accountOrRefPrefixRegex =
        Regex(
            pattern =
                "(?:a/c|acct|ac|account|card|ending(?:\\s+(?:with|in))?|last\\s+4|xx+|x{2,}|\\*{2,}|" +
                    "pnr|ref(?:erence)?(?:\\s*(?:no\\.?|number|id))?|" +
                    "order(?:\\s*(?:no\\.?|id))?|txn(?:\\s*id)?|txnid|transaction\\s*id|" +
                    "utr|rrn|invoice|inv|ticket|booking|policy|folio|loan|cust(?:omer)?\\s*id|crn|cif|" +
                    "call|helpline|toll[-\\s]?free|dial)\\s*[:#.-]?\\s*$",
            option = RegexOption.IGNORE_CASE,
        )

    private val urlPrefixRegex =
        Regex(
            pattern = "(?:https?://\\S*|\\b[a-z0-9-]+\\.[a-z]{2,}/\\S*)$",
            option = RegexOption.IGNORE_CASE,
        )

    private const val PREFIX_LOOKBEHIND_CHARS = 28
    private const val SUFFIX_LOOKAHEAD_CHARS = 16

    fun isOtpMessage(body: String): Boolean = extractOtpCode(body) != null

    fun extractOtpCode(body: String): String? {
        if (body.isBlank()) return null
        val keywordMatches = otpKeywordRegex.findAll(body).toList()
        if (keywordMatches.isEmpty()) return null

        val validCandidates =
            candidateTokenRegex
                .findAll(body)
                .filter { match -> isValidCandidateToken(match.value) && !isFalsePositiveMatch(body, match) }
                .toList()
        if (validCandidates.isEmpty()) return null

        return validCandidates
            .minByOrNull { candidate ->
                keywordMatches.minOf { keyword ->
                    distanceToKeyword(candidate.range, keyword.range)
                }
            }?.value
    }

    private fun distanceToKeyword(
        candidate: IntRange,
        keyword: IntRange,
    ): Int =
        when {
            candidate.first >= keyword.last -> candidate.first - keyword.last
            keyword.first >= candidate.last -> keyword.first - candidate.last
            else -> 0
        }

    private fun isValidCandidateToken(token: String): Boolean {
        if (maskedAccountTokenRegex.matches(token)) return false
        if (attachedCurrencyTokenRegex.matches(token)) return false
        if (durationOrUnitTokenRegex.matches(token)) return false
        if (dateMonthTokenRegex.matches(token)) return false
        return true
    }

    private fun isFalsePositiveMatch(
        body: String,
        match: MatchResult,
    ): Boolean {
        val start = match.range.first
        val endExclusive = match.range.last + 1
        val prefixStart = (start - PREFIX_LOOKBEHIND_CHARS).coerceAtLeast(0)
        val suffixEnd = (endExclusive + SUFFIX_LOOKAHEAD_CHARS).coerceAtMost(body.length)
        val prefix = body.substring(prefixStart, start)
        val suffix = body.substring(endExclusive, suffixEnd)
        val prevChar = if (start > 0) body[start - 1] else null
        val nextChar = if (endExclusive < body.length) body[endExclusive] else null

        if (isCurrencyAmount(prefix, suffix, nextChar, body, endExclusive)) return true
        if (isDateOrTimeToken(prevChar, nextChar, body, start, endExclusive)) return true
        if (isPhoneOrWebFragment(prevChar, nextChar, prefix)) return true
        if (accountOrRefPrefixRegex.containsMatchIn(prefix)) return true
        return false
    }

    private fun isCurrencyAmount(
        prefix: String,
        suffix: String,
        nextChar: Char?,
        body: String,
        endExclusive: Int,
    ): Boolean {
        if (currencyPrefixRegex.containsMatchIn(prefix)) return true
        if (currencySuffixRegex.containsMatchIn(suffix)) return true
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
        if (prevChar != null && prevChar in charArrayOf('/', '-', ':', '.')) {
            val beforePrev = if (start >= 2) body[start - 2] else null
            if (beforePrev != null && beforePrev.isDigit()) return true
        }
        if (nextChar != null && nextChar in charArrayOf('/', '-', ':', '.')) {
            val afterNext = if (endExclusive + 1 < body.length) body[endExclusive + 1] else null
            if (afterNext != null && afterNext.isDigit()) return true
        }
        return false
    }

    private fun isPhoneOrWebFragment(
        prevChar: Char?,
        nextChar: Char?,
        prefix: String,
    ): Boolean {
        if (prevChar == '+' || prevChar == '@' || nextChar == '@') return true
        if (prefix.trimEnd().endsWith("+91")) return true
        if (prevChar == '-' && nextChar == '-') return true
        if (urlPrefixRegex.containsMatchIn(prefix)) return true
        return false
    }
}
