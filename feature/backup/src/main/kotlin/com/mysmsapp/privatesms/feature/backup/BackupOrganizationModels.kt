package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.common.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContact
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.validateAndCanonicalizeVaultContactAddress
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import com.mysmsapp.privatesms.core.model.decodeAccountReconciliationCheckpoints
import com.mysmsapp.privatesms.core.model.decodeSavedFilterPresets
import com.mysmsapp.privatesms.core.model.encodeAccountReconciliationCheckpoints
import com.mysmsapp.privatesms.core.model.encodeSavedFilterPresets
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeMetadataKeys
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/**
 * Explicit allowlist of non-sensitive `app_metadata` keys eligible for `PSMSBK01` backup export and
 * restore. Security-sensitive keys (passphrases, recovery keys, SQLCipher keys, OAuth tokens, PIN
 * hashes, or any unknown key) are strictly excluded on both export and restore.
 */
object BackupSettingsAllowlist {
    const val SIM_SIGNATURE_KEY_PREFIX: String = "sms_signature_sim_"
    const val PROMO_OPT_OUT_KEY_PREFIX: String = "promo_opt_out:"
    const val GROUP_CUSTOM_NAME_KEY_PREFIX: String = "group_custom_name:"
    const val CHAT_THEME_COLOR_KEY_PREFIX: String = "chat_theme_color:"
    const val CHAT_WALLPAPER_KEY_PREFIX: String = "chat_wallpaper:"
    const val CHAT_REPEAT_INTERVAL_KEY_PREFIX: String = "chat_repeat_interval_minutes:"
    const val THREAD_SIM_KEY_PREFIX: String = "thread_sim:"
    const val THREAD_SIGNATURE_KEY_PREFIX: String = SmsSignatureResolver.KEY_THREAD_SIGNATURE_PREFIX
    const val COMPOSE_SAVED_RECIPIENT_LISTS_KEY: String = "compose_saved_recipient_lists_v1"
    const val AUTO_REMIND_BOOKMARKED_OFFERS_KEY: String = "auto_remind_bookmarked_offers"
    const val VAULT_DISCREET_NOTIFICATIONS_ENABLED_KEY: String = "vault_discreet_notifications_enabled"
    const val VAULT_DISCREET_NOTIFICATION_LABEL_KEY: String = "vault_discreet_notification_label"
    const val VAULT_PRE_REGISTERED_CONTACTS_KEY: String =
        VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS
    const val NOTIFICATION_REPEAT_UNREAD_INTERVAL_MINUTES_KEY: String = "notification_repeat_unread_interval_minutes"
    const val NOTIFICATION_REPEAT_UNREAD_MAX_COUNT_KEY: String = "notification_repeat_unread_max_count"
    const val NOTIFICATION_QUIET_HOURS_START_MINUTES_KEY: String = "notification_quiet_hours_start_minutes"
    const val NOTIFICATION_QUIET_HOURS_END_MINUTES_KEY: String = "notification_quiet_hours_end_minutes"
    const val MIN_QUIET_HOURS_MINUTES: Int = 0
    const val MAX_QUIET_HOURS_MINUTES: Int = 1439
    const val MIN_REPEAT_UNREAD_INTERVAL_MINUTES: Int = 0
    const val MAX_REPEAT_UNREAD_INTERVAL_MINUTES: Int = 60
    const val MIN_REPEAT_UNREAD_MAX_COUNT: Int = 1
    const val MAX_REPEAT_UNREAD_MAX_COUNT: Int = 10
    val QUIET_HOURS_MINUTES_RANGE: IntRange = MIN_QUIET_HOURS_MINUTES..MAX_QUIET_HOURS_MINUTES
    val REPEAT_UNREAD_INTERVAL_MINUTES_RANGE: IntRange =
        MIN_REPEAT_UNREAD_INTERVAL_MINUTES..MAX_REPEAT_UNREAD_INTERVAL_MINUTES
    val REPEAT_UNREAD_MAX_COUNT_RANGE: IntRange = MIN_REPEAT_UNREAD_MAX_COUNT..MAX_REPEAT_UNREAD_MAX_COUNT
    const val PASSBOOK_CUSTOM_CATEGORIES_KEY: String = "passbook_custom_categories_json"
    const val PASSBOOK_MERCHANT_CATEGORY_RULES_KEY: String = "passbook_merchant_category_rules_json"
    const val PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY: String =
        PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY
    const val PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY: String =
        PassbookLocalMetadataJsonCodec.METADATA_KEY_CASH_WALLET_OPENING_BALANCE
    const val PASSBOOK_OFFLINE_FX_RATES_KEY: String =
        PassbookLocalMetadataJsonCodec.METADATA_KEY_OFFLINE_FX_RATES
    const val PASSBOOK_RECONCILIATION_CHECKPOINTS_KEY: String =
        PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS
    const val PASSBOOK_SAVED_FILTER_PRESETS_KEY: String =
        PassbookLocalMetadataJsonCodec.METADATA_KEY_SAVED_FILTER_PRESETS
    const val PASSBOOK_HIDE_BALANCES_DEFAULT_KEY: String = "passbook_hide_balances_default"
    const val PASSBOOK_BUDGET_ALERT_NOTIFICATIONS_ENABLED_KEY: String = "passbook_budget_alert_notifications_enabled"
    const val PASSBOOK_BUDGET_WARNING_THRESHOLDS_KEY: String = "passbook_budget_warning_thresholds_v1"
    const val PASSBOOK_RECURRING_RENEWAL_ALERTS_ENABLED_KEY: String = "passbook_recurring_renewal_alerts_enabled"
    const val PASSBOOK_RECURRING_RENEWAL_DEFAULT_LEAD_DAYS_KEY: String = "passbook_recurring_renewal_default_lead_days"
    const val MIN_PASSBOOK_RECURRING_RENEWAL_LEAD_DAYS: Int = 0
    const val MAX_PASSBOOK_RECURRING_RENEWAL_LEAD_DAYS: Int = 30
    val PASSBOOK_RECURRING_RENEWAL_LEAD_DAYS_RANGE: IntRange =
        MIN_PASSBOOK_RECURRING_RENEWAL_LEAD_DAYS..MAX_PASSBOOK_RECURRING_RENEWAL_LEAD_DAYS
    const val RETENTION_KEEP_UNREAD_KEY: String = "retention_keep_unread"
    const val RETENTION_RECYCLE_BIN_WINDOW_KEY: String = "retention_recycle_bin_window"
    const val INCOGNITO_KEYBOARD_ENABLED_KEY: String = "incognito_keyboard_enabled"
    const val NOTIFICATION_ACTION_SLOT_1_KEY: String = "notification_action_slot_1"
    const val NOTIFICATION_ACTION_SLOT_2_KEY: String = "notification_action_slot_2"
    const val NOTIFICATION_ACTION_SLOT_3_KEY: String = "notification_action_slot_3"
    const val NOTIFICATION_SHADE_MUTE_DURATION_KEY: String = "notification_shade_mute_duration"
    const val INBOX_SORT_MODE_KEY: String = "pref_inbox_sort_mode"

