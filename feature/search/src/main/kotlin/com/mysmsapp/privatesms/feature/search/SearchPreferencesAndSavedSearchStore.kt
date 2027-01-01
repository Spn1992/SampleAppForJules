@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.res.Resources
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.model.SmsCategory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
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
    private val resources: Resources?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {
    @Inject
    constructor(
        appMetadataDao: AppMetadataDao,
        @ApplicationContext context: Context,
    ) : this(
        appMetadataDao = appMetadataDao,
        resources = context.resources,
        internalMarker = 0,
    )

    constructor(
        appMetadataDao: AppMetadataDao,
        resources: Resources? = null,
    ) : this(
        appMetadataDao = appMetadataDao,
        resources = resources,
        internalMarker = 0,
    )

    constructor(
        resources: Resources? = null,
    ) : this(
        appMetadataDao = null,
        resources = resources,
        internalMarker = 0,
    )

    private val inMemoryHistoryEnabled = MutableStateFlow(true)
    private val inMemorySavedSearches = MutableStateFlow<List<SavedSearchPreset>>(emptyList())

    fun observeSearchHistoryEnabled(): Flow<Boolean> {
        val dao = appMetadataDao ?: return inMemoryHistoryEnabled
        return dao
            .observeByKey(KEY_SEARCH_HISTORY_ENABLED)
            .map { entity -> entity?.metadataValue }
            .distinctUntilChanged()
            .map { raw -> parseHistoryEnabled(raw) }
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
        return dao
            .observeByKey(KEY_SAVED_SEARCHES)
            .map { entity -> entity?.metadataValue }
            .distinctUntilChanged()
            .map { raw -> decodeSavedSearches(raw) }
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
        val normalizedFilters = filters.normalizedForSavedSearch()
        if (trimmedQuery.isEmpty() && !normalizedFilters.hasActiveFilters) return null
        val resolvedName =
            name
                ?.trim()
                ?.take(MAX_PRESET_NAME_LENGTH)
                ?.takeIf { it.isNotEmpty() }
                ?: resources?.let { buildDefaultSavedSearchName(it, trimmedQuery, normalizedFilters) }
                ?: trimmedQuery.take(MAX_PRESET_NAME_LENGTH)
        val normalizedQuery = trimmedQuery.lowercase(Locale.ROOT)
        val current = getSavedSearches()
        val existingMatch =
            current.firstOrNull { preset ->
                preset.query.trim().lowercase(Locale.ROOT) == normalizedQuery &&
                    preset.filters.normalizedForSavedSearch() == normalizedFilters
            }
        val preset =
            SavedSearchPreset(
                id = existingMatch?.id ?: UUID.randomUUID().toString(),
                name = resolvedName,
                query = trimmedQuery,
                filters = normalizedFilters,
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
        val normalizedPreset = preset.copy(filters = preset.filters.normalizedDestination())
        val current = getSavedSearches()
        val updated =
            (listOf(normalizedPreset) + current.filterNot { it.id == normalizedPreset.id })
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
            val filters = preset.filters.normalizedDestination()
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
                put("draftsOnly", filters.draftsOnly)
                put("failedOnly", filters.failedOnly)
                put("linksOnly", filters.linksOnly)
                put("mediaFilter", filters.mediaFilter.name)
                put("contactFilter", filters.contactFilter)
                put("starredOnly", filters.starredOnly)
                put("senderTypeFilter", filters.senderTypeFilter.name)
                put("directionFilter", filters.directionFilter.name)
                put("archiveFilter", filters.archiveFilter.name)
                filters.customFolderName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { put("customFolderName", it) }
                filters.customStartMillis?.let { put("customStartMillis", it) }
                filters.customEndMillis?.let { put("customEndMillis", it) }
                val (normalizedMinAmount, normalizedMaxAmount) = normalizeAmountBounds(filters.minAmount, filters.maxAmount)
                normalizedMinAmount?.let { put("minAmount", it) }
                normalizedMaxAmount?.let { put("maxAmount", it) }
                filters.normalizedCurrencyCode?.let { put("currencyCode", it) }
                put("sortOrder", filters.sortOrder.name)
                put("resultGrouping", filters.resultGrouping.name)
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

        private inline fun <reified E : Enum<E>> JSONObject.optEnumOrDefault(
            key: String,
            defaultValue: E,
        ): E =
            optString(key, defaultValue.name)
                .let { raw -> runCatching { enumValueOf<E>(raw) }.getOrDefault(defaultValue) }

        private fun decodeFilterCriteria(obj: JSONObject): SearchFilterCriteria {
            val category =
                obj
                    .optString("category", "")
                    .takeIf { it.isNotBlank() }
                    ?.let { raw -> runCatching { SmsCategory.valueOf(raw) }.getOrNull() }
            val customFolderName =
                obj
                    .optString("customFolderName", "")
                    .trim()
                    .takeIf { it.isNotEmpty() }
            val rawMinAmount =
                if (obj.has("minAmount") && !obj.isNull("minAmount")) {
                    obj.optDouble("minAmount")
                } else {
                    null
                }
            val rawMaxAmount =
                if (obj.has("maxAmount") && !obj.isNull("maxAmount")) {
                    obj.optDouble("maxAmount")
                } else {
                    null
                }
            val (normalizedMinAmount, normalizedMaxAmount) = normalizeAmountBounds(rawMinAmount, rawMaxAmount)
            val currencyCode =
                obj
                    .optString("currencyCode", "")
                    .takeIf { it.isNotBlank() }
                    ?.let(::normalizeAmountCurrencyCode)
            return SearchFilterCriteria(
                category = category,
                dateRange = obj.optEnumOrDefault("dateRange", SearchDateRange.ANY),
                simFilter = obj.optEnumOrDefault("simFilter", SearchSimFilter.ANY),
                attachmentsOnly = obj.optBoolean("attachmentsOnly", false),
                amountOnly = obj.optBoolean("amountOnly", false),
                unreadOnly = obj.optBoolean("unreadOnly", false),
                draftsOnly = obj.optBoolean("draftsOnly", false),
                failedOnly = obj.optBoolean("failedOnly", false),
                linksOnly = obj.optBoolean("linksOnly", false),
                mediaFilter = obj.optEnumOrDefault("mediaFilter", SearchMediaFilter.ANY),
                contactFilter = obj.optString("contactFilter", ""),
                starredOnly = obj.optBoolean("starredOnly", false),
                senderTypeFilter = obj.optEnumOrDefault("senderTypeFilter", SearchSenderTypeFilter.ANY),
                directionFilter = obj.optEnumOrDefault("directionFilter", SearchDirectionFilter.ANY),
                archiveFilter = obj.optEnumOrDefault("archiveFilter", SearchArchiveFilter.ALL),
                customFolderName = customFolderName,
                customStartMillis = if (obj.has("customStartMillis")) obj.optLong("customStartMillis") else null,
                customEndMillis = if (obj.has("customEndMillis")) obj.optLong("customEndMillis") else null,
                minAmount = normalizedMinAmount,
                maxAmount = normalizedMaxAmount,
                currencyCode = currencyCode,
                sortOrder = obj.optEnumOrDefault("sortOrder", SearchSortOrder.NEWEST_FIRST),
                resultGrouping = obj.optEnumOrDefault("resultGrouping", SearchResultGrouping.MESSAGES),
            ).normalizedDestination()
        }
    }
}

internal fun findMatchingSavedSearch(
    query: String,
    filters: SearchFilterCriteria,
    savedSearches: List<SavedSearchPreset>,
): SavedSearchPreset? {
    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    val normalizedFilters = filters.normalizedForSavedSearch()
    if (normalizedQuery.isEmpty() && !normalizedFilters.hasActiveFilters) return null
    return savedSearches.firstOrNull { preset ->
        preset.query.trim().lowercase(Locale.ROOT) == normalizedQuery &&
            preset.filters.normalizedForSavedSearch() == normalizedFilters
    }
}

private fun SearchFilterCriteria.normalizedForSavedSearch(): SearchFilterCriteria {
    val dest = normalizedDestination()
    val (normalizedMin, normalizedMax) = normalizeAmountBounds(dest.minAmount, dest.maxAmount)
    val normalizedCurrency = dest.normalizedCurrencyCode
    return if (dest.minAmount != normalizedMin || dest.maxAmount != normalizedMax || dest.currencyCode != normalizedCurrency) {
        dest.copy(minAmount = normalizedMin, maxAmount = normalizedMax, currencyCode = normalizedCurrency)
    } else {
        dest
    }
}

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

@Suppress("CyclomaticComplexMethod")
private fun collectSavedSearchFilterTokens(
    resources: Resources,
    filters: SearchFilterCriteria,
): List<String> {
    val tokens = mutableListOf<String>()
    if (filters.starredOnly) tokens += resources.getString(R.string.offline_search_filter_starred)
    if (filters.unreadOnly) tokens += resources.getString(R.string.offline_search_filter_unread)
    if (filters.draftsOnly) tokens += resources.getString(R.string.offline_search_filter_drafts)
    if (filters.failedOnly) tokens += resources.getString(R.string.offline_search_filter_failed)
    if (filters.linksOnly) tokens += resources.getString(R.string.offline_search_filter_links)
    resolveMediaFilterToken(resources, filters)?.let { tokens += it }
    when (filters.senderTypeFilter) {
        SearchSenderTypeFilter.KNOWN -> tokens += resources.getString(R.string.offline_search_filter_sender_type_known)
        SearchSenderTypeFilter.UNKNOWN -> tokens += resources.getString(R.string.offline_search_filter_sender_type_unknown)
        SearchSenderTypeFilter.ANY -> Unit
    }
    when (filters.directionFilter) {
        SearchDirectionFilter.SENT -> tokens += resources.getString(R.string.offline_search_filter_direction_sent)
        SearchDirectionFilter.RECEIVED -> tokens += resources.getString(R.string.offline_search_filter_direction_received)
        SearchDirectionFilter.ANY -> Unit
    }
    when (filters.archiveFilter) {
        SearchArchiveFilter.ACTIVE_ONLY -> tokens += resources.getString(R.string.offline_search_filter_archive_active)
        SearchArchiveFilter.ARCHIVED_ONLY -> tokens += resources.getString(R.string.offline_search_filter_archive_archived)
        SearchArchiveFilter.ALL -> Unit
    }
    val normalized = filters.normalizedDestination()
    val customFolder = normalized.normalizedCustomFolderName
    if (customFolder != null) {
        tokens += resources.getString(R.string.offline_search_filter_custom_folder_value, customFolder)
    } else {
        normalized.category?.let { category ->
            tokens += resources.getString(categoryLabelRes(category))
        }
    }
    resolveAmountFilterToken(resources, filters)?.let { tokens += it }
    when (filters.simFilter) {
        SearchSimFilter.SIM_1 -> tokens += resources.getString(R.string.offline_search_filter_sim_1)
        SearchSimFilter.SIM_2 -> tokens += resources.getString(R.string.offline_search_filter_sim_2)
        SearchSimFilter.ANY -> Unit
    }
    resolveDateFilterToken(resources, filters)?.let { tokens += it }
    if (filters.contactFilter.isNotBlank()) {
        tokens += resources.getString(R.string.offline_search_filter_sender_value, filters.contactFilter.trim())
    }
    if (filters.resultGrouping == SearchResultGrouping.CONVERSATIONS) {
        tokens += resources.getString(R.string.offline_search_grouping_conversations)
    }
    if (filters.sortOrder == SearchSortOrder.OLDEST_FIRST) {
        tokens += resources.getString(R.string.offline_search_sort_oldest_first)
    }
    return tokens
}

private fun resolveAmountFilterToken(
    resources: Resources,
    filters: SearchFilterCriteria,
): String? {
    if (!filters.hasAmountFilter) return null
    val (minAmount, maxAmount) = normalizeAmountBounds(filters.minAmount, filters.maxAmount)
    val currencyCode = filters.normalizedCurrencyCode
    val locale = resources.configuration.locales.get(0) ?: Locale.getDefault()
    return if (currencyCode != null) {
        resolveCurrencyAmountFilterToken(resources, currencyCode, minAmount, maxAmount, locale)
    } else {
        resolveNeutralAmountFilterToken(resources, minAmount, maxAmount, locale)
    }
}

private fun resolveNeutralAmountFilterToken(
    resources: Resources,
    minAmount: Double?,
    maxAmount: Double?,
    locale: Locale,
): String =
    when {
        minAmount != null && maxAmount != null ->
            resources.getString(
                R.string.offline_search_filter_amount_range_between,
                formatAmountFilterNumber(minAmount, locale),
                formatAmountFilterNumber(maxAmount, locale),
            )
        minAmount != null ->
            resources.getString(
                R.string.offline_search_filter_amount_range_min,
                formatAmountFilterNumber(minAmount, locale),
            )
        maxAmount != null ->
            resources.getString(
                R.string.offline_search_filter_amount_range_max,
                formatAmountFilterNumber(maxAmount, locale),
            )
        else -> resources.getString(R.string.offline_search_filter_amounts)
    }

private fun resolveCurrencyAmountFilterToken(
    resources: Resources,
    currencyCode: String,
    minAmount: Double?,
    maxAmount: Double?,
    locale: Locale,
): String =
    when {
        minAmount != null && maxAmount != null ->
            resources.getString(
                R.string.offline_search_filter_amount_currency_range_between,
                currencyCode,
                formatAmountFilterNumber(minAmount, locale),
                formatAmountFilterNumber(maxAmount, locale),
            )
        minAmount != null ->
            resources.getString(
                R.string.offline_search_filter_amount_currency_range_min,
                currencyCode,
                formatAmountFilterNumber(minAmount, locale),
            )
        maxAmount != null ->
            resources.getString(
                R.string.offline_search_filter_amount_currency_range_max,
                currencyCode,
                formatAmountFilterNumber(maxAmount, locale),
            )
        else -> resources.getString(R.string.offline_search_filter_amount_currency_only, currencyCode)
    }

internal fun formatAmountFilterNumber(
    value: Double,
    locale: Locale = Locale.getDefault(),
): String {
    val formatter =
        NumberFormat.getNumberInstance(locale).apply {
            isGroupingUsed = true
            minimumFractionDigits = 0
            maximumFractionDigits = 2
        }
    return formatter.format(if (value == 0.0) 0.0 else value)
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
