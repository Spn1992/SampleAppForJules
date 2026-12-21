@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.search

import android.content.res.Resources
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class SavedSearchPreset(
    val id: String,
    val name: String,
    val query: String = "",
    val filters: SearchFilterCriteria = SearchFilterCriteria(),
    val createdAtEpochMillis: Long = 0L,
)

/**
 * Local encrypted persistence store for search history opt-out preference and saved search presets,
 * backed by [AppMetadataDao] inside SQLCipher (with an in-memory fallback for unit tests).
 */
@Singleton
class SearchPreferencesAndSavedSearchStore private constructor(
    private val appMetadataDao: AppMetadataDao?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {
    @Inject
    constructor(
        appMetadataDao: AppMetadataDao,
    ) : this(
        appMetadataDao = appMetadataDao,
        internalMarker = 0,
    )

    constructor() : this(
        appMetadataDao = null,
        internalMarker = 0,
    )

    private val inMemoryHistoryEnabled = MutableStateFlow(true)
    private val inMemorySavedSearches = MutableStateFlow<List<SavedSearchPreset>>(emptyList())

    fun observeSearchHistoryEnabled(): Flow<Boolean> {
        val dao = appMetadataDao ?: return inMemoryHistoryEnabled
        return dao.observeByKey(KEY_SEARCH_HISTORY_ENABLED).map { entity ->
            parseHistoryEnabled(entity?.metadataValue)
        }
    }

    suspend fun isSearchHistoryEnabled(): Boolean {
        val dao = appMetadataDao ?: return inMemoryHistoryEnabled.value
        return parseHistoryEnabled(dao.getByKey(KEY_SEARCH_HISTORY_ENABLED)?.metadataValue)
    }

    suspend fun setSearchHistoryEnabled(
        enabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val dao = appMetadataDao
        if (dao == null) {
            inMemoryHistoryEnabled.value = enabled
            return
        }
        dao.upsertValue(
            key = KEY_SEARCH_HISTORY_ENABLED,
            value = enabled.toString(),
            nowMillis = nowMillis,
        )
    }

    fun observeSavedSearches(): Flow<List<SavedSearchPreset>> {
        val dao = appMetadataDao ?: return inMemorySavedSearches
        return dao.observeByKey(KEY_SAVED_SEARCHES).map { entity ->
            decodeSavedSearches(entity?.metadataValue)
        }
    }

    suspend fun getSavedSearches(): List<SavedSearchPreset> {
        val dao = appMetadataDao ?: return inMemorySavedSearches.value
        return decodeSavedSearches(dao.getByKey(KEY_SAVED_SEARCHES)?.metadataValue)
    }

    suspend fun saveSearch(
        name: String?,
        query: String,
        filters: SearchFilterCriteria,
        nowMillis: Long = System.currentTimeMillis(),
    ): SavedSearchPreset? {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty() && !filters.hasActiveFilters) return null
        val resolvedName =
            name
                ?.trim()
                ?.take(MAX_PRESET_NAME_LENGTH)
                ?.takeIf { it.isNotEmpty() }
                ?: buildDefaultSavedSearchName(trimmedQuery, filters)
        val normalizedQuery = trimmedQuery.lowercase(Locale.ROOT)
        val current = getSavedSearches()
        val existingMatch =
            current.firstOrNull { preset ->
                preset.query.trim().lowercase(Locale.ROOT) == normalizedQuery && preset.filters == filters
            }
        val preset =
            SavedSearchPreset(
                id = existingMatch?.id ?: UUID.randomUUID().toString(),
                name = resolvedName,
                query = trimmedQuery,
                filters = filters,
                createdAtEpochMillis = nowMillis,
            )
        val updated =
            (listOf(preset) + current.filterNot { it.id == preset.id })
                .take(MAX_SAVED_SEARCHES)
        persistSavedSearches(updated, nowMillis)
        return preset
    }

    suspend fun deleteSavedSearch(
        presetId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val current = getSavedSearches()
        val updated = current.filterNot { it.id == presetId }
        if (updated.size == current.size) return
        persistSavedSearches(updated, nowMillis)
    }

    suspend fun restoreSavedSearch(
        preset: SavedSearchPreset,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val current = getSavedSearches()
        val updated =
            (listOf(preset) + current.filterNot { it.id == preset.id })
                .sortedByDescending { it.createdAtEpochMillis }
                .take(MAX_SAVED_SEARCHES)
        persistSavedSearches(updated, nowMillis)
    }

    private suspend fun persistSavedSearches(
        presets: List<SavedSearchPreset>,
        nowMillis: Long,
    ) {
        val dao = appMetadataDao
        if (dao == null) {
            inMemorySavedSearches.value = presets
            return
        }
        dao.upsertValue(
            key = KEY_SAVED_SEARCHES,
            value = encodeSavedSearches(presets),
            nowMillis = nowMillis,
        )
    }

    companion object {
        const val KEY_SEARCH_HISTORY_ENABLED = "search_history_enabled"
        const val KEY_SAVED_SEARCHES = "search_saved_presets_v1"
        const val MAX_SAVED_SEARCHES = 20
        const val MAX_PRESET_NAME_LENGTH = 64

        private fun parseHistoryEnabled(raw: String?): Boolean = raw?.toBooleanStrictOrNull() ?: true

        internal fun encodeSavedSearches(presets: List<SavedSearchPreset>): String {
            val array = JSONArray()
            for (preset in presets) {
                array.put(encodePreset(preset))
            }
            return array.toString()
        }

        internal fun decodeSavedSearches(raw: String?): List<SavedSearchPreset> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                val parsed = ArrayList<SavedSearchPreset>(array.length())
                for (index in 0 until array.length()) {
                    val obj = array.optJSONObject(index) ?: continue
                    decodePreset(obj)?.let { parsed += it }
                }
                parsed.take(MAX_SAVED_SEARCHES)
            }.getOrDefault(emptyList())
        }

        private fun encodePreset(preset: SavedSearchPreset): JSONObject {
            val filters = preset.filters
            return JSONObject().apply {
                put("id", preset.id)
                put("name", preset.name)
                put("query", preset.query)
                put("createdAt", preset.createdAtEpochMillis)
                filters.category?.let { put("category", it.name) }
                put("dateRange", filters.dateRange.name)
                put("simFilter", filters.simFilter.name)
                put("attachmentsOnly", filters.attachmentsOnly)
                put("amountOnly", filters.amountOnly)
                put("unreadOnly", filters.unreadOnly)
                put("linksOnly", filters.linksOnly)
                put("mediaFilter", filters.mediaFilter.name)
                put("contactFilter", filters.contactFilter)
                put("starredOnly", filters.starredOnly)
                put("senderTypeFilter", filters.senderTypeFilter.name)
                filters.customStartMillis?.let { put("customStartMillis", it) }
                filters.customEndMillis?.let { put("customEndMillis", it) }
            }
        }

        private fun decodePreset(obj: JSONObject): SavedSearchPreset? {
            val id = obj.optString("id", "").trim()
            val name = obj.optString("name", "").trim()
            if (id.isEmpty() || name.isEmpty()) return null
            val query = obj.optString("query", "").trim()
            val filters = decodeFilterCriteria(obj)
            if (query.isEmpty() && !filters.hasActiveFilters) return null
            return SavedSearchPreset(
                id = id,
                name = name,
                query = query,
                filters = filters,
                createdAtEpochMillis = obj.optLong("createdAt", 0L),
            )
        }

        private fun decodeFilterCriteria(obj: JSONObject): SearchFilterCriteria {
            val category =
                obj
                    .optString("category", "")
                    .takeIf { it.isNotBlank() }
                    ?.let { raw -> runCatching { SmsCategory.valueOf(raw) }.getOrNull() }
            val dateRange =
                obj
                    .optString("dateRange", SearchDateRange.ANY.name)
                    .let { raw -> runCatching { SearchDateRange.valueOf(raw) }.getOrDefault(SearchDateRange.ANY) }
            val simFilter =
                obj
                    .optString("simFilter", SearchSimFilter.ANY.name)
                    .let { raw -> runCatching { SearchSimFilter.valueOf(raw) }.getOrDefault(SearchSimFilter.ANY) }
            val mediaFilter =
                obj
                    .optString("mediaFilter", SearchMediaFilter.ANY.name)
                    .let { raw -> runCatching { SearchMediaFilter.valueOf(raw) }.getOrDefault(SearchMediaFilter.ANY) }
            val senderTypeFilter =
                obj
                    .optString("senderTypeFilter", SearchSenderTypeFilter.ANY.name)
                    .let { raw ->
                        runCatching { SearchSenderTypeFilter.valueOf(raw) }.getOrDefault(SearchSenderTypeFilter.ANY)
                    }
            val customStartMillis = if (obj.has("customStartMillis")) obj.optLong("customStartMillis") else null
            val customEndMillis = if (obj.has("customEndMillis")) obj.optLong("customEndMillis") else null
            return SearchFilterCriteria(
                category = category,
                dateRange = dateRange,
                simFilter = simFilter,
                attachmentsOnly = obj.optBoolean("attachmentsOnly", false),
                amountOnly = obj.optBoolean("amountOnly", false),
                unreadOnly = obj.optBoolean("unreadOnly", false),
                linksOnly = obj.optBoolean("linksOnly", false),
                mediaFilter = mediaFilter,
                contactFilter = obj.optString("contactFilter", ""),
                starredOnly = obj.optBoolean("starredOnly", false),
                senderTypeFilter = senderTypeFilter,
                customStartMillis = customStartMillis,
                customEndMillis = customEndMillis,
            )
        }
    }
}

