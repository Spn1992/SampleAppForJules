package com.mysmsapp.privatesms.intelligence.extractors

import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Extracted one-time password / verification code metadata.
 */
data class ExtractedOtp(
    val code: String,
    val isAlphanumeric: Boolean,
)

/**
 * Architectural boundary for deterministic offline OTP code extraction (`SPEC.md` Section 4.4).
 */
interface OtpExtractorBoundary {
    fun extract(body: String): ExtractedOtp? = null

    fun extractCode(body: String): String? = extract(body)?.code

    fun isOtpMessage(body: String): Boolean = extract(body) != null
}

/**
 * Deterministic 4–8 character numeric and alphanumeric OTP extractor with proximity ranking and
 * strict false-positive guards against:
 * - Currency / transaction amounts (`Rs. 1500`, `INR 4999`, `₹2500`, `$1234.00`, `1,250.00`)
 * - Dates and times (`12/04/2026`, `2026-04-12`, `15-08-26`, `12 Apr 2026`, `10:30 AM`)
 * - 10-digit phone numbers (`9876543210`, `+91-9876543210`, `1800-123-4567`)
 * - Masked or explicit account/card digits (`XX1234`, `A/c XX1234`, `ending 4321`, `card *5678`)
 * - Reference, order, transaction, and PNR IDs (`Ref 894512`, `Txn ID 123456`, `PNR 4521897634`)
 * - URLs, email addresses, durations/units (`10mins`, `24hrs`), and regular words
 *
 * Strictly offline, pre-compiled regexes, zero PII logging.
 */
