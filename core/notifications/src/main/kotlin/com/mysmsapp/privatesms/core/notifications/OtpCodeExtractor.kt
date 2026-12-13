package com.mysmsapp.privatesms.core.notifications

/**
 * On-device OTP extractor implementing `SPEC.md` Section 4.4:
 * extracts 4-to-8 character numeric or alphanumeric verification codes while rejecting
 * currency amounts, dates/years, phone/helpline numbers, account/card masks, and PNR/reference IDs.
 */
object OtpCodeExtractor {

    private val otpKeywordRegex = Regex(
        pattern = "\\b(otp|one[-\\s]?time\\s+(?:password|passcode|pin|code)|verification\\s+code|" +
            "verify(?:ing)?\\s+(?:your\\s+)?(?:account|login|code|identity)?|" +
            "login\\s+code|passcode|security\\s+code|auth(?:entication)?\\s+code|" +
            "is\\s+your\\s+(?:verification\\s+|security\\s+|login\\s+)?code|" +
            "do\\s+not\\s+share|2fa)\\b",
        option = RegexOption.IGNORE_CASE,
    )

    // Matches 4-8 char numeric or uppercase/mixed alphanumeric tokens (must contain at least 1 digit).
    // Supports optional single-letter prefix like "G-482916" by capturing the code body.
    private val candidateTokenRegex = Regex(
        pattern = "(?<![A-Za-z0-9])(?:[A-Za-z]-)?([A-Za-z0-9]{4,8})(?![A-Za-z0-9])",
    )

    // Currency prefixes directly before a candidate (e.g., "Rs. 4500", "INR 12000", "₹999", "$1200")
    private val currencyPrefixRegex = Regex(
        pattern = "(?:rs\\.?|inr|usd|eur|gbp|₹|\\$|€|£|amount|amt)\\s*:?\\s*$",
        option = RegexOption.IGNORE_CASE,
    )

    // Currency suffixes directly after a candidate (e.g., "4500 INR", "5000/-", "1200.50")
    private val currencySuffixRegex = Regex(
        pattern = "^(?:\\.\\d{1,2}|/-|\\s*(?:rs\\.?|inr|usd|eur|gbp|₹)\\b)",
        option = RegexOption.IGNORE_CASE,
    )

    // Account, card, helpline, PNR, order, train, or reference prefixes directly before a candidate
    private val nonOtpPrefixRegex = Regex(
        pattern = "(?:a/c|acct|account|card|ending(?:\\s+(?:in|with))?|xx+|\\*\\*+|" +
            "call|dial|helpline|toll[-\\s]?free|contact|mob(?:ile)?|phone|" +
            "pnr|order(?:\\s*(?:id|no|#))?|ref(?:erence)?(?:\\s*(?:id|no))?|" +
            "txn(?:\\s*(?:id|no))?|utr|rrn|train(?:\\s*no)?|flight(?:\\s*no)?|" +
            "invoice(?:\\s*no)?|ticket(?:\\s*no)?)\\s*[:#-]?\\s*$",
        option = RegexOption.IGNORE_CASE,
    )

    // Phone number separators (e.g., "+91-9876543210", "1800-123-4567")
    private val phoneContextBeforeRegex = Regex("(?:\\+\\d{1,3}[-\\s]?|\\b1800[-\\s]?|\\b\\d{3,4}-)$")
    private val phoneContextAfterRegex = Regex("^(?:-\\d{3,4}\\b)")

    // Date / time separators around a candidate (e.g., "12/11/2026", "2026-12-11", "10:30")
    private val dateTimeBeforeRegex = Regex(
        pattern = "(?:\\d{1,2}[/-]|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\s+\\d{1,2},?\\s+|\\d{1,2}:)$",
        option = RegexOption.IGNORE_CASE,
    )
    private val dateTimeAfterRegex = Regex("^(?:[/-]\\d{1,4}\\b|:\\d{2}\\b)")

    // Explicit OTP introduction directly before a candidate boosts ranking
    private val strongOtpLeadInRegex = Regex(
        pattern = "(?:otp|code|passcode|pin|password)\\s*(?:is|:|-)?\\s*$",
        option = RegexOption.IGNORE_CASE,
    )

    private val excludedTokenSuffixes = setOf(
        "mins", "min", "hrs", "hr", "sec", "secs", "days", "rs", "inr", "am", "pm",
    )

    private val dateContextKeywords = setOf(
        "valid", "expir", "date", " on ", "till", "until",
    )

    fun isOtpMessage(body: String): Boolean = extractOtpCode(body) != null

