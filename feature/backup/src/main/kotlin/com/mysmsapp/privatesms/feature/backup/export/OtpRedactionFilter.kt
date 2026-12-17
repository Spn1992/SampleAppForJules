package com.mysmsapp.privatesms.feature.backup.export

/**
 * Shared OTP redaction filter applied before writing any plaintext export bytes
 * (TXT, CSV, JSON, or PDF). Replaces every detected OTP / verification code with `••••••`.
 */
object OtpRedactionFilter {
    const val REDACTED_OTP_MASK: String = "\u2022\u2022\u2022\u2022\u2022\u2022"

    // Prefixed OTP tokens such as G-482910, FB-192834, WA-901234
    private val prefixedOtpRegex = Regex("""\b[A-Za-z]{1,3}-\d{4,8}\b""")

    // Keyword-anchored numeric or alphanumeric OTPs (e.g. "OTP is 482910", "verification code: AB12CD")
    private val keywordBeforeOtpRegex =
        Regex(
            """(?i)\b(otp|one[- ]?time[- ]?(?:password|passcode|pin|code)|verification[- ]?code|security[- ]?code|login[- ]?code|auth(?:entication)?[- ]?code|passcode|mpin|pin|cvv|code)\b(\s*(?:is|:|-|=|#|number)?\s*)([A-Z0-9]{4,8})\b""",
        )

    // Code-before-keyword (e.g. "482910 is your OTP", "918273 is the verification code")
    private val otpBeforeKeywordRegex =
        Regex(
            """(?i)\b(\d{4,8})\b(\s+(?:is\s+(?:your|the)\s+)?(?:otp|one[- ]?time[- ]?(?:password|passcode|pin|code)|verification[- ]?code|security[- ]?code|login[- ]?code|passcode|mpin)\b)""",
        )

    // Standalone 4-8 digit numbers inside messages that mention OTP/verification intent
    private val otpIntentRegex =
        Regex(
            """(?i)\b(otp|one[- ]?time|verification|verify|passcode|mpin|2fa|two[- ]?factor|authenticate|login\s+code|do\s+not\s+share)\b""",
        )
    private val standaloneDigitOtpRegex = Regex("""(?<!\d)\d{4,8}(?!\d)""")

    fun redactOtps(text: String): String {
        if (text.isEmpty()) return text
        var result = prefixedOtpRegex.replace(text, REDACTED_OTP_MASK)
        result =
            keywordBeforeOtpRegex.replace(result) { match ->
                val keyword = match.groupValues[1]
                val separator = match.groupValues[2]
                val candidate = match.groupValues[3]
                if (candidate.any { it.isDigit() }) {
                    "$keyword$separator$REDACTED_OTP_MASK"
                } else {
                    match.value
                }
            }
        result =
            otpBeforeKeywordRegex.replace(result) { match ->
                val suffix = match.groupValues[2]
                "$REDACTED_OTP_MASK$suffix"
            }
        if (otpIntentRegex.containsMatchIn(result)) {
            result = standaloneDigitOtpRegex.replace(result, REDACTED_OTP_MASK)
        }
        return result
    }
}
