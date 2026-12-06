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
    private val currencyRegex = Regex("(?i)(?:rs\\.?|inr|₹|\\$)\\s*[0-9,]+(?:\\.[0-9]{1,2})?")
    private val phoneOrLongDigitsRegex = Regex("(?:\\+?\\d[\\d\\s\\-]{7,}\\d)")
    private val otpNumericRegex = Regex("\\b\\d{4,8}\\b")

    fun redact(raw: String): String =
        raw
            .replace(emailRegex, "[REDACTED_EMAIL]")
            .replace(currencyRegex, "[REDACTED_AMOUNT]")
            .replace(phoneOrLongDigitsRegex, "[REDACTED_NUMBER]")
            .replace(otpNumericRegex, "[REDACTED_CODE]")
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
}

interface DiagnosticLogger {
    fun recordClassification(decision: ClassificationDecision, latencyMicros: Long)
    fun entries(): List<ClassificationAuditLogEntry>
    fun formattedLines(): List<String>
    fun clear()
}

/**
 * Privacy-safe structured logger enforcing SPEC.md Sections 3, 4.4, and 5.1:
 * Diagnostic logs MUST NEVER emit phone numbers, OTPs, attachment names, content URIs,
 * or message bodies. Only allowlisted diagnostic keys, classification rule hashes,
 * and scrubbed scalar metadata are permitted.
 */
