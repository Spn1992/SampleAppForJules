package com.mysmsapp.privatesms.core.model

/**
 * Identifies the functional role of a Hilt-multibound intelligence plugin.
 */
enum class IntelligencePluginKind {
    CLASSIFIER,
    OTP_EXTRACTOR,
    REMINDER_EXTRACTOR,
    PASSBOOK_EXTRACTOR,
    SCAM_DETECTOR,
}

/**
 * Base contract for all offline, versioned on-device intelligence plugins.
 * Per-message `(messageId, pluginId, rulePackVersion)` stamps are persisted in SQLCipher so
 * bumping a single rule pack triggers targeted background re-indexing without wiping derived data.
 */
interface VersionedIntelligencePlugin {
    val pluginId: String
    val rulePackVersion: String
    val kind: IntelligencePluginKind
}

/**
 * Deterministic OTP card extracted offline from an SMS message.
 * Never logged in plaintext and never auto-copied to the clipboard.
 */
data class OtpCardModel(
    val messageId: String,
    val code: String,
    val serviceName: String,
    val senderAddress: String,
    val timestampEpochMs: Long,
    val expiresAtEpochMs: Long,
    val ruleId: String,
    val rulePackVersion: String,
)

/**
 * Unified Smart Reminder categories matching SPEC.md Section 4.5.
 */
enum class GeneralSmartReminderCategory(val displayLabel: String) {
    AUTOPAY("AutoPay"),
    BILL("Bill"),
    TRAIN_PNR("Train PNR"),
    FLIGHT("Flight"),
    DELIVERY("Delivery"),
    APPOINTMENT("Appointment"),
}

/**
 * Multi-category Smart Reminder derived offline from versioned JSON rule packs
 * or synced from RBI 24-hour AutoPay pre-debit notices.
 */
data class GeneralSmartReminder(
    val reminderId: String,
    val sourceSmsId: String,
    val category: GeneralSmartReminderCategory,
    val title: String,
    val provider: String,
    val dueAtEpochMillis: Long,
    val amountPaise: Long? = null,
    val pnrOrRef: String? = null,
    val secondaryInfo: String? = null,
    val state: String = "ACTIVE",
    val ruleId: String,
    val rulePackVersion: String,
    val linkedTransactionId: String? = null,
    val accountLast4: String? = null,
    val umnOrMandateRef: String? = null,
)

/**
 * Severity levels for on-device Scam Shield signals (SPEC.md Section 4.9).
 */
enum class ScamSeverity {
    NONE,
    LOW,
    MEDIUM,
    HIGH,
}

/**
 * Deterministic phishing / impersonation / suspicious-link warning produced offline by Scam Shield.
 */
data class ScamSignalResult(
    val messageId: String,
    val severity: ScamSeverity,
    val categoryLabel: String,
    val title: String,
    val explanation: String,
    val matchedRuleIds: List<String>,
    val unknownSenderLinksDisabled: Boolean,
    val extractedUrls: List<String>,
    val rulePackVersion: String,
)
