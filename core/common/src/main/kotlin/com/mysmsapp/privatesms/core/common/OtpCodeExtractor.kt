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
                    "(?:2fa|mfa)\\s+code|is\\s+your\\s+code|your\\s+code)\\b",
            option = RegexOption.IGNORE_CASE,
        )

    // Matches standalone hyphenated 3+3/4+4 numeric tokens OR 4-to-8 character numeric/mixed-alphanumeric tokens.
    private val candidateTokenRegex =
        Regex(
            "(?<![A-Za-z0-9])(?:\\d{3}-\\d{3}|\\d{4}-\\d{4}|\\d{4,8}|" +
                "(?=[A-Za-z0-9]*\\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{4,8})(?![A-Za-z0-9])",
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

    private val mixedCaseWordTokenRegex = Regex("^(?=.*[A-Z])(?=.*[a-z]{2,})[A-Za-z0-9]+$")

    private val monthNamePrefixRegex =
        Regex(
            pattern =
                "(?<![A-Za-z0-9])(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|" +
                    "jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|" +
                    "nov(?:ember)?|dec(?:ember)?)" +
                    "(?:[\\s,/-]+\\d{1,2}(?:st|nd|rd|th)?)?[\\s,/-]+$",
            option = RegexOption.IGNORE_CASE,
        )

    private val monthNameSuffixRegex =
        Regex(
            pattern =
                "^[\\s/-]+(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|" +
                    "jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|" +
                    "nov(?:ember)?|dec(?:ember)?)(?![A-Za-z0-9])",
            option = RegexOption.IGNORE_CASE,
        )

    private val accountOrRefPrefixRegex =
        Regex(
            pattern =
                "(?<![A-Za-z0-9])(?:a/c|acct|ac|account|card|ending(?:\\s+(?:with|in))?|" +
                    "last\\s+4(?:\\s+digits)?|x{2,}|\\*{2,}|" +
                    "pnr|ref(?:erence)?(?:\\s*(?:no\\.?|number|id))?|" +
                    "order(?:\\s*(?:no\\.?|id))?|txn(?:\\s*id)?|txnid|transaction\\s*id|" +
                    "utr|rrn|invoice|inv|ticket|booking|policy|folio|loan|cust(?:omer)?\\s*id|crn|cif|" +
                    "awb(?:\\s*(?:no\\.?|number|id))?|umn(?:\\s*(?:no\\.?|number|id))?|" +
                    "block(?:card)?(?:\\s*(?:card|code))?|(?<!time\\s)pin(?:\\s*code)?|" +
                    "to|short\\s*code|" +
                    "call|helpline|toll[-\\s]?free|dial)\\s*[:#.*-]?\\s*$",
            option = RegexOption.IGNORE_CASE,
        )

    private val urlOrDomainTokenRegex =
        Regex(
            pattern =
                "^(?:https?://\\S+|www\\.[a-z0-9-]+(?:\\.[a-z0-9-]+)+(?:/\\S*)?|" +
                    "[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,}(?::\\d{1,5})?/\\S*|" +
                    "[a-z0-9-]+(?:\\.[a-z0-9-]+){2,}(?::\\d{1,5})?|" +
                    "[a-z0-9-]+\\.(?:com|in|org|net|io|co|gov|edu|app|dev|me|ly|gl|xyz|info|biz)(?::\\d{1,5})?)$",
            option = RegexOption.IGNORE_CASE,
        )

    private const val PREFIX_LOOKBEHIND_CHARS = 28
    private const val SUFFIX_LOOKAHEAD_CHARS = 16
    private const val MAX_KEYWORD_DISTANCE_CHARS = 80
    private const val YEAR_TOKEN_LENGTH = 4
    private const val HYPHENATED_YEAR_RANGE_LENGTH = YEAR_TOKEN_LENGTH * 2 + 1
    private const val MIN_PLAUSIBLE_YEAR = 1900
    private const val MAX_PLAUSIBLE_YEAR = 2099
    private val DATE_TIME_SEPARATORS = charArrayOf('/', '-', ':', '.')
    private val TOKEN_TRIM_CHARS = charArrayOf('(', ')', '[', ']', '{', '}', '<', '>', '"', '\'', ',', ';', '.')

    private data class CandidateContext(
        val body: String,
        val token: String,
        val start: Int,
        val endExclusive: Int,
        val prefix: String,
        val suffix: String,
    )

    fun isOtpMessage(body: String): Boolean = extractOtpCode(body) != null

    fun extractOtpCode(body: String): String? {
        if (body.isBlank()) return null
        val effectiveBody = SmsInlineQuoteParser.stripInlineQuotePrefix(body)
        if (effectiveBody.isBlank()) return null
        val keywordMatches = otpKeywordRegex.findAll(effectiveBody).toList()
        if (keywordMatches.isEmpty()) return null

        val validCandidates =
            candidateTokenRegex
                .findAll(effectiveBody)
                .filter { match -> isValidCandidateToken(match.value) && !isFalsePositiveMatch(effectiveBody, match) }
                .map { match ->
                    val nearestKeyword =
                        keywordMatches.minBy { keyword ->
                            distanceToKeyword(match.range, keyword.range)
                        }
                    Triple(match, nearestKeyword, distanceToKeyword(match.range, nearestKeyword.range))
                }.filter { (_, _, distance) -> distance <= MAX_KEYWORD_DISTANCE_CHARS }
                .toList()
        if (validCandidates.isEmpty()) return null

        return validCandidates
            .minWithOrNull(
                compareBy<Triple<MatchResult, MatchResult, Int>> { (candidate, _, _) ->
                    if (candidate.value.none(Char::isLowerCase)) 0 else 1
                }.thenBy { (_, _, distance) ->
                    distance
                }.thenBy { (candidate, nearest, _) ->
                    if (candidate.range.first >= nearest.range.first) 0 else 1
                },
            )?.first
            ?.value
            ?.replace("-", "")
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
        if (mixedCaseWordTokenRegex.matches(token)) return false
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
        val ctx =
            CandidateContext(
                body = body,
                token = match.value,
                start = start,
                endExclusive = endExclusive,
                prefix = body.substring(prefixStart, start),
                suffix = body.substring(endExclusive, suffixEnd),
            )

        if (isCurrencyAmount(ctx)) return true
        if (isDateOrTimeToken(ctx)) return true
        if (isPhoneOrWebFragment(ctx)) return true
        if (accountOrRefPrefixRegex.containsMatchIn(ctx.prefix)) return true
        return false
    }

    private fun isCurrencyAmount(ctx: CandidateContext): Boolean {
        if (currencyPrefixRegex.containsMatchIn(ctx.prefix)) return true
        if (currencySuffixRegex.containsMatchIn(ctx.suffix)) return true
        val prevChar = ctx.body.getOrNull(ctx.start - 1)
        val nextChar = ctx.body.getOrNull(ctx.endExclusive)
        // Reject comma-grouped or decimal amounts such as 1,250, 12,3456, or 1250.00
        val hasGroupedOrDecimalSuffix =
            (nextChar == ',' || nextChar == '.') &&
                ctx.body.getOrNull(ctx.endExclusive + 1)?.isDigit() == true
        val hasGroupedOrDecimalPrefix =
            (prevChar == ',' || prevChar == '.') &&
                ctx.body.getOrNull(ctx.start - 2)?.isDigit() == true
        return hasGroupedOrDecimalSuffix || hasGroupedOrDecimalPrefix
    }

    private fun isDateOrTimeToken(ctx: CandidateContext): Boolean {
        val hasNumericDatePrefix =
            ctx.start >= 2 &&
                ctx.body[ctx.start - 1] in DATE_TIME_SEPARATORS &&
                ctx.body[ctx.start - 2].isDigit()
        val hasNumericDateSuffix =
            ctx.endExclusive + 1 < ctx.body.length &&
                ctx.body[ctx.endExclusive] in DATE_TIME_SEPARATORS &&
                ctx.body[ctx.endExclusive + 1].isDigit()
        if (hasNumericDatePrefix || hasNumericDateSuffix) return true
        if (isHyphenatedYearRange(ctx.token)) return true

        val year =
            if (ctx.token.length == YEAR_TOKEN_LENGTH && ctx.token.all(Char::isDigit)) {
                ctx.token.toIntOrNull()
            } else {
                null
            }
        return year != null &&
            year in MIN_PLAUSIBLE_YEAR..MAX_PLAUSIBLE_YEAR &&
            (monthNamePrefixRegex.containsMatchIn(ctx.prefix) || monthNameSuffixRegex.containsMatchIn(ctx.suffix))
    }

    private fun isHyphenatedYearRange(token: String): Boolean {
        if (token.length != HYPHENATED_YEAR_RANGE_LENGTH || token[YEAR_TOKEN_LENGTH] != '-') return false
        val startYear = token.substring(0, YEAR_TOKEN_LENGTH).toIntOrNull() ?: return false
        val endYear = token.substring(YEAR_TOKEN_LENGTH + 1).toIntOrNull() ?: return false
        return startYear in MIN_PLAUSIBLE_YEAR..MAX_PLAUSIBLE_YEAR &&
            endYear in MIN_PLAUSIBLE_YEAR..MAX_PLAUSIBLE_YEAR
    }

    private fun isPhoneOrWebFragment(ctx: CandidateContext): Boolean {
        val prevChar = ctx.body.getOrNull(ctx.start - 1)
        val nextChar = ctx.body.getOrNull(ctx.endExclusive)
        if (prevChar == '+' || prevChar == '@' || nextChar == '@') return true
        if (ctx.prefix.trimEnd().endsWith("+91")) return true
        if (prevChar == '-' && nextChar == '-') return true
        val surroundingToken = extractSurroundingToken(ctx.body, ctx.start, ctx.endExclusive)
        return surroundingToken.isNotEmpty() &&
            (
                surroundingToken.contains("http://", ignoreCase = true) ||
                    surroundingToken.contains("https://", ignoreCase = true) ||
                    urlOrDomainTokenRegex.matches(surroundingToken)
            )
    }

    private fun extractSurroundingToken(
        body: String,
        start: Int,
        endExclusive: Int,
    ): String {
        var tokenStart = start
        while (tokenStart > 0 && !body[tokenStart - 1].isWhitespace()) {
            tokenStart--
        }
        var tokenEnd = endExclusive
        while (tokenEnd < body.length && !body[tokenEnd].isWhitespace()) {
            tokenEnd++
        }
        return body.substring(tokenStart, tokenEnd).trim(*TOKEN_TRIM_CHARS)
    }
}
