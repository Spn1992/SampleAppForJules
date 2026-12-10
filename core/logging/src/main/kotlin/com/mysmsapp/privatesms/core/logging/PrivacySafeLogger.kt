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
 * Scrubs recovery keys, UPI handles, emails, TRAI headers, Indian currency/lakh/crore balances,
 * masked accounts, phone numbers, and numeric/alphanumeric OTPs before any diagnostic output.
 * Per SPEC.md Sections 3, 4.4, and 5.1, SECURITY.md Threat 11, and docs/TROUBLESHOOTING.md:
 * message bodies, OTPs, phone numbers, sender headers, amounts, recovery keys, and search terms
 * MUST NEVER appear in logs or unencrypted diagnostic exports.
 */
object SensitiveDataRedactor {
    // 1. 52-char Crockford Base32 RecoveryKey (13 groups of 4 separated by '-' or whitespace, or 52 contiguous symbols,
    // including Crockford transcription aliases I/L/O, plus 8-12 hyphen-separated Base32 recovery keys). Evaluated first
    // so numeric and alphanumeric OTP patterns never split a recovery key into fragments.
    private val recoveryKeyRegex = Regex(
        "(?:(?i:\\b[0-9A-Z]{4}(?:-[0-9A-Z]{4}){7,12}\\b)" +
            "|\\b[0-9A-TV-Z]{4}(?:[ \\t][0-9A-TV-Z]{4}){12}\\b" +
            "|(?i:\\b(?=[0-9A-TV-Z \\t]{0,63}\\d)[0-9A-TV-Z]{4}(?:[ \\t][0-9A-TV-Z]{4}){12}\\b)" +
            "|(?i:\\b[0-9A-TV-Z]{52}\\b))"
    )

    // 2. Standard email addresses with TLD dot.
    private val emailRegex = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")

    // 3. Indian UPI Virtual Payment Addresses (e.g. 9876543210@ibl, +919876543210@upi, grocerystore@okaxis).
    // Evaluated before phone/digit rules so mobile-number UPI handles leave no trailing @handle suffix.
    private val upiHandleRegex = Regex(
        "(?<![A-Za-z0-9._%+\\-])\\+?[A-Za-z0-9][A-Za-z0-9._\\-]{0,63}@[A-Za-z][A-Za-z0-9\\-]{1,31}\\b"
    )

    // 4. Indian TRAI DLT sender headers with -P/-S/-T/-G suffix (e.g. AX-HDFCBK-S, VM-SBIINB-T, TN-SBI-T,
    // GJ-MEESHO-P, AD-UIDAIG-G, AD-IRCTCi-T) and legacy 6-8 char headers (e.g. VM-HDFCBK).
    private val traiHeaderRegex = Regex(
        "(?:(?i:\\b[a-z]{2}-[a-z0-9]{3,9}-[pstg]\\b)|\\b[A-Z]{2} [A-Z0-9]{3,9}-[PSTG]\\b|\\b[A-Z]{2}-(?:[A-Z][A-Za-z0-9]{5,7}|[0-9][A-Za-z][A-Za-z0-9]{4,6})\\b)"
    )

    // 5. Linear-time currency and Indian lakh/crore amount patterns:
    //    - Leading currency tokens (Rs., INR, USD, ₹, $) with optional lakh/lac/crore/Cr/Dr and '/-'
    //    - Numeric lakh/lac/crore balances with or without currency symbols
    //    - Trailing INR / Rs. / rupees / ₹ amounts (e.g. 18,450.00 INR)
    //    - Indian comma-grouped lakh & crore balances (e.g. 1,37,510.50, 25,00,000, 1,25,00,000.00)
    private val currencyAndBalanceRegex = Regex(
        "(?:(?i)(?:rs\\.?|inr|usd|₹|\\$)[ \\t]*\\d[\\d,]*(?:\\.\\d{1,2})?(?:[ \\t]*(?:lakhs?|lacs?|crores?|cr\\b|dr\\b))?(?:/-)?" +
            "|(?i)\\b\\d[\\d,]*(?:\\.\\d{1,2})?[ \\t]*(?:lakhs?|lacs?|crores?)\\b(?:[ \\t]*(?:inr\\b|rs\\.?(?!\\w)|rupees?\\b|₹))?" +
            "|(?i)\\b\\d[\\d,]*(?:\\.\\d{1,2})?[ \\t]*(?:inr\\b|rs\\.?(?!\\w)|rupees?\\b|₹)" +
            "|\\b\\d{1,2}(?:,\\d{2})+,\\d{3}(?:\\.\\d{1,2})?\\b)"
    )

