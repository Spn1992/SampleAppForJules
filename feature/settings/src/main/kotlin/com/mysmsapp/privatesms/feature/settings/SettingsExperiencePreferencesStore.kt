package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * In-app chat message text size preference.
 */
enum class ChatFontSizeOption(
    val storageValue: String,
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
    val label: String,
    val coreAction: InboxSwipeAction?,
) {
    OFF(storageValue = "OFF", label = "Off", coreAction = null),
    PIN(storageValue = "PIN", label = "Pin / Unpin", coreAction = null),
    MARK_READ_UNREAD(
        storageValue = InboxSwipeAction.MARK_READ_UNREAD.name,
        label = InboxSwipeAction.MARK_READ_UNREAD.label,
        coreAction = InboxSwipeAction.MARK_READ_UNREAD,
    ),
    ARCHIVE(
        storageValue = InboxSwipeAction.ARCHIVE.name,
        label = InboxSwipeAction.ARCHIVE.label,
        coreAction = InboxSwipeAction.ARCHIVE,
    ),
    MOVE_TO(
        storageValue = InboxSwipeAction.MOVE_TO.name,
        label = InboxSwipeAction.MOVE_TO.label,
        coreAction = InboxSwipeAction.MOVE_TO,
    ),
    STAR(
        storageValue = InboxSwipeAction.STAR.name,
        label = InboxSwipeAction.STAR.label,
        coreAction = InboxSwipeAction.STAR,
    ),
    MOVE_TO_TRASH(
        storageValue = InboxSwipeAction.MOVE_TO_TRASH.name,
        label = InboxSwipeAction.MOVE_TO_TRASH.label,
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

data class SettingsExperiencePreferences(
    val hideNotificationPreviews: Boolean = false,
    val chatFontSize: ChatFontSizeOption = ChatFontSizeOption.NORMAL,
    val simpleCharactersEnabled: Boolean = false,
    val leftSwipeOverride: SwipeActionUiOption? = null,
    val rightSwipeOverride: SwipeActionUiOption? = null,
)

/**
 * Persists Wave AR6 Settings experience preferences inside encrypted [AppMetadataDao]
 * without requiring schema or module changes outside `:feature:settings`.
 */
@Singleton
class SettingsExperiencePreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observePreferences(): Flow<SettingsExperiencePreferences> =
            combine(
                appMetadataDao.observeByKey(KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE),
                appMetadataDao.observeByKey(KEY_HIDE_NOTIFICATION_PREVIEWS),
                appMetadataDao.observeByKey(KEY_CHAT_FONT_SIZE),
                appMetadataDao.observeByKey(KEY_CHAT_FONT_SCALE),
                appMetadataDao.observeByKey(KEY_SIMPLE_CHARACTERS_ENABLED),
                appMetadataDao.observeByKey(KEY_SWIPE_LEFT_OVERRIDE),
                appMetadataDao.observeByKey(KEY_SWIPE_RIGHT_OVERRIDE),
            ) { values ->
                val privacyMode = values[0]
                val legacyHidePreviews = values[1]
                val fontSize = values[2]
                val fontScale = values[3]
                val simpleChars = values[4]
                val leftOverride = values[5]
                val rightOverride = values[6]
                SettingsExperiencePreferences(
                    hideNotificationPreviews = resolveHideNotificationPreviews(privacyMode, legacyHidePreviews),
                    chatFontSize = resolveChatFontSize(fontSize, fontScale),
                    simpleCharactersEnabled =
                        simpleChars?.metadataValue?.toBooleanStrictOrNull() ?: false,
                    leftSwipeOverride =
                        SwipeActionUiOption.fromStorageValueOrNull(leftOverride?.metadataValue),
                    rightSwipeOverride =
                        SwipeActionUiOption.fromStorageValueOrNull(rightOverride?.metadataValue),
                )
            }

        fun observeHideNotificationPreviews(): Flow<Boolean> =
            combine(
                appMetadataDao.observeByKey(KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE),
                appMetadataDao.observeByKey(KEY_HIDE_NOTIFICATION_PREVIEWS),
            ) { privacyMode, legacyHidePreviews ->
                resolveHideNotificationPreviews(privacyMode, legacyHidePreviews)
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

        private fun resolveHideNotificationPreviews(
            privacyMode: AppMetadataEntity?,
            legacyHidePreviews: AppMetadataEntity?,
        ): Boolean =
            if (privacyMode != null) {
                privacyMode.metadataValue.equals(PRIVACY_MODE_HIDE_SENDER_AND_CONTENT, ignoreCase = true)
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
            const val KEY_SWIPE_LEFT_OVERRIDE = "inbox_swipe_left_override"
            const val KEY_SWIPE_RIGHT_OVERRIDE = "inbox_swipe_right_override"
            const val PRIVACY_MODE_HIDE_SENDER_AND_CONTENT = "HIDE_SENDER_AND_CONTENT"
            const val PRIVACY_MODE_HIDE_OTP_CODES = "HIDE_OTP_CODES"
        }
    }
