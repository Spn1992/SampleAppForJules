package com.mysmsapp.privatesms.core.telephony.autoreply

import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import java.util.Locale

/**
 * Built-in offline Away Mode auto-reply presets.
 */
enum class AwayModePreset(
    val storageKey: String,
    val defaultReplyText: String,
) {
    DRIVING(
        storageKey = "driving",
        defaultReplyText = "I'm driving right now and can't text. I'll reply when it's safe.",
    ),
    MEETING(
        storageKey = "meeting",
        defaultReplyText = "I'm in a meeting right now and will get back to you soon.",
    ),
    VACATION(
        storageKey = "vacation",
        defaultReplyText = "I'm away on vacation with limited access to messages. I'll reply when I'm back.",
    ),
    ;

    companion object {
        fun fromStorageKey(raw: String?): AwayModePreset {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)
            return entries.firstOrNull { it.storageKey == cleaned } ?: DRIVING
        }
    }
}

/**
 * Audience scoping for offline Away Mode auto-replies.
 * Defaults to [SAVED_CONTACTS_ONLY] to minimize carrier SMS charges and prevent replies to strangers.
 */
enum class AwayModeAudienceScope(
    val storageKey: String,
) {
    SAVED_CONTACTS_ONLY("saved_contacts_only"),
    ALL_PERSONAL_NUMBERS("all_personal_numbers"),
    ;

    companion object {
        fun fromStorageKey(raw: String?): AwayModeAudienceScope {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)
            return entries.firstOrNull { it.storageKey == cleaned } ?: SAVED_CONTACTS_ONLY
        }
    }
}

/**
 * Immutable persisted configuration for offline Away Mode auto-reply.
 */
data class AwayModeSettings(
    val isEnabled: Boolean = false,
    val activePreset: AwayModePreset = AwayModePreset.DRIVING,
    val presetMessages: Map<AwayModePreset, String> = defaultPresetMessages(),
    val audienceScope: AwayModeAudienceScope = AwayModeAudienceScope.SAVED_CONTACTS_ONLY,
    val doNotReplyExclusions: List<String> = emptyList(),
    val cooldownMinutes: Int = DEFAULT_COOLDOWN_MINUTES,
    val pauseWhileRoaming: Boolean = DEFAULT_PAUSE_WHILE_ROAMING,
    val carrierCostAcknowledged: Boolean = false,
    val expiresAtEpochMillis: Long? = null,
    val disabledSubscriptionIds: Set<Int> = emptySet(),
) {
    fun messageForPreset(preset: AwayModePreset): String =
        presetMessages[preset]?.trim()?.takeIf { it.isNotEmpty() } ?: preset.defaultReplyText

    fun activeReplyText(): String = messageForPreset(activePreset)

    fun isExpiredAt(nowEpochMillis: Long): Boolean = expiresAtEpochMillis != null && nowEpochMillis >= expiresAtEpochMillis

    fun isSimEnabled(subscriptionId: Int): Boolean {
        if (!isValidSubscriptionId(subscriptionId)) {
            return disabledSubscriptionIds.isEmpty()
        }
        return subscriptionId !in disabledSubscriptionIds
    }

    fun isSimEnabled(
        subscriptionId: Int,
        fallbackSubscriptionId: Int,
    ): Boolean = isSimEnabled(resolveEffectiveSubscriptionId(subscriptionId, fallbackSubscriptionId))

    fun isSenderExcluded(
        rawAddress: String,
        normalizedAddress: String = SenderAddressNormalizer.DEFAULT.normalize(rawAddress),
    ): Boolean {
        if (doNotReplyExclusions.isEmpty()) return false
        val targetPhoneKey = ActiveSimProvider.normalizePhoneKey(rawAddress)
        return doNotReplyExclusions.any { entry ->
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) return@any false
            val normalizedEntry = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
            if (normalizedEntry.isNotEmpty() && normalizedEntry == normalizedAddress) {
                return@any true
            }
            val entryPhoneKey = ActiveSimProvider.normalizePhoneKey(trimmed)
            targetPhoneKey.isNotEmpty() && entryPhoneKey.isNotEmpty() && entryPhoneKey == targetPhoneKey
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MINUTES: Int = 30
        const val MIN_COOLDOWN_MINUTES: Int = 15
        const val MAX_COOLDOWN_MINUTES: Int = 24 * 60
        const val DEFAULT_PAUSE_WHILE_ROAMING: Boolean = true
        const val MAX_REPLY_MESSAGE_LENGTH: Int = 320

        val COOLDOWN_PRESET_MINUTES: List<Int> = listOf(15, 30, 60, 180, 360, 720, 1440)
        val EXPIRY_DURATION_PRESET_MINUTES: List<Int> = listOf(30, 60, 120, 240, 480, 1440)

        fun defaultPresetMessages(): Map<AwayModePreset, String> = AwayModePreset.entries.associateWith { it.defaultReplyText }

        fun clampCooldownMinutes(minutes: Int): Int = minutes.coerceIn(MIN_COOLDOWN_MINUTES, MAX_COOLDOWN_MINUTES)

        fun isValidSubscriptionId(subscriptionId: Int): Boolean =
            subscriptionId >= 0 &&
                subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
                subscriptionId != SubscriptionManager.DEFAULT_SUBSCRIPTION_ID

        fun resolveEffectiveSubscriptionId(
            subscriptionId: Int,
            fallbackSubscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        ): Int =
            when {
                isValidSubscriptionId(subscriptionId) -> subscriptionId
                isValidSubscriptionId(fallbackSubscriptionId) -> fallbackSubscriptionId
                else -> SubscriptionManager.INVALID_SUBSCRIPTION_ID
            }
    }
}