    // 6. Masked bank accounts and cards (e.g. A/c XX1902, A/C X1902, Bank AC X4421, A/c ending 4821,
    // XX4821, **4321, **** 9012, 4111XXXXXXXX1234).
    private val maskedAccountRegex = Regex(
        "(?:(?i)\\b(?:a/c|acct|account|card)[ \\t]*(?:(?:no\\.?|number|ending(?:[ \\t]+with)?|#)[ \\t]*)?(?:[x*]{1,12}[- \\t]?)?\\d{2,6}\\b" +
            "|(?i)\\bac[ \\t]*(?:[x*]{1,12}[- \\t]?|(?:no\\.?|number|ending(?:[ \\t]+with)?|#)[ \\t]*[x*]{0,12})\\d{2,6}\\b" +
            "|(?<![A-Za-z0-9])(?:[xX]{2,12}|\\*{1,12})[- \\t]?\\d{2,6}\\b" +
            "|(?i)\\b[A-Z0-9]{2,6}[x*]{2,12}\\d{2,6}\\b)"
    )

    // 7. Linear-time phone numbers and 9+ digit identifiers (mobile numbers, UTRs, Aadhaar/SRN, PNRs, cards).
    private val phoneOrLongDigitsRegex = Regex(
        "(?<![A-Za-z0-9])(?:(?:\\+\\d{1,3}[ \\t\\-]?(?:\\(\\d{2,5}\\)[ \\t\\-]?)?|\\(\\d{2,5}\\)[ \\t\\-]?)\\d(?:[ \\t\\-]?\\d){6,18}|\\d(?:[ \\t\\-]?\\d){8,24})\\b"
    )

    // 8. OTP codes (4-8 chars):
    //    - Prefixed OTPs (e.g. G-482910, FB-192834)
    //    - Numeric 4-8 digit OTPs
    //    - Alphanumeric 4-8 char OTPs containing BOTH at least one letter and at least one digit,
    //      preserving plain English words and underscore identifiers in diagnostic output.
    private val otpPrefixedRegex = Regex("\\b[A-Za-z]{1,3}-\\d{4,8}\\b")
    private val otpNumericRegex = Regex("\\b\\d{4,8}\\b")
    private val otpAlphanumericRegex = Regex(
        "(?<![A-Za-z0-9_])(?=[A-Za-z0-9]{4,8}(?![A-Za-z0-9_]))(?:" +
            "[A-Z]+[0-9][A-Z0-9]*" +
            "|[0-9]+[A-Za-z][A-Za-z0-9]*" +
            "|[A-Za-z]+[0-9]+[A-Za-z][A-Za-z0-9]*" +
            "|[a-z]{1,4}[0-9]{4,7}" +
            ")"
    )

    private const val SENSITIVE_FIELD_NAMES =
        "sms_?body|mms_?body|raw_?body|message_?body|msg_?body|message_?text|sms_?text|raw_?text|" +
            "body|message|text|content|snippet|preview|subject|" +
            "search_?query|search_?terms?|fts_?query|raw_?query|filter_?query|query|" +
            "passphrase|password|printable_?code|recovery_?key|secret"

    private val jsonFreeTextFieldRegex = Regex(
        "(?i)\"($SENSITIVE_FIELD_NAMES)\"([ \\t]*:[ \\t]*)\"(?:\\\\.|[^\"\\\\])*\""
    )

    private val keyValueFreeTextSuffixRegex = Regex(
        "(?i)\\b($SENSITIVE_FIELD_NAMES)\\b([ \\t]*[:=][ \\t]*)(?:\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^\\r\\n]*)"
    )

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
            .replace(recoveryKeyRegex, "[REDACTED_RECOVERY_KEY]")
            .replace(emailRegex, "[REDACTED_EMAIL]")
            .replace(upiHandleRegex, "[REDACTED_UPI]")
            .replace(traiHeaderRegex, "[REDACTED_HEADER]")
            .replace(currencyAndBalanceRegex, "[REDACTED_AMOUNT]")
            .replace(maskedAccountRegex, "[REDACTED_ACCOUNT]")
            .replace(phoneOrLongDigitsRegex, "[REDACTED_NUMBER]")
            .replace(otpPrefixedRegex, "[REDACTED_CODE]")
            .replace(otpNumericRegex, "[REDACTED_CODE]")
            .replace(otpAlphanumericRegex, "[REDACTED_CODE]")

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