@Singleton
class DeterministicOtpExtractor
    @Inject
    constructor() : OtpExtractorBoundary {
        override fun extract(body: String): ExtractedOtp? {
            val trimmed = body.trim()
            if (trimmed.length < MIN_BODY_LENGTH) return null
            val keywordMatches = OTP_CONTEXT_REGEX.findAll(trimmed).toList()
            if (keywordMatches.isEmpty()) return null

            val sanitized = sanitizeNonOtpTokens(trimmed)
            val sanitizedKeywords = OTP_CONTEXT_REGEX.findAll(sanitized).toList()
            if (sanitizedKeywords.isEmpty()) return null

            val explicitCandidate = findExplicitAnchorCandidate(sanitized)
            if (explicitCandidate != null) {
                return toExtractedOtp(explicitCandidate)
            }

            val copulaCandidate = findPostKeywordCopulaCandidate(sanitized, sanitizedKeywords)
            if (copulaCandidate != null) {
                return toExtractedOtp(copulaCandidate)
            }

            val numericCandidate =
                findClosestCandidate(
                    sanitized = sanitized,
                    regex = STANDALONE_NUMERIC_OTP_REGEX,
                    keywords = sanitizedKeywords,
                    requireUppercaseForAlpha = false,
                )
            if (numericCandidate != null) {
                return toExtractedOtp(numericCandidate)
            }

            val alphaNumericCandidate =
                findClosestCandidate(
                    sanitized = sanitized,
                    regex = STANDALONE_ALPHANUMERIC_OTP_REGEX,
                    keywords = sanitizedKeywords,
                    requireUppercaseForAlpha = true,
                )
            return alphaNumericCandidate?.let(::toExtractedOtp)
        }

        private fun sanitizeNonOtpTokens(input: String): String =
            input
                .replace(URL_REGEX, " ")
                .replace(EMAIL_REGEX, " ")
                .replace(PHONE_NUMBER_REGEX, " ")
                .replace(PNR_NUMBER_REGEX, " ")
                .replace(REFERENCE_ID_REGEX, " ")
                .replace(CURRENCY_AMOUNT_REGEX, " ")
                .replace(FORMATTED_AMOUNT_REGEX, " ")
                .replace(DATE_TOKEN_REGEX, " ")
                .replace(TEXTUAL_DATE_REGEX, " ")
                .replace(ACCOUNT_OR_CARD_MASK_REGEX, " ")
                .replace(TIME_TOKEN_REGEX, " ")

        private fun findExplicitAnchorCandidate(sanitized: String): String? {
            val afterMatch =
                EXPLICIT_AFTER_KEYWORD_REGEX
                    .findAll(sanitized)
                    .mapNotNull { it.groupValues.getOrNull(1) }
                    .firstOrNull { isValidOtpCandidate(it, requireUppercaseForAlpha = false) }
            if (afterMatch != null) return afterMatch

            return EXPLICIT_BEFORE_KEYWORD_REGEX
                .findAll(sanitized)
                .mapNotNull { it.groupValues.getOrNull(1) }
                .firstOrNull { isValidOtpCandidate(it, requireUppercaseForAlpha = false) }
        }

        private fun findPostKeywordCopulaCandidate(
            sanitized: String,
            keywords: List<MatchResult>,
        ): String? {
            for (keyword in keywords) {
                val windowStart = keyword.range.last + 1
                if (windowStart >= sanitized.length) continue
                val windowEnd = (windowStart + COPULA_WINDOW_CHARS).coerceAtMost(sanitized.length)
                val window = sanitized.substring(windowStart, windowEnd)
                val match =
                    POST_KEYWORD_COPULA_REGEX
                        .findAll(window)
                        .mapNotNull { it.groupValues.getOrNull(1) }
                        .firstOrNull { isValidOtpCandidate(it, requireUppercaseForAlpha = false) }
                if (match != null) return match
            }
            return null
        }

        private fun findClosestCandidate(
            sanitized: String,
            regex: Regex,
            keywords: List<MatchResult>,
            requireUppercaseForAlpha: Boolean,
        ): String? {
            val candidates =
                regex
                    .findAll(sanitized)
                    .filter { match ->
                        val token = match.groupValues.getOrNull(1) ?: return@filter false
                        isValidOtpCandidate(token, requireUppercaseForAlpha = requireUppercaseForAlpha)
                    }.toList()
            if (candidates.isEmpty()) return null

            return candidates
                .minWithOrNull(
                    compareBy<MatchResult> { candidate ->
                        minKeywordDistance(candidate, keywords)
                    }.thenBy { candidate ->
                        // Prefer candidates appearing after the nearest keyword on ties
                        val nearest = keywords.minByOrNull { abs(candidate.range.first - it.range.first) }
                        if (nearest != null && candidate.range.first >= nearest.range.first) 0 else 1
                    },
                )?.groupValues
                ?.getOrNull(1)
        }

        private fun minKeywordDistance(
            candidate: MatchResult,
            keywords: List<MatchResult>,
        ): Int =
            keywords.minOf { keyword ->
                when {
                    candidate.range.first > keyword.range.last -> candidate.range.first - keyword.range.last
                    keyword.range.first > candidate.range.last -> keyword.range.first - candidate.range.last
                    else -> 0
                }
            }

        private fun toExtractedOtp(code: String): ExtractedOtp =
            ExtractedOtp(
                code = code,
                isAlphanumeric = code.any(Char::isLetter),
            )

        private fun isValidOtpCandidate(
            candidate: String,
            requireUppercaseForAlpha: Boolean,
        ): Boolean {
            if (candidate.length !in MIN_OTP_LENGTH..MAX_OTP_LENGTH) return false
            if (!candidate.any(Char::isDigit)) return false
            if (requireUppercaseForAlpha && candidate.any(Char::isLowerCase)) return false
            if (isLikelyYearToken(candidate)) return false
            val lower = candidate.lowercase(Locale.ROOT)
            if (lower in BLOCKED_TOKENS) return false
            if (DURATION_OR_UNIT_TOKEN_REGEX.matches(lower)) return false
            if (MASKED_OR_PREFIXED_NON_OTP_REGEX.matches(lower)) return false
            return true
        }

        private fun isLikelyYearToken(candidate: String): Boolean {
            if (candidate.length != YEAR_TOKEN_LENGTH || !candidate.all(Char::isDigit)) return false
            val year = candidate.toIntOrNull() ?: return false
            return year in MIN_BLOCKED_YEAR..MAX_BLOCKED_YEAR
        }

        companion object {
            private const val MIN_BODY_LENGTH = 8
            private const val MIN_OTP_LENGTH = 4
            private const val MAX_OTP_LENGTH = 8
            private const val COPULA_WINDOW_CHARS = 64
            private const val YEAR_TOKEN_LENGTH = 4
            private const val MIN_BLOCKED_YEAR = 2020
            private const val MAX_BLOCKED_YEAR = 2035

            private val DEFAULT_INSTANCE = DeterministicOtpExtractor()

            fun extractOtp(body: String): ExtractedOtp? = DEFAULT_INSTANCE.extract(body)

            fun extractOtpCode(body: String): String? = DEFAULT_INSTANCE.extractCode(body)

            fun isOtpMessage(body: String): Boolean = DEFAULT_INSTANCE.isOtpMessage(body)

            private val BLOCKED_TOKENS = setOf("code", "pass", "auth", "bank", "card", "time", "date")

            private val OTP_CONTEXT_REGEX =
                Regex(
                    """\b(?:otp|one[\s-]?time[\s-]?password|verification\s+code|security\s+code|login\s+code|sign[\s-]?in\s+code|passcode|auth(?:entication)?\s+code|confirm(?:ation)?\s+code|2fa\s+code|access\s+code|m-?pin|mpin|cvv\s+otp|use\s+code|code\s+is)\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val URL_REGEX =
                Regex(
                    """(?:https?://|www\.)\S+|\b[a-z0-9-]+\.(?:com|in|co\.in|org|net|io|ly|me|gl)/\S+""",
                    RegexOption.IGNORE_CASE,
                )

            private val EMAIL_REGEX =
                Regex("""\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b""", RegexOption.IGNORE_CASE)

            private val PHONE_NUMBER_REGEX =
                Regex(
                    """(?:\+?91[\s-]?)?\b[6-9]\d{9}\b|\b1800[\s-]?\d{3,4}[\s-]?\d{3,4}\b|\+\d{1,3}[\s-]?\d{6,12}\b""",
                )

            private val PNR_NUMBER_REGEX =
                Regex("""\bPNR(?:\s*(?:NO\.?|NUMBER|:|#))?\s*[:\-]?\s*[A-Z0-9]{6,10}\b""", RegexOption.IGNORE_CASE)

            private val REFERENCE_ID_REGEX =
                Regex(
                    """\b(?:ref(?:erence)?|txn|transaction|order|utr|rrn|invoice|inv|ticket|case|booking|docket|awb|upi\s+ref)(?:\s*(?:no\.?|number|id|#|:))?\s*[:#\-]?\s*[A-Z0-9-]{4,20}\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val CURRENCY_AMOUNT_REGEX =
                Regex(
                    """(?:₹|Rs\.?|INR|USD|EUR|GBP|AED|SGD|\$|€|£)\s*\d[\d,]*(?:\.\d{1,2})?|\b\d[\d,]*(?:\.\d{1,2})?\s*(?:INR|Rs\.?|rupees|USD|EUR|GBP)\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val FORMATTED_AMOUNT_REGEX =
                Regex("""\b\d{1,3}(?:,\d{2,3})+(?:\.\d{1,2})?\b|\b\d+\.\d{2}\b""")

            private val DATE_TOKEN_REGEX =
                Regex(
                    """\b(?:\d{1,2}[-/]\d{1,2}[-/]\d{2,4}|\d{4}[-/]\d{1,2}[-/]\d{1,2})\b""",
                )

            private val TEXTUAL_DATE_REGEX =
                Regex(
                    """\b(?:\d{1,2}[\s-](?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*[\s-]\d{2,4}|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\s+\d{1,2},?\s+\d{2,4})\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val TIME_TOKEN_REGEX =
                Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\s*(?:AM|PM)?\b""", RegexOption.IGNORE_CASE)

            private val ACCOUNT_OR_CARD_MASK_REGEX =
                Regex(
                    """\b(?:a/c|acct|account|card(?:\s+ending(?:\s+with|\s+in)?)?|ending(?:\s+with|\s+in)?|last\s+4\s+digits|xx+)\s*(?:no\.?|number|#|:|\*|-)?\s*[xX*]{0,6}\d{3,8}\b|[xX*]{2,}\d{3,6}\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val EXPLICIT_AFTER_KEYWORD_REGEX =
                Regex(
                    """\b(?:otp|one[\s-]?time[\s-]?password|verification\s+code|security\s+code|login\s+code|sign[\s-]?in\s+code|passcode|auth(?:entication)?\s+code|confirm(?:ation)?\s+code|2fa\s+code|access\s+code|code)\b(?:\s+(?:is|for|to|of))?\s*[:#\-]?\s*(?:is\s+)?([A-Z0-9]{4,8})\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val EXPLICIT_BEFORE_KEYWORD_REGEX =
                Regex(
                    """\b([A-Z0-9]{4,8})\s+(?:is\s+(?:your|the)\s+)?(?:[A-Z][a-z]+\s+)?(?:otp|one[\s-]?time[\s-]?password|verification\s+code|security\s+code|login\s+code|sign[\s-]?in\s+code|passcode|auth(?:entication)?\s+code|confirm(?:ation)?\s+code|2fa\s+code)\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val POST_KEYWORD_COPULA_REGEX =
                Regex(
                    """(?:\bis\b|\bare\b|:)\s*([A-Z0-9]{4,8})\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val STANDALONE_NUMERIC_OTP_REGEX = Regex("""\b(\d{4,8})\b""")

            private val STANDALONE_ALPHANUMERIC_OTP_REGEX =
                Regex("""\b((?=[A-Z0-9]{4,8}\b)(?=[A-Z0-9]*\d)(?=[A-Z0-9]*[A-Z])[A-Z0-9]{4,8})\b""")

            private val DURATION_OR_UNIT_TOKEN_REGEX =
                Regex(
                    """^\d+(?:min|mins|minute|minutes|hr|hrs|hour|hours|sec|secs|day|days|wk|wks|am|pm|gb|mb|kb|tb|rs|inr|usd|eur|gbp)$""",
                )

            private val MASKED_OR_PREFIXED_NON_OTP_REGEX =
                Regex("""^(?:x{1,4}\d{3,6}|(?:ref|txn|utr|rrn|ord|inv|upi|imps|neft|pnr|rs|inr|usd|eur|gbp)\d{3,6})$""")
        }
    }
