package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * In-app chat message text size preference.
 */
enum class ChatFontSizeOption(
    val storageValue: String,
    @Deprecated(
        message = "Use labelRes() or localizedLabel() for localized UI text.",
    )
    val label: String,
    val scaleFactor: Float,
) {
    SMALL(storageValue = "SMALL", label = "Small", scaleFactor = 0.85f),
    NORMAL(storageValue = "NORMAL", label = "Normal", scaleFactor = 1.0f),
    LARGE(storageValue = "LARGE", label = "Large", scaleFactor = 1.25f),
    EXTRA_LARGE(storageValue = "EXTRA_LARGE", label = "Extra Large", scaleFactor = 1.5f),
    ;

    companion object {
        fun fromStorageValue(raw: String?): ChatFontSizeOption =
            entries.firstOrNull { it.storageValue.equals(raw, ignoreCase = true) } ?: NORMAL

        fun fromScaleFactor(scale: Float): ChatFontSizeOption = entries.minByOrNull { abs(it.scaleFactor - scale) } ?: NORMAL
    }
}

/**
 * Settings UI representation of inbox swipe actions, including `OFF` and `PIN`
 * in addition to [InboxSwipeAction] entries.
 */
enum class SwipeActionUiOption(
    val storageValue: String,
    @Deprecated(
        message = "Use labelRes() or localizedLabel() for localized UI text.",
    )
    val label: String,
    val coreAction: InboxSwipeAction?,
) {
    OFF(storageValue = "OFF", label = "Off", coreAction = null),
    PIN(storageValue = "PIN", label = "Pin / Unpin", coreAction = null),
    MARK_READ_UNREAD(
        storageValue = InboxSwipeAction.MARK_READ_UNREAD.name,
        label = "Mark read / unread",
        coreAction = InboxSwipeAction.MARK_READ_UNREAD,
    ),
    ARCHIVE(
        storageValue = InboxSwipeAction.ARCHIVE.name,
        label = "Archive",
        coreAction = InboxSwipeAction.ARCHIVE,
    ),
    MOVE_TO(
        storageValue = InboxSwipeAction.MOVE_TO.name,
        label = "Move to",
        coreAction = InboxSwipeAction.MOVE_TO,
    ),
    STAR(
        storageValue = InboxSwipeAction.STAR.name,
        label = "Star",
        coreAction = InboxSwipeAction.STAR,
    ),
    MOVE_TO_TRASH(
        storageValue = InboxSwipeAction.MOVE_TO_TRASH.name,
        label = "Move to Trash",
        coreAction = InboxSwipeAction.MOVE_TO_TRASH,
    ),
    ;

    companion object {
        fun fromCoreAction(action: InboxSwipeAction): SwipeActionUiOption = entries.first { it.coreAction == action }

        fun fromStorageValueOrNull(raw: String?): SwipeActionUiOption? =
            raw?.let { candidate ->
                entries.firstOrNull { it.storageValue.equals(candidate, ignoreCase = true) }
            }
    }
}

/**
 * User preference for whether long outgoing text messages automatically convert to MMS.
 */
enum class LongSmsToMmsModeOption(
    val storageValue: String,
) {
    CARRIER_DEFAULT(storageValue = "CARRIER_DEFAULT"),
    CUSTOM_THRESHOLD(storageValue = "CUSTOM_THRESHOLD"),
    ALWAYS_SMS(storageValue = "ALWAYS_SMS"),
    ;

    companion object {
        fun fromStorageValue(raw: String?): LongSmsToMmsModeOption =
            entries.firstOrNull { it.storageValue.equals(raw, ignoreCase = true) }
                ?: CARRIER_DEFAULT
    }
}

/**
 * Optional delay before dispatching an outgoing SMS so users can cancel accidental sends.
 */