@Singleton
class PrivacySafeLogger(
    private val emitToLogcat: Boolean,
) : AppLogger, DiagnosticLogger {

    @Inject
    constructor() : this(emitToLogcat = true)

    data class LogEntry(
        val level: Level,
        val tag: String,
        val event: String,
        val attributes: Map<String, String>,
        val throwableClass: String? = null,
    ) {
        fun formattedMessage(): String {
            val attrs = if (attributes.isEmpty()) {
                ""
            } else {
                attributes.entries.joinToString(prefix = " [", postfix = "]", separator = ", ") {
                    "${it.key}=${it.value}"
                }
            }
            val err = throwableClass?.let { " errorType=$it" } ?: ""
            return "$event$attrs$err"
        }
    }

    enum class Level { DEBUG, INFO, WARN, ERROR }

    private val recordedEntries = CopyOnWriteArrayList<LogEntry>()
    private val buffer = CopyOnWriteArrayList<ClassificationAuditLogEntry>()

    override fun info(tag: String, event: String) {
        val scrubbed = SensitiveDataRedactor.redact(event)
        record(Level.INFO, sanitizeTag(tag), scrubbed, emptyMap(), null)
    }

    override fun warn(tag: String, event: String) {
        val scrubbed = SensitiveDataRedactor.redact(event)
        record(Level.WARN, sanitizeTag(tag), scrubbed, emptyMap(), null)
    }

    override fun error(tag: String, event: String, throwableClass: String?) {
        val scrubbed = SensitiveDataRedactor.redact(event)
        val entry = LogEntry(
            level = Level.ERROR,
            tag = sanitizeTag(tag),
            event = sanitizeValue("event", scrubbed),
            attributes = emptyMap(),
            throwableClass = throwableClass,
        )
        appendEntry(entry)
        if (emitToLogcat) {
            runCatching { Log.e(entry.tag, entry.formattedMessage()) }
        }
    }

    fun d(tag: String, event: String, attributes: Map<String, Any?> = emptyMap()) {
        record(Level.DEBUG, tag, event, attributes, null)
    }

    fun i(tag: String, event: String, attributes: Map<String, Any?> = emptyMap()) {
        record(Level.INFO, tag, event, attributes, null)
    }

    fun w(
        tag: String,
        event: String,
        attributes: Map<String, Any?> = emptyMap(),
        throwable: Throwable? = null,
    ) {
        record(Level.WARN, tag, event, attributes, throwable)
    }

    fun e(
        tag: String,
        event: String,
        attributes: Map<String, Any?> = emptyMap(),
        throwable: Throwable? = null,
    ) {
        record(Level.ERROR, tag, event, attributes, throwable)
    }

    fun entriesSnapshot(): List<LogEntry> = recordedEntries.toList()

    fun clearRecordedEntries() {
        recordedEntries.clear()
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
    }

    private fun sanitizeTag(tag: String): String = tag.take(23)

    private fun appendEntry(entry: LogEntry) {
        if (recordedEntries.size >= MAX_RING_BUFFER) {
            recordedEntries.removeAt(0)
        }
        recordedEntries.add(entry)
    }

    private fun record(
        level: Level,
        tag: String,
        event: String,
        rawAttributes: Map<String, Any?>,
        throwable: Throwable?,
    ) {
        val safeEvent = sanitizeValue("event", event)
        val safeAttributes = LinkedHashMap<String, String>()
        for ((key, rawVal) in rawAttributes) {
            if (isProhibitedKey(key)) {
                safeAttributes[key] = REDACTED_TOKEN
            } else {
                safeAttributes[key] = sanitizeValue(key, rawVal?.toString() ?: "null")
            }
        }
        // Never log throwable.message because ContentResolver/IO exceptions can embed filenames or phone numbers
        val entry = LogEntry(
            level = level,
            tag = tag,
            event = safeEvent,
            attributes = safeAttributes,
            throwableClass = throwable?.javaClass?.simpleName,
        )
        appendEntry(entry)

        if (emitToLogcat) {
            val formatted = entry.formattedMessage()
            runCatching {
                when (level) {
                    Level.DEBUG -> Log.d(tag, formatted)
                    Level.INFO -> Log.i(tag, formatted)
                    Level.WARN -> Log.w(tag, formatted)
                    Level.ERROR -> Log.e(tag, formatted)
                }
            }
        }
    }

    companion object {
        const val REDACTED_TOKEN = "[REDACTED]"
        private const val MAX_RING_BUFFER = 512

        private val PROHIBITED_KEY_FRAGMENTS = listOf(
            "phone",
            "number",
            "address",
            "sender",
            "recipient",
            "body",
            "text",
            "subject",
            "content",
            "filename",
            "attachmentname",
            "displayname",
            "otp",
            "uri",
            "path",
            "locationurl",
        )

        // Matches international or domestic 7-15 digit phone-like sequences
        private val PHONE_LIKE_REGEX = Regex("""(?<!\w)\+?[0-9][0-9\-\s().]{6,16}[0-9](?!\w)""")
        private val URI_SCHEME_REGEX = Regex("""(?i)\b(content|file|sms|smsto|mms|mmsto|tel|mailto)://\S+""")
        private val FILE_EXT_REGEX = Regex("""(?i)\b[\w\-. ]+\.(jpg|jpeg|png|webp|gif|vcf|vcard|mp3|aac|ogg|amr|mp4|3gp|pdu)\b""")

        // Safe numeric diagnostic keys that may legitimately hold epoch timestamps or byte counts
        private val SAFE_NUMERIC_KEYS = setOf(
            "subId",
            "subscriptionId",
            "resultCode",
            "httpStatus",
            "sizeBytes",
            "messageSizeBytes",
            "budgetBytes",
            "maxSizeBytes",
            "partCount",
            "staleDeletedCount",
            "providerMmsId",
            "threadId",
            "pduType",
            "sdkInt",
        )

        fun isProhibitedKey(key: String): Boolean {
            if (key in SAFE_NUMERIC_KEYS) return false
            val normalized = key.lowercase().replace("_", "")
            return PROHIBITED_KEY_FRAGMENTS.any { normalized.contains(it) }
        }

        fun sanitizeValue(key: String, raw: String): String {
            if (key in SAFE_NUMERIC_KEYS && raw.all { it.isDigit() || it == '-' }) {
                return raw
            }
            var scrubbed = raw
            scrubbed = URI_SCHEME_REGEX.replace(scrubbed, REDACTED_TOKEN)
            scrubbed = FILE_EXT_REGEX.replace(scrubbed, REDACTED_TOKEN)
            scrubbed = PHONE_LIKE_REGEX.replace(scrubbed, REDACTED_TOKEN)
            return scrubbed
        }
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