    val PASSBOOK_METADATA_KEYS: Set<String> =
        setOf(
            PASSBOOK_CUSTOM_CATEGORIES_KEY,
            PASSBOOK_MERCHANT_CATEGORY_RULES_KEY,
            PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY,
            PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY,
            PASSBOOK_OFFLINE_FX_RATES_KEY,
            PASSBOOK_RECONCILIATION_CHECKPOINTS_KEY,
            PASSBOOK_SAVED_FILTER_PRESETS_KEY,
            PASSBOOK_HIDE_BALANCES_DEFAULT_KEY,
            PASSBOOK_BUDGET_ALERT_NOTIFICATIONS_ENABLED_KEY,
            PASSBOOK_BUDGET_WARNING_THRESHOLDS_KEY,
            PASSBOOK_RECURRING_RENEWAL_ALERTS_ENABLED_KEY,
            PASSBOOK_RECURRING_RENEWAL_DEFAULT_LEAD_DAYS_KEY,
        )

    val VAULT_METADATA_KEYS: Set<String> =
        setOf(
            VAULT_DISCREET_NOTIFICATIONS_ENABLED_KEY,
            VAULT_DISCREET_NOTIFICATION_LABEL_KEY,
            VAULT_PRE_REGISTERED_CONTACTS_KEY,
        )

    val ALLOWED_KEYS: Set<String> =
        setOf(
            "default_inbox_tab",
            "retention_otp_window",
            "retention_promotions_window",
            "retention_blocked_window",
            "retention_spam_window",
            RETENTION_KEEP_UNREAD_KEY,
            RETENTION_RECYCLE_BIN_WINDOW_KEY,
            "inbox_swipe_left_action",
            "inbox_swipe_right_action",
            "inbox_swipe_left_override",
            "inbox_swipe_right_override",
            "conversation_double_tap_action",
            "blocking_quarantine_unknown_senders",
            "sms_delivery_reports_enabled",
            "whole_app_flag_secure_enabled",
            INCOGNITO_KEYBOARD_ENABLED_KEY,
            "sms_signature_enabled",
            "sms_signature_global",
            "otp_clipboard_auto_clear_seconds",
            "notification_preview_privacy_mode",
            "notification_hide_sensitive_previews",
            NOTIFICATION_REPEAT_UNREAD_INTERVAL_MINUTES_KEY,
            NOTIFICATION_REPEAT_UNREAD_MAX_COUNT_KEY,
            "notification_per_sim_channels_enabled",
            "notification_quiet_hours_enabled",
            NOTIFICATION_QUIET_HOURS_START_MINUTES_KEY,
            NOTIFICATION_QUIET_HOURS_END_MINUTES_KEY,
            "notification_quiet_hours_days_csv",
            "notification_quiet_hours_delivery_mode",
            "notification_quiet_hours_allow_otp",
            "notification_quiet_hours_allow_vip",
            NOTIFICATION_ACTION_SLOT_1_KEY,
            NOTIFICATION_ACTION_SLOT_2_KEY,
            NOTIFICATION_ACTION_SLOT_3_KEY,
            NOTIFICATION_SHADE_MUTE_DURATION_KEY,
            DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME,
            "mms_auto_download_enabled",
            "mms_auto_download_roaming_enabled",
            "multi_recipient_send_mode",
            "sms_simple_characters_enabled",
            "chat_font_size_option",
            "chat_font_scale",
            "custom_quick_replies_v1",
            "search_history_enabled",
            "search_saved_presets_v1",
            "pref_show_iphone_reactions_as_emoji",
            "pref_unanswered_nudges_enabled",
            "pref_inbox_preview_lines",
            INBOX_SORT_MODE_KEY,
            KEY_KEEP_ARCHIVED_CHATS_ARCHIVED,
            "long_sms_to_mms_mode",
            "long_sms_to_mms_custom_threshold",
            "sms_send_delay_seconds",
            "enter_key_sends_message",
            "theme_preference",
            "dynamic_color",
            "recent_otp_expiry_minutes",
            PASSBOOK_CUSTOM_CATEGORIES_KEY,
            PASSBOOK_MERCHANT_CATEGORY_RULES_KEY,
            PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY,
            PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY,
            PASSBOOK_OFFLINE_FX_RATES_KEY,
            PASSBOOK_RECONCILIATION_CHECKPOINTS_KEY,
            PASSBOOK_SAVED_FILTER_PRESETS_KEY,
            PASSBOOK_HIDE_BALANCES_DEFAULT_KEY,
            PASSBOOK_BUDGET_ALERT_NOTIFICATIONS_ENABLED_KEY,
            PASSBOOK_BUDGET_WARNING_THRESHOLDS_KEY,
            PASSBOOK_RECURRING_RENEWAL_ALERTS_ENABLED_KEY,
            PASSBOOK_RECURRING_RENEWAL_DEFAULT_LEAD_DAYS_KEY,
            COMPOSE_SAVED_RECIPIENT_LISTS_KEY,
            AUTO_REMIND_BOOKMARKED_OFFERS_KEY,
        ) + VAULT_METADATA_KEYS + AwayModeMetadataKeys.ALL_SETTING_KEYS

    fun isAllowedKey(key: String): Boolean =
        key in ALLOWED_KEYS ||
            (key.startsWith(SIM_SIGNATURE_KEY_PREFIX) && key.substring(SIM_SIGNATURE_KEY_PREFIX.length).toIntOrNull() != null) ||
            isAllowedPromoOptOutKey(key)

    fun canonicalizeKey(key: String): String {
        if (!key.startsWith(PROMO_OPT_OUT_KEY_PREFIX)) return key
        val rawSenderKey = key.substring(PROMO_OPT_OUT_KEY_PREFIX.length)
        val canonicalSenderKey = PromoOptOutClassifier.normalizeSenderKey(rawSenderKey)
        return if (canonicalSenderKey.isNotEmpty()) {
            "$PROMO_OPT_OUT_KEY_PREFIX$canonicalSenderKey"
        } else {
            key
        }
    }