internal fun findMatchingSavedSearch(
    query: String,
    filters: SearchFilterCriteria,
    savedSearches: List<SavedSearchPreset>,
): SavedSearchPreset? {
    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    if (normalizedQuery.isEmpty() && !filters.hasActiveFilters) return null
    return savedSearches.firstOrNull { preset ->
        preset.query.trim().lowercase(Locale.ROOT) == normalizedQuery && preset.filters == filters
    }
}

internal fun isCurrentSearchSaved(
    query: String,
    filters: SearchFilterCriteria,
    savedSearches: List<SavedSearchPreset>,
): Boolean = findMatchingSavedSearch(query, filters, savedSearches) != null

internal fun buildDefaultSavedSearchName(
    resources: Resources,
    query: String,
    filters: SearchFilterCriteria,
): String {
    val trimmedQuery = query.trim()
    val filterTokens = collectSavedSearchFilterTokens(resources, filters)
    val raw =
        when {
            trimmedQuery.isNotEmpty() && filterTokens.isNotEmpty() ->
                "$trimmedQuery · ${filterTokens.take(2).joinToString(", ")}"
            trimmedQuery.isNotEmpty() -> trimmedQuery
            filterTokens.isNotEmpty() -> filterTokens.take(3).joinToString(" · ")
            else -> resources.getString(R.string.offline_search_saved_default_name)
        }
    return raw.take(SearchPreferencesAndSavedSearchStore.MAX_PRESET_NAME_LENGTH)
}

