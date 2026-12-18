package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-app chat message text size preference.
 */
enum class ChatFontSizeOption(
    val storageValue: String,
    val label: String,
) {
    SMALL(storageValue = "SMALL", label = "Small"),
    NORMAL(storageValue = "NORMAL", label = "Normal"),
    LARGE(storageValue = "LARGE", label = "Large"),
    EXTRA_LARGE(storageValue = "EXTRA_LARGE", label = "Extra Large"),
    ;

    companion object {
        fun fromStorageValue(raw: String?): ChatFontSizeOption =
            entries.firstOrNull { it.storageValue.equals(raw, ignoreCase = true) } ?: NORMAL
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
                appMetadataDao.observeByKey(KEY_HIDE_NOTIFICATION_PREVIEWS),
                appMetadataDao.observeByKey(KEY_CHAT_FONT_SIZE),
                appMetadataDao.observeByKey(KEY_SIMPLE_CHARACTERS_ENABLED),
                appMetadataDao.observeByKey(KEY_SWIPE_LEFT_OVERRIDE),
                appMetadataDao.observeByKey(KEY_SWIPE_RIGHT_OVERRIDE),
            ) { hidePreviews, fontSize, simpleChars, leftOverride, rightOverride ->
                SettingsExperiencePreferences(
                    hideNotificationPreviews =
                        hidePreviews?.metadataValue?.toBooleanStrictOrNull() ?: false,
                    chatFontSize = ChatFontSizeOption.fromStorageValue(fontSize?.metadataValue),
                    simpleCharactersEnabled =
                        simpleChars?.metadataValue?.toBooleanStrictOrNull() ?: false,
                    leftSwipeOverride =
                        SwipeActionUiOption.fromStorageValueOrNull(leftOverride?.metadataValue),
                    rightSwipeOverride =
                        SwipeActionUiOption.fromStorageValueOrNull(rightOverride?.metadataValue),
                )
            }

        fun observeHideNotificationPreviews(): Flow<Boolean> =
            appMetadataDao.observeByKey(KEY_HIDE_NOTIFICATION_PREVIEWS).map { entity ->
                entity?.metadataValue?.toBooleanStrictOrNull() ?: false
            }

        suspend fun setHideNotificationPreviews(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_HIDE_NOTIFICATION_PREVIEWS, enabled.toString(), nowMillis)
        }

        suspend fun setChatFontSize(
            option: ChatFontSizeOption,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsert(KEY_CHAT_FONT_SIZE, option.storageValue, nowMillis)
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

        private suspend fun upsert(
            key: String,
            value: String,
            nowMillis: Long,
        ) {
            val existing = appMetadataDao.getByKey(key)
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = key,
                    metadataValue = value,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
        }

        companion object {
            const val KEY_HIDE_NOTIFICATION_PREVIEWS = "notification_hide_sensitive_previews"
            const val KEY_CHAT_FONT_SIZE = "chat_font_size_option"
            const val KEY_SIMPLE_CHARACTERS_ENABLED = "sms_simple_characters_enabled"
            const val KEY_SWIPE_LEFT_OVERRIDE = "inbox_swipe_left_override"
            const val KEY_SWIPE_RIGHT_OVERRIDE = "inbox_swipe_right_override"
        }
    }
