package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.common.parseKeepArchivedChatsArchived
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.InboxSortMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton
import com.mysmsapp.privatesms.core.common.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED as SHARED_KEY_KEEP_ARCHIVED_CHATS_ARCHIVED

/**
 * Preview line density option for inbox thread/message list rows (`1`, `2`, or `3` lines).
 * Mirrors `InboxPreviewDensity` in `:feature:inbox` and defaults to [BALANCED] (2 lines).
 */
enum class InboxPreviewLineDensityOption(
    val maxLines: Int,
) {
    COMPACT(maxLines = 1),
    BALANCED(maxLines = 2),
    COMFORTABLE(maxLines = 3),
    ;

    companion object {
        val DEFAULT: InboxPreviewLineDensityOption = BALANCED

        fun fromLineCount(lines: Int?): InboxPreviewLineDensityOption =
            when (lines) {
                1 -> COMPACT
                3 -> COMFORTABLE
                else -> BALANCED
            }

        fun fromStorageValue(raw: String?): InboxPreviewLineDensityOption {
            if (raw.isNullOrBlank()) return DEFAULT
            val trimmed = raw.trim()
            trimmed.toIntOrNull()?.let { return fromLineCount(it) }
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) } ?: DEFAULT
        }
    }
}

data class InboxPreferences(
    val showIphoneReactionsAsEmoji: Boolean = InboxPreferencesStore.DEFAULT_SHOW_IPHONE_REACTIONS_AS_EMOJI,
    val unansweredNudgesEnabled: Boolean = InboxPreferencesStore.DEFAULT_UNANSWERED_NUDGES_ENABLED,
    val inboxPreviewLineDensity: InboxPreviewLineDensityOption = InboxPreviewLineDensityOption.DEFAULT,
    val inboxSortMode: InboxSortMode = InboxSortMode.DEFAULT,
    val keepArchivedChatsArchived: Boolean = InboxPreferencesStore.DEFAULT_KEEP_ARCHIVED_CHATS_ARCHIVED,
)

/**
 * Persists Wave G15 inbox and conversation display preferences inside encrypted [AppMetadataDao]
 * using the exact keys, serialization, and fallback parsing expected by `:feature:inbox`.
 */
@Singleton
class InboxPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observePreferences(): Flow<InboxPreferences> =
            appMetadataDao
                .observeByKeys(ALL_KEYS)
                .map(::parsePreferences)
                .distinctUntilChanged()

        suspend fun getPreferences(): InboxPreferences = parsePreferences(appMetadataDao.getByKeys(ALL_KEYS))

        private fun parsePreferences(entities: List<AppMetadataEntity>): InboxPreferences {
            val valuesByKey = entities.associateBy({ it.metadataKey }, { it.metadataValue })
            return InboxPreferences(
                showIphoneReactionsAsEmoji =
                    parseBooleanPreference(
                        raw = valuesByKey[KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI],
                        defaultValue = DEFAULT_SHOW_IPHONE_REACTIONS_AS_EMOJI,
                    ),
                unansweredNudgesEnabled =
                    parseBooleanPreference(
                        raw = valuesByKey[KEY_UNANSWERED_NUDGES_ENABLED],
                        defaultValue = DEFAULT_UNANSWERED_NUDGES_ENABLED,
                    ),
                inboxPreviewLineDensity =
                    InboxPreviewLineDensityOption.fromStorageValue(valuesByKey[KEY_INBOX_PREVIEW_LINES]),
                inboxSortMode =
                    InboxSortMode.fromStorageValue(valuesByKey[KEY_INBOX_SORT_MODE]),
                keepArchivedChatsArchived =
                    parseKeepArchivedChatsArchived(valuesByKey[KEY_KEEP_ARCHIVED_CHATS_ARCHIVED]),
            )
        }

        suspend fun setShowIphoneReactionsAsEmoji(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI,
                value = enabled.toString(),
                nowMillis = nowMillis,
            )
        }

        suspend fun setUnansweredNudgesEnabled(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_UNANSWERED_NUDGES_ENABLED,
                value = enabled.toString(),
                nowMillis = nowMillis,
            )
        }

        suspend fun setInboxPreviewLineDensity(
            density: InboxPreviewLineDensityOption,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_INBOX_PREVIEW_LINES,
                value = density.maxLines.toString(),
                nowMillis = nowMillis,
            )
        }

        suspend fun setInboxSortMode(
            sortMode: InboxSortMode,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_INBOX_SORT_MODE,
                value = sortMode.storageValue,
                nowMillis = nowMillis,
            )
        }

        suspend fun setKeepArchivedChatsArchived(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_KEEP_ARCHIVED_CHATS_ARCHIVED,
                value = enabled.toString(),
                nowMillis = nowMillis,
            )
        }

        companion object {
            const val KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI = "pref_show_iphone_reactions_as_emoji"
            const val KEY_UNANSWERED_NUDGES_ENABLED = "pref_unanswered_nudges_enabled"
            const val KEY_INBOX_PREVIEW_LINES = "pref_inbox_preview_lines"
            const val KEY_INBOX_SORT_MODE = "pref_inbox_sort_mode"
            const val KEY_KEEP_ARCHIVED_CHATS_ARCHIVED = SHARED_KEY_KEEP_ARCHIVED_CHATS_ARCHIVED
            private val ALL_KEYS: List<String> =
                listOf(
                    KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI,
                    KEY_UNANSWERED_NUDGES_ENABLED,
                    KEY_INBOX_PREVIEW_LINES,
                    KEY_INBOX_SORT_MODE,
                    KEY_KEEP_ARCHIVED_CHATS_ARCHIVED,
                )

            const val DEFAULT_SHOW_IPHONE_REACTIONS_AS_EMOJI = true
            const val DEFAULT_UNANSWERED_NUDGES_ENABLED = true
            const val DEFAULT_KEEP_ARCHIVED_CHATS_ARCHIVED = false

            internal fun parseBooleanPreference(
                raw: String?,
                defaultValue: Boolean,
            ): Boolean {
                val normalized = raw?.trim()?.lowercase() ?: return defaultValue
                return when (normalized) {
                    "false", "0", "off", "no" -> false
                    else -> true
                }
            }
        }
    }