    fun normalizeAllowedValue(
        key: String,
        value: String,
    ): String? {
        if (!isAllowedKey(key)) return null
        if (key.startsWith(PROMO_OPT_OUT_KEY_PREFIX)) {
            return normalizePromoOptOutAllowedValue(value)
        }
        if (key in PASSBOOK_COMPLEX_VALUE_KEYS) {
            return normalizePassbookAllowedValue(key = key, value = value)
        }
        return when (key) {
            NOTIFICATION_QUIET_HOURS_START_MINUTES_KEY,
            NOTIFICATION_QUIET_HOURS_END_MINUTES_KEY,
            -> normalizeIntInRange(value = value, validRange = QUIET_HOURS_MINUTES_RANGE)
            NOTIFICATION_REPEAT_UNREAD_INTERVAL_MINUTES_KEY ->
                normalizeIntInRange(value = value, validRange = REPEAT_UNREAD_INTERVAL_MINUTES_RANGE)
            NOTIFICATION_REPEAT_UNREAD_MAX_COUNT_KEY ->
                normalizeIntInRange(value = value, validRange = REPEAT_UNREAD_MAX_COUNT_RANGE)
            RETENTION_KEEP_UNREAD_KEY,
            INCOGNITO_KEYBOARD_ENABLED_KEY,
            PASSBOOK_HIDE_BALANCES_DEFAULT_KEY,
            PASSBOOK_BUDGET_ALERT_NOTIFICATIONS_ENABLED_KEY,
            PASSBOOK_RECURRING_RENEWAL_ALERTS_ENABLED_KEY,
            AUTO_REMIND_BOOKMARKED_OFFERS_KEY,
            KEY_KEEP_ARCHIVED_CHATS_ARCHIVED,
            "enter_key_sends_message",
            AwayModeMetadataKeys.KEY_ENABLED,
            AwayModeMetadataKeys.KEY_PAUSE_WHILE_ROAMING,
            AwayModeMetadataKeys.KEY_CARRIER_COST_ACKNOWLEDGED,
            -> normalizeBooleanValue(value)
            "conversation_double_tap_action" ->
                ConversationDoubleTapAction.entries
                    .firstOrNull { it.name.equals(value.trim(), ignoreCase = true) }
                    ?.name
            RETENTION_RECYCLE_BIN_WINDOW_KEY -> normalizeRecycleBinRetentionWindow(value)
            INBOX_SORT_MODE_KEY -> InboxSortMode.fromStorageValue(value).storageValue
            VAULT_PRE_REGISTERED_CONTACTS_KEY ->
                VaultPreRegisteredContactsBackupCodec.normalize(value)
            VAULT_DISCREET_NOTIFICATION_LABEL_KEY,
            NOTIFICATION_ACTION_SLOT_1_KEY,
            NOTIFICATION_ACTION_SLOT_2_KEY,
            NOTIFICATION_ACTION_SLOT_3_KEY,
            NOTIFICATION_SHADE_MUTE_DURATION_KEY,
            -> value.trim().takeIf { it.isNotEmpty() }
            else -> normalizeAwayModeOrDefaultValue(key = key, value = value)
        }
    }

    private val PASSBOOK_COMPLEX_VALUE_KEYS: Set<String> =
        setOf(
            PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY,
            PASSBOOK_RECURRING_RENEWAL_DEFAULT_LEAD_DAYS_KEY,
            PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY,
            PASSBOOK_OFFLINE_FX_RATES_KEY,
            PASSBOOK_RECONCILIATION_CHECKPOINTS_KEY,
            PASSBOOK_SAVED_FILTER_PRESETS_KEY,
            PASSBOOK_BUDGET_WARNING_THRESHOLDS_KEY,
        )

    private fun normalizePassbookAllowedValue(
        key: String,
        value: String,
    ): String? =
        when (key) {
            PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY -> {
                val minDay = PassbookLocalMetadataJsonCodec.MIN_FINANCIAL_MONTH_START_DAY
                val maxDay = PassbookLocalMetadataJsonCodec.MAX_FINANCIAL_MONTH_START_DAY
                normalizeIntInRange(value = value, validRange = minDay..maxDay)
            }
            PASSBOOK_RECURRING_RENEWAL_DEFAULT_LEAD_DAYS_KEY ->
                normalizeIntInRange(value = value, validRange = PASSBOOK_RECURRING_RENEWAL_LEAD_DAYS_RANGE)
            PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY ->
                PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(value)?.let { decoded ->
                    PassbookLocalMetadataJsonCodec.encodeCashWalletOpeningBalance(decoded).takeIf { it.isNotEmpty() }
                }
            PASSBOOK_OFFLINE_FX_RATES_KEY ->
                PassbookLocalMetadataJsonCodec
                    .decodeOfflineFxRates(value)
                    .takeIf { it.isNotEmpty() }
                    ?.let { PassbookLocalMetadataJsonCodec.encodeOfflineFxRates(it) }
            PASSBOOK_RECONCILIATION_CHECKPOINTS_KEY ->
                PassbookLocalMetadataJsonCodec
                    .decodeAccountReconciliationCheckpoints(value)
                    .takeIf { it.isNotEmpty() }
                    ?.let { PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(it) }
            PASSBOOK_SAVED_FILTER_PRESETS_KEY ->
                PassbookLocalMetadataJsonCodec
                    .decodeSavedFilterPresets(value)
                    .takeIf { it.isNotEmpty() }
                    ?.let { PassbookLocalMetadataJsonCodec.encodeSavedFilterPresets(it) }
            PASSBOOK_BUDGET_WARNING_THRESHOLDS_KEY ->
                PassbookBudgetWarningThresholdsBackupCodec.normalize(value)
            else -> null
        }

    private fun normalizeBooleanValue(value: String): String? =
        value
            .trim()
            .lowercase()
            .toBooleanStrictOrNull()
            ?.toString()

    private fun normalizeRecycleBinRetentionWindow(value: String): String? {
        val trimmed = value.trim()
        val matched =
            if (trimmed.isEmpty()) {
                null
            } else {
                RecycleBinRetentionWindow.entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
                    ?: trimmed.toIntOrNull()?.let { parsedDays ->
                        RecycleBinRetentionWindow.entries.firstOrNull { it.days == parsedDays }
                    }
            }
        return matched?.name
    }

    private fun normalizeIntInRange(
        value: String,
        validRange: IntRange,
    ): String? {
        val parsed = value.trim().toIntOrNull() ?: return null
        return if (parsed in validRange) parsed.toString() else null
    }

    private val BACKUP_ELIGIBLE_WALLPAPER_KINDS: Set<String> = setOf("SOLID", "GRADIENT", "PATTERN")
    private val SAFE_WALLPAPER_PRESET_ID_REGEX = Regex("^[A-Z0-9_]{1,40}$")
    private const val MIN_WALLPAPER_DIM_AMOUNT: Double = 0.0
    private const val MAX_WALLPAPER_DIM_AMOUNT: Double = 0.75
    private const val DEFAULT_WALLPAPER_DIM_AMOUNT: Double = 0.35

