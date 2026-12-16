package com.mysmsapp.privatesms.intelligence.extractors

import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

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
}

/**
 * Deterministic 4–8 character OTP extractor with strict false-positive guards against:
 * - Currency / INR amounts (`Rs. 1250`, `INR 4500.00`, `₹5000`)
 * - Dates (`12/04/2026`, `2026-04-12`, `15-08-26`)
 * - 10-digit phone numbers (`9876543210`, `+91-9876543210`)
 * - Masked or explicit account/card digits (`XX1234`, `A/c 123456`, `Card ending 4321`)
 * - 10-digit train/flight PNRs (`PNR 4521897634`)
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
            if (!OTP_CONTEXT_REGEX.containsMatchIn(trimmed)) return null

            // Strip known non-OTP structured tokens so they cannot be mistaken for verification codes
            val sanitized =
                trimmed
                    .replace(PHONE_NUMBER_REGEX, " ")
                    .replace(PNR_NUMBER_REGEX, " ")
                    .replace(CURRENCY_AMOUNT_REGEX, " ")
                    .replace(DATE_TOKEN_REGEX, " ")
                    .replace(ACCOUNT_OR_CARD_MASK_REGEX, " ")
                    .replace(TIME_TOKEN_REGEX, " ")

            // Prefer explicit OTP anchor patterns first ("OTP is 482910", "482910 is your OTP")
            val explicitMatch =
                EXPLICIT_AFTER_KEYWORD_REGEX.find(sanitized)?.groupValues?.getOrNull(1)
                    ?: EXPLICIT_BEFORE_KEYWORD_REGEX.find(sanitized)?.groupValues?.getOrNull(1)

            if (explicitMatch != null && isValidOtpCandidate(explicitMatch)) {
                return ExtractedOtp(
                    code = explicitMatch,
                    isAlphanumeric = explicitMatch.any(Char::isLetter),
                )
            }

            // Fallback: standalone 4–8 digit numeric token in an OTP-context message
            val fallbackNumeric =
                STANDALONE_NUMERIC_OTP_REGEX
                    .findAll(sanitized)
                    .map { it.groupValues[1] }
                    .firstOrNull { isValidOtpCandidate(it) }
                    ?: return null

            return ExtractedOtp(
                code = fallbackNumeric,
                isAlphanumeric = false,
            )
        }

        private fun isValidOtpCandidate(candidate: String): Boolean {
            if (candidate.length !in MIN_OTP_LENGTH..MAX_OTP_LENGTH) return false
            if (!candidate.any(Char::isDigit)) return false
            // Reject obvious years like 2024, 2025, 2026 when standalone 4-digit
            if (candidate.length == 4 && candidate.startsWith("20") && candidate.all(Char::isDigit)) {
                val year = candidate.toIntOrNull()
                if (year != null && year in 2020..2035) return false
            }
            val lower = candidate.lowercase(Locale.ROOT)
            if (lower in BLOCKED_TOKENS) return false
            return true
        }

        companion object {
            private const val MIN_BODY_LENGTH = 8
            private const val MIN_OTP_LENGTH = 4
            private const val MAX_OTP_LENGTH = 8

            private val BLOCKED_TOKENS = setOf("code", "pass", "auth", "bank", "card", "time", "date")

            private val OTP_CONTEXT_REGEX =
                Regex(
                    """\b(?:otp|one[\s-]?time[\s-]?password|verification\s+code|security\s+code|login\s+code|passcode|auth(?:entication)?\s+code|m-?pin|mpin|cvv\s+otp|use\s+code|code\s+is)\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val PHONE_NUMBER_REGEX =
                Regex("""(?:\+?91[\s-]?)?\b[6-9]\d{9}\b|\b1800[\s-]?\d{3,4}[\s-]?\d{3,4}\b""")

            private val PNR_NUMBER_REGEX =
                Regex("""\bPNR(?:\s*(?:NO\.?|NUMBER|:|#))?\s*[:\-]?\s*[A-Z0-9]{6,10}\b""", RegexOption.IGNORE_CASE)

            private val CURRENCY_AMOUNT_REGEX =
                Regex(
                    """(?:₹|Rs\.?|INR|USD|\$)\s*\d[\d,]*(?:\.\d{1,2})?|\b\d[\d,]*(?:\.\d{1,2})?\s*(?:INR|Rs\.?|rupees)\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val DATE_TOKEN_REGEX =
                Regex(
                    """\b(?:\d{1,2}[-/]\d{1,2}[-/]\d{2,4}|\d{4}[-/]\d{1,2}[-/]\d{1,2})\b""",
                )

            private val TIME_TOKEN_REGEX =
                Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\s*(?:AM|PM)?\b""", RegexOption.IGNORE_CASE)

            private val ACCOUNT_OR_CARD_MASK_REGEX =
                Regex(
                    """\b(?:a/c|acct|account|card|ending(?:\s+with|\s+in)?|xx+)\s*(?:no\.?|number|#|:|\*|-)?\s*[xX*]{0,6}\d{3,8}\b|[xX*]{2,}\d{3,6}\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val EXPLICIT_AFTER_KEYWORD_REGEX =
                Regex(
                    """\b(?:otp|one[\s-]?time[\s-]?password|verification\s+code|security\s+code|login\s+code|passcode|code)\b(?:\s+(?:is|for|to|of))?\s*[:#\-]?\s*(?:is\s+)?([A-Z0-9]{4,8})\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val EXPLICIT_BEFORE_KEYWORD_REGEX =
                Regex(
                    """\b([A-Z0-9]{4,8})\s+(?:is\s+(?:your|the)\s+)?(?:otp|one[\s-]?time[\s-]?password|verification\s+code|security\s+code|login\s+code|passcode)\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val STANDALONE_NUMERIC_OTP_REGEX = Regex("""\b(\d{4,8})\b""")
        }
    }