enum class SmsSendDelayOption(
    val delaySeconds: Int,
    val storageValue: String,
) {
    OFF(delaySeconds = 0, storageValue = "0"),
    THREE_SECONDS(delaySeconds = 3, storageValue = "3"),
    FIVE_SECONDS(delaySeconds = 5, storageValue = "5"),
    THIRTY_SECONDS(delaySeconds = 30, storageValue = "30"),
    ;

    val delayMillis: Long
        get() = delaySeconds * 1_000L

    companion object {
        fun fromStorageValue(raw: String?): SmsSendDelayOption {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return OFF
            return entries.firstOrNull {
                it.storageValue.equals(trimmed, ignoreCase = true) ||
                    it.name.equals(trimmed, ignoreCase = true)
            } ?: trimmed.toIntOrNull()?.let(::fromSeconds) ?: OFF
        }

        fun fromSeconds(seconds: Int): SmsSendDelayOption =
            when {
                seconds >= THIRTY_SECONDS.delaySeconds -> THIRTY_SECONDS
                seconds >= FIVE_SECONDS.delaySeconds -> FIVE_SECONDS
                seconds >= THREE_SECONDS.delaySeconds -> THREE_SECONDS
                else -> OFF
            }
    }
}

data class SettingsExperiencePreferences(
    val hideNotificationPreviews: Boolean = false,
    val chatFontSize: ChatFontSizeOption = ChatFontSizeOption.NORMAL,
    val simpleCharactersEnabled: Boolean = false,
    val leftSwipeOverride: SwipeActionUiOption? = null,
    val rightSwipeOverride: SwipeActionUiOption? = null,
    val longSmsToMmsMode: LongSmsToMmsModeOption = LongSmsToMmsModeOption.CARRIER_DEFAULT,
    val longSmsToMmsCustomThreshold: Int =
        SettingsExperiencePreferencesStore.DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
    val smsSendDelay: SmsSendDelayOption = SmsSendDelayOption.OFF,
    val repeatUnreadIntervalMinutes: Int = NotificationActionContract.DEFAULT_REPEAT_UNREAD_INTERVAL_MINUTES,
    val repeatUnreadMaxCount: Int = NotificationActionContract.DEFAULT_REPEAT_UNREAD_MAX_COUNT,
    val perSimNotificationChannelsEnabled: Boolean = false,
    val askSimEveryTimeEnabled: Boolean = false,
)

/**
 * Persists Wave AR6 Settings experience preferences inside encrypted [AppMetadataDao]
 * without requiring schema or module changes outside `:feature:settings`.
 */
