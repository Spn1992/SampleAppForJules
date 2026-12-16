package com.mysmsapp.privatesms.feature.search

import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.RecentSearchQueryDao
import com.mysmsapp.privatesms.core.database.RecentSearchQueryEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class SearchDateRange(
    val label: String,
    val windowDays: Long?,
) {
    ANY("Any time", null),
    LAST_7_DAYS("Last 7d", 7L),
    LAST_30_DAYS("Last 30d", 30L),
    LAST_90_DAYS("Last 90d", 90L),
}

enum class SearchSimFilter(
    val label: String,
) {
    ANY("Any SIM"),
    SIM_1("SIM 1"),
    SIM_2("SIM 2"),
}

data class SearchFilterCriteria(
    val category: SmsCategory? = null,
    val dateRange: SearchDateRange = SearchDateRange.ANY,
    val simFilter: SearchSimFilter = SearchSimFilter.ANY,
    val attachmentsOnly: Boolean = false,
    val amountOnly: Boolean = false,
) {
    val hasActiveFilters: Boolean
        get() =
            category != null ||
                dateRange != SearchDateRange.ANY ||
                simFilter != SearchSimFilter.ANY ||
                attachmentsOnly ||
                amountOnly
}

data class SearchQueryResults(
    val records: List<MessageMetaRecord>,
    val categoriesByMetaId: Map<Long, SmsCategory> = emptyMap(),
)

/**
 * Offline FTS4 search repository (`SPEC.md` Section 4.10 & 5.3).
 *
 * Strictly returns `PROVIDER_BACKED` inbox results and never surfaces `VAULT_OWNED` or
 * `TRASH_OWNED` items. Search terms are never logged.
 */
