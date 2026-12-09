package com.mysmsapp.privatesms.core.logging

import android.util.Log
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Scrubs OTPs, phone numbers, currency amounts, emails, and account digits before any diagnostic output.
 * Per SPEC.md Sections 3, 4.4, and 5.1: message bodies, OTPs, phone numbers, amounts, and search terms
 * MUST NEVER appear in logs.
 */
object SensitiveDataRedactor {
    private val emailRegex = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val recoveryKeyRegex = Regex("\\b[A-Z2-9]{4}(-[A-Z2-9]{4}){3,}\\b")
    private val currencyRegex = Regex("(?i)(?:rs\\.?|inr|₹|\\$|usd)\\s*[0-9,]+(?:\\.[0-9]{1,2})?")
    private val phoneOrLongDigitsRegex = Regex("\\+?\\d[\\d\\s\\-]{7,}\\d")
    private val otpNumericRegex = Regex("\\b\\d{4,8}\\b")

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
        "limit",
        "merchant",
        "payee",
        "account",
        "card",
        "pan",
        "passphrase",
        "password",
        "secret",
        "recovery",
        "token",
    )

    private val allowedNumericKeys = setOf(
        "archiveCount",
        "rotatedCount",
        "sizeBytes",
        "daysRemaining",
        "statusCode",
        "schemaVersion",
        "insertedCount",
        "duplicatesSkipped",
    )

    fun redact(raw: String): String =
        raw
            .replace(emailRegex, "[REDACTED_EMAIL]")
            .replace(recoveryKeyRegex, "[REDACTED_KEY]")
            .replace(currencyRegex, "[REDACTED_AMOUNT]")
            .replace(phoneOrLongDigitsRegex, "[REDACTED_NUMBER]")
            .replace(otpNumericRegex, "[REDACTED_CODE]")

    fun redactAttribute(key: String, rawValue: String): String {
        val lowerKey = key.lowercase(Locale.ROOT)
        if (forbiddenKeyFragments.any { lowerKey.contains(it) }) {
            return "[REDACTED]"
        }
        if (key in allowedNumericKeys && rawValue.all { it.isDigit() }) {
            return rawValue
        }
        return redact(rawValue)
    }
}

data class SafeLogEntry(
    val level: LogLevel,
    val event: String,
    val attributes: Map<String, String>,
) {
    enum class LogLevel { INFO, WARN, ERROR }
}

/**
 * Privacy-safe diagnostic telemetry record.
 * Never accepts raw SMS bodies, sender phone numbers, OTPs, account digits, or currency amounts.
 */
data class ClassificationAuditLogEntry(
    val category: SmsCategory,
    val traiSuffix: TraiSuffix,
    val winningRuleId: String,
    val rulePackVersion: String,
    val transactionScoreRounded: String,
    val promotionScoreRounded: String,
    val normalizedTemplateHash: String,
    val phishingFlagged: Boolean,
    val passbookEligible: Boolean,
    val latencyMicros: Long
) {
    fun formatLine(): String =
        "rule=${sanitizeId(winningRuleId)} pack=${sanitizeId(rulePackVersion)} " +
            "suffix=${traiSuffix.name} cat=${category.name} " +
            "txScore=$transactionScoreRounded promoScore=$promotionScoreRounded " +
            "tplHash=${sanitizeHexHash(normalizedTemplateHash)} " +
            "phishing=$phishingFlagged passbook=$passbookEligible latencyUs=$latencyMicros"

    companion object {
        private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9_.:-]")
        private val HEX_HASH_REGEX = Regex("^[a-fA-F0-9]{16,64}$")

        fun sanitizeId(raw: String): String =
            raw.replace(SAFE_ID_REGEX, "_").take(64)

        fun sanitizeHexHash(hash: String): String {
            require(HEX_HASH_REGEX.matches(hash)) {
                "Template hash must be a hex digest without raw text."
            }
            return hash.lowercase(Locale.ROOT)
        }
    }
}

interface AppLogger {
    fun info(tag: String, event: String)
    fun warn(tag: String, event: String)
    fun error(tag: String, event: String, throwableClass: String? = null)

    fun info(event: String, attributes: Map<String, String> = emptyMap())
    fun warn(event: String, attributes: Map<String, String> = emptyMap())
    fun error(event: String, attributes: Map<String, String> = emptyMap())
}