    /**
     * Validates and normalizes a per-thread `chat_wallpaper:<key>` JSON value for backup export or
     * restore. Only offline preset kinds (`SOLID`, `GRADIENT`, `PATTERN`) are eligible; device-local
     * custom `PHOTO` paths and malformed payloads return `null` and are excluded.
     */
    @Suppress("TooGenericExceptionCaught")
    fun normalizeBackupWallpaperValue(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val obj = Json.parseToJsonElement(trimmed).jsonObject
            val kind =
                obj["kind"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.trim()
                    ?.uppercase() ?: return null
            if (kind !in BACKUP_ELIGIBLE_WALLPAPER_KINDS) return null
            val presetId =
                obj["presetId"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.trim()
                    ?.uppercase() ?: return null
            if (!SAFE_WALLPAPER_PRESET_ID_REGEX.matches(presetId)) return null
            val dimInDark = obj["dimInDarkTheme"]?.jsonPrimitive?.booleanOrNull ?: true
            val rawDim = obj["dimAmount"]?.jsonPrimitive?.doubleOrNull ?: DEFAULT_WALLPAPER_DIM_AMOUNT
            val clampedDim =
                if (rawDim.isFinite()) {
                    rawDim.coerceIn(MIN_WALLPAPER_DIM_AMOUNT, MAX_WALLPAPER_DIM_AMOUNT)
                } else {
                    DEFAULT_WALLPAPER_DIM_AMOUNT
                }
            val roundedDim = (clampedDim * 100.0).roundToInt() / 100.0
            buildJsonObject {
                put("v", 1)
                put("kind", kind)
                put("presetId", presetId)
                put("dimInDarkTheme", dimInDark)
                put("dimAmount", roundedDim)
            }.toString()
        } catch (_: Exception) {
            null
        }
    }

    fun normalizeConversationSignatureOverrideValue(value: String): String? =
        SmsSignatureResolver.serializeConversationOverride(
            SmsSignatureResolver.parseConversationOverride(value),
        )

    fun filterAllowed(entries: Map<String, String>): Map<String, String> {
        val result = LinkedHashMap<String, String>(entries.size)
        val promoSourceIsCanonical = HashMap<String, Boolean>()
        val promoTimestampByKey = HashMap<String, Long>()
        for ((key, value) in entries) {
            val normalized = normalizeAllowedValue(key, value) ?: continue
            val canonicalKey = canonicalizeKey(key)
            if (!canonicalKey.startsWith(PROMO_OPT_OUT_KEY_PREFIX)) {
                result[canonicalKey] = normalized
                continue
            }
            val isExactCanonical = key == canonicalKey
            val timestamp = parsePromoOptOutPayload(normalized)?.optedOutAtEpochMillis ?: -1L
            val existing = result[canonicalKey]
            val existingIsCanonical = promoSourceIsCanonical[canonicalKey] == true
            val existingTimestamp = promoTimestampByKey[canonicalKey] ?: -1L
            val shouldReplace =
                existing == null ||
                    (isExactCanonical && !existingIsCanonical) ||
                    (isExactCanonical == existingIsCanonical && timestamp > existingTimestamp)
            if (shouldReplace) {
                result[canonicalKey] = normalized
                promoSourceIsCanonical[canonicalKey] = isExactCanonical
                promoTimestampByKey[canonicalKey] = timestamp
            }
        }
        return result
    }
}

private object PassbookBudgetWarningThresholdsBackupCodec {
    private const val MIN_WARNING_THRESHOLD_PERCENT: Int = 10
    private const val MAX_WARNING_THRESHOLD_PERCENT: Int = 99
    private const val DEFAULT_WARNING_THRESHOLD_PERCENT: Int = 80
    private val VALID_WARNING_THRESHOLD_RANGE: IntRange =
        MIN_WARNING_THRESHOLD_PERCENT..MAX_WARNING_THRESHOLD_PERCENT

