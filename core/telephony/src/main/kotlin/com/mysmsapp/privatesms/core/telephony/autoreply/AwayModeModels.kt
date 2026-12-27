package com.mysmsapp.privatesms.core.telephony.autoreply

import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.WeeklyTimeWindow
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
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
 * Recurring weekly Away Mode schedule rule evaluated in device local time ([ZoneId.systemDefault]).
 *
 * Times are minutes since midnight (`0..1439`). When `startMinutesOfDay > endMinutesOfDay`
 * (for example `22:00` to `07:00`), the window crosses midnight and attributes the post-midnight
 * segment (`00:00..endMinutesOfDay`) to the preceding weekday (`dayOfWeek.minus(1)`).
 */
data class AwayModeScheduleRule(
    val id: String,
    val label: String = "",
    val enabled: Boolean = true,
    val activeDays: Set<DayOfWeek> = WEEKDAYS,
    val startMinutesOfDay: Int = DEFAULT_START_MINUTES,
    val endMinutesOfDay: Int = DEFAULT_END_MINUTES,
    val preset: AwayModePreset = AwayModePreset.DRIVING,
) {
    private val timeWindow: WeeklyTimeWindow
        get() =
            WeeklyTimeWindow(
                startMinutesOfDay = startMinutesOfDay,
                endMinutesOfDay = endMinutesOfDay,
                activeDays = activeDays,
            )

    val normalizedStartMinutes: Int
        get() = timeWindow.normalizedStartMinutes

    val normalizedEndMinutes: Int
        get() = timeWindow.normalizedEndMinutes

    val crossesMidnight: Boolean
        get() = timeWindow.crossesMidnight

    fun isActiveAt(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean = enabled && timeWindow.isActiveAt(epochMillis = epochMillis, zoneId = zoneId)

    fun currentWindowEndEpochMillis(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (!isActiveAt(epochMillis, zoneId)) return null
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        val start = normalizedStartMinutes
        val end = normalizedEndMinutes
        val minuteOfDay = zoned.hour * MINUTES_PER_HOUR + zoned.minute
        val endDate =
            when {
                start == end -> zoned.toLocalDate().plusDays(1)
                start < end -> zoned.toLocalDate()
                minuteOfDay >= start -> zoned.toLocalDate().plusDays(1)
                else -> zoned.toLocalDate()
            }
        val endTime =
            if (start == end) {
                LocalTime.MIDNIGHT
            } else {
                LocalTime.of(end / MINUTES_PER_HOUR, end % MINUTES_PER_HOUR)
            }
        val candidate = endDate.atTime(endTime).atZone(zoneId)
        val resolved =
            if (candidate.toInstant().toEpochMilli() <= epochMillis) {
                candidate.withLaterOffsetAtOverlap()
            } else {
                candidate
            }
        return resolved.toInstant().toEpochMilli()
    }

    companion object {
        const val MINUTES_PER_HOUR: Int = WeeklyTimeWindow.MINUTES_PER_HOUR
        const val MINUTES_PER_DAY: Int = WeeklyTimeWindow.MINUTES_PER_DAY
        const val DEFAULT_START_MINUTES: Int = 8 * MINUTES_PER_HOUR
        const val DEFAULT_END_MINUTES: Int = 9 * MINUTES_PER_HOUR

        val WEEKDAYS: Set<DayOfWeek> =
            setOf(
                DayOfWeek.MONDAY,
                DayOfWeek.TUESDAY,
                DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY,
                DayOfWeek.FRIDAY,
            )

        fun normalizeMinutesOfDay(minutes: Int): Int = WeeklyTimeWindow.normalizeMinutesOfDay(minutes)

        fun serializeDays(days: Set<DayOfWeek>): String = WeeklyTimeWindow.serializeDays(days)

        fun parseDays(raw: String?): Set<DayOfWeek> =
            WeeklyTimeWindow.parseDays(
                raw = raw,
                defaultWhenNull = emptySet(),
            )
    }
}

/**
 * Resolved effective activation state for Away Mode at a given instant.
 */
sealed interface AwayModeActivation {
    val preset: AwayModePreset
    val nextExpirationEpochMillis: Long?

    data class Manual(
        override val preset: AwayModePreset,
        val expiresAtEpochMillis: Long?,
    ) : AwayModeActivation {
        override val nextExpirationEpochMillis: Long?
            get() = expiresAtEpochMillis
    }

    data class Scheduled(
        val rule: AwayModeScheduleRule,
        val windowEndsAtEpochMillis: Long,
    ) : AwayModeActivation {
        override val preset: AwayModePreset
            get() = rule.preset
        override val nextExpirationEpochMillis: Long
            get() = windowEndsAtEpochMillis
    }
}

/**
 * Shared effective status for Away Mode across Settings Hub and Auto-Reply surfaces.
 */
sealed interface AwayModeStatus {
    data class ManualActive(
        val preset: AwayModePreset,
        val expiresAtEpochMillis: Long?,
    ) : AwayModeStatus

    data class ScheduledActive(
        val rule: AwayModeScheduleRule,
        val windowEndsAtEpochMillis: Long,
    ) : AwayModeStatus

    data class SchedulePaused(
        val rule: AwayModeScheduleRule?,
        val pausedUntilEpochMillis: Long,
    ) : AwayModeStatus

    data class SchedulesArmed(
        val enabledCount: Int,
    ) : AwayModeStatus

    data object Off : AwayModeStatus
}

/**
 * Local send outcome recorded in the bounded encrypted Away Mode reply log.
 */
enum class AwayModeReplyDeliveryOutcome(
    val storageKey: String,
) {
    SENT("sent"),
    FAILED("failed"),
    ;

    companion object {
        fun fromStorageKey(raw: String?): AwayModeReplyDeliveryOutcome {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)
            return entries.firstOrNull { it.storageKey == cleaned } ?: FAILED
        }
    }
}

