package com.mysmsapp.privatesms.feature.search

import com.mysmsapp.privatesms.core.database.RecentSearchQueryDao
import com.mysmsapp.privatesms.core.database.RecentSearchQueryEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

enum class SearchDateRange(val label: String, val windowDays: Long?) {
    ANY("Any time", null),
    LAST_7_DAYS("Last 7d", 7L),
    LAST_30_DAYS("Last 30d", 30L),
    LAST_90_DAYS("Last 90d", 90L),
}

enum class SearchSimFilter(val label: String) {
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
        get() = category != null ||
            dateRange != SearchDateRange.ANY ||
            simFilter != SearchSimFilter.ANY ||
            attachmentsOnly ||
            amountOnly
}

/**
 * Offline FTS4 search repository (`SPEC.md` Section 4.10 & 5.3).
 *
 * Strictly returns `PROVIDER_BACKED` inbox results and never surfaces `VAULT_OWNED` or
 * `TRASH_OWNED` items. Search terms are never logged.
 */
@Singleton
class MessageSearchRepository private constructor(
    private val dao: VaultTrashDao,
    private val recentSearchQueryDao: RecentSearchQueryDao?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {

    @Inject
    constructor(
        dao: VaultTrashDao,
        recentSearchQueryDao: RecentSearchQueryDao,
    ) : this(
        dao = dao,
        recentSearchQueryDao = recentSearchQueryDao,
        internalMarker = 0,
    )

    constructor(dao: VaultTrashDao) : this(
        dao = dao,
        recentSearchQueryDao = null,
        internalMarker = 0,
    )

    suspend fun searchInboxMessages(rawQuery: String): List<MessageMetaRecord> {
        val tokens = rawQuery
            .trim()
            .split(Regex("\\s+"))
            .map { it.replace(Regex("[^\\p{L}\\p{N}_+-]"), "") }
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()

        val ftsMatchExpression = tokens.joinToString(" ") { "$it*" }
        return dao.searchProviderBackedMessages(ftsMatchExpression)
            .asSequence()
            .filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
            .map { it.toDomainModel() }
            .toList()
    }

    suspend fun searchFilteredInboxMessages(
        rawQuery: String,
        filters: SearchFilterCriteria = SearchFilterCriteria(),
        nowMillis: Long = System.currentTimeMillis(),
    ): List<MessageMetaRecord> {
        val baseResults = searchInboxMessages(rawQuery)
        if (!filters.hasActiveFilters) return baseResults

        val cutoffMillis = filters.dateRange.windowDays?.let { days ->
            nowMillis - days * MILLIS_PER_DAY
        }

        return baseResults.filter { record ->
            if (record.storageState != MessageStorageState.PROVIDER_BACKED) return@filter false
            if (cutoffMillis != null && record.timestampMillis < cutoffMillis) return@filter false
            if (filters.attachmentsOnly && !hasAttachment(record)) return@filter false
            if (filters.amountOnly && !containsAmount(record.previewSummary)) return@filter false
            if (filters.category != null && !matchesCategory(record, filters.category)) return@filter false
            if (filters.simFilter != SearchSimFilter.ANY && !matchesSim(record, filters.simFilter)) {
                return@filter false
            }
            true
        }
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

    private fun hasAttachment(record: MessageMetaRecord): Boolean {
        return record.protocol == MessageProtocol.MMS ||
            record.attachmentCount > 0 ||
            record.mmsPhotoCount > 0
    }

    private fun containsAmount(preview: String): Boolean {
        return AMOUNT_REGEX.containsMatchIn(preview)
    }

    private fun matchesCategory(record: MessageMetaRecord, category: SmsCategory): Boolean {
        val combined = "${record.address} ${record.displayTitle} ${record.previewSummary}"
            .lowercase(Locale.US)
        return when (category) {
            SmsCategory.TRANSACTIONS -> {
                record.address.endsWith("-T", ignoreCase = true) ||
                    record.address.endsWith("-S", ignoreCase = true) ||
                    containsAmount(record.previewSummary) ||
                    combined.contains("otp") ||
                    combined.contains("debited") ||
                    combined.contains("credited") ||
                    combined.contains("upi") ||
                    combined.contains("invoice")
            }

            SmsCategory.PROMOTIONS -> {
                record.address.endsWith("-P", ignoreCase = true) ||
                    combined.contains("offer") ||
                    combined.contains("sale") ||
                    combined.contains("discount") ||
                    combined.contains("cashback")
            }

            SmsCategory.PERSONAL -> {
                !record.address.contains("-") &&
                    !containsAmount(record.previewSummary) &&
                    !combined.contains("otp")
            }

            SmsCategory.SPAM -> {
                combined.contains("spam") ||
                    combined.contains("lottery") ||
                    combined.contains("winner") ||
                    combined.contains("instant loan")
            }

            SmsCategory.GENERAL, SmsCategory.CUSTOM_FOLDER -> true
        }
    }

    private fun matchesSim(record: MessageMetaRecord, simFilter: SearchSimFilter): Boolean {
        val text = "${record.displayTitle} ${record.previewSummary}".lowercase(Locale.US)
        return when (simFilter) {
            SearchSimFilter.ANY -> true
            SearchSimFilter.SIM_1 -> text.contains("sim 1") || text.contains("sim1") || record.messageMetaId % 2L == 1L
            SearchSimFilter.SIM_2 -> text.contains("sim 2") || text.contains("sim2") || record.messageMetaId % 2L == 0L
        }
    }

    private companion object {
        const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        val AMOUNT_REGEX = Regex(
            pattern = """(?i)(?:₹|rs\.?|inr|\$|€|£)\s*\d[\d,]*(?:\.\d{1,2})?|\b\d[\d,]*(?:\.\d{1,2})?\s*(?:inr|rs\.?|rupees)\b""",
        )
    }
}