internal fun buildDefaultSavedSearchName(
    query: String,
    filters: SearchFilterCriteria,
): String {
    val trimmedQuery = query.trim()
    val filterTokens = collectSavedSearchFilterTokens(filters)
    val raw =
        when {
            trimmedQuery.isNotEmpty() && filterTokens.isNotEmpty() ->
                "$trimmedQuery · ${filterTokens.take(2).joinToString(", ")}"
            trimmedQuery.isNotEmpty() -> trimmedQuery
            filterTokens.isNotEmpty() -> filterTokens.take(3).joinToString(" · ")
            else -> "Saved search"
        }
    return raw.take(SearchPreferencesAndSavedSearchStore.MAX_PRESET_NAME_LENGTH)
}

internal fun formatSavedSearchSubtitle(
    resources: Resources,
    preset: SavedSearchPreset,
): String {
    val parts = mutableListOf<String>()
    if (preset.query.isNotBlank()) {
        parts += "\"${preset.query.trim()}\""
    }
    parts += collectSavedSearchFilterTokens(resources, preset.filters)
    return parts.joinToString(" · ")
}

internal fun formatSavedSearchSubtitle(preset: SavedSearchPreset): String {
    val parts = mutableListOf<String>()
    if (preset.query.isNotBlank()) {
        parts += "\"${preset.query.trim()}\""
    }
    parts += collectSavedSearchFilterTokens(preset.filters)
    return parts.joinToString(" · ")
}

