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
    private val recoveryKeyRegex =
        Regex(
            "(?:(?i:\\b[0-9A-Z]{4}(?:-[0-9A-Z]{4}){7,12}\\b)" +
                "|\\b[0-9A-TV-Z]{4}(?:[ \\t][0-9A-TV-Z]{4}){12}\\b" +
                "|(?i:\\b(?=[0-9A-TV-Z \\t]{0,63}\\d)[0-9A-TV-Z]{4}(?:[ \\t][0-9A-TV-Z]{4}){12}\\b)" +
                "|(?i:\\b[0-9A-TV-Z]{52}\\b))",
        )

    // 2. Standard email addresses with TLD dot.
    private val emailRegex = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")

    // 3. Indian UPI Virtual Payment Addresses (e.g. 9876543210@ibl, +919876543210@upi, grocerystore@okaxis).
    // Evaluated before phone/digit rules so mobile-number UPI handles leave no trailing @handle suffix.
    private val upiHandleRegex =
        Regex(
            "(?<![A-Za-z0-9._%+\\-])\\+?[A-Za-z0-9][A-Za-z0-9._\\-]{0,63}@[A-Za-z][A-Za-z0-9\\-]{1,31}\\b",
        )

    // 4. Indian TRAI DLT sender headers with -P/-S/-T/-G suffix (e.g. AX-HDFCBK-S, VM-SBIINB-T, TN-SBI-T,
    // GJ-MEESHO-P, AD-UIDAIG-G, AD-IRCTCi-T) and legacy 6-8 char headers (e.g. VM-HDFCBK).
    private val traiHeaderRegex =
        Regex(
            "(?:(?i:\\b[a-z]{2}-[a-z0-9]{3,9}-[pstg]\\b)|\\b[A-Z]{2} [A-Z0-9]{3,9}-[PSTG]\\b|" +
                "\\b[A-Z]{2}-(?:[A-Z][A-Za-z0-9]{5,7}|[0-9][A-Za-z][A-Za-z0-9]{4,6})\\b)",
        )

    // 5. Linear-time currency and Indian lakh/crore amount patterns:
    //    - Leading currency tokens (Rs., INR, USD, ₹, $) with optional lakh/lac/crore/Cr/Dr and '/-'
    //    - Numeric lakh/lac/crore balances with or without currency symbols
    //    - Trailing INR / Rs. / rupees / ₹ amounts (e.g. 18,450.00 INR)
    //    - Indian comma-grouped lakh & crore balances (e.g. 1,37,510.50, 25,00,000, 1,25,00,000.00)
    private val currencyAndBalanceRegex =
        Regex(
            "(?:(?i)(?:rs\\.?|inr|usd|₹|\\$)[ \\t]*\\d[\\d,]*(?:\\.\\d{1,2})?(?:[ \\t]*(?:lakhs?|lacs?|crores?|cr\\b|dr\\b))?(?:/-)?" +
                "|(?i)\\b\\d[\\d,]*(?:\\.\\d{1,2})?[ \\t]*(?:lakhs?|lacs?|crores?)\\b(?:[ \\t]*(?:inr\\b|rs\\.?(?!\\w)|rupees?\\b|₹))?" +
                "|(?i)\\b\\d[\\d,]*(?:\\.\\d{1,2})?[ \\t]*(?:inr\\b|rs\\.?(?!\\w)|rupees?\\b|₹)" +
                "|\\b\\d{1,2}(?:,\\d{2})+,\\d{3}(?:\\.\\d{1,2})?\\b)",
        )

    // 6. Masked bank accounts and cards (e.g. A/c XX1902, A/C X1902, Bank AC X4421, A/c ending 4821,
    // XX4821, **4321, **** 9012, 4111XXXXXXXX1234).
    private val maskedAccountRegex =
        Regex(
            "(?:(?i)\\b(?:a/c|acct|account|card)[ \\t]*" +
                "(?:(?:no\\.?|number|ending(?:[ \\t]+with)?|#)[ \\t]*)?(?:[x*]{1,12}[- \\t]?)?\\d{2,6}\\b" +
                "|(?i)\\bac[ \\t]*(?:[x*]{1,12}[- \\t]?|(?:no\\.?|number|ending(?:[ \\t]+with)?|#)[ \\t]*[x*]{0,12})\\d{2,6}\\b" +
                "|(?<![A-Za-z0-9])(?:[xX]{2,12}|\\*{1,12})[- \\t]?\\d{2,6}\\b" +
                "|(?i)\\b[A-Z0-9]{2,6}[x*]{2,12}\\d{2,6}\\b)",
        )

    // 7. Linear-time phone numbers and 9+ digit identifiers (mobile numbers, UTRs, Aadhaar/SRN, PNRs, cards).
    private val phoneOrLongDigitsRegex =
        Regex(
            "(?<![A-Za-z0-9])(?:(?:\\+\\d{1,3}[ \\t\\-]?(?:\\(\\d{2,5}\\)[ \\t\\-]?)?|" +
                "\\(\\d{2,5}\\)[ \\t\\-]?)\\d(?:[ \\t\\-]?\\d){6,18}|\\d(?:[ \\t\\-]?\\d){8,24})\\b",
        )

    // 8. OTP codes (4-8 chars):
    //    - Prefixed OTPs (e.g. G-482910, FB-192834)
    //    - Numeric 4-8 digit OTPs
    //    - Alphanumeric 4-8 char OTPs containing BOTH at least one letter and at least one digit,
    //      preserving plain English words and underscore identifiers in diagnostic output.
    private val otpPrefixedRegex = Regex("\\b[A-Za-z]{1,3}-\\d{4,8}\\b")
    private val otpNumericRegex = Regex("\\b\\d{4,8}\\b")
    private val otpAlphanumericRegex =
        Regex(
            "(?<![A-Za-z0-9_])(?=[A-Za-z0-9]{4,8}(?![A-Za-z0-9_]))(?:" +
                "[A-Z]+[0-9][A-Z0-9]*" +
                "|[0-9]+[A-Za-z][A-Za-z0-9]*" +
                "|[A-Za-z]+[0-9]+[A-Za-z][A-Za-z0-9]*" +
                "|[a-z]{1,4}[0-9]{4,7}" +
                ")",
        )

    private const val SENSITIVE_FIELD_NAMES =
        "sms_?body|mms_?body|raw_?body|message_?body|msg_?body|message_?text|sms_?text|raw_?text|" +
            "body|message|text|content|snippet|preview|subject|" +
            "search_?query|search_?terms?|fts_?query|raw_?query|filter_?query|query|" +
            "passphrase|password|printable_?code|recovery_?key|secret"

    private val jsonFreeTextFieldRegex =
        Regex(
            "(?i)\"($SENSITIVE_FIELD_NAMES)\"([ \\t]*:[ \\t]*)\"(?:\\\\.|[^\"\\\\])*\"",
        )

    private val keyValueFreeTextSuffixRegex =
        Regex(
            "(?i)\\b($SENSITIVE_FIELD_NAMES)\\b([ \\t]*[:=][ \\t]*)(?:\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^\\r\\n]*)",
        )

    private val forbiddenKeyFragments =
        listOf(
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

    private val allowedNumericKeys =
        setOf(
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

    fun redactAttribute(
        key: String,
        rawValue: String,
    ): String {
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
        val withoutFreeText =
            singleLine
                .replace(jsonFreeTextFieldRegex, "\"$1\"$2\"[REDACTED_TEXT]\"")
                .replace(keyValueFreeTextSuffixRegex, "$1$2[REDACTED_TEXT]")
        return redact(withoutFreeText)
    }

    fun scrubDiagnosticLines(lines: Iterable<String>): List<String> = lines.map(::scrubDiagnosticLine)

    fun scrubDiagnosticExport(rawExport: String): String = rawExport.lineSequence().joinToString("\n", transform = ::scrubDiagnosticLine)
}

data class SafeLogEntry(
    val level: LogLevel,
    val event: String,
    val attributes: Map<String, String>,
) {
    enum class LogLevel { INFO, WARN, ERROR }
}

/**
 * Single privacy-redacted runtime log entry retained in [PrivacySafeLogger]'s bounded in-memory
 * ring buffer so diagnostics exports can include real redacted runtime logs.
 */
data class RuntimeLogEntry(
    val timestampEpochMs: Long,
    val level: SafeLogEntry.LogLevel,
    val tag: String,
    val message: String,
) {
    fun formatLine(): String {
        val singleLineTag = normalizeLogLineText(tag)
        val singleLineMessage = normalizeLogLineText(message)
        val scrubbedTag = SensitiveDataRedactor.redact(singleLineTag)
        val scrubbedMessage = SensitiveDataRedactor.scrubDiagnosticLine(singleLineMessage)
        return "$timestampEpochMs [${level.name}] $scrubbedTag: $scrubbedMessage"
    }
}

private val LOG_LINE_BREAK_REGEX = Regex("[\\r\\n]+")

private fun normalizeLogLineText(raw: String): String =
    raw
        .trimEnd('\r', '\n')
        .replace(LOG_LINE_BREAK_REGEX, " ")

/**
 * Allowlisted structured log events. Prevents free-text SMS content, phone numbers, search queries,
 * or recovery keys from being passed as log event strings.
 */
enum class LogEvent(
    val code: String,
) {
    APP_BOOTSTRAP("app_bootstrap"),
    SMS_ROLE_CHANGED("sms_role_changed"),
    INBOUND_SMS_PERSISTED("inbound_sms_persisted"),
    INBOUND_MMS_PERSISTED("inbound_mms_persisted"),
    INBOUND_MMS_DOWNLOAD_DEFERRED("inbound_mms_download_deferred"),
    INBOUND_MMS_DOWNLOAD_DISPATCHED("inbound_mms_download_dispatched"),
    INBOUND_MMS_DOWNLOAD_FAILED("inbound_mms_download_failed"),
    OUTBOUND_MMS_DISPATCHED("outbound_mms_dispatched"),
    OUTBOUND_MMS_COMPLETED("outbound_mms_completed"),
    OUTBOUND_MMS_FAILED("outbound_mms_failed"),
    MMS_DELIVERY_IND_APPLIED("mms_delivery_ind_applied"),
    MMS_ACK_COMPLETED("mms_ack_completed"),
    MMS_WAP_PUSH_REJECTED("mms_wap_push_rejected"),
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

    data class IntValue(
        val value: Int,
    ) : LogAttributeValue {
        override fun render(): String = value.toString()
    }

    data class LongValue(
        val value: Long,
    ) : LogAttributeValue {
        override fun render(): String = value.toString()
    }

    data class DoubleValue(
        val value: Double,
    ) : LogAttributeValue {
        override fun render(): String =
            if (value.isFinite()) {
                String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
            } else {
                "non_finite"
            }
    }

    data class BooleanValue(
        val value: Boolean,
    ) : LogAttributeValue {
        override fun render(): String = value.toString()
    }

    data class EnumValue(
        val value: Enum<*>,
    ) : LogAttributeValue {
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
    val latencyMicros: Long,
) {
    fun formatLine(): String {
        val safeTemplateHash =
            if (normalizedTemplateHash == OMITTED_TEMPLATE_HASH) {
                OMITTED_TEMPLATE_HASH
            } else {
                sanitizeHexHash(normalizedTemplateHash)
            }
        return "rule=${sanitizeId(winningRuleId)} pack=${sanitizeId(rulePackVersion)} " +
            "suffix=${traiSuffix.name} cat=${category.name} " +
            "txScore=$transactionScoreRounded promoScore=$promotionScoreRounded " +
            "tplHash=$safeTemplateHash " +
            "phishing=$phishingFlagged passbook=$passbookEligible latencyUs=$latencyMicros"
    }

    companion object {
        const val OMITTED_TEMPLATE_HASH = "omitted"
        private const val MAX_ID_LENGTH = 64
        private const val MIN_HEX_HASH_LENGTH = 16
        private const val MAX_HEX_HASH_LENGTH = 64
        private const val SCORE_SCALE = 100.0
        private const val SCORE_DIVISOR = 100L
        private const val TWO_DIGIT_THRESHOLD = 10

        fun sanitizeId(raw: String): String {
            val limit = minOf(raw.length, MAX_ID_LENGTH)
            var allSafe = true
            for (i in 0 until limit) {
                if (!isSafeIdChar(raw[i])) {
                    allSafe = false
                    break
                }
            }
            if (allSafe) {
                return if (raw.length <= MAX_ID_LENGTH) raw else raw.substring(0, limit)
            }
            val chars = CharArray(limit)
            for (i in 0 until limit) {
                val c = raw[i]
                chars[i] = if (isSafeIdChar(c)) c else '_'
            }
            return String(chars)
        }

        fun sanitizeHexHash(hash: String): String {
            val len = hash.length
            require(len in MIN_HEX_HASH_LENGTH..MAX_HEX_HASH_LENGTH) {
                "Template hash must be a hex digest without raw text."
            }
            var hasUppercase = false
            for (i in 0 until len) {
                val c = hash[i]
                val isLowerHex = (c in '0'..'9') || (c in 'a'..'f')
                if (!isLowerHex) {
                    require(c in 'A'..'F') {
                        "Template hash must be a hex digest without raw text."
                    }
                    hasUppercase = true
                }
            }
            return if (hasUppercase) hash.lowercase(Locale.ROOT) else hash
        }

        internal fun formatScoreTwoDecimals(score: Double): String {
            if (!score.isFinite()) return String.format(Locale.US, "%.2f", score)
            val scaled = Math.round(score * SCORE_SCALE)
            val negative = scaled < 0L
            val absScaled = if (negative) -scaled else scaled
            val whole = absScaled / SCORE_DIVISOR
            val frac = (absScaled % SCORE_DIVISOR).toInt()
            return buildString(6) {
                if (negative) append('-')
                append(whole)
                append('.')
                if (frac < TWO_DIGIT_THRESHOLD) append('0')
                append(frac)
            }
        }

        private fun isSafeIdChar(c: Char): Boolean =
            (c in 'A'..'Z') ||
                (c in 'a'..'z') ||
                (c in '0'..'9') ||
                c == '_' ||
                c == '.' ||
                c == ':' ||
                c == '-'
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

    fun info(
        tag: String,
        event: String,
    )

    fun warn(
        tag: String,
        event: String,
    )

    fun error(
        tag: String,
        event: String,
        throwableClass: String? = null,
    )

    fun info(
        event: String,
        attributes: Map<String, String> = emptyMap(),
    ) {
        val safeAttrs = attributes.mapValues { (k, v) -> SensitiveDataRedactor.redactAttribute(k, v) }
        info("MySMSApp", if (safeAttrs.isEmpty()) event else "$event attrs=$safeAttrs")
    }

    fun warn(
        event: String,
        attributes: Map<String, String> = emptyMap(),
    ) {
        val safeAttrs = attributes.mapValues { (k, v) -> SensitiveDataRedactor.redactAttribute(k, v) }
        warn("MySMSApp", if (safeAttrs.isEmpty()) event else "$event attrs=$safeAttrs")
    }

    fun error(
        event: String,
        attributes: Map<String, String> = emptyMap(),
    ) {
        val safeAttrs = attributes.mapValues { (k, v) -> SensitiveDataRedactor.redactAttribute(k, v) }
        error("MySMSApp", if (safeAttrs.isEmpty()) event else "$event attrs=$safeAttrs", null)
    }
}

interface DiagnosticLogger {
    val maxClassificationEntries: Int
        get() = PrivacySafeLogger.DEFAULT_MAX_CLASSIFICATION_ENTRIES

    fun recordClassification(
        decision: ClassificationDecision,
        latencyMicros: Long,
    )

    fun recordClassificationBatch(
        decisions: List<ClassificationDecision>,
        latencyMicrosPerItem: Long,
    ) {
        for (decision in decisions) {
            recordClassification(decision, latencyMicrosPerItem)
        }
    }

    fun entries(): List<ClassificationAuditLogEntry>

    fun formattedLines(): List<String>

    fun runtimeLogEntries(): List<RuntimeLogEntry> = emptyList()

    fun exportRedactedLogLines(maxLines: Int = PrivacySafeLogger.DEFAULT_MAX_RUNTIME_LOG_ENTRIES): List<String> =
        if (maxLines <= 0) {
            emptyList()
        } else {
            runtimeLogEntries().takeLast(maxLines).map { it.formatLine() }
        }

    fun exportRedactedLogSnapshot(maxLines: Int = PrivacySafeLogger.DEFAULT_MAX_RUNTIME_LOG_ENTRIES): String =
        exportRedactedLogLines(maxLines).joinToString(separator = "\n")

    fun clear()
}

@Singleton
class PrivacySafeLogger(
    override val maxClassificationEntries: Int = DEFAULT_MAX_CLASSIFICATION_ENTRIES,
    private val maxStructuredEntries: Int = DEFAULT_MAX_STRUCTURED_ENTRIES,
    private val maxRuntimeLogEntries: Int = DEFAULT_MAX_RUNTIME_LOG_ENTRIES,
    private val clockMillis: () -> Long = System::currentTimeMillis,
) : AppLogger,
    DiagnosticLogger {
    @Inject
    constructor() : this(
        maxClassificationEntries = DEFAULT_MAX_CLASSIFICATION_ENTRIES,
        maxStructuredEntries = DEFAULT_MAX_STRUCTURED_ENTRIES,
        maxRuntimeLogEntries = DEFAULT_MAX_RUNTIME_LOG_ENTRIES,
    )

    init {
        require(maxClassificationEntries > 0) { "maxClassificationEntries must be positive" }
        require(maxStructuredEntries > 0) { "maxStructuredEntries must be positive" }
        require(maxRuntimeLogEntries > 0) { "maxRuntimeLogEntries must be positive" }
    }

    private val bufferLock = Any()
    private val structuredLock = Any()
    private val runtimeLogLock = Any()
    private val buffer =
        ArrayDeque<ClassificationAuditLogEntry>(
            maxClassificationEntries.coerceAtMost(DEFAULT_MAX_CLASSIFICATION_ENTRIES),
        )
    private val structuredEntries =
        ArrayDeque<SafeLogEntry>(
            maxStructuredEntries.coerceAtMost(DEFAULT_MAX_STRUCTURED_ENTRIES),
        )
    private val runtimeLogs =
        ArrayDeque<RuntimeLogEntry>(
            maxRuntimeLogEntries.coerceAtMost(DEFAULT_MAX_RUNTIME_LOG_ENTRIES),
        )

    override fun info(
        tag: String,
        event: LogEvent,
        attributes: Map<String, LogAttributeValue>,
    ) {
        val safeTag = sanitizeTag(tag)
        val formatted = formatLogMessage(event = event, attributes = attributes)
        recordRuntimeLog(SafeLogEntry.LogLevel.INFO, safeTag, formatted)
        runCatching { Log.i(safeTag, formatted) }
    }

    override fun warn(
        tag: String,
        event: LogEvent,
        attributes: Map<String, LogAttributeValue>,
    ) {
        val safeTag = sanitizeTag(tag)
        val formatted = formatLogMessage(event = event, attributes = attributes)
        recordRuntimeLog(SafeLogEntry.LogLevel.WARN, safeTag, formatted)
        runCatching { Log.w(safeTag, formatted) }
    }

    override fun error(
        tag: String,
        event: LogEvent,
        throwable: Throwable?,
        attributes: Map<String, LogAttributeValue>,
    ) {
        val safeTag = sanitizeTag(tag)
        val formatted = formatLogMessage(event = event, attributes = attributes, throwable = throwable)
        recordRuntimeLog(SafeLogEntry.LogLevel.ERROR, safeTag, formatted)
        runCatching { Log.e(safeTag, formatted) }
    }

    override fun info(
        tag: String,
        event: String,
    ) {
        val safeTag = sanitizeTag(tag)
        val redacted = SensitiveDataRedactor.redact(event)
        recordRuntimeLog(SafeLogEntry.LogLevel.INFO, safeTag, redacted)
        runCatching { Log.i(safeTag, redacted) }
    }

    override fun warn(
        tag: String,
        event: String,
    ) {
        val safeTag = sanitizeTag(tag)
        val redacted = SensitiveDataRedactor.redact(event)
        recordRuntimeLog(SafeLogEntry.LogLevel.WARN, safeTag, redacted)
        runCatching { Log.w(safeTag, redacted) }
    }

    override fun error(
        tag: String,
        event: String,
        throwableClass: String?,
    ) {
        val safeTag = sanitizeTag(tag)
        val suffix = throwableClass?.let { " (exception=$it)" }.orEmpty()
        val redacted = SensitiveDataRedactor.redact(event) + suffix
        recordRuntimeLog(SafeLogEntry.LogLevel.ERROR, safeTag, redacted)
        runCatching { Log.e(safeTag, redacted) }
    }

    override fun info(
        event: String,
        attributes: Map<String, String>,
    ) {
        val entry = recordStructured(SafeLogEntry.LogLevel.INFO, event, attributes)
        val message = "${entry.event} attrs=${entry.attributes}"
        recordRuntimeLog(SafeLogEntry.LogLevel.INFO, STRUCTURED_TAG, message)
        runCatching { Log.i(STRUCTURED_TAG, message) }
    }

    override fun warn(
        event: String,
        attributes: Map<String, String>,
    ) {
        val entry = recordStructured(SafeLogEntry.LogLevel.WARN, event, attributes)
        val message = "${entry.event} attrs=${entry.attributes}"
        recordRuntimeLog(SafeLogEntry.LogLevel.WARN, STRUCTURED_TAG, message)
        runCatching { Log.w(STRUCTURED_TAG, message) }
    }

    override fun error(
        event: String,
        attributes: Map<String, String>,
    ) {
        val entry = recordStructured(SafeLogEntry.LogLevel.ERROR, event, attributes)
        val message = "${entry.event} attrs=${entry.attributes}"
        recordRuntimeLog(SafeLogEntry.LogLevel.ERROR, STRUCTURED_TAG, message)
        runCatching { Log.e(STRUCTURED_TAG, message) }
    }

    fun recordedEntries(): List<SafeLogEntry> = synchronized(structuredLock) { structuredEntries.toList() }

    override fun runtimeLogEntries(): List<RuntimeLogEntry> = synchronized(runtimeLogLock) { runtimeLogs.toList() }

    override fun exportRedactedLogLines(maxLines: Int): List<String> {
        if (maxLines <= 0) return emptyList()
        val snapshot = synchronized(runtimeLogLock) { runtimeLogs.toList() }
        return snapshot.takeLast(maxLines).map { it.formatLine() }
    }

    override fun exportRedactedLogSnapshot(maxLines: Int): String = exportRedactedLogLines(maxLines).joinToString(separator = "\n")

    private fun recordRuntimeLog(
        level: SafeLogEntry.LogLevel,
        tag: String,
        redactedMessage: String,
    ) {
        val singleLineTag = normalizeLogLineText(sanitizeTag(tag))
        val singleLineMessage = normalizeLogLineText(redactedMessage)
        val scrubbedTag = SensitiveDataRedactor.redact(singleLineTag)
        val scrubbedMessage = SensitiveDataRedactor.scrubDiagnosticLine(singleLineMessage)
        val entry =
            RuntimeLogEntry(
                timestampEpochMs = clockMillis(),
                level = level,
                tag = scrubbedTag,
                message = scrubbedMessage,
            )
        synchronized(runtimeLogLock) {
            if (runtimeLogs.size >= maxRuntimeLogEntries) {
                runtimeLogs.removeFirst()
            }
            runtimeLogs.addLast(entry)
        }
    }

    private fun recordStructured(
        level: SafeLogEntry.LogLevel,
        event: String,
        attributes: Map<String, String>,
    ): SafeLogEntry {
        val safeEvent = SensitiveDataRedactor.redact(event)
        val safeAttributes =
            attributes.mapValues { (key, value) ->
                SensitiveDataRedactor.redactAttribute(key, value)
            }
        val entry = SafeLogEntry(level = level, event = safeEvent, attributes = safeAttributes)
        synchronized(structuredLock) {
            if (structuredEntries.size >= maxStructuredEntries) {
                structuredEntries.removeFirst()
            }
            structuredEntries.addLast(entry)
        }
        return entry
    }

    internal fun formatLogMessage(
        event: LogEvent,
        attributes: Map<String, LogAttributeValue> = emptyMap(),
        throwable: Throwable? = null,
    ): String {
        val rawFormatted =
            buildString {
                append("event=").append(event.code)
                for ((rawKey, attrValue) in attributes) {
                    val safeKey = sanitizeAttributeKey(rawKey)
                    val rendered =
                        if (isForbiddenAttributeKey(rawKey)) {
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

    override fun recordClassification(
        decision: ClassificationDecision,
        latencyMicros: Long,
    ) {
        val entry = buildClassificationEntry(decision, latencyMicros)
        synchronized(bufferLock) {
            if (buffer.size >= maxClassificationEntries) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
        }
    }

    override fun recordClassificationBatch(
        decisions: List<ClassificationDecision>,
        latencyMicrosPerItem: Long,
    ) {
        if (decisions.isEmpty()) return
        val startIndex = (decisions.size - maxClassificationEntries).coerceAtLeast(0)
        val count = decisions.size - startIndex
        val entries = ArrayList<ClassificationAuditLogEntry>(count)
        for (i in startIndex until decisions.size) {
            entries.add(buildClassificationEntry(decisions[i], latencyMicrosPerItem))
        }
        synchronized(bufferLock) {
            val overflow = (buffer.size + entries.size) - maxClassificationEntries
            if (overflow > 0) {
                if (overflow >= buffer.size) {
                    buffer.clear()
                } else {
                    repeat(overflow) { buffer.removeFirst() }
                }
            }
            for (entry in entries) {
                buffer.addLast(entry)
            }
        }
    }

    private fun buildClassificationEntry(
        decision: ClassificationDecision,
        latencyMicros: Long,
    ): ClassificationAuditLogEntry {
        val rawHash = decision.normalizedTemplateHash
        val safeHash =
            if (rawHash.isEmpty()) {
                ClassificationAuditLogEntry.OMITTED_TEMPLATE_HASH
            } else {
                ClassificationAuditLogEntry.sanitizeHexHash(rawHash)
            }
        return ClassificationAuditLogEntry(
            category = decision.category,
            traiSuffix = decision.traiHeader.suffix,
            winningRuleId = ClassificationAuditLogEntry.sanitizeId(decision.winningRuleId),
            rulePackVersion = ClassificationAuditLogEntry.sanitizeId(decision.rulePackVersion),
            transactionScoreRounded = ClassificationAuditLogEntry.formatScoreTwoDecimals(decision.transactionScore),
            promotionScoreRounded = ClassificationAuditLogEntry.formatScoreTwoDecimals(decision.promotionScore),
            normalizedTemplateHash = safeHash,
            phishingFlagged = decision.phishingBanner != null,
            passbookEligible = decision.passbookEligible,
            latencyMicros = latencyMicros.coerceAtLeast(0L),
        )
    }

    override fun entries(): List<ClassificationAuditLogEntry> = synchronized(bufferLock) { buffer.toList() }

    override fun formattedLines(): List<String> {
        val snapshot = synchronized(bufferLock) { buffer.toList() }
        return snapshot.map { SensitiveDataRedactor.scrubDiagnosticLine(it.formatLine()) }
    }

    override fun clear() {
        synchronized(bufferLock) { buffer.clear() }
        synchronized(structuredLock) { structuredEntries.clear() }
        synchronized(runtimeLogLock) { runtimeLogs.clear() }
    }

    internal fun sanitizeTag(tag: String): String = tag.take(MAX_LOGCAT_TAG_LENGTH)

    companion object {
        const val DEFAULT_MAX_CLASSIFICATION_ENTRIES = 500
        const val DEFAULT_MAX_STRUCTURED_ENTRIES = 500
        const val DEFAULT_MAX_RUNTIME_LOG_ENTRIES = 500
        private const val STRUCTURED_TAG = "MySMSApp"
        private const val MAX_LOGCAT_TAG_LENGTH = 23
        private val UNSAFE_KEY_CHARS_REGEX = Regex("[^A-Za-z0-9_.-]")
        private val FORBIDDEN_ATTR_KEY_FRAGMENTS =
            listOf(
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

        private fun sanitizeAttributeKey(rawKey: String): String {
            val cleaned = rawKey.replace(UNSAFE_KEY_CHARS_REGEX, "_").take(32)
            return cleaned.ifEmpty { "attr" }
        }

        private fun sanitizeIdentifier(raw: String): String = raw.replace(UNSAFE_KEY_CHARS_REGEX, "_").take(64).ifEmpty { "Throwable" }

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
