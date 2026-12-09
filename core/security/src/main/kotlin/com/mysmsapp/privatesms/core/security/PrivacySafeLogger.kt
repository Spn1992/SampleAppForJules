package com.mysmsapp.privatesms.core.security

import java.util.concurrent.CopyOnWriteArrayList

data class SafeLogEntry(
    val level: LogLevel,
    val event: String,
    val attributes: Map<String, String>,
) {
    enum class LogLevel { INFO, WARN, ERROR }
}

interface PrivacySafeLogger {
    fun info(event: String, attributes: Map<String, String> = emptyMap())
    fun warn(event: String, attributes: Map<String, String> = emptyMap())
    fun error(event: String, attributes: Map<String, String> = emptyMap())
}

/**
 * Privacy-first structured logger.
 * Guardrail: Never logs message bodies, phone numbers, OTP codes, financial balances,
 * passphrases, or recovery keys. Any attribute key or value matching sensitive patterns is redacted.
 */
class RedactingPrivacySafeLogger : PrivacySafeLogger {
    private val entries = CopyOnWriteArrayList<SafeLogEntry>()

    private val forbiddenKeyFragments = listOf(
        "body",
        "message",
        "sms",
        "text",
        "phone",
        "address",
        "sender",
        "recipient",
        "otp",
        "code",
        "balance",
        "amount",
        "passphrase",
        "password",
        "secret",
        "recovery",
        "token",
    )

    private val phoneOrOtpRegex = Regex("""(\+?\d[\d\s\-]{3,}\d)|(\b\d{4,8}\b)""")
    private val currencyAmountRegex = Regex("""(?i)(₹|\$|rs\.?|inr|usd)\s*[\d,]+(\.\d+)?""")
    private val recoveryKeyRegex = Regex("""\b[A-Z0-9]{4}(-[A-Z0-9]{4}){3,}\b""")

    fun recordedEntries(): List<SafeLogEntry> = entries.toList()

    override fun info(event: String, attributes: Map<String, String>) {
        record(SafeLogEntry.LogLevel.INFO, event, attributes)
    }

    override fun warn(event: String, attributes: Map<String, String>) {
        record(SafeLogEntry.LogLevel.WARN, event, attributes)
    }

    override fun error(event: String, attributes: Map<String, String>) {
        record(SafeLogEntry.LogLevel.ERROR, event, attributes)
    }

    private fun record(
        level: SafeLogEntry.LogLevel,
        event: String,
        attributes: Map<String, String>,
    ) {
        val safeEvent = scrubValue("event", event)
        val safeAttributes = attributes.mapValues { (key, value) ->
            val lowerKey = key.lowercase()
            if (forbiddenKeyFragments.any { lowerKey.contains(it) }) {
                "[REDACTED]"
            } else {
                scrubValue(key, value)
            }
        }
        entries.add(SafeLogEntry(level = level, event = safeEvent, attributes = safeAttributes))
    }

    private fun scrubValue(key: String, raw: String): String {
        val allowNumericKey = key in ALLOWED_NUMERIC_KEYS
        if (allowNumericKey && raw.all { it.isDigit() }) {
            return raw
        }
        return raw
            .replace(recoveryKeyRegex, "[REDACTED_KEY]")
            .replace(currencyAmountRegex, "[REDACTED_AMOUNT]")
            .replace(phoneOrOtpRegex, "[REDACTED_NUM]")
    }

    companion object {
        private val ALLOWED_NUMERIC_KEYS = setOf(
            "archiveCount",
            "rotatedCount",
            "sizeBytes",
            "daysRemaining",
            "statusCode",
            "schemaVersion",
            "insertedCount",
            "duplicatesSkipped",
        )
    }
}