    /**
     * Scrubs a single diagnostic export line per docs/TROUBLESHOOTING.md: strips free-text message body,
     * search query, passphrase, and recovery-key suffixes (both JSON and key=value/key: value forms)
     * before applying full PII and secret token redaction.
     */
    fun scrubDiagnosticLine(line: String): String {
        val singleLine = line.trimEnd('\r', '\n')
        val withoutFreeText = singleLine
            .replace(jsonFreeTextFieldRegex, "\"$1\"$2\"[REDACTED_TEXT]\"")
            .replace(keyValueFreeTextSuffixRegex, "$1$2[REDACTED_TEXT]")
        return redact(withoutFreeText)
    }

    fun scrubDiagnosticLines(lines: Iterable<String>): List<String> =
        lines.map(::scrubDiagnosticLine)

    fun scrubDiagnosticExport(rawExport: String): String =
        rawExport.lineSequence().joinToString("\n", transform = ::scrubDiagnosticLine)
}

data class SafeLogEntry(
    val level: LogLevel,
    val event: String,
    val attributes: Map<String, String>,
) {
    enum class LogLevel { INFO, WARN, ERROR }
}

/**
 * Allowlisted structured log events. Prevents free-text SMS content, phone numbers, search queries,
 * or recovery keys from being passed as log event strings.
 */
enum class LogEvent(val code: String) {
    APP_BOOTSTRAP("app_bootstrap"),
    SMS_ROLE_CHANGED("sms_role_changed"),
    INBOUND_SMS_PERSISTED("inbound_sms_persisted"),
    INBOUND_MMS_PERSISTED("inbound_mms_persisted"),
    INBOUND_MMS_DOWNLOAD_DEFERRED("inbound_mms_download_deferred"),
    MMS_SEND_SIZE_CAP_REJECTED("mms_send_size_cap_rejected"),
    MMS_SEND_DISPATCHED("mms_send_dispatched"),
    MMS_SEND_DISPATCH_EXCEPTION("mms_send_dispatch_exception"),
    MMS_WAP_PUSH_REJECTED("mms_wap_push_rejected"),
    INBOUND_MMS_DOWNLOAD_DISPATCHED("inbound_mms_download_dispatched"),
    INBOUND_MMS_DOWNLOAD_FAILED("inbound_mms_download_failed"),
    OUTBOUND_MMS_DISPATCHED("outbound_mms_dispatched"),
    OUTBOUND_MMS_COMPLETED("outbound_mms_completed"),
    OUTBOUND_MMS_FAILED("outbound_mms_failed"),
    MMS_DELIVERY_IND_APPLIED("mms_delivery_ind_applied"),
    MMS_WAP_PUSH_UNEXPECTED_TYPE("mms_wap_push_unexpected_type"),
    MMS_ACK_COMPLETED("mms_ack_completed"),
    MMS_DOWNLOAD_DISPATCHED("mms_download_dispatched"),
    MMS_DOWNLOAD_DISPATCH_EXCEPTION("mms_download_dispatch_exception"),
    MMS_SEND_FAILED("mms_send_failed"),
    MMS_SEND_CONF_REJECTED("mms_send_conf_rejected"),
    MMS_SEND_COMPLETED("mms_send_completed"),
    MMS_DOWNLOAD_FAILED("mms_download_failed"),
    MMS_DOWNLOAD_READ_ERROR("mms_download_read_error"),
    MMS_RETRIEVE_DECODE_REJECTED("mms_retrieve_decode_rejected"),
    MMS_RETRIEVE_STATUS_FAILED("mms_retrieve_status_failed"),
    MMS_DOWNLOAD_COMPLETED("mms_download_completed"),
    OUTBOUND_SMS_DISPATCHED("outbound_sms_dispatched"),
    OUTBOUND_SMS_FAILED("outbound_sms_failed"),
    INBOX_SORT_COMPLETED("inbox_sort_completed"),
    CLASSIFICATION_RECORDED("classification_recorded"),
    DATABASE_INITIALIZED("database_initialized"),
    DATABASE_MAINTENANCE("database_maintenance"),
    BACKUP_STARTED("backup_started"),
    BACKUP_COMPLETED("backup_completed"),
    BACKUP_FAILED("backup_failed"),
    RESTORE_COMPLETED("restore_completed"),
    RESTORE_FAILED("restore_failed"),
    DRIVE_SYNC_STATUS("drive_sync_status"),
    SCHEDULER_STATE_CHANGED("scheduler_state_changed"),
    DIAGNOSTIC_EXPORT_COMPLETED("diagnostic_export_completed"),
    SECURITY_CHECK_FAILED("security_check_failed"),
}