    fun extractOtpCode(body: String): String? {
        if (body.isBlank()) return null
        val keywordMatches = otpKeywordRegex.findAll(body).toList()
        if (keywordMatches.isEmpty()) return null

        val candidates = candidateTokenRegex.findAll(body).mapNotNull { match ->
            scoreMatchIfValid(body, match, keywordMatches)
        }.toList()

        return candidates
            .maxWithOrNull(compareBy<ScoredCandidate> { it.score }.thenByDescending { -it.index })
            ?.code
    }

    private fun scoreMatchIfValid(
        body: String,
        match: MatchResult,
        keywordMatches: List<MatchResult>,
    ): ScoredCandidate? {
        val codeGroup = match.groups[1] ?: return null
        val token = codeGroup.value
        val start = codeGroup.range.first
        val endExclusive = codeGroup.range.last + 1

        if (!isValidOtpToken(token)) return null
        if (isExcludedByContext(body, match.range.first, start, endExclusive, token)) return null

        val beforeSlice = body.substring((match.range.first - 24).coerceAtLeast(0), match.range.first)
        val isNumeric = token.all { it.isDigit() }
        val hasStrongLeadIn = strongOtpLeadInRegex.containsMatchIn(beforeSlice)
        val minKeywordDistance = keywordMatches.minOf { kw ->
            distanceToRange(start, endExclusive, kw.range)
        }
        val lengthBonus = when {
            isNumeric && token.length in 4..6 -> 100
            isNumeric -> 50
            else -> 20
        }
        val score = (if (hasStrongLeadIn) 1000 else 0) + lengthBonus - minKeywordDistance
        return ScoredCandidate(code = token, score = score, index = start)
    }

    private fun distanceToRange(start: Int, endExclusive: Int, range: IntRange): Int = when {
        start >= range.last -> start - range.last
        range.first >= endExclusive -> range.first - endExclusive
        else -> 0
    }

    private fun isValidOtpToken(token: String): Boolean {
        if (token.length !in 4..8) return false
        val digitCount = token.count { it.isDigit() }
        if (digitCount == 0) return false
        if (digitCount == token.length) return true
        return isValidAlphanumericOtpToken(token, digitCount)
    }

    private fun isValidAlphanumericOtpToken(token: String, digitCount: Int): Boolean {
        // Require letters and at least 2 digits for alphanumeric OTPs to avoid words like "pass1" or "3rd"
        if (digitCount < 2 || token.none { it.isLetter() }) return false
        val lower = token.lowercase()
        return excludedTokenSuffixes.none { lower.endsWith(it) }
    }

    private fun isExcludedByContext(
        body: String,
        fullMatchStart: Int,
        codeStart: Int,
        codeEndExclusive: Int,
        token: String,
    ): Boolean {
        val beforeWindow = body.substring((fullMatchStart - 32).coerceAtLeast(0), fullMatchStart)
        val afterWindow = body.substring(codeEndExclusive, (codeEndExclusive + 16).coerceAtMost(body.length))

        return matchesExcludedContextRegex(beforeWindow, afterWindow) ||
            isCalendarYearInDateContext(token, beforeWindow) ||
            isMaskedAccountAdjacent(body, fullMatchStart, codeStart)
    }

    private fun matchesExcludedContextRegex(beforeWindow: String, afterWindow: String): Boolean {
        val beforeExcluded = currencyPrefixRegex.containsMatchIn(beforeWindow) ||
            nonOtpPrefixRegex.containsMatchIn(beforeWindow) ||
            phoneContextBeforeRegex.containsMatchIn(beforeWindow) ||
            dateTimeBeforeRegex.containsMatchIn(beforeWindow)
        if (beforeExcluded) return true
        return currencySuffixRegex.containsMatchIn(afterWindow) ||
            phoneContextAfterRegex.containsMatchIn(afterWindow) ||
            dateTimeAfterRegex.containsMatchIn(afterWindow)
    }

    private fun isCalendarYearInDateContext(token: String, beforeWindow: String): Boolean {
        if (token.length != 4 || !token.all { it.isDigit() }) return false
        val numericYear = token.toIntOrNull() ?: return false
        if (numericYear !in 1900..2099) return false
        val lowerBefore = beforeWindow.lowercase()
        return dateContextKeywords.any { lowerBefore.contains(it) }
    }

    private fun isMaskedAccountAdjacent(
        body: String,
        fullMatchStart: Int,
        codeStart: Int,
    ): Boolean {
        if (codeStart <= 0 || fullMatchStart != codeStart) return false
        val prevChar = body[codeStart - 1]
        return prevChar == '*' || prevChar == 'X' || prevChar == 'x'
    }

    private data class ScoredCandidate(
        val code: String,
        val score: Int,
        val index: Int,
    )
}
