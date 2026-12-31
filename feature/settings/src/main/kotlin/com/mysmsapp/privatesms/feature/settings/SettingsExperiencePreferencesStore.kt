package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.common.parseEnterKeySendsMessage
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.notifications.NotificationShadeSnoozeDuration
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeContract
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import com.mysmsapp.privatesms.core.common.KEY_CONVERSATION_DOUBLE_TAP_ACTION as SHARED_KEY_CONVERSATION_DOUBLE_TAP_ACTION
import com.mysmsapp.privatesms.core.common.KEY_ENTER_KEY_SENDS_MESSAGE as SHARED_KEY_ENTER_KEY_SENDS_MESSAGE

/**
 * In-app chat message text size preference.
 */
enum class ChatFontSizeOption(
    val storageValue: String,
    val scaleFactor: Float,
) {
    SMALL(storageValue = "SMALL", scaleFactor = 0.85f),
    NORMAL(storageValue = "NORMAL", scaleFactor = 1.0f),
    LARGE(storageValue = "LARGE", scaleFactor = 1.25f),
    EXTRA_LARGE(storageValue = "EXTRA_LARGE", scaleFactor = 1.5f),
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
    val coreAction: InboxSwipeAction?,
) {
    OFF(storageValue = "OFF", coreAction = null),
    PIN(storageValue = "PIN", coreAction = null),
    MARK_READ_UNREAD(
        storageValue = InboxSwipeAction.MARK_READ_UNREAD.name,
        coreAction = InboxSwipeAction.MARK_READ_UNREAD,
    ),
    ARCHIVE(
        storageValue = InboxSwipeAction.ARCHIVE.name,
        coreAction = InboxSwipeAction.ARCHIVE,
    ),
    MOVE_TO(
        storageValue = InboxSwipeAction.MOVE_TO.name,
        coreAction = InboxSwipeAction.MOVE_TO,
    ),
    STAR(
        storageValue = InboxSwipeAction.STAR.name,
        coreAction = InboxSwipeAction.STAR,
    ),
    MUTE(
        storageValue = InboxSwipeAction.MUTE.name,
        coreAction = InboxSwipeAction.MUTE,
    ),
    SNOOZE(
        storageValue = InboxSwipeAction.SNOOZE.name,
        coreAction = InboxSwipeAction.SNOOZE,
    ),
    MOVE_TO_TRASH(
        storageValue = InboxSwipeAction.MOVE_TO_TRASH.name,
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
    CARRIER_DEFAULT(storageValue = OutgoingSendModeContract.LONG_SMS_MODE_CARRIER_DEFAULT),
    CUSTOM_THRESHOLD(storageValue = OutgoingSendModeContract.LONG_SMS_MODE_CUSTOM_THRESHOLD),
    ALWAYS_SMS(storageValue = OutgoingSendModeContract.LONG_SMS_MODE_ALWAYS_SMS),
    ;

    companion object {
        fun fromStorageValue(raw: String?): LongSmsToMmsModeOption {
            val normalized = OutgoingSendModeContract.normalizeLongSmsToMmsModeStorageValue(raw)
            return entries.firstOrNull { it.storageValue == normalized } ?: CARRIER_DEFAULT
        }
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
    val notificationPreviewPrivacyMode: NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.DEFAULT,
    val hideNotificationPreviews: Boolean =
        notificationPreviewPrivacyMode == NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
    val chatFontSize: ChatFontSizeOption = ChatFontSizeOption.NORMAL,
    val simpleCharactersEnabled: Boolean = false,
    val leftSwipeOverride: SwipeActionUiOption? = null,
    val rightSwipeOverride: SwipeActionUiOption? = null,
    val doubleTapMessageAction: ConversationDoubleTapAction = ConversationDoubleTapAction.DEFAULT,
    val enterKeySendsMessage: Boolean = false,
    val longSmsToMmsMode: LongSmsToMmsModeOption = LongSmsToMmsModeOption.CARRIER_DEFAULT,
    val longSmsToMmsCustomThreshold: Int =
        SettingsExperiencePreferencesStore.DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
    val smsSendDelay: SmsSendDelayOption = SmsSendDelayOption.OFF,
    val repeatUnreadIntervalMinutes: Int = NotificationActionContract.DEFAULT_REPEAT_UNREAD_INTERVAL_MINUTES,
    val repeatUnreadMaxCount: Int = NotificationActionContract.DEFAULT_REPEAT_UNREAD_MAX_COUNT,
    val perSimNotificationChannelsEnabled: Boolean = false,
    val askSimEveryTimeEnabled: Boolean = false,
    val notificationActionSlots: NotificationActionSlotsConfig = NotificationActionSlotsConfig.DEFAULT,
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
            val previewPrivacyMode =
                NotificationPreviewPrivacyMode.resolveEffectiveMode(
                    persistedModeRaw = byKey[KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE]?.metadataValue,
                    hideSensitivePreviewsRaw = byKey[KEY_HIDE_NOTIFICATION_PREVIEWS]?.metadataValue,
                )
            return SettingsExperiencePreferences(
                notificationPreviewPrivacyMode = previewPrivacyMode,
                hideNotificationPreviews =
                    previewPrivacyMode == NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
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
                doubleTapMessageAction =
                    ConversationDoubleTapAction.fromStorageName(byKey[KEY_CONVERSATION_DOUBLE_TAP_ACTION]?.metadataValue),
                enterKeySendsMessage =
                    parseEnterKeySendsMessage(byKey[KEY_ENTER_KEY_SENDS_MESSAGE]?.metadataValue),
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
                perSimNotificationChannelsEnabled = parseBooleanMetadata(byKey[KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED]),
                askSimEveryTimeEnabled = parseBooleanMetadata(byKey[KEY_ASK_SIM_EVERY_TIME]),
                notificationActionSlots =
                    NotificationActionSlotsConfig.fromRawSlots(
                        slot1Raw = byKey[KEY_NOTIFICATION_ACTION_SLOT_1]?.metadataValue,
                        slot2Raw = byKey[KEY_NOTIFICATION_ACTION_SLOT_2]?.metadataValue,
                        slot3Raw = byKey[KEY_NOTIFICATION_ACTION_SLOT_3]?.metadataValue,
                        muteDurationRaw = byKey[KEY_NOTIFICATION_SHADE_MUTE_DURATION]?.metadataValue,
                        snoozeDurationRaw = byKey[KEY_NOTIFICATION_SHADE_SNOOZE_DURATION]?.metadataValue,
                    ),
            )
        }

        private fun parseBooleanMetadata(entity: AppMetadataEntity?): Boolean =
            entity?.metadataValue?.trim()?.equals("true", ignoreCase = true) == true

        suspend fun setNotificationPreviewPrivacyMode(
            mode: NotificationPreviewPrivacyMode,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE, mode.name, nowMillis)
            appMetadataDao.deleteByKey(KEY_HIDE_NOTIFICATION_PREVIEWS)
        }

        suspend fun setHideNotificationPreviews(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val privacyMode =
                if (enabled) {
                    NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT
                } else {
                    NotificationPreviewPrivacyMode.HIDE_OTP_CODES
                }
            setNotificationPreviewPrivacyMode(privacyMode, nowMillis)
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

        suspend fun setEnterKeySendsMessage(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_ENTER_KEY_SENDS_MESSAGE, enabled.toString(), nowMillis)
        }

        suspend fun setDoubleTapMessageAction(
            action: ConversationDoubleTapAction,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_CONVERSATION_DOUBLE_TAP_ACTION, action.name, nowMillis)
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

        suspend fun setNotificationActionSlots(
            config: NotificationActionSlotsConfig,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val normalized = config.normalize()
            upsert(KEY_NOTIFICATION_ACTION_SLOT_1, normalized.slot1.storageValue, nowMillis)
            upsert(KEY_NOTIFICATION_ACTION_SLOT_2, normalized.slot2.storageValue, nowMillis)
            upsert(KEY_NOTIFICATION_ACTION_SLOT_3, normalized.slot3.storageValue, nowMillis)
        }

        suspend fun setNotificationShadeMuteDuration(
            duration: NotificationShadeMuteDuration,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_NOTIFICATION_SHADE_MUTE_DURATION, duration.storageValue, nowMillis)
        }

        suspend fun setNotificationShadeSnoozeDuration(
            duration: NotificationShadeSnoozeDuration,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_NOTIFICATION_SHADE_SNOOZE_DURATION, duration.storageValue, nowMillis)
        }

        suspend fun resetNotificationActionSlots() {
            appMetadataDao.deleteByKey(KEY_NOTIFICATION_ACTION_SLOT_1)
            appMetadataDao.deleteByKey(KEY_NOTIFICATION_ACTION_SLOT_2)
            appMetadataDao.deleteByKey(KEY_NOTIFICATION_ACTION_SLOT_3)
            appMetadataDao.deleteByKey(KEY_NOTIFICATION_SHADE_MUTE_DURATION)
            appMetadataDao.deleteByKey(KEY_NOTIFICATION_SHADE_SNOOZE_DURATION)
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
            const val KEY_LONG_SMS_TO_MMS_MODE = OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE
            const val KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD =
                OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD
            const val KEY_SMS_SEND_DELAY_SECONDS = "sms_send_delay_seconds"
            const val KEY_ENTER_KEY_SENDS_MESSAGE = SHARED_KEY_ENTER_KEY_SENDS_MESSAGE
            const val KEY_CONVERSATION_DOUBLE_TAP_ACTION = SHARED_KEY_CONVERSATION_DOUBLE_TAP_ACTION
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
            const val KEY_NOTIFICATION_ACTION_SLOT_1 =
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_1
            const val KEY_NOTIFICATION_ACTION_SLOT_2 =
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_2
            const val KEY_NOTIFICATION_ACTION_SLOT_3 =
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_3
            const val KEY_NOTIFICATION_SHADE_MUTE_DURATION =
                NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION
            const val KEY_NOTIFICATION_SHADE_SNOOZE_DURATION =
                NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_SNOOZE_DURATION
            private val ALL_KEYS: List<String> =
                listOf(
                    KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                    KEY_HIDE_NOTIFICATION_PREVIEWS,
                    KEY_CHAT_FONT_SIZE,
                    KEY_CHAT_FONT_SCALE,
                    KEY_SIMPLE_CHARACTERS_ENABLED,
                    KEY_SWIPE_LEFT_OVERRIDE,
                    KEY_SWIPE_RIGHT_OVERRIDE,
                    KEY_CONVERSATION_DOUBLE_TAP_ACTION,
                    KEY_LONG_SMS_TO_MMS_MODE,
                    KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
                    KEY_SMS_SEND_DELAY_SECONDS,
                    KEY_ENTER_KEY_SENDS_MESSAGE,
                    KEY_REPEAT_UNREAD_INTERVAL_MINUTES,
                    KEY_REPEAT_UNREAD_MAX_COUNT,
                    KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED,
                    KEY_ASK_SIM_EVERY_TIME,
                    KEY_NOTIFICATION_ACTION_SLOT_1,
                    KEY_NOTIFICATION_ACTION_SLOT_2,
                    KEY_NOTIFICATION_ACTION_SLOT_3,
                    KEY_NOTIFICATION_SHADE_MUTE_DURATION,
                    KEY_NOTIFICATION_SHADE_SNOOZE_DURATION,
                )
            const val MIN_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD =
                OutgoingSendModeContract.MIN_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD
            const val MAX_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD =
                OutgoingSendModeContract.MAX_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD
            const val DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD =
                OutgoingSendModeContract.DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD
            val LONG_SMS_TO_MMS_PRESET_THRESHOLDS: List<Int> = listOf(3, 4, 5, 7)

            fun normalizeCustomThreshold(raw: Int): Int = OutgoingSendModeContract.normalizeLongSmsToMmsCustomThreshold(raw)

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