/**
 * Single entry in the bounded local encrypted Away Mode auto-reply log.
 */
data class AwayModeReplyLogEntry(
    val sentAtEpochMillis: Long,
    val normalizedSender: String,
    val preset: AwayModePreset,
    val ruleLabel: String? = null,
    val subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val outcome: AwayModeReplyDeliveryOutcome,
)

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
    val scheduleRules: List<AwayModeScheduleRule> = emptyList(),
    val schedulePausedUntilEpochMillis: Long? = null,
) {
    fun messageForPreset(preset: AwayModePreset): String =
        presetMessages[preset]?.trim()?.takeIf { it.isNotEmpty() } ?: preset.defaultReplyText

    fun activeReplyText(): String = messageForPreset(activePreset)

    fun isExpiredAt(nowEpochMillis: Long): Boolean = expiresAtEpochMillis != null && nowEpochMillis >= expiresAtEpochMillis

    fun isSchedulePausedAt(nowEpochMillis: Long): Boolean =
        schedulePausedUntilEpochMillis != null && nowEpochMillis < schedulePausedUntilEpochMillis

    fun findMatchingScheduleRule(
        nowEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): AwayModeScheduleRule? = scheduleRules.firstOrNull { rule -> rule.isActiveAt(nowEpochMillis, zoneId) }

    fun resolveActiveActivation(
        nowEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): AwayModeActivation? {
        if (isEnabled && !isExpiredAt(nowEpochMillis)) {
            return AwayModeActivation.Manual(
                preset = activePreset,
                expiresAtEpochMillis = expiresAtEpochMillis,
            )
        }
        if (isSchedulePausedAt(nowEpochMillis)) {
            return null
        }
        val matchingRule = findMatchingScheduleRule(nowEpochMillis, zoneId) ?: return null
        val windowEndsAt = matchingRule.currentWindowEndEpochMillis(nowEpochMillis, zoneId) ?: return null
        return AwayModeActivation.Scheduled(
            rule = matchingRule,
            windowEndsAtEpochMillis = windowEndsAt,
        )
    }

    fun resolveStatus(
        nowEpochMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): AwayModeStatus {
        val activation = resolveActiveActivation(nowEpochMillis = nowEpochMillis, zoneId = zoneId)
        val enabledScheduleCount = scheduleRules.count { it.enabled }
        val pausedUntil = schedulePausedUntilEpochMillis
        return when {
            activation is AwayModeActivation.Manual ->
                AwayModeStatus.ManualActive(
                    preset = activation.preset,
                    expiresAtEpochMillis = activation.expiresAtEpochMillis,
                )
            activation is AwayModeActivation.Scheduled ->
                AwayModeStatus.ScheduledActive(
                    rule = activation.rule,
                    windowEndsAtEpochMillis = activation.windowEndsAtEpochMillis,
                )
            isSchedulePausedAt(nowEpochMillis) && pausedUntil != null && enabledScheduleCount > 0 ->
                AwayModeStatus.SchedulePaused(
                    rule = findMatchingScheduleRule(nowEpochMillis, zoneId),
                    pausedUntilEpochMillis = pausedUntil,
                )
            enabledScheduleCount > 0 -> AwayModeStatus.SchedulesArmed(enabledCount = enabledScheduleCount)
            else -> AwayModeStatus.Off
        }
    }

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
        const val MAX_SCHEDULE_RULES: Int = 5
        const val MAX_SCHEDULE_RULE_LABEL_LENGTH: Int = 48
        const val MAX_REPLY_LOG_ENTRIES: Int = 50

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
    const val KEY_SCHEDULE_RULES = "away_mode_schedule_rules"
    const val KEY_SCHEDULE_PAUSED_UNTIL_EPOCH_MS = "away_mode_schedule_paused_until_epoch_ms"
    const val KEY_REPLY_LOG = "away_mode_reply_log"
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
            KEY_SCHEDULE_RULES,
            KEY_SCHEDULE_PAUSED_UNTIL_EPOCH_MS,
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
    SCHEDULE_PAUSED,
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