@Suppress("CyclomaticComplexMethod")
private fun collectSavedSearchFilterTokens(
    resources: Resources,
    filters: SearchFilterCriteria,
): List<String> {
    val tokens = mutableListOf<String>()
    if (filters.starredOnly) tokens += resources.getString(R.string.offline_search_filter_starred)
    if (filters.unreadOnly) tokens += resources.getString(R.string.offline_search_filter_unread)
    if (filters.linksOnly) tokens += resources.getString(R.string.offline_search_filter_links)
    resolveMediaFilterToken(resources, filters)?.let { tokens += it }
    when (filters.senderTypeFilter) {
        SearchSenderTypeFilter.KNOWN -> tokens += resources.getString(R.string.offline_search_filter_sender_type_known)
        SearchSenderTypeFilter.UNKNOWN -> tokens += resources.getString(R.string.offline_search_filter_sender_type_unknown)
        SearchSenderTypeFilter.ANY -> Unit
    }
    filters.category?.let { category ->
        tokens += resources.getString(categoryLabelRes(category))
    }
    if (filters.amountOnly) tokens += resources.getString(R.string.offline_search_filter_amounts)
    when (filters.simFilter) {
        SearchSimFilter.SIM_1 -> tokens += resources.getString(R.string.offline_search_filter_sim_1)
        SearchSimFilter.SIM_2 -> tokens += resources.getString(R.string.offline_search_filter_sim_2)
        SearchSimFilter.ANY -> Unit
    }
    resolveDateFilterToken(resources, filters)?.let { tokens += it }
    if (filters.contactFilter.isNotBlank()) {
        tokens += resources.getString(R.string.offline_search_filter_sender_value, filters.contactFilter.trim())
    }
    return tokens
}

private fun resolveMediaFilterToken(
    resources: Resources,
    filters: SearchFilterCriteria,
): String? =
    when (filters.mediaFilter) {
        SearchMediaFilter.IMAGES -> resources.getString(R.string.offline_search_filter_media_images)
        SearchMediaFilter.VIDEOS -> resources.getString(R.string.offline_search_filter_media_videos)
        SearchMediaFilter.ATTACHMENTS -> resources.getString(R.string.offline_search_filter_media_files)
        SearchMediaFilter.ANY ->
            if (filters.attachmentsOnly) {
                resources.getString(R.string.offline_search_filter_media_files)
            } else {
                null
            }
    }

private fun categoryLabelRes(category: SmsCategory): Int =
    when (category) {
        SmsCategory.TRANSACTIONS -> R.string.offline_search_category_transactions
        SmsCategory.PROMOTIONS -> R.string.offline_search_category_promotions
        SmsCategory.PERSONAL -> R.string.offline_search_category_personal
        SmsCategory.SPAM -> R.string.offline_search_category_spam
        SmsCategory.GENERAL -> R.string.offline_search_category_general
        SmsCategory.CUSTOM_FOLDER -> R.string.offline_search_category_custom
    }

private fun resolveDateFilterToken(
    resources: Resources,
    filters: SearchFilterCriteria,
): String? =
    when {
        filters.hasCustomDateRange -> resources.getString(R.string.offline_search_filter_custom_dates)
        filters.dateRange == SearchDateRange.LAST_7_DAYS -> resources.getString(R.string.offline_search_filter_date_7d)
        filters.dateRange == SearchDateRange.LAST_30_DAYS -> resources.getString(R.string.offline_search_filter_date_30d)
        filters.dateRange == SearchDateRange.LAST_90_DAYS -> resources.getString(R.string.offline_search_filter_date_90d)
        else -> null
    }

@Suppress("CyclomaticComplexMethod")
private fun collectSavedSearchFilterTokens(filters: SearchFilterCriteria): List<String> {
    val tokens = mutableListOf<String>()
    if (filters.starredOnly) tokens += "Starred"
    if (filters.unreadOnly) tokens += "Unread"
    if (filters.linksOnly) tokens += "Links"
    if (filters.mediaFilter != SearchMediaFilter.ANY) {
        tokens += filters.mediaFilter.label
    } else if (filters.attachmentsOnly) {
        tokens += "Files"
    }
    if (filters.senderTypeFilter != SearchSenderTypeFilter.ANY) {
        tokens += filters.senderTypeFilter.label
    }
    filters.category?.let { category ->
        tokens +=
            when (category) {
                SmsCategory.TRANSACTIONS -> "Transactions"
                SmsCategory.PROMOTIONS -> "Promotions"
                SmsCategory.PERSONAL -> "Personal"
                SmsCategory.SPAM -> "Spam"
                SmsCategory.GENERAL -> "General"
                SmsCategory.CUSTOM_FOLDER -> "Custom"
            }
    }
    if (filters.amountOnly) tokens += "Amounts"
    if (filters.simFilter != SearchSimFilter.ANY) tokens += filters.simFilter.label
    if (filters.hasCustomDateRange) {
        tokens += "Custom dates"
    } else if (filters.dateRange != SearchDateRange.ANY) {
        tokens += filters.dateRange.label
    }
    if (filters.contactFilter.isNotBlank()) {
        tokens += "Sender: ${filters.contactFilter.trim()}"
    }
    return tokens
}