/**
 * Compile-time typed attribute values for [AppLogger]. Only primitive numeric/boolean values and
 * enums are permitted; free-text [String] values are intentionally unrepresentable.
 */
sealed interface LogAttributeValue {
    fun render(): String

    data class IntValue(val value: Int) : LogAttributeValue {
        override fun render(): String = value.toString()
    }

    data class LongValue(val value: Long) : LogAttributeValue {
        override fun render(): String = value.toString()
    }

    data class DoubleValue(val value: Double) : LogAttributeValue {
        override fun render(): String =
            if (value.isFinite()) {
                String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
            } else {
                "non_finite"
            }
    }

    data class BooleanValue(val value: Boolean) : LogAttributeValue {
        override fun render(): String = value.toString()
    }

    data class EnumValue(val value: Enum<*>) : LogAttributeValue {
        override fun render(): String = value.name
    }

    companion object {
        fun of(value: Int): LogAttributeValue = IntValue(value)
        fun of(value: Long): LogAttributeValue = LongValue(value)
        fun of(value: Double): LogAttributeValue = DoubleValue(value)
        fun of(value: Boolean): LogAttributeValue = BooleanValue(value)
        fun of(value: Enum<*>): LogAttributeValue = EnumValue(value)
    }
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
    fun info(
        tag: String,
        event: LogEvent,
        attributes: Map<String, LogAttributeValue> = emptyMap(),
    ) {
        val attrs = attributes.entries.joinToString(" ") { (k, v) -> "$k=${v.render()}" }
        info(tag, if (attrs.isEmpty()) "event=${event.code}" else "event=${event.code} $attrs")
    }

    fun warn(
        tag: String,
        event: LogEvent,
        attributes: Map<String, LogAttributeValue> = emptyMap(),
    ) {
        val attrs = attributes.entries.joinToString(" ") { (k, v) -> "$k=${v.render()}" }
        warn(tag, if (attrs.isEmpty()) "event=${event.code}" else "event=${event.code} $attrs")
    }

    fun error(
        tag: String,
        event: LogEvent,
        throwable: Throwable? = null,
        attributes: Map<String, LogAttributeValue> = emptyMap(),
    ) {
        val attrs = attributes.entries.joinToString(" ") { (k, v) -> "$k=${v.render()}" }
        error(
            tag,
            if (attrs.isEmpty()) "event=${event.code}" else "event=${event.code} $attrs",
            throwable?.let { it::class.simpleName ?: "Throwable" },
        )
    }

    fun info(tag: String, event: String)
    fun warn(tag: String, event: String)
    fun error(tag: String, event: String, throwableClass: String? = null)

    fun info(event: String, attributes: Map<String, String> = emptyMap()) {
        val safeAttrs = attributes.mapValues { (k, v) -> SensitiveDataRedactor.redactAttribute(k, v) }
        info("MySMSApp", if (safeAttrs.isEmpty()) event else "$event attrs=$safeAttrs")
    }

    fun warn(event: String, attributes: Map<String, String> = emptyMap()) {
        val safeAttrs = attributes.mapValues { (k, v) -> SensitiveDataRedactor.redactAttribute(k, v) }
        warn("MySMSApp", if (safeAttrs.isEmpty()) event else "$event attrs=$safeAttrs")
    }

    fun error(event: String, attributes: Map<String, String> = emptyMap()) {
        val safeAttrs = attributes.mapValues { (k, v) -> SensitiveDataRedactor.redactAttribute(k, v) }
        error("MySMSApp", if (safeAttrs.isEmpty()) event else "$event attrs=$safeAttrs", null)
    }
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
    private val structuredEntries = CopyOnWriteArrayList<SafeLogEntry>()