/**
 * Canonical encrypted `AppMetadataDao` keys for Away Mode settings and per-sender cooldowns.
 */
object AwayModeMetadataKeys {
    const val KEY_ENABLED = "away_mode_enabled"
    const val KEY_ACTIVE_PRESET = "away_mode_active_preset"
    const val KEY_PRESET_TEXT_DRIVING = "away_mode_preset_text_driving"
    const val KEY_PRESET_TEXT_MEETING = "away_mode_preset_text_meeting"
    const val KEY_PRESET_TEXT_VACATION = "away_mode_preset_text_vacation"
    const val KEY_AUDIENCE_SCOPE = "away_mode_audience_scope"
    const val KEY_DO_NOT_REPLY_EXCLUSIONS = "away_mode_do_not_reply_exclusions"
    const val KEY_COOLDOWN_MINUTES = "away_mode_cooldown_minutes"
    const val KEY_PAUSE_WHILE_ROAMING = "away_mode_pause_while_roaming"
    const val KEY_CARRIER_COST_ACKNOWLEDGED = "away_mode_carrier_cost_acknowledged"
    const val KEY_EXPIRES_AT_EPOCH_MS = "away_mode_expires_at_epoch_ms"
    const val KEY_DISABLED_SUB_IDS = "away_mode_disabled_sub_ids"
    const val COOLDOWN_TIMESTAMP_PREFIX = "away_mode_cooldown_ts:"

    val ALL_SETTING_KEYS: List<String> =
        listOf(
            KEY_ENABLED,
            KEY_ACTIVE_PRESET,
            KEY_PRESET_TEXT_DRIVING,
            KEY_PRESET_TEXT_MEETING,
            KEY_PRESET_TEXT_VACATION,
            KEY_AUDIENCE_SCOPE,
            KEY_DO_NOT_REPLY_EXCLUSIONS,
            KEY_COOLDOWN_MINUTES,
            KEY_PAUSE_WHILE_ROAMING,
            KEY_CARRIER_COST_ACKNOWLEDGED,
            KEY_EXPIRES_AT_EPOCH_MS,
            KEY_DISABLED_SUB_IDS,
        )

    fun presetMessageKey(preset: AwayModePreset): String =
        when (preset) {
            AwayModePreset.DRIVING -> KEY_PRESET_TEXT_DRIVING
            AwayModePreset.MEETING -> KEY_PRESET_TEXT_MEETING
            AwayModePreset.VACATION -> KEY_PRESET_TEXT_VACATION
        }

    fun cooldownTimestampKey(normalizedSender: String): String = "$COOLDOWN_TIMESTAMP_PREFIX$normalizedSender"
}

enum class AwayModeSkipReason {
    DIRECT_BOOT_LOCKED,
    DISABLED,
    EXPIRED,
    EMPTY_REPLY,
    NOT_ONE_TO_ONE_SMS,
    VAULTED_THREAD,
    QUARANTINED_SENDER,
    MUTED_THREAD,
    OTP_MESSAGE,
    SCAM_FLAGGED,
    SIM_DISABLED,
    ROAMING_PAUSED,
    NON_PERSONAL_SENDER,
    SELF_NUMBER,
    BLOCKED_SENDER,
    EXCLUDED_SENDER,
    NOT_SAVED_CONTACT,
    COOLDOWN_ACTIVE,
}

sealed interface AwayModeEvaluationOutcome {
    data class Replied(
        val normalizedSender: String,
        val subId: Int,
        val result: OutboundSmsResult,
    ) : AwayModeEvaluationOutcome

    data class Skipped(
        val reason: AwayModeSkipReason,
    ) : AwayModeEvaluationOutcome
}