interface DiagnosticLogger {
    fun recordClassification(decision: ClassificationDecision, latencyMicros: Long)
    fun entries(): List<ClassificationAuditLogEntry>
    fun formattedLines(): List<String>
    fun clear()
}

@Singleton
class PrivacySafeLogger @Inject constructor() : AppLogger, DiagnosticLogger {
    private val buffer = CopyOnWriteArrayList<ClassificationAuditLogEntry>()
    private val structuredEntries = CopyOnWriteArrayList<SafeLogEntry>()

    override fun info(tag: String, event: String) {
        runCatching { Log.i(sanitizeTag(tag), SensitiveDataRedactor.redact(event)) }
    }

    override fun warn(tag: String, event: String) {
        runCatching { Log.w(sanitizeTag(tag), SensitiveDataRedactor.redact(event)) }
    }

    override fun error(tag: String, event: String, throwableClass: String?) {
        val suffix = throwableClass?.let { " (exception=$it)" }.orEmpty()
        runCatching { Log.e(sanitizeTag(tag), SensitiveDataRedactor.redact(event) + suffix) }
    }

    override fun info(event: String, attributes: Map<String, String>) {
        val entry = recordStructured(SafeLogEntry.LogLevel.INFO, event, attributes)
        runCatching { Log.i(STRUCTURED_TAG, "${entry.event} attrs=${entry.attributes}") }
    }

    override fun warn(event: String, attributes: Map<String, String>) {
        val entry = recordStructured(SafeLogEntry.LogLevel.WARN, event, attributes)
        runCatching { Log.w(STRUCTURED_TAG, "${entry.event} attrs=${entry.attributes}") }
    }

    override fun error(event: String, attributes: Map<String, String>) {
        val entry = recordStructured(SafeLogEntry.LogLevel.ERROR, event, attributes)
        runCatching { Log.e(STRUCTURED_TAG, "${entry.event} attrs=${entry.attributes}") }
    }

    fun recordedEntries(): List<SafeLogEntry> = structuredEntries.toList()

    private fun recordStructured(
        level: SafeLogEntry.LogLevel,
        event: String,
        attributes: Map<String, String>,
    ): SafeLogEntry {
        val safeEvent = SensitiveDataRedactor.redact(event)
        val safeAttributes = attributes.mapValues { (key, value) ->
            SensitiveDataRedactor.redactAttribute(key, value)
        }
        val entry = SafeLogEntry(level = level, event = safeEvent, attributes = safeAttributes)
        structuredEntries.add(entry)
        return entry
    }

    override fun recordClassification(decision: ClassificationDecision, latencyMicros: Long) {
        val entry = ClassificationAuditLogEntry(
            category = decision.category,
            traiSuffix = decision.traiHeader.suffix,
            winningRuleId = ClassificationAuditLogEntry.sanitizeId(decision.winningRuleId),
            rulePackVersion = ClassificationAuditLogEntry.sanitizeId(decision.rulePackVersion),
            transactionScoreRounded = String.format(Locale.US, "%.2f", decision.transactionScore),
            promotionScoreRounded = String.format(Locale.US, "%.2f", decision.promotionScore),
            normalizedTemplateHash = ClassificationAuditLogEntry.sanitizeHexHash(decision.normalizedTemplateHash),
            phishingFlagged = decision.phishingBanner != null,
            passbookEligible = decision.passbookEligible,
            latencyMicros = latencyMicros.coerceAtLeast(0L)
        )
        buffer.add(entry)
    }

    override fun entries(): List<ClassificationAuditLogEntry> = buffer.toList()

    override fun formattedLines(): List<String> = buffer.map { it.formatLine() }

    override fun clear() {
        buffer.clear()
        structuredEntries.clear()
    }

    private fun sanitizeTag(tag: String): String = tag.take(23)

    companion object {
        private const val STRUCTURED_TAG = "MySMSApp"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LoggingModule {
    @Binds
    @Singleton
    abstract fun bindAppLogger(impl: PrivacySafeLogger): AppLogger

    @Binds
    @Singleton
    abstract fun bindDiagnosticLogger(impl: PrivacySafeLogger): DiagnosticLogger
}