    override fun info(
        tag: String,
        event: LogEvent,
        attributes: Map<String, LogAttributeValue>,
    ) {
        runCatching { Log.i(sanitizeTag(tag), formatLogMessage(event = event, attributes = attributes)) }
    }

    override fun warn(
        tag: String,
        event: LogEvent,
        attributes: Map<String, LogAttributeValue>,
    ) {
        runCatching { Log.w(sanitizeTag(tag), formatLogMessage(event = event, attributes = attributes)) }
    }

    override fun error(
        tag: String,
        event: LogEvent,
        throwable: Throwable?,
        attributes: Map<String, LogAttributeValue>,
    ) {
        runCatching {
            Log.e(
                sanitizeTag(tag),
                formatLogMessage(event = event, attributes = attributes, throwable = throwable),
            )
        }
    }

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

    internal fun formatLogMessage(
        event: LogEvent,
        attributes: Map<String, LogAttributeValue> = emptyMap(),
        throwable: Throwable? = null,
    ): String {
        val rawFormatted = buildString {
            append("event=").append(event.code)
            for ((rawKey, attrValue) in attributes) {
                val safeKey = sanitizeAttributeKey(rawKey)
                val rendered = if (isForbiddenAttributeKey(rawKey)) {
                    "[REDACTED]"
                } else {
                    attrValue.render()
                }
                append(' ').append(safeKey).append('=').append(rendered)
            }
            if (throwable != null) {
                val exceptionClass = throwable::class.simpleName ?: "Throwable"
                append(" exception=").append(sanitizeIdentifier(exceptionClass))
            }
        }
        return SensitiveDataRedactor.redact(rawFormatted)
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

    override fun formattedLines(): List<String> =
        buffer.map { SensitiveDataRedactor.scrubDiagnosticLine(it.formatLine()) }

    override fun clear() {
        buffer.clear()
        structuredEntries.clear()
    }

    internal fun sanitizeTag(tag: String): String = tag.take(MAX_LOGCAT_TAG_LENGTH)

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
            tag = sanitizeTag(tag),
            event = safeEvent,
            attributes = safeAttributes,
            throwableClass = throwable?.javaClass?.simpleName,
        )
        appendEntry(entry)

        if (emitToLogcat) {
            val formatted = entry.formattedMessage()
            runCatching {
                when (level) {
                    Level.DEBUG -> Log.d(entry.tag, formatted)
                    Level.INFO -> Log.i(entry.tag, formatted)
                    Level.WARN -> Log.w(entry.tag, formatted)
                    Level.ERROR -> Log.e(entry.tag, formatted)
                }
            }
        }
    }

    companion object {
        const val REDACTED_TOKEN = "[REDACTED]"
        private const val MAX_RING_BUFFER = 512
        private const val STRUCTURED_TAG = "MySMSApp"
        private const val MAX_LOGCAT_TAG_LENGTH = 23
        private val UNSAFE_KEY_CHARS_REGEX = Regex("[^A-Za-z0-9_.-]")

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

        private val FORBIDDEN_ATTR_KEY_FRAGMENTS = listOf(
            "body",
            "message",
            "sms",
            "mms",
            "text",
            "content",
            "snippet",
            "preview",
            "subject",
            "query",
            "search",
            "phone",
            "sender",
            "recipient",
            "address",
            "otp",
            "amount",
            "balance",
            "passphrase",
            "password",
            "secret",
            "recovery",
            "printable",
            "token",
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

        private fun sanitizeAttributeKey(rawKey: String): String {
            val cleaned = rawKey.replace(UNSAFE_KEY_CHARS_REGEX, "_").take(32)
            return cleaned.ifEmpty { "attr" }
        }

        private fun sanitizeIdentifier(raw: String): String =
            raw.replace(UNSAFE_KEY_CHARS_REGEX, "_").take(64).ifEmpty { "Throwable" }

        private fun isForbiddenAttributeKey(rawKey: String): Boolean {
            val lower = rawKey.lowercase(Locale.ROOT)
            return FORBIDDEN_ATTR_KEY_FRAGMENTS.any { lower.contains(it) }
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
