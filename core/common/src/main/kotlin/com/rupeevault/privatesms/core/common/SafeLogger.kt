package com.rupeevault.privatesms.core.common

/**
 * Privacy-safe structured logger enforcing SPEC.md Section 3 & Section 5.1.7:
 * Never log SMS message content, phone numbers, OTPs, amounts, merchant names, or account digits.
 */
class SafeLogger(
    private val sink: (String) -> Unit = {}
) {
    private val forbiddenKeyPattern = Regex(
        "(body|message|sms|otp|amount|balance|limit|merchant|payee|account|card|pan|phone|sender)",
        RegexOption.IGNORE_CASE
    )
    private val rawDigitsPattern = Regex("\\d{4,}")

    fun info(event: String, attributes: Map<String, String> = emptyMap()) {
        val sanitized = attributes.entries.associate { (key, value) ->
            val safeValue = if (forbiddenKeyPattern.containsMatchIn(key) || rawDigitsPattern.containsMatchIn(value)) {
                "[REDACTED]"
            } else {
                value
            }
            key to safeValue
        }
        sink("event=$event attrs=$sanitized")
    }
}
