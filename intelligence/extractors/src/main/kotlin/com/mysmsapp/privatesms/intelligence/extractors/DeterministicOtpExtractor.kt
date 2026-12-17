package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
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

    fun extractCode(body: String): String? = extract(body)?.code

    fun isOtpMessage(body: String): Boolean = extract(body) != null
}

/**
 * Deterministic 4–8 character numeric and alphanumeric OTP extractor delegating to the shared
 * [OtpCodeExtractor] so intelligence, inbox UI, and notification surfaces stay in exact parity.
 *
 * Strictly offline, pre-compiled regexes, zero PII logging.
 */
@Singleton
class DeterministicOtpExtractor
    @Inject
    constructor() : OtpExtractorBoundary {
        override fun extract(body: String): ExtractedOtp? {
            val code = OtpCodeExtractor.extractOtpCode(body) ?: return null
            return ExtractedOtp(
                code = code,
                isAlphanumeric = code.any(Char::isLetter),
            )
        }

        companion object {
            private val DEFAULT_INSTANCE = DeterministicOtpExtractor()

            fun extractOtp(body: String): ExtractedOtp? = DEFAULT_INSTANCE.extract(body)

            fun extractOtpCode(body: String): String? = DEFAULT_INSTANCE.extractCode(body)

            fun isOtpMessage(body: String): Boolean = DEFAULT_INSTANCE.isOtpMessage(body)
        }
    }
