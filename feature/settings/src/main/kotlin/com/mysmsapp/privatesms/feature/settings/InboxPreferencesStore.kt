package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Preview line density option for inbox thread/message list rows (`1`, `2`, or `3` lines).
 * Mirrors `InboxPreviewDensity` in `:feature:inbox` and defaults to [BALANCED] (2 lines).
 */
enum class InboxPreviewLineDensityOption(
    val maxLines: Int,
    val label: String,
) {
    COMPACT(maxLines = 1, label = "Compact"),
    BALANCED(maxLines = 2, label = "Balanced"),
    COMFORTABLE(maxLines = 3, label = "Comfortable"),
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
            combine(
                appMetadataDao.observeByKey(KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI),
                appMetadataDao.observeByKey(KEY_UNANSWERED_NUDGES_ENABLED),
                appMetadataDao.observeByKey(KEY_INBOX_PREVIEW_LINES),
            ) { reactionsEntity, nudgesEntity, densityEntity ->
                InboxPreferences(
                    showIphoneReactionsAsEmoji =
                        parseBooleanPreference(
                            raw = reactionsEntity?.metadataValue,
                            defaultValue = DEFAULT_SHOW_IPHONE_REACTIONS_AS_EMOJI,
                        ),
                    unansweredNudgesEnabled =
                        parseBooleanPreference(
                            raw = nudgesEntity?.metadataValue,
                            defaultValue = DEFAULT_UNANSWERED_NUDGES_ENABLED,
                        ),
                    inboxPreviewLineDensity =
                        InboxPreviewLineDensityOption.fromStorageValue(densityEntity?.metadataValue),
                )
            }

        suspend fun getPreferences(): InboxPreferences {
            val reactionsRaw = appMetadataDao.getByKey(KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI)?.metadataValue
            val nudgesRaw = appMetadataDao.getByKey(KEY_UNANSWERED_NUDGES_ENABLED)?.metadataValue
            val densityRaw = appMetadataDao.getByKey(KEY_INBOX_PREVIEW_LINES)?.metadataValue
            return InboxPreferences(
                showIphoneReactionsAsEmoji =
                    parseBooleanPreference(
                        raw = reactionsRaw,
                        defaultValue = DEFAULT_SHOW_IPHONE_REACTIONS_AS_EMOJI,
                    ),
                unansweredNudgesEnabled =
                    parseBooleanPreference(
                        raw = nudgesRaw,
                        defaultValue = DEFAULT_UNANSWERED_NUDGES_ENABLED,
                    ),
                inboxPreviewLineDensity = InboxPreviewLineDensityOption.fromStorageValue(densityRaw),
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

        companion object {
            const val KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI = "pref_show_iphone_reactions_as_emoji"
            const val KEY_UNANSWERED_NUDGES_ENABLED = "pref_unanswered_nudges_enabled"
            const val KEY_INBOX_PREVIEW_LINES = "pref_inbox_preview_lines"

            const val DEFAULT_SHOW_IPHONE_REACTIONS_AS_EMOJI = true
            const val DEFAULT_UNANSWERED_NUDGES_ENABLED = true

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