@Singleton
@Suppress("TooManyFunctions")
class SettingsExperiencePreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observePreferences(): Flow<SettingsExperiencePreferences> =
            appMetadataDao
                .observeByKeys(ALL_KEYS)
                .map(::parsePreferences)
                .distinctUntilChanged()

        fun observeSmsSendDelay(): Flow<SmsSendDelayOption> =
            appMetadataDao
                .observeByKey(KEY_SMS_SEND_DELAY_SECONDS)
                .map { entity ->
                    SmsSendDelayOption.fromStorageValue(entity?.metadataValue)
                }.distinctUntilChanged()

        private fun parsePreferences(entities: List<AppMetadataEntity>): SettingsExperiencePreferences {
            val byKey = entities.associateBy { it.metadataKey }
            return SettingsExperiencePreferences(
                hideNotificationPreviews =
                    resolveHideNotificationPreviews(
                        privacyMode = byKey[KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE],
                        legacyHidePreviews = byKey[KEY_HIDE_NOTIFICATION_PREVIEWS],
                    ),
                chatFontSize =
                    resolveChatFontSize(
                        fontSize = byKey[KEY_CHAT_FONT_SIZE],
                        fontScale = byKey[KEY_CHAT_FONT_SCALE],
                    ),
                simpleCharactersEnabled =
                    byKey[KEY_SIMPLE_CHARACTERS_ENABLED]?.metadataValue?.toBooleanStrictOrNull() ?: false,
                leftSwipeOverride =
                    SwipeActionUiOption.fromStorageValueOrNull(byKey[KEY_SWIPE_LEFT_OVERRIDE]?.metadataValue),
                rightSwipeOverride =
                    SwipeActionUiOption.fromStorageValueOrNull(byKey[KEY_SWIPE_RIGHT_OVERRIDE]?.metadataValue),
                longSmsToMmsMode =
                    LongSmsToMmsModeOption.fromStorageValue(byKey[KEY_LONG_SMS_TO_MMS_MODE]?.metadataValue),
                longSmsToMmsCustomThreshold =
                    normalizeCustomThreshold(
                        byKey[KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD]?.metadataValue?.toIntOrNull()
                            ?: DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
                    ),
                smsSendDelay =
                    SmsSendDelayOption.fromStorageValue(byKey[KEY_SMS_SEND_DELAY_SECONDS]?.metadataValue),
                repeatUnreadIntervalMinutes =
                    normalizeRepeatUnreadIntervalMinutes(
                        byKey[KEY_REPEAT_UNREAD_INTERVAL_MINUTES]?.metadataValue?.toIntOrNull()
                            ?: NotificationActionContract.DEFAULT_REPEAT_UNREAD_INTERVAL_MINUTES,
                    ),
                repeatUnreadMaxCount =
                    normalizeRepeatUnreadMaxCount(
                        byKey[KEY_REPEAT_UNREAD_MAX_COUNT]?.metadataValue?.toIntOrNull()
                            ?: NotificationActionContract.DEFAULT_REPEAT_UNREAD_MAX_COUNT,
                    ),
                perSimNotificationChannelsEnabled =
                    byKey[KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED]
                        ?.metadataValue
                        ?.trim()
                        ?.equals("true", ignoreCase = true) == true,
                askSimEveryTimeEnabled =
                    byKey[KEY_ASK_SIM_EVERY_TIME]
                        ?.metadataValue
                        ?.trim()
                        ?.equals("true", ignoreCase = true) == true,
            )
        }

        suspend fun setHideNotificationPreviews(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val privacyMode =
                if (enabled) {
                    PRIVACY_MODE_HIDE_SENDER_AND_CONTENT
                } else {
                    PRIVACY_MODE_HIDE_OTP_CODES
                }
            upsert(KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE, privacyMode, nowMillis)
        }

        suspend fun setChatFontSize(
            option: ChatFontSizeOption,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_CHAT_FONT_SIZE, option.storageValue, nowMillis)
            upsert(KEY_CHAT_FONT_SCALE, option.scaleFactor.toString(), nowMillis)
        }

        suspend fun setSimpleCharactersEnabled(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_SIMPLE_CHARACTERS_ENABLED, enabled.toString(), nowMillis)
        }

        suspend fun setLongSmsToMmsMode(
            mode: LongSmsToMmsModeOption,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_LONG_SMS_TO_MMS_MODE, mode.storageValue, nowMillis)
        }

        suspend fun setLongSmsToMmsCustomThreshold(
            threshold: Int,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val normalized = normalizeCustomThreshold(threshold)
            upsert(KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD, normalized.toString(), nowMillis)
        }

        suspend fun setSmsSendDelay(
            option: SmsSendDelayOption,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_SMS_SEND_DELAY_SECONDS, option.storageValue, nowMillis)
        }

        suspend fun setRepeatUnreadIntervalMinutes(
            intervalMinutes: Int,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val normalized = normalizeRepeatUnreadIntervalMinutes(intervalMinutes)
            upsert(KEY_REPEAT_UNREAD_INTERVAL_MINUTES, normalized.toString(), nowMillis)
        }

        suspend fun setRepeatUnreadMaxCount(
            maxCount: Int,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val normalized = normalizeRepeatUnreadMaxCount(maxCount)
            upsert(KEY_REPEAT_UNREAD_MAX_COUNT, normalized.toString(), nowMillis)
        }

        suspend fun setPerSimNotificationChannelsEnabled(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED, enabled.toString(), nowMillis)
        }

        suspend fun setAskSimEveryTimeEnabled(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_ASK_SIM_EVERY_TIME, enabled.toString(), nowMillis)
        }

        suspend fun setLeftSwipeOverride(
            option: SwipeActionUiOption?,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            if (option == null || option.coreAction != null) {
                appMetadataDao.deleteByKey(KEY_SWIPE_LEFT_OVERRIDE)
            } else {
                upsert(KEY_SWIPE_LEFT_OVERRIDE, option.storageValue, nowMillis)
            }
        }

        suspend fun setRightSwipeOverride(
            option: SwipeActionUiOption?,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            if (option == null || option.coreAction != null) {
                appMetadataDao.deleteByKey(KEY_SWIPE_RIGHT_OVERRIDE)
            } else {
                upsert(KEY_SWIPE_RIGHT_OVERRIDE, option.storageValue, nowMillis)
            }
        }

        private suspend fun upsert(
            key: String,
            value: String,
            nowMillis: Long,
        ) {
            appMetadataDao.upsertValue(
                key = key,
                value = value,
                nowMillis = nowMillis,
            )
        }

        companion object {
            const val KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE = "notification_preview_privacy_mode"
            const val KEY_HIDE_NOTIFICATION_PREVIEWS = "notification_hide_sensitive_previews"
            const val KEY_CHAT_FONT_SIZE = "chat_font_size_option"
            const val KEY_CHAT_FONT_SCALE = "chat_font_scale"
            const val KEY_SIMPLE_CHARACTERS_ENABLED = "sms_simple_characters_enabled"
            const val KEY_LONG_SMS_TO_MMS_MODE = "long_sms_to_mms_mode"
            const val KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD = "long_sms_to_mms_custom_threshold"
            const val KEY_SMS_SEND_DELAY_SECONDS = "sms_send_delay_seconds"
            const val KEY_SWIPE_LEFT_OVERRIDE = "inbox_swipe_left_override"
            const val KEY_SWIPE_RIGHT_OVERRIDE = "inbox_swipe_right_override"
            const val KEY_REPEAT_UNREAD_INTERVAL_MINUTES =
                NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES
            const val KEY_REPEAT_UNREAD_MAX_COUNT =
                NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT
            const val KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED =
                NotificationActionContract.METADATA_KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED
            const val KEY_ASK_SIM_EVERY_TIME =
                DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME
            private val ALL_KEYS: List<String> =
                listOf(
                    KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                    KEY_HIDE_NOTIFICATION_PREVIEWS,
                    KEY_CHAT_FONT_SIZE,
                    KEY_CHAT_FONT_SCALE,
                    KEY_SIMPLE_CHARACTERS_ENABLED,
                    KEY_SWIPE_LEFT_OVERRIDE,
                    KEY_SWIPE_RIGHT_OVERRIDE,
                    KEY_LONG_SMS_TO_MMS_MODE,
                    KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
                    KEY_SMS_SEND_DELAY_SECONDS,
                    KEY_REPEAT_UNREAD_INTERVAL_MINUTES,
                    KEY_REPEAT_UNREAD_MAX_COUNT,
                    KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED,
                    KEY_ASK_SIM_EVERY_TIME,
                )
            const val PRIVACY_MODE_HIDE_SENDER_AND_CONTENT = "HIDE_SENDER_AND_CONTENT"
            const val PRIVACY_MODE_HIDE_OTP_CODES = "HIDE_OTP_CODES"
            const val MIN_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD = 2
            const val MAX_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD = 10
            const val DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD = 4
            val LONG_SMS_TO_MMS_PRESET_THRESHOLDS: List<Int> = listOf(3, 4, 5, 7)

            fun normalizeCustomThreshold(raw: Int): Int =
                raw.coerceIn(
                    MIN_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
                    MAX_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
                )

            fun normalizeRepeatUnreadIntervalMinutes(raw: Int): Int =
                if (raw <= 0) {
                    0
                } else {
                    raw.coerceAtMost(NotificationActionContract.REPEAT_UNREAD_INTERVAL_PRESET_MINUTES.max())
                }

            fun normalizeRepeatUnreadMaxCount(raw: Int): Int =
                raw.coerceIn(
                    NotificationActionContract.REPEAT_UNREAD_MAX_COUNT_PRESETS.min(),
                    NotificationActionContract.REPEAT_UNREAD_MAX_COUNT_PRESETS.max(),
                )
        }
    }

private fun resolveHideNotificationPreviews(
    privacyMode: AppMetadataEntity?,
    legacyHidePreviews: AppMetadataEntity?,
): Boolean =
    if (privacyMode != null) {
        privacyMode.metadataValue.equals(
            SettingsExperiencePreferencesStore.PRIVACY_MODE_HIDE_SENDER_AND_CONTENT,
            ignoreCase = true,
        )
    } else {
        legacyHidePreviews?.metadataValue?.toBooleanStrictOrNull() ?: false
    }

private fun resolveChatFontSize(
    fontSize: AppMetadataEntity?,
    fontScale: AppMetadataEntity?,
): ChatFontSizeOption {
    val parsedScale = fontScale?.metadataValue?.toFloatOrNull()
    return when {
        fontSize != null && parsedScale != null && fontScale.updatedAtEpochMillis > fontSize.updatedAtEpochMillis ->
            ChatFontSizeOption.fromScaleFactor(parsedScale)
        fontSize != null -> ChatFontSizeOption.fromStorageValue(fontSize.metadataValue)
        parsedScale != null -> ChatFontSizeOption.fromScaleFactor(parsedScale)
        else -> ChatFontSizeOption.NORMAL
    }
}