@Singleton
@Suppress("TooManyFunctions")
class MessageSearchRepository private constructor(
    private val dao: VaultTrashDao,
    private val recentSearchQueryDao: RecentSearchQueryDao?,
    private val classificationAuditDao: ClassificationAuditDao?,
    private val activeSimProvider: ActiveSimProvider,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {
    @Inject
    constructor(
        dao: VaultTrashDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
        activeSimProvider: ActiveSimProvider,
    ) : this(
        dao = dao,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = activeSimProvider,
        internalMarker = 0,
    )

    constructor(dao: VaultTrashDao) : this(
        dao = dao,
        recentSearchQueryDao = null,
        classificationAuditDao = null,
        activeSimProvider = EmptyActiveSimProvider,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        recentSearchQueryDao: RecentSearchQueryDao,
    ) : this(
        dao = dao,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = null,
        activeSimProvider = EmptyActiveSimProvider,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
    ) : this(
        dao = dao,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = EmptyActiveSimProvider,
        internalMarker = 0,
    )

    suspend fun searchInboxMessages(rawQuery: String): List<MessageMetaRecord> {
        val tokens =
            rawQuery
                .trim()
                .split(Regex("\\s+"))
                .map { it.replace(Regex("[^\\p{L}\\p{N}_+-]"), "") }
                .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()

        val ftsMatchExpression = tokens.joinToString(" ") { "$it*" }
        return dao
            .searchProviderBackedMessages(ftsMatchExpression)
            .asSequence()
            .filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
            .map { it.toDomainModel() }
            .toList()
    }

    suspend fun searchFilteredInboxMessages(
        rawQuery: String,
        filters: SearchFilterCriteria = SearchFilterCriteria(),
        nowMillis: Long = System.currentTimeMillis(),
    ): List<MessageMetaRecord> =
        searchFilteredInboxMessagesWithMetadata(
            rawQuery = rawQuery,
            filters = filters,
            nowMillis = nowMillis,
        ).records

    suspend fun searchFilteredInboxMessagesWithMetadata(
        rawQuery: String,
        filters: SearchFilterCriteria = SearchFilterCriteria(),
        nowMillis: Long = System.currentTimeMillis(),
    ): SearchQueryResults {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty() && !filters.hasActiveFilters) {
            return SearchQueryResults(emptyList())
        }

        val baseResults =
            if (trimmed.isNotEmpty()) {
                searchInboxMessages(trimmed)
            } else {
                dao
                    .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                    .asSequence()
                    .filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
                    .map { it.toDomainModel() }
                    .toList()
            }
        if (baseResults.isEmpty()) {
            return SearchQueryResults(emptyList())
        }

        val slotBySubId =
            activeSimProvider
                .getActiveSims()
                .associate { it.subscriptionId to it.slotNumber }
        val categoriesByMetaId = loadCategoriesByMetaId(baseResults)
        val cutoffMillis =
            filters.dateRange.windowDays?.let { days ->
                nowMillis - days * MILLIS_PER_DAY
            }

        val matchedRecords =
            baseResults
                .asSequence()
                .filter { record ->
                    matchesAllFilters(
                        record = record,
                        filters = filters,
                        cutoffMillis = cutoffMillis,
                        categoriesByMetaId = categoriesByMetaId,
                        slotBySubId = slotBySubId,
                    )
                }.map { record ->
                    val resolvedSlot = resolveSimSlot(record, slotBySubId)
                    if (record.simSlot == null && resolvedSlot != null) {
                        record.copy(simSlot = resolvedSlot)
                    } else {
                        record
                    }
                }.toList()

        val matchedIds = matchedRecords.mapTo(HashSet(matchedRecords.size)) { it.messageMetaId }
        val matchedCategories = categoriesByMetaId.filterKeys { it in matchedIds }
        return SearchQueryResults(
            records = matchedRecords,
            categoriesByMetaId = matchedCategories,
        )
    }

    fun observeRecentQueries(limit: Int = 8): Flow<List<String>> {
        val recentDao = recentSearchQueryDao ?: return flowOf(emptyList())
        return recentDao.observeRecentQueries(limit).map { entities ->
            entities.map { it.queryText }
        }
    }

    suspend fun recordRecentQuery(
        rawQuery: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val recentDao = recentSearchQueryDao ?: return
        val trimmed = rawQuery.trim()
        if (trimmed.length < 2) return
        val normalized = trimmed.lowercase(Locale.US)
        recentDao.upsertQuery(
            RecentSearchQueryEntity(
                normalizedQuery = normalized,
                queryText = trimmed,
                lastUsedEpochMillis = nowMillis,
            ),
        )
    }

    suspend fun deleteRecentQuery(rawQuery: String) {
        val recentDao = recentSearchQueryDao ?: return
        val normalized = rawQuery.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) return
        recentDao.deleteByNormalizedQuery(normalized)
    }

    suspend fun clearRecentQueries() {
        recentSearchQueryDao?.clearAll()
    }

    private suspend fun loadCategoriesByMetaId(records: List<MessageMetaRecord>): Map<Long, SmsCategory> {
        val auditDao = classificationAuditDao ?: return emptyMap()
        val canonicalIdByMetaId = LinkedHashMap<Long, String>(records.size)
        for (record in records) {
            val canonicalId = record.canonicalMessageId() ?: continue
            canonicalIdByMetaId[record.messageMetaId] = canonicalId
        }
        if (canonicalIdByMetaId.isEmpty()) return emptyMap()

        val categoryByCanonicalId = HashMap<String, SmsCategory>(canonicalIdByMetaId.size)
        val distinctIds = canonicalIdByMetaId.values.distinct()
        for (chunk in distinctIds.chunked(AUDIT_QUERY_CHUNK_SIZE)) {
            val audits = auditDao.getByMessageIds(chunk)
            for (audit in audits) {
                val parsed = runCatching { SmsCategory.valueOf(audit.category) }.getOrNull() ?: continue
                categoryByCanonicalId[audit.messageId] = parsed
            }
        }

        val resolved = HashMap<Long, SmsCategory>(canonicalIdByMetaId.size)
        for ((metaId, canonicalId) in canonicalIdByMetaId) {
            val category = categoryByCanonicalId[canonicalId] ?: continue
            resolved[metaId] = category
        }
        return resolved
    }

    private fun matchesAllFilters(
        record: MessageMetaRecord,
        filters: SearchFilterCriteria,
        cutoffMillis: Long?,
        categoriesByMetaId: Map<Long, SmsCategory>,
        slotBySubId: Map<Int, Int>,
    ): Boolean {
        if (record.storageState != MessageStorageState.PROVIDER_BACKED) return false
        if (cutoffMillis != null && record.timestampMillis < cutoffMillis) return false
        if (filters.attachmentsOnly && !hasAttachment(record)) return false
        if (filters.amountOnly && !containsAmount(record.previewSummary)) return false
        if (filters.category != null && !matchesCategory(record, filters.category, categoriesByMetaId)) {
            return false
        }
        if (filters.simFilter != SearchSimFilter.ANY && !matchesSim(record, filters.simFilter, slotBySubId)) {
            return false
        }
        return true
    }

    private fun hasAttachment(record: MessageMetaRecord): Boolean =
        record.protocol == MessageProtocol.MMS ||
            record.attachmentCount > 0 ||
            record.mmsPhotoCount > 0

    private fun containsAmount(preview: String): Boolean = AMOUNT_REGEX.containsMatchIn(preview)

    private fun matchesCategory(
        record: MessageMetaRecord,
        category: SmsCategory,
        categoriesByMetaId: Map<Long, SmsCategory>,
    ): Boolean {
        val persistedCategory = categoriesByMetaId[record.messageMetaId] ?: return false
        return persistedCategory == category
    }

    private fun resolveSimSlot(
        record: MessageMetaRecord,
        slotBySubId: Map<Int, Int>,
    ): Int? {
        val storedSlot = record.simSlot?.takeIf { it > 0 }
        if (storedSlot != null) return storedSlot
        val subId = record.subscriptionId?.takeIf { it >= 0 } ?: return null
        return slotBySubId[subId]
    }

    private fun matchesSim(
        record: MessageMetaRecord,
        simFilter: SearchSimFilter,
        slotBySubId: Map<Int, Int>,
    ): Boolean {
        if (simFilter == SearchSimFilter.ANY) return true
        val resolvedSlot = resolveSimSlot(record, slotBySubId) ?: return false
        return when (simFilter) {
            SearchSimFilter.ANY -> true
            SearchSimFilter.SIM_1 -> resolvedSlot == 1
            SearchSimFilter.SIM_2 -> resolvedSlot == 2
        }
    }

    private companion object {
        const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        const val AUDIT_QUERY_CHUNK_SIZE = 500
        val AMOUNT_REGEX =
            Regex(
                pattern = """(?i)(?:₹|rs\.?|inr|\$|€|£)\s*\d[\d,]*(?:\.\d{1,2})?|\b\d[\d,]*(?:\.\d{1,2})?\s*(?:inr|rs\.?|rupees)\b""",
            )
    }
}