    fun normalize(rawJson: String): String? {
        val jsonObject = parseJsonObject(rawJson) ?: return null
        val normalized = sortedMapOf<String, Int>()
        for ((rawKey, rawValue) in jsonObject) {
            if (rawKey.isBlank()) continue
            val percent = parseValidPercent(rawValue) ?: continue
            val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(rawKey)
            if (canonicalScopeKey.isNotBlank()) {
                normalized[canonicalScopeKey] = percent
            }
        }
        return if (normalized.isEmpty()) null else encode(normalized)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun parseJsonObject(rawJson: String): JsonObject? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        return try {
            Json.parseToJsonElement(trimmed) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    private fun parseValidPercent(rawValue: JsonElement): Int? {
        val primitive = rawValue as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        val percent = primitive.intOrNull ?: return null
        return percent.takeIf { it in VALID_WARNING_THRESHOLD_RANGE && it != DEFAULT_WARNING_THRESHOLD_PERCENT }
    }

    private fun encode(normalized: Map<String, Int>): String =
        buildJsonObject {
            for ((scopeKey, percent) in normalized) {
                put(scopeKey, percent)
            }
        }.toString()
}

private const val MAX_PROMO_OPT_OUT_SENDER_KEY_LENGTH: Int = 64
private const val MAX_PROMO_OPT_OUT_RAW_SENDER_LENGTH: Int = 128
private const val MAX_PROMO_OPT_OUT_PAYLOAD_LENGTH: Int = 512
private val PROMO_OPT_OUT_ALLOWED_FIELDS: Set<String> =
    setOf("rawSender", "mode", "optedOutAtEpochMillis")

private data class ParsedPromoOptOutPayload(
    val rawSender: String,
    val mode: PromoOptOutMode,
    val optedOutAtEpochMillis: Long,
)

private fun isAllowedPromoOptOutKey(key: String): Boolean {
    if (!key.startsWith(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX)) return false
    val rawSenderKey = key.substring(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX.length)
    val isSafeSuffix =
        rawSenderKey.isNotEmpty() &&
            rawSenderKey == rawSenderKey.trim() &&
            rawSenderKey.length <= MAX_PROMO_OPT_OUT_SENDER_KEY_LENGTH &&
            rawSenderKey.none { it.isISOControl() }
    return isSafeSuffix && PromoOptOutClassifier.normalizeSenderKey(rawSenderKey).isNotEmpty()
}

private fun normalizePromoOptOutAllowedValue(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty() || trimmed.length > MAX_PROMO_OPT_OUT_PAYLOAD_LENGTH) return null
    val parsed = parsePromoOptOutPayload(trimmed) ?: return null
    return buildJsonObject {
        put("rawSender", parsed.rawSender)
        put("mode", parsed.mode.name)
        put("optedOutAtEpochMillis", parsed.optedOutAtEpochMillis)
    }.toString()
}

@Suppress("TooGenericExceptionCaught")
private fun parsePromoOptOutPayload(trimmed: String): ParsedPromoOptOutPayload? {
    val obj =
        try {
            Json.parseToJsonElement(trimmed) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
    if (obj.keys.any { it !in PROMO_OPT_OUT_ALLOWED_FIELDS }) return null

    val rawSender = parsePromoOptOutRawSender(obj) ?: return null
    val mode = parsePromoOptOutMode(obj) ?: return null
    val optedOutAtEpochMillis = parsePromoOptOutTimestamp(obj) ?: return null

    return ParsedPromoOptOutPayload(
        rawSender = rawSender,
        mode = mode,
        optedOutAtEpochMillis = optedOutAtEpochMillis,
    )
}

private fun parsePromoOptOutRawSender(obj: JsonObject): String? {
    val primitive = obj["rawSender"] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    val rawSender = primitive.content.trim()
    val isValid =
        rawSender.isNotEmpty() &&
            rawSender.length <= MAX_PROMO_OPT_OUT_RAW_SENDER_LENGTH &&
            rawSender.none { it.isISOControl() }
    return rawSender.takeIf { isValid }
}

private fun parsePromoOptOutMode(obj: JsonObject): PromoOptOutMode? {
    val primitive = obj["mode"] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    val modeName = primitive.content.trim()
    return PromoOptOutMode.entries.firstOrNull { it.name == modeName }
}

private fun parsePromoOptOutTimestamp(obj: JsonObject): Long? {
    val primitive = obj["optedOutAtEpochMillis"] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val timestamp = primitive.longOrNull ?: return null
    return timestamp.takeIf { it >= 0L }
}

internal object VaultPreRegisteredContactsBackupCodec {
    private const val FIELD_NORMALIZED_ADDRESS = "normalizedAddress"
    private const val FIELD_DISPLAY_ADDRESS = "displayAddress"
    private const val FIELD_DISPLAY_NAME = "displayName"
    private const val FIELD_CREATED_AT_MILLIS = "createdAtMillis"

    fun normalize(rawJson: String): String? {
        val parsed = parse(rawJson)
        return if (parsed.isEmpty()) null else encode(parsed)
    }

    fun merge(
        existingJson: String?,
        restoredJson: String,
    ): String? {
        val existing = parse(existingJson)
        val restored = parse(restoredJson)
        if (existing.isEmpty() && restored.isEmpty()) return null
        val merged = LinkedHashMap<String, VaultPreRegisteredContact>(existing.size + restored.size)
        for (contact in existing) {
            merged[contact.normalizedAddress] = contact
        }
        for (contact in restored) {
            if (contact.normalizedAddress !in merged) {
                merged[contact.normalizedAddress] = contact
            }
        }
        return encode(merged.values.sortedByDescending { it.createdAtMillis })
    }

    @Suppress("TooGenericExceptionCaught")
    fun parse(rawJson: String?): List<VaultPreRegisteredContact> {
        val trimmed = rawJson?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyList()
        val array =
            try {
                Json.parseToJsonElement(trimmed) as? JsonArray
            } catch (_: Exception) {
                null
            } ?: return emptyList()
        val byNormalized = LinkedHashMap<String, VaultPreRegisteredContact>(array.size)
        for (element in array) {
            val contact = parseEntry(element as? JsonObject ?: continue) ?: continue
            if (contact.normalizedAddress !in byNormalized) {
                byNormalized[contact.normalizedAddress] = contact
            }
        }
        return byNormalized.values.sortedByDescending { it.createdAtMillis }
    }

    fun encode(contacts: List<VaultPreRegisteredContact>): String =
        buildJsonArray {
            for (contact in contacts) {
                add(
                    buildJsonObject {
                        put(FIELD_NORMALIZED_ADDRESS, contact.normalizedAddress)
                        put(FIELD_DISPLAY_ADDRESS, contact.displayAddress)
                        contact.displayName?.let { put(FIELD_DISPLAY_NAME, it) }
                        put(FIELD_CREATED_AT_MILLIS, contact.createdAtMillis)
                    },
                )
            }
        }.toString()

    private fun parseEntry(obj: JsonObject): VaultPreRegisteredContact? {
        val rawNormalized =
            (obj[FIELD_NORMALIZED_ADDRESS] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                .orEmpty()
        val (canonical, validationError) = validateAndCanonicalizeVaultContactAddress(rawNormalized)
        if (validationError != null || canonical == null) return null
        val displayAddress =
            (obj[FIELD_DISPLAY_ADDRESS] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it.none { ch -> ch.isISOControl() } }
                ?: canonical
        val displayName =
            (obj[FIELD_DISPLAY_NAME] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it.none { ch -> ch.isISOControl() } }
        val createdAtMillis =
            (obj[FIELD_CREATED_AT_MILLIS] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.longOrNull
                ?.coerceAtLeast(0L)
                ?: 0L
        return VaultPreRegisteredContact(
            normalizedAddress = canonical,
            displayAddress = displayAddress,
            displayName = displayName,
            createdAtMillis = createdAtMillis,
        )
    }
}

@Serializable
data class ScopedSenderRuleBackupRecord(
    val ruleId: String,
    val normalizedSender: String,
    val displaySender: String,
    val targetCategory: String,
    val scope: String,
    val customFolderName: String? = null,
    val normalizedTemplateHash: String? = null,
    val scopedCompositeKey: String,
    val intentLabelsCsv: String = "",
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    fun toLegacySenderRuleRecord(): SenderRuleRecord =
        SenderRuleRecord(
            senderPattern = normalizedSender,
            targetCategory = targetCategory,
            updatedAtEpochMs = updatedAtEpochMs,
        )
}

@Serializable
data class BlockRuleBackupRecord(
    val ruleId: String,
    val ruleType: String,
    val pattern: String,
    val normalizedPattern: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val isEnabled: Boolean = true,
)

@Serializable
data class KeywordSortingRuleBackupRecord(
    val ruleId: String,
    val keyword: String,
    val targetCategory: String,
    val customFolderName: String? = null,
    val matchMode: String,
    val isEnabled: Boolean = true,
    val priority: Int = 0,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Serializable
data class CustomFolderBackupRecord(
    val folderId: String,
    val displayName: String,
    val normalizedName: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val iconKey: String? = null,
    val accentColorKey: String? = null,
    val sortOrder: Int = 0,
)

@Serializable
data class StarredMessageBackupRecord(
    val messageId: String,
    val starredAtEpochMillis: Long,
    val messageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class PinnedMessageBackupRecord(
    val threadId: Long,
    val messageId: String,
    val previewText: String,
    val messageTimestampEpochMillis: Long,
    val pinnedAtEpochMillis: Long,
    val messageFingerprint: String? = null,
    val protocol: String? = null,
    val normalizedAddressKey: String? = null,
)

@Serializable
data class SingleMessageOverrideBackupRecord(
    val messageId: String,
    val targetCategory: String,
    val customFolderName: String? = null,
    val updatedAtEpochMs: Long,
    val messageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class ThreadTriageStateBackupRecord(
    val threadKey: String,
    val isPinned: Boolean,
    val pinnedAtMillis: Long? = null,
    val isStarred: Boolean = false,
    val isArchived: Boolean = false,
    val isMuted: Boolean = false,
    val updatedAtMillis: Long,
    val normalizedAddressKey: String? = null,
)

@Serializable
data class PassbookTransactionOverrideBackupRecord(
    val transactionId: String,
    val overriddenState: String? = null,
    val overriddenMerchantName: String? = null,
    val updatedAtEpochMillis: Long,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
    val overriddenAmountPaise: Long? = null,
)

@Serializable
data class PassbookCategoryOverrideBackupRecord(
    val transactionId: String,
    val categoryName: String,
    val updatedAtEpochMillis: Long,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class TrustedSenderBackupRecord(
    val trustedId: String,
    val displayAddress: String,
    val normalizedAddress: String,
    val note: String? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class PassbookMonthlyBudgetBackupRecord(
    val scopeKey: String,
    val yearMonth: String,
    val limitPaise: Long,
    val dismissedAlertLevel: String? = null,
    val updatedAtEpochMillis: Long,
    val dismissedYearMonth: String? = null,
    val rolloverPolicy: String = "NONE",
    val rolloverStartYearMonth: String? = null,
)

@Serializable
data class PassbookManualCashExpenseBackupRecord(
    val id: String,
    val merchantName: String,
    val amountPaise: Long,
    val category: String? = null,
    val occurredAtEpochMillis: Long,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = occurredAtEpochMillis,
    val state: String = "POSTED_EXPENSE",
    val direction: String = "DEBIT",
    val accountId: String = PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_ACCOUNT_ID,
    val institution: String = PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_INSTITUTION,
    val accountKind: String = "WALLET",
    val last4: String = PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_LAST4,
    val counterpartyAccountId: String? = null,
    val adjustsManualNetWorthBalance: Boolean = false,
)

@Serializable
data class PassbookCategorySplitBackupRecord(
    val categoryKey: String,
    val amountPaise: Long,
    val note: String = "",
)

@Serializable
data class PassbookTransactionAnnotationBackupRecord(
    val transactionId: String,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = 0L,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
    val excludedFromSpend: Boolean = false,
    val personalSharePaise: Long? = null,
    val categorySplits: List<PassbookCategorySplitBackupRecord> = emptyList(),
    val billedInrOverridePaise: Long? = null,
    val excludeFromSpendOverride: Boolean? = null,
    val reconciliationStatus: String = TransactionReconciliationStatus.UNCLEARED.name,
    val reconciledAtEpochMillis: Long? = null,
)

@Serializable
data class PassbookRefundLinkBackupRecord(
    val refundTransactionId: String,
    val debitTransactionId: String,
    val appliedAmountPaise: Long,
    val updatedAtEpochMillis: Long = 0L,
    val refundSourceMessageFingerprint: String? = null,
    val refundProtocol: String? = null,
    val debitSourceMessageFingerprint: String? = null,
    val debitProtocol: String? = null,
)

interface PassbookRefundLinkBackupDataSource {
    fun passbookRefundLinks(): Flow<PassbookRefundLinkBackupRecord> = emptyFlow()
}

@Serializable
data class PassbookMergedDuplicateLinkBackupRecord(
    val keptTransactionId: String,
    val droppedTransactionId: String,
    val mergedAtEpochMillis: Long = 0L,
    val keptSourceMessageFingerprint: String? = null,
    val keptProtocol: String? = null,
    val droppedSourceMessageFingerprint: String? = null,
    val droppedProtocol: String? = null,
)

@Serializable
data class PassbookDismissedDuplicatePairBackupRecord(
    val firstTransactionId: String,
    val secondTransactionId: String,
    val firstSourceMessageFingerprint: String? = null,
    val firstProtocol: String? = null,
    val secondSourceMessageFingerprint: String? = null,
    val secondProtocol: String? = null,
)

@Serializable
data class PassbookHiddenAccountBackupRecord(
    val accountId: String,
)

@Serializable
data class PassbookAccountNicknameBackupRecord(
    val accountId: String,
    val nickname: String,
)

@Serializable
data class PassbookRecurringCommitmentBackupRecord(
    val merchantKey: String,
    val lifecycleState: String,
    val remainingInstallments: Int? = null,
    val cadenceOverride: String? = null,
    val commitmentKindOverride: String? = null,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class PassbookManualRecurringTemplateBackupRecord(
    val id: String,
    val direction: String = "DEBIT",
    val merchantName: String,
    val amountPaise: Long,
    val categoryKey: String? = null,
    val cadence: String = "MONTHLY",
    val startDateIso: String,
    val endDateIso: String? = null,
    val remainingCount: Int? = null,
    val postingMode: String = "CONFIRM_ON_DUE",
    val lifecycleState: String = "ACTIVE",
    val note: String = "",
    val tagsJson: String = "[]",
    val lastProcessedDueDateIso: String? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class PassbookManualRecurringOccurrenceBackupRecord(
    val occurrenceKey: String,
    val templateId: String,
    val dueLocalDateIso: String,
    val status: String = "POSTED",
    val postedExpenseId: String? = null,
    val processedAtEpochMillis: Long,
)

@Serializable
data class PassbookSmartReminderBackupRecord(
    val reminderId: String,
    val sourceSmsId: String,
    val linkedTransactionId: String,
    val title: String,
    val provider: String,
    val amountPaise: Long,
    val dueAtEpochMillis: Long,
    val umnOrMandateRef: String? = null,
    val accountLast4: String,
    val state: String,
    val createdAt: Long,
    val updatedAt: Long,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class SavedOfferBookmarkBackupRecord(
    val offerId: String,
    val sourceSmsId: String,
    val senderAddress: String,
    val merchantNormalized: String,
    val merchantDisplayName: String,
    val couponCode: String? = null,
    val discountSummary: String,
    val expiryEpochMillis: Long? = null,
    val confidence: Float,
    val status: String,
    val sourceBodyPreview: String,
    val receivedAtEpochMillis: Long,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val category: String = "OTHER",
    val isSaved: Boolean = true,
    val savedAtEpochMillis: Long? = null,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class ConversationNotificationPreferenceBackupRecord(
    val threadKey: String,
    val alertLevel: String = "DEFAULT",
    val isMuted: Boolean = false,
    val soundUri: String? = null,
    val vibrationEnabled: Boolean? = null,
    val bypassDnd: Boolean = false,
    val customChannelId: String? = null,
    val updatedAtEpochMillis: Long = 0L,
    val normalizedAddressKey: String? = null,
    val mutedUntilEpochMillis: Long? = null,
    val vibrationPattern: String? = null,
)

@Serializable
data class ThreadCustomizationBackupRecord(
    val threadKey: String,
    val customGroupName: String? = null,
    val chatThemeColor: String? = null,
    val updatedAtEpochMillis: Long = 0L,
    val normalizedAddressKey: String? = null,
    val repeatUnreadIntervalMinutes: Int? = null,
    val chatWallpaper: String? = null,
    val pinnedSubscriptionId: Int? = null,
    val conversationSignatureOverride: String? = null,
)

@Serializable
data class Trai1909ReportBackupRecord(
    val reportId: String,
    val senderAddress: String,
    val normalizedSender: String,
    val complaintExcerpt: String,
    val dispatchedPayload: String,
    val status: String,
    val failureReason: String? = null,
    val carrierReferenceId: String? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val acknowledgedAtEpochMillis: Long? = null,
)

@Serializable
data class ThreadAutoDeleteTimerBackupRecord(
    val threadKey: String,
    val retentionDays: Int,
    val updatedAtEpochMillis: Long = 0L,
    val normalizedAddressKey: String? = null,
)

@Serializable
data class PendingScheduledSmsPartBackupRecord(
    val partIndex: Int,
    val totalParts: Int,
    val charStartOffset: Int,
    val charEndOffset: Int,
    val state: String,
    val requestCode: Int,
    val attemptCount: Int = 0,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class PendingScheduledMmsAttachmentBackupRecord(
    val sortOrder: Int = 0,
    val contentType: String,
    val displayName: String = "",
    val blobSha256: String? = null,
    val plaintextByteSize: Long = 0L,
)

@Serializable
data class PendingScheduledSmsBackupRecord(
    val scheduleUuid: String,
    val conversationId: Long,
    val recipientAddress: String,
    val recipientDisplayName: String,
    val bodyText: String,
    val subId: Int? = null,
    val simLabel: String? = null,
    val scheduledForEpochMillis: Long,
    val exactAlarmGranted: Boolean = false,
    val state: String = "SCHEDULED",
    val attemptCount: Int = 0,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val normalizedRecipientAddress: String? = null,
    val parts: List<PendingScheduledSmsPartBackupRecord> = emptyList(),
    val recurrenceRule: String? = null,
    val isMms: Boolean = false,
    val mmsSubject: String? = null,
    val groupRecipients: List<String> = emptyList(),
    val attachmentCount: Int = 0,
    val attachments: List<PendingScheduledMmsAttachmentBackupRecord> = emptyList(),
    val recurrenceEndEpochMillis: Long? = null,
    val recurrenceMaxOccurrences: Int? = null,
    val recurrenceCompletedCount: Int? = null,
    val recurrenceBoundsRecorded: Boolean = false,
    val askBeforeSending: Boolean = false,
)

@Serializable
data class PassbookSavingsGoalLinkBackupRecord(
    val linkId: String,
    val linkType: String,
    val targetId: String,
    val allocationCapPaise: Long? = null,
    val allocationPercentBps: Int? = null,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
)

@Serializable
data class PassbookSavingsGoalBackupRecord(
    val goalId: String,
    val name: String,
    val targetAmountPaise: Long,
    val currencyCode: String = "INR",
    val targetDateEpochMillis: Long? = null,
    val note: String? = null,
    val isArchived: Boolean = false,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val links: List<PassbookSavingsGoalLinkBackupRecord> = emptyList(),
)

@Serializable
data class PassbookSavingsGoalContributionBackupRecord(
    val contributionId: String,
    val goalId: String,
    val amountPaise: Long,
    val note: String? = null,
    val occurredAtEpochMillis: Long,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class PassbookIouEntryBackupRecord(
    val iouId: String,
    val counterpartyName: String,
    val normalizedCounterpartyKey: String,
    val direction: String,
    val principalAmountPaise: Long,
    val currencyCode: String = "INR",
    val sourceTransactionId: String? = null,
    val dueDateEpochMillis: Long? = null,
    val note: String? = null,
    val settlementStatus: String = "OPEN",
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
    val splitGroupId: String? = null,
    val splitMode: String? = null,
)

@Serializable
data class PassbookIouSettlementLinkBackupRecord(
    val settlementId: String,
    val iouId: String,
    val repaymentTransactionId: String? = null,
    val amountPaise: Long,
    val note: String? = null,
    val settledAtEpochMillis: Long,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class PassbookManualAccountBackupRecord(
    val accountId: String,
    val name: String,
    val side: String,
    val category: String,
    val currentBalancePaise: Long,
    val currencyCode: String = "INR",
    val note: String? = null,
    val isHidden: Boolean = false,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val aprBps: Int? = null,
    val minimumMonthlyPaymentPaise: Long? = null,
)

@Serializable
data class PassbookNetWorthSnapshotBackupRecord(
    val snapshotId: String,
    val monthKey: String,
    val liquidAssetsPaise: Long,
    val manualAssetsPaise: Long,
    val cardDuesPaise: Long,
    val manualLiabilitiesPaise: Long,
    val netWorthPaise: Long,
    val capturedAtEpochMillis: Long,
)

@Serializable
data class PassbookCsvImportBatchBackupRecord(
    val batchId: String,
    val fileName: String,
    val sourcePreset: String,
    val totalRows: Int,
    val importedCount: Int,
    val duplicateSkippedCount: Int,
    val errorCount: Int,
    val importedAtEpochMillis: Long,
)

@Serializable
data class PassbookCsvImportedTransactionBackupRecord(
    val id: String,
    val batchId: String,
    val rowNumber: Int,
    val accountId: String,
    val institution: String,
    val accountKind: String,
    val last4: String,
    val state: String,
    val rrn: String? = null,
    val merchantRaw: String,
    val merchantNormalized: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val occurredAtEpochMillis: Long,
    val paymentRail: String,
    val direction: String,
    val currencyCode: String = "INR",
    val categoryName: String? = null,
    val tagsSerialized: String? = null,
    val note: String? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class PassbookReceiptAttachmentBackupRecord(
    val attachmentId: String,
    val transactionId: String,
    val sourceSmsFingerprint: String? = null,
    val sourceSmsProtocol: String? = null,
    val displayName: String,
    val mimeType: String,
    val plaintextByteSize: Long,
    val sha256Hex: String,
    val imageWidth: Int? = null,
    val imageHeight: Int? = null,
    val pageCount: Int? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val payloadBase64: String,
)

@Serializable
data class CustomSmsParserRuleBackupRecord(
    val ruleId: String,
    val senderPattern: String,
    val senderMatchMode: String,
    val debitKeywords: List<String> = emptyList(),
    val creditKeywords: List<String> = emptyList(),
    val customCurrencyTokens: List<String> = emptyList(),
    val amountTokenIndex: Int? = null,
    val accountKind: String? = null,
    val enabled: Boolean = true,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
)

data class RestoredOrganizationCounts(
    val blockRulesRestored: Int = 0,
    val keywordSortingRulesRestored: Int = 0,
    val customFoldersRestored: Int = 0,
    val starredMessagesRestored: Int = 0,
    val pinnedMessagesRestored: Int = 0,
    val singleMessageOverridesRestored: Int = 0,
    val threadTriageStatesRestored: Int = 0,
    val conversationNotificationPreferencesRestored: Int = 0,
    val pendingScheduledSmsRestored: Int = 0,
    val settingsRestored: Int = 0,
    val passbookTransactionOverridesRestored: Int = 0,
    val passbookCategoryOverridesRestored: Int = 0,
    val trustedSendersRestored: Int = 0,
    val passbookMonthlyBudgetsRestored: Int = 0,
    val passbookManualCashExpensesRestored: Int = 0,
    val passbookTransactionAnnotationsRestored: Int = 0,
    val passbookHiddenAccountsRestored: Int = 0,
    val passbookAccountNicknamesRestored: Int = 0,
    val savedOfferBookmarksRestored: Int = 0,
    val threadCustomizationsRestored: Int = 0,
    val passbookRefundLinksRestored: Int = 0,
    val passbookMergedDuplicateLinksRestored: Int = 0,
    val passbookDismissedDuplicatePairsRestored: Int = 0,
    val passbookRecurringCommitmentsRestored: Int = 0,
    val passbookManualRecurringTemplatesRestored: Int = 0,
    val passbookManualRecurringOccurrencesRestored: Int = 0,
    val passbookSmartRemindersRestored: Int = 0,
    val passbookSavingsGoalsRestored: Int = 0,
    val passbookSavingsGoalContributionsRestored: Int = 0,
    val passbookIouEntriesRestored: Int = 0,
    val passbookIouSettlementLinksRestored: Int = 0,
    val passbookManualAccountsRestored: Int = 0,
    val passbookNetWorthSnapshotsRestored: Int = 0,
    val passbookCsvImportBatchesRestored: Int = 0,
    val passbookCsvImportedTransactionsRestored: Int = 0,
    val passbookReceiptAttachmentsRestored: Int = 0,
    val customSmsParserRulesRestored: Int = 0,
    val trai1909ReportsRestored: Int = 0,
) {
    val totalItems: Int
        get() =
            blockRulesRestored +
                keywordSortingRulesRestored +
                customFoldersRestored +
                starredMessagesRestored +
                pinnedMessagesRestored +
                singleMessageOverridesRestored +
                threadTriageStatesRestored +
                conversationNotificationPreferencesRestored +
                pendingScheduledSmsRestored +
                settingsRestored +
                passbookTransactionOverridesRestored +
                passbookCategoryOverridesRestored +
                trustedSendersRestored +
                passbookMonthlyBudgetsRestored +
                passbookManualCashExpensesRestored +
                passbookTransactionAnnotationsRestored +
                passbookHiddenAccountsRestored +
                passbookAccountNicknamesRestored +
                savedOfferBookmarksRestored +
                threadCustomizationsRestored +
                passbookRefundLinksRestored +
                passbookMergedDuplicateLinksRestored +
                passbookDismissedDuplicatePairsRestored +
                passbookRecurringCommitmentsRestored +
                passbookManualRecurringTemplatesRestored +
                passbookManualRecurringOccurrencesRestored +
                passbookSmartRemindersRestored +
                passbookSavingsGoalsRestored +
                passbookSavingsGoalContributionsRestored +
                passbookIouEntriesRestored +
                passbookIouSettlementLinksRestored +
                passbookManualAccountsRestored +
                passbookNetWorthSnapshotsRestored +
                passbookCsvImportBatchesRestored +
                passbookCsvImportedTransactionsRestored +
                passbookReceiptAttachmentsRestored +
                customSmsParserRulesRestored +
                trai1909ReportsRestored
}

internal data class ParsedCanonicalMessageId(
    val protocol: String,
    val providerId: Long,
    val prefix: String,
) {
    fun formatWithProviderId(newProviderId: Long): String = "$prefix$newProviderId"
}

internal object CanonicalMessageIdCodec {
    const val PROTOCOL_SMS: String = "SMS"
    const val PROTOCOL_MMS: String = "MMS"

    private const val PREFIX_SMS: String = "sms:"
    private const val PREFIX_MMS: String = "mms:"
    private const val PREFIX_TXN: String = "txn_"

    fun smsMessageId(providerId: Long): String = "$PREFIX_SMS$providerId"

    fun parse(messageId: String): ParsedCanonicalMessageId? {
        val trimmed = messageId.trim()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith(PREFIX_SMS, ignoreCase = true) -> {
                val id = trimmed.substring(PREFIX_SMS.length).toLongOrNull() ?: return null
                ParsedCanonicalMessageId(
                    protocol = PROTOCOL_SMS,
                    providerId = id,
                    prefix = trimmed.substring(0, PREFIX_SMS.length),
                )
            }
            trimmed.startsWith(PREFIX_MMS, ignoreCase = true) -> {
                val id = trimmed.substring(PREFIX_MMS.length).toLongOrNull() ?: return null
                ParsedCanonicalMessageId(
                    protocol = PROTOCOL_MMS,
                    providerId = id,
                    prefix = trimmed.substring(0, PREFIX_MMS.length),
                )
            }
            else -> {
                val id = trimmed.toLongOrNull() ?: return null
                ParsedCanonicalMessageId(
                    protocol = PROTOCOL_SMS,
                    providerId = id,
                    prefix = "",
                )
            }
        }
    }

    fun formatForProtocol(
        originalMessageId: String,
        protocol: String?,
        newProviderId: Long,
    ): String {
        val parsed = parse(originalMessageId)
        if (parsed != null) {
            return parsed.formatWithProviderId(newProviderId)
        }
        return when (protocol?.uppercase()) {
            PROTOCOL_MMS -> "$PREFIX_MMS$newProviderId"
            PROTOCOL_SMS -> "$PREFIX_SMS$newProviderId"
            else -> newProviderId.toString()
        }
    }

    fun parseTransactionId(transactionId: String): ParsedCanonicalMessageId? {
        val trimmed = transactionId.trim()
        if (!trimmed.startsWith(PREFIX_TXN, ignoreCase = true)) return null
        val txnPrefix = trimmed.substring(0, PREFIX_TXN.length)
        val inner = parse(trimmed.substring(PREFIX_TXN.length)) ?: return null
        return inner.copy(prefix = "$txnPrefix${inner.prefix}")
    }

    fun formatTransactionIdForProtocol(
        originalTransactionId: String,
        protocol: String?,
        newProviderId: Long,
    ): String {
        val parsed = parseTransactionId(originalTransactionId)
        if (parsed != null) {
            return parsed.formatWithProviderId(newProviderId)
        }
        return when (protocol?.uppercase()) {
            PROTOCOL_MMS -> "$PREFIX_TXN$PREFIX_MMS$newProviderId"
            PROTOCOL_SMS -> "$PREFIX_TXN$PREFIX_SMS$newProviderId"
            else -> "$PREFIX_TXN$newProviderId"
        }
    }
}

private const val MMS_INSERT_ADDRESS_PLACEHOLDER = "insert-address-token"
private const val GROUP_PARTICIPANT_SEPARATOR = ","

/**
 * Produces a deterministic thread address key from an MMS message's participant addresses:
 * - For 1:1 MMS threads (1 unique non-placeholder participant), returns that single normalized
 *   address (matching 1:1 SMS threads).
 * - For group MMS threads (2+ unique participants), returns the sorted comma-joined normalized
 *   participant set so group preferences never collide with 1:1 chats.
 */
internal fun canonicalMmsThreadAddressKey(
    rawAddresses: Iterable<String>,
    normalizer: SenderAddressNormalizer,
): String? {
    val participants = sortedSetOf<String>()
    for (raw in rawAddresses) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals(MMS_INSERT_ADDRESS_PLACEHOLDER, ignoreCase = true)) {
            continue
        }
        val normalized = normalizer.normalize(trimmed)
        if (normalized.isNotEmpty()) {
            participants.add(normalized)
        }
    }
    if (participants.isEmpty()) return null
    return if (participants.size == 1) {
        participants.first()
    } else {
        participants.joinToString(GROUP_PARTICIPANT_SEPARATOR)
    }
}

private fun normalizeAwayModeOrDefaultValue(
    key: String,
    value: String,
): String? =
    when (key) {
        AwayModeMetadataKeys.KEY_COOLDOWN_MINUTES -> {
            val validRange = AwayModeSettings.MIN_COOLDOWN_MINUTES..AwayModeSettings.MAX_COOLDOWN_MINUTES
            value
                .trim()
                .toIntOrNull()
                ?.takeIf { it in validRange }
                ?.toString()
        }
        AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS,
        AwayModeMetadataKeys.KEY_SCHEDULE_PAUSED_UNTIL_EPOCH_MS,
        ->
            value
                .trim()
                .toLongOrNull()
                ?.takeIf { it > 0L }
                ?.toString()
        AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS ->
            normalizeDisabledSubscriptionIds(value)
        else -> value
    }

private fun normalizeDisabledSubscriptionIds(value: String): String? =
    value
        .split(',')
        .mapNotNull { token -> token.trim().toIntOrNull()?.takeIf { it > 0 } }
        .distinct()
        .sorted()
        .takeIf { it.isNotEmpty() }
        ?.joinToString(separator = ",")
