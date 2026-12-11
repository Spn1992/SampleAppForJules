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

    fun isOtpMessage(body: String): Boolean = extractOtpCode(body) != null

    fun extractOtpCode(body: String): String? {
        if (body.isBlank()) return null
        val keywordMatches = otpKeywordRegex.findAll(body).toList()
        if (keywordMatches.isEmpty()) return null

        val candidates = mutableListOf<ScoredCandidate>()
        for (match in candidateTokenRegex.findAll(body)) {
            val codeGroup = match.groups[1] ?: continue
            val token = codeGroup.value
            val start = codeGroup.range.first
            val endExclusive = codeGroup.range.last + 1

            if (!isValidOtpToken(token)) continue
            if (isExcludedByContext(body, match.range.first, start, endExclusive, token)) continue

            val beforeSlice = body.substring((match.range.first - 24).coerceAtLeast(0), match.range.first)
            val isNumeric = token.all { it.isDigit() }
            val hasStrongLeadIn = strongOtpLeadInRegex.containsMatchIn(beforeSlice)
            val minKeywordDistance = keywordMatches.minOf { kw ->
                when {
                    start >= kw.range.last -> start - kw.range.last
                    kw.range.first >= endExclusive -> kw.range.first - endExclusive
                    else -> 0
                }
            }
            val score = (if (hasStrongLeadIn) 1000 else 0) +
                (if (isNumeric && token.length in 4..6) 100 else if (isNumeric) 50 else 20) -
                minKeywordDistance

            candidates += ScoredCandidate(code = token, score = score, index = start)
        }

        return candidates
            .maxWithOrNull(compareBy<ScoredCandidate> { it.score }.thenByDescending { -it.index })
            ?.code
    }

    private fun isValidOtpToken(token: String): Boolean {
        if (token.length !in 4..8) return false
        val digitCount = token.count { it.isDigit() }
        if (digitCount == 0) return false
        // Reject tokens that are mostly lowercase English words with a trailing digit (e.g. "pass1")
        // unless they are purely numeric or have uppercase/mixed alphanumeric OTP structure.
        if (digitCount < token.length) {
            val letterCount = token.count { it.isLetter() }
            if (letterCount == 0) return false
            // Require at least 2 digits for alphanumeric OTPs to avoid words like "2FA" (too short anyway) or "3rd"
            if (digitCount < 2) return false
            // Reject common duration/amount-like suffixes such as "10mins", "24hrs", "100rs", "2026yr"
            val lower = token.lowercase()
            if (lower.endsWith("mins") || lower.endsWith("min") || lower.endsWith("hrs") ||
                lower.endsWith("hr") || lower.endsWith("sec") || lower.endsWith("secs") ||
                lower.endsWith("days") || lower.endsWith("rs") || lower.endsWith("inr") ||
                lower.endsWith("am") || lower.endsWith("pm")
            ) {
                return false
            }
        }
        return true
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

        if (currencyPrefixRegex.containsMatchIn(beforeWindow)) return true
        if (currencySuffixRegex.containsMatchIn(afterWindow)) return true
        if (nonOtpPrefixRegex.containsMatchIn(beforeWindow)) return true
        if (phoneContextBeforeRegex.containsMatchIn(beforeWindow)) return true
        if (phoneContextAfterRegex.containsMatchIn(afterWindow)) return true
        if (dateTimeBeforeRegex.containsMatchIn(beforeWindow)) return true
        if (dateTimeAfterRegex.containsMatchIn(afterWindow)) return true

        // Reject standalone 4-digit calendar years (1900..2099) when preceded by date-related words
        if (token.length == 4 && token.all { it.isDigit() }) {
            val numericYear = token.toIntOrNull()
            if (numericYear != null && numericYear in 1900..2099) {
                val lowerBefore = beforeWindow.lowercase()
                if (lowerBefore.contains("valid") || lowerBefore.contains("expir") ||
                    lowerBefore.contains("date") || lowerBefore.contains(" on ") ||
                    lowerBefore.contains("till") || lowerBefore.contains("until")
                ) {
                    return true
                }
            }
        }

        // Reject masked account/card tokens directly adjacent to X or * (e.g. "XX4321" or "**4321")
        if (codeStart > 0) {
            val prevChar = body[codeStart - 1]
            if (prevChar == '*' || prevChar == 'X' || prevChar == 'x') {
                // Only reject if not a single-letter OTP prefix like "G-482916"
                if (fullMatchStart == codeStart) return true
            }
        }

        return false
    }

    private data class ScoredCandidate(
        val code: String,
        val score: Int,
        val index: Int,
    )
}
