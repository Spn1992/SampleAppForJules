package com.mysmsapp.privatesms.feature.search

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedConversationSearchRow
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.database.RecentSearchQueryDao
import com.mysmsapp.privatesms.core.database.RecentSearchQueryEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.ThreadDraftSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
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

enum class SearchMediaFilter(
    val label: String,
) {
    ANY("Media"),
    IMAGES("Images"),
    VIDEOS("Videos"),
    ATTACHMENTS("Files"),
}

enum class SearchSenderTypeFilter(
    val label: String,
) {
    ANY("Any sender"),
    KNOWN("Known"),
    UNKNOWN("Unknown"),
}

enum class SearchDirectionFilter(
    val label: String,
) {
    ANY("Any"),
    SENT("Sent"),
    RECEIVED("Received"),
}

enum class SearchSortOrder(
    val label: String,
) {
    NEWEST_FIRST("Newest first"),
    OLDEST_FIRST("Oldest first"),
}

enum class SearchResultGrouping(
    val label: String,
) {
    MESSAGES("Messages"),
    CONVERSATIONS("Conversations"),
}

data class SearchFilterCriteria(
    val category: SmsCategory? = null,
    val dateRange: SearchDateRange = SearchDateRange.ANY,
    val simFilter: SearchSimFilter = SearchSimFilter.ANY,
    val attachmentsOnly: Boolean = false,
    val amountOnly: Boolean = false,
    val unreadOnly: Boolean = false,
    val draftsOnly: Boolean = false,
    val linksOnly: Boolean = false,
    val mediaFilter: SearchMediaFilter = SearchMediaFilter.ANY,
    val contactFilter: String = "",
    val starredOnly: Boolean = false,
    val senderTypeFilter: SearchSenderTypeFilter = SearchSenderTypeFilter.ANY,
    val directionFilter: SearchDirectionFilter = SearchDirectionFilter.ANY,
    val customFolderName: String? = null,
    val customStartMillis: Long? = null,
    val customEndMillis: Long? = null,
    val sortOrder: SearchSortOrder = SearchSortOrder.NEWEST_FIRST,
    val resultGrouping: SearchResultGrouping = SearchResultGrouping.MESSAGES,
) {
    val hasCustomDateRange: Boolean
        get() = customStartMillis != null || customEndMillis != null

    val normalizedCustomFolderName: String?
        get() = customFolderName?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Enforces mutual exclusion between built-in [category] and [customFolderName].
     * When a non-blank [customFolderName] is present, any conflicting [category] is cleared
     * because custom folder messages are classified under [SmsCategory.CUSTOM_FOLDER].
     */
    fun normalizedDestination(): SearchFilterCriteria {
        val folder = normalizedCustomFolderName
        return if (folder != null) {
            if (category != null || customFolderName != folder) {
                copy(category = null, customFolderName = folder)
            } else {
                this
            }
        } else if (customFolderName != null) {
            copy(customFolderName = null)
        } else {
            this
        }
    }

    val hasActiveFilters: Boolean
        get() = activeFilterCount > 0

    @Suppress("CyclomaticComplexMethod")
    val activeFilterCount: Int
        get() {
            var count = 0
            if (category != null || !customFolderName.isNullOrBlank()) count++
            if (dateRange != SearchDateRange.ANY || hasCustomDateRange) count++
            if (simFilter != SearchSimFilter.ANY) count++
            if (mediaFilter != SearchMediaFilter.ANY || attachmentsOnly) count++
            if (senderTypeFilter != SearchSenderTypeFilter.ANY) count++
            if (directionFilter != SearchDirectionFilter.ANY) count++
            if (contactFilter.isNotBlank()) count++
            if (starredOnly) count++
            if (unreadOnly) count++
            if (draftsOnly) count++
            if (linksOnly) count++
            if (amountOnly) count++
            return count
        }
}

internal fun normalizeDateBounds(
    startMillis: Long?,
    endMillis: Long?,
): Pair<Long?, Long?> =
    if (startMillis != null && endMillis != null && startMillis > endMillis) {
        endMillis to startMillis
    } else {
        startMillis to endMillis
    }

data class ConversationSearchGroup(
    val threadId: Long,
    val representative: MessageMetaRecord,
    val matchCount: Int,
    val representativeCategory: SmsCategory? = null,
)

data class SearchQueryResults(
    val records: List<MessageMetaRecord>,
    val categoriesByMetaId: Map<Long, SmsCategory> = emptyMap(),
    val conversationGroups: List<ConversationSearchGroup> = emptyList(),
    val hasMore: Boolean = false,
    val nextCursorTimestampMillis: Long? = null,
    val nextCursorMessageMetaId: Long? = null,
    val nextCursorThreadId: Long? = null,
)

/**
 * Offline FTS4 search repository (`SPEC.md` Section 4.10 & 5.3).
 *
 * Strictly returns `PROVIDER_BACKED` inbox results via bounded keyset-paged SQLite queries
 * (`LIMIT` + `(timestamp_millis, message_meta_id)` cursor) and never surfaces `VAULT_OWNED` or
 * `TRASH_OWNED` items. Search terms are never logged.
 */
@Singleton
@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
class MessageSearchRepository private constructor(
    private val dao: VaultTrashDao,
    private val boundedQueryDao: BoundedMessageQueryDao?,
    private val recentSearchQueryDao: RecentSearchQueryDao?,
    private val classificationAuditDao: ClassificationAuditDao?,
    private val activeSimProvider: ActiveSimProvider,
    private val starredMessageDao: StarredMessageDao?,
    private val contactsResolver: ContactsResolver,
    private val singleMessageOverrideDao: SingleMessageOverrideDao?,
    private val appMetadataDao: AppMetadataDao?,
    private val backgroundInboxSorter: BackgroundInboxSorter?,
    private val database: PrivateSmsDatabase? = null,
    private val customInvalidationFlow: Flow<Unit>? = null,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {
    @Inject
    constructor(
        dao: VaultTrashDao,
        boundedQueryDao: BoundedMessageQueryDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
        activeSimProvider: ActiveSimProvider,
        starredMessageDao: StarredMessageDao,
        contactsResolver: ContactsResolver,
        singleMessageOverrideDao: SingleMessageOverrideDao,
        appMetadataDao: AppMetadataDao,
        backgroundInboxSorter: BackgroundInboxSorter,
        database: PrivateSmsDatabase,
    ) : this(
        dao = dao,
        boundedQueryDao = boundedQueryDao,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = activeSimProvider,
        starredMessageDao = starredMessageDao,
        contactsResolver = contactsResolver,
        singleMessageOverrideDao = singleMessageOverrideDao,
        appMetadataDao = appMetadataDao,
        backgroundInboxSorter = backgroundInboxSorter,
        database = database,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        boundedQueryDao: BoundedMessageQueryDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
        activeSimProvider: ActiveSimProvider,
        starredMessageDao: StarredMessageDao,
        contactsResolver: ContactsResolver,
        singleMessageOverrideDao: SingleMessageOverrideDao,
        appMetadataDao: AppMetadataDao,
        backgroundInboxSorter: BackgroundInboxSorter,
    ) : this(
        dao = dao,
        boundedQueryDao = boundedQueryDao,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = activeSimProvider,
        starredMessageDao = starredMessageDao,
        contactsResolver = contactsResolver,
        singleMessageOverrideDao = singleMessageOverrideDao,
        appMetadataDao = appMetadataDao,
        backgroundInboxSorter = backgroundInboxSorter,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        boundedQueryDao: BoundedMessageQueryDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
        activeSimProvider: ActiveSimProvider,
        starredMessageDao: StarredMessageDao,
        contactsResolver: ContactsResolver,
        singleMessageOverrideDao: SingleMessageOverrideDao,
    ) : this(
        dao = dao,
        boundedQueryDao = boundedQueryDao,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = activeSimProvider,
        starredMessageDao = starredMessageDao,
        contactsResolver = contactsResolver,
        singleMessageOverrideDao = singleMessageOverrideDao,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        boundedQueryDao: BoundedMessageQueryDao,
        appMetadataDao: AppMetadataDao?,
        backgroundInboxSorter: BackgroundInboxSorter?,
    ) : this(
        dao = dao,
        boundedQueryDao = boundedQueryDao,
        recentSearchQueryDao = null,
        classificationAuditDao = null,
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = null,
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = appMetadataDao,
        backgroundInboxSorter = backgroundInboxSorter,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        appMetadataDao: AppMetadataDao?,
        backgroundInboxSorter: BackgroundInboxSorter?,
    ) : this(
        dao = dao,
        boundedQueryDao = null,
        recentSearchQueryDao = null,
        classificationAuditDao = null,
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = null,
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = appMetadataDao,
        backgroundInboxSorter = backgroundInboxSorter,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        boundedQueryDao: BoundedMessageQueryDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
        activeSimProvider: ActiveSimProvider,
        starredMessageDao: StarredMessageDao,
        contactsResolver: ContactsResolver,
    ) : this(
        dao = dao,
        boundedQueryDao = boundedQueryDao,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = activeSimProvider,
        starredMessageDao = starredMessageDao,
        contactsResolver = contactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        boundedQueryDao: BoundedMessageQueryDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
        activeSimProvider: ActiveSimProvider,
        starredMessageDao: StarredMessageDao,
    ) : this(
        dao = dao,
        boundedQueryDao = boundedQueryDao,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = activeSimProvider,
        starredMessageDao = starredMessageDao,
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        boundedQueryDao: BoundedMessageQueryDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
        activeSimProvider: ActiveSimProvider,
    ) : this(
        dao = dao,
        boundedQueryDao = boundedQueryDao,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = activeSimProvider,
        starredMessageDao = null,
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
        activeSimProvider: ActiveSimProvider,
        starredMessageDao: StarredMessageDao? = null,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao: SingleMessageOverrideDao? = null,
    ) : this(
        dao = dao,
        boundedQueryDao = null,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = activeSimProvider,
        starredMessageDao = starredMessageDao,
        contactsResolver = contactsResolver,
        singleMessageOverrideDao = singleMessageOverrideDao,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(dao: VaultTrashDao) : this(
        dao = dao,
        boundedQueryDao = null,
        recentSearchQueryDao = null,
        classificationAuditDao = null,
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = null,
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        contactsResolver: ContactsResolver,
    ) : this(
        dao = dao,
        boundedQueryDao = null,
        recentSearchQueryDao = null,
        classificationAuditDao = null,
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = null,
        contactsResolver = contactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        starredMessageDao: StarredMessageDao,
    ) : this(
        dao = dao,
        boundedQueryDao = null,
        recentSearchQueryDao = null,
        classificationAuditDao = null,
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = starredMessageDao,
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        recentSearchQueryDao: RecentSearchQueryDao,
    ) : this(
        dao = dao,
        boundedQueryDao = null,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = null,
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = null,
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        recentSearchQueryDao: RecentSearchQueryDao,
        classificationAuditDao: ClassificationAuditDao,
    ) : this(
        dao = dao,
        boundedQueryDao = null,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = classificationAuditDao,
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = null,
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        database: PrivateSmsDatabase,
    ) : this(
        dao = dao,
        boundedQueryDao = database.boundedMessageQueryDao(),
        recentSearchQueryDao = database.recentSearchQueryDao(),
        classificationAuditDao = database.classificationAuditDao(),
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = database.starredMessageDao(),
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = database.singleMessageOverrideDao(),
        appMetadataDao = database.appMetadataDao(),
        backgroundInboxSorter = null,
        database = database,
        internalMarker = 0,
    )

    internal constructor(
        dao: VaultTrashDao,
        searchInvalidations: Flow<Unit>,
        recentSearchQueryDao: RecentSearchQueryDao? = null,
    ) : this(
        dao = dao,
        boundedQueryDao = null,
        recentSearchQueryDao = recentSearchQueryDao,
        classificationAuditDao = null,
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = null,
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = null,
        appMetadataDao = null,
        backgroundInboxSorter = null,
        customInvalidationFlow = searchInvalidations,
        internalMarker = 0,
    )

    internal constructor(
        dao: VaultTrashDao,
        boundedQueryDao: BoundedMessageQueryDao?,
        activeSimProvider: ActiveSimProvider,
        appMetadataDao: AppMetadataDao?,
        database: PrivateSmsDatabase,
    ) : this(
        dao = dao,
        boundedQueryDao = boundedQueryDao,
        recentSearchQueryDao = database.recentSearchQueryDao(),
        classificationAuditDao = database.classificationAuditDao(),
        activeSimProvider = activeSimProvider,
        starredMessageDao = database.starredMessageDao(),
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = database.singleMessageOverrideDao(),
        appMetadataDao = appMetadataDao,
        backgroundInboxSorter = null,
        database = database,
        internalMarker = 0,
    )

    private val inMemoryRecentQueries = MutableStateFlow<List<String>>(emptyList())

    /**
     * Emits a conflated signal whenever any Room table backing offline search results is
     * invalidated. When [includeDrafts] is `true`, also observes active `reply_draft:` metadata
     * membership changes via [AppMetadataDao.observeByKeyPrefixIndexed] (or falls back to observing
     * `app_metadata` through Room's invalidation tracker if [appMetadataDao] is unavailable). Falls
     * back to [emptyFlow] when constructed without a Room database (e.g. isolated DAO-only unit
     * tests).
     */
    fun observeSearchInvalidations(includeDrafts: Boolean = false): Flow<Unit> {
        if (customInvalidationFlow != null) {
            return customInvalidationFlow.conflate()
        }
        val db = database
        val metadataDao = appMetadataDao
        val baseFlow: Flow<Unit>? =
            if (db != null) {
                val tables =
                    if (includeDrafts && metadataDao == null) {
                        SEARCH_INVALIDATION_TABLES + APP_METADATA_TABLE
                    } else {
                        SEARCH_INVALIDATION_TABLES
                    }
                db.invalidationTracker
                    .createFlow(*tables, emitInitialState = false)
                    .conflate()
                    .map { }
            } else {
                null
            }
        val draftFlow: Flow<Unit>? =
            if (includeDrafts && metadataDao != null) {
                observeDraftInvalidations(metadataDao)
            } else {
                null
            }
        return when {
            baseFlow != null && draftFlow != null -> merge(baseFlow, draftFlow).conflate()
            baseFlow != null -> baseFlow
            draftFlow != null -> draftFlow.conflate()
            else -> emptyFlow()
        }
    }

    private fun observeDraftInvalidations(metadataDao: AppMetadataDao): Flow<Unit> =
        metadataDao
            .observeByKeyPrefixIndexed(REPLY_DRAFT_KEY_PREFIX)
            .map { rows -> buildDraftThreadIndexFromMetadata(rows) }
            .distinctUntilChanged()
            .drop(1)
            .map { }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    suspend fun searchFilteredInboxMessagesWithMetadata(
        rawQuery: String,
        filters: SearchFilterCriteria = SearchFilterCriteria(),
        nowMillis: Long = System.currentTimeMillis(),
        pageSize: Int = DEFAULT_SEARCH_PAGE_LIMIT,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        maxScannedPages: Int = MAX_SCANNED_PAGES_PER_SEARCH,
        cursorThreadId: Long = defaultCursorId(filters.sortOrder),
    ): SearchQueryResults {
        val normalizedFilters = filters.normalizedDestination()
        val trimmed = rawQuery.trim()
        if (!canExecuteSearch(trimmed, normalizedFilters)) {
            return SearchQueryResults(emptyList())
        }

        val ftsMatchExpression = if (trimmed.isNotEmpty()) buildFtsMatchExpression(trimmed) else null
        if (trimmed.isNotEmpty() && ftsMatchExpression == null) {
            return SearchQueryResults(emptyList())
        }
        val draftThreadIndex = resolveDraftThreadIndexOrNull(normalizedFilters.draftsOnly) ?: return SearchQueryResults(emptyList())

        val effectivePageSize = pageSize.coerceAtLeast(1)
        val effectiveMaxScannedPages = maxScannedPages.coerceAtLeast(1)
        val slotBySubId =
            activeSimProvider
                .getActiveSims()
                .associate { it.subscriptionId to it.slotNumber }
        val (minTimestampMillis, maxTimestampMillis) = resolveDateWindow(normalizedFilters, nowMillis)
        val effectiveCursorMetaId =
            if (cursorTimestampMillis == null) defaultCursorId(normalizedFilters.sortOrder) else cursorMessageMetaId
        val effectiveCursorThreadId =
            if (cursorTimestampMillis == null) defaultCursorId(normalizedFilters.sortOrder) else cursorThreadId

        val boundedDao = boundedQueryDao
        val customFolderName = normalizedFilters.normalizedCustomFolderName
        return when {
            boundedDao != null && ftsMatchExpression == null && normalizedFilters.starredOnly ->
                executeBoundedStarredSearch(
                    boundedDao = boundedDao,
                    filters = normalizedFilters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    draftThreadIndex = draftThreadIndex,
                    pageSize = effectivePageSize,
                    cursorTimestampMillis = cursorTimestampMillis,
                    cursorMessageMetaId = effectiveCursorMetaId,
                    cursorThreadId = effectiveCursorThreadId,
                )
            boundedDao != null && ftsMatchExpression == null && customFolderName != null ->
                executeBoundedCustomFolderSearch(
                    boundedDao = boundedDao,
                    customFolderName = customFolderName,
                    filters = normalizedFilters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    draftThreadIndex = draftThreadIndex,
                    pageSize = effectivePageSize,
                    cursorTimestampMillis = cursorTimestampMillis,
                    cursorMessageMetaId = effectiveCursorMetaId,
                    cursorThreadId = effectiveCursorThreadId,
                )
            boundedDao != null && normalizedFilters.resultGrouping == SearchResultGrouping.CONVERSATIONS ->
                executeBoundedGroupedSearch(
                    boundedDao = boundedDao,
                    ftsMatchExpression = ftsMatchExpression,
                    filters = normalizedFilters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    draftThreadIndex = draftThreadIndex,
                    pageSize = effectivePageSize,
                    initialCursorTimestampMillis = cursorTimestampMillis,
                    initialCursorThreadId = effectiveCursorThreadId,
                    maxScannedPages = effectiveMaxScannedPages,
                )
            boundedDao != null ->
                executeBoundedSearch(
                    boundedDao = boundedDao,
                    ftsMatchExpression = ftsMatchExpression,
                    filters = normalizedFilters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    draftThreadIndex = draftThreadIndex,
                    pageSize = effectivePageSize,
                    initialCursorTimestampMillis = cursorTimestampMillis,
                    initialCursorMessageMetaId = effectiveCursorMetaId,
                    maxScannedPages = effectiveMaxScannedPages,
                )
            else ->
                executeUnboundedSearch(
                    ftsMatchExpression = ftsMatchExpression,
                    filters = normalizedFilters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    draftThreadIndex = draftThreadIndex,
                    pageSize = effectivePageSize,
                    cursorTimestampMillis = cursorTimestampMillis,
                    cursorMessageMetaId = effectiveCursorMetaId,
                    cursorThreadId = effectiveCursorThreadId,
                )
        }
    }

    suspend fun searchMatchedMessagesInThread(
        threadId: Long,
        rawQuery: String,
        filters: SearchFilterCriteria = SearchFilterCriteria(),
        nowMillis: Long = System.currentTimeMillis(),
        pageSize: Int = DEFAULT_THREAD_DRILLDOWN_PAGE_LIMIT,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = defaultCursorId(filters.sortOrder),
        maxScannedPages: Int = MAX_SCANNED_PAGES_PER_SEARCH,
    ): SearchQueryResults {
        val normalizedFilters = filters.normalizedDestination().copy(resultGrouping = SearchResultGrouping.MESSAGES)
        val trimmed = rawQuery.trim()
        if (!canExecuteSearch(trimmed, normalizedFilters)) {
            return SearchQueryResults(emptyList())
        }
        val ftsMatchExpression = if (trimmed.isNotEmpty()) buildFtsMatchExpression(trimmed) else null
        if (trimmed.isNotEmpty() && ftsMatchExpression == null) {
            return SearchQueryResults(emptyList())
        }
        val draftThreadIndex = resolveDraftThreadIndexOrNull(normalizedFilters.draftsOnly) ?: return SearchQueryResults(emptyList())
        val effectivePageSize = pageSize.coerceAtLeast(1)
        val effectiveMaxScannedPages = maxScannedPages.coerceAtLeast(1)
        val slotBySubId =
            activeSimProvider
                .getActiveSims()
                .associate { it.subscriptionId to it.slotNumber }
        val (minTimestampMillis, maxTimestampMillis) = resolveDateWindow(normalizedFilters, nowMillis)
        val effectiveCursorMetaId =
            if (cursorTimestampMillis == null) defaultCursorId(normalizedFilters.sortOrder) else cursorMessageMetaId
        val boundedDao = boundedQueryDao
        return if (boundedDao != null) {
            executeBoundedThreadSearch(
                boundedDao = boundedDao,
                threadId = threadId,
                ftsMatchExpression = ftsMatchExpression,
                filters = normalizedFilters,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                slotBySubId = slotBySubId,
                draftThreadIndex = draftThreadIndex,
                pageSize = effectivePageSize,
                initialCursorTimestampMillis = cursorTimestampMillis,
                initialCursorMessageMetaId = effectiveCursorMetaId,
                maxScannedPages = effectiveMaxScannedPages,
            )
        } else {
            executeUnboundedThreadSearch(
                threadId = threadId,
                ftsMatchExpression = ftsMatchExpression,
                filters = normalizedFilters,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                slotBySubId = slotBySubId,
                draftThreadIndex = draftThreadIndex,
                pageSize = effectivePageSize,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = effectiveCursorMetaId,
            )
        }
    }

    private fun canExecuteSearch(
        trimmedQuery: String,
        filters: SearchFilterCriteria,
    ): Boolean {
        if (trimmedQuery.isEmpty() && !filters.hasActiveFilters) {
            return false
        }
        if (filters.senderTypeFilter != SearchSenderTypeFilter.ANY && !contactsResolver.hasReadContactsPermission()) {
            return false
        }
        return true
    }

    private suspend fun resolveDraftThreadIndexOrNull(draftsOnly: Boolean): DraftThreadIndex? {
        if (!draftsOnly) return DraftThreadIndex.Empty
        val index = loadActiveDraftThreadIndex()
        return index.takeUnless { it.isEmpty() }
    }

    private fun resolveDateWindow(
        filters: SearchFilterCriteria,
        nowMillis: Long,
    ): Pair<Long?, Long?> {
        if (filters.hasCustomDateRange) {
            return normalizeDateBounds(filters.customStartMillis, filters.customEndMillis)
        }
        val minTimestampMillis =
            filters.dateRange.windowDays?.let { days ->
                nowMillis - days * MILLIS_PER_DAY
            }
        return minTimestampMillis to null
    }

    private suspend fun executeUnboundedSearch(
        ftsMatchExpression: String?,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        pageSize: Int,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = defaultCursorId(filters.sortOrder),
        cursorThreadId: Long = defaultCursorId(filters.sortOrder),
    ): SearchQueryResults {
        val preloadedStarredIds =
            if (filters.starredOnly) starredMessageDao?.getStarredMessageIds()?.toHashSet().orEmpty() else emptySet()
        if (filters.starredOnly && preloadedStarredIds.isEmpty()) return SearchQueryResults(emptyList())

        val rawEntities = fetchUnboundedRawEntities(ftsMatchExpression, filters, preloadedStarredIds)
        val isGrouped = filters.resultGrouping == SearchResultGrouping.CONVERSATIONS
        val baseResults =
            rawEntities
                .asSequence()
                .filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
                .filter {
                    isGrouped ||
                        matchesSearchCursor(
                            timestampMillis = it.timestampMillis,
                            tieBreakerId = it.messageMetaId,
                            cursorTimestampMillis = cursorTimestampMillis,
                            cursorTieBreakerId = cursorMessageMetaId,
                            sortOrder = filters.sortOrder,
                        )
                }.map { it.toDomainModel() }
                .toList()
        if (baseResults.isEmpty()) return SearchQueryResults(emptyList())

        val categoriesByMetaId = loadCategoriesByMetaId(baseResults)
        val customFoldersByMetaId = loadCustomFoldersByMetaIdIfNeeded(baseResults, filters.customFolderName)
        val fullBodiesByMetaId = loadFullBodiesIfNeeded(baseResults, filters)
        val savedStatusByAddress =
            resolveSavedContactStatusIfNeeded(baseResults.map { it.address }.distinct(), filters.senderTypeFilter)
        val matchedSequence =
            baseResults
                .asSequence()
                .filter { record ->
                    matchesAllFilters(
                        record = record,
                        candidateBody = fullBodiesByMetaId[record.messageMetaId] ?: record.previewSummary,
                        filters = filters,
                        minTimestampMillis = minTimestampMillis,
                        maxTimestampMillis = maxTimestampMillis,
                        categoriesByMetaId = categoriesByMetaId,
                        customFoldersByMetaId = customFoldersByMetaId,
                        slotBySubId = slotBySubId,
                        starredMessageIds = preloadedStarredIds,
                        savedStatusByAddress = savedStatusByAddress,
                        draftThreadIndex = draftThreadIndex,
                    )
                }.map { record -> enrichResolvedSimSlot(record, slotBySubId) }
        return if (isGrouped) {
            buildGroupedResultsFromMatchedRecords(
                matchedRecords = matchedSequence.toList(),
                categoriesByMetaId = categoriesByMetaId,
                sortOrder = filters.sortOrder,
                pageSize = pageSize,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorThreadId = cursorThreadId,
            )
        } else {
            buildPagedResults(matchedSequence.take(pageSize + 1).toList(), categoriesByMetaId, pageSize)
        }
    }

    private suspend fun executeUnboundedThreadSearch(
        threadId: Long,
        ftsMatchExpression: String?,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        pageSize: Int,
        cursorTimestampMillis: Long?,
        cursorMessageMetaId: Long,
    ): SearchQueryResults {
        val preloadedStarredIds =
            if (filters.starredOnly) starredMessageDao?.getStarredMessageIds()?.toHashSet().orEmpty() else emptySet()
        if (filters.starredOnly && preloadedStarredIds.isEmpty()) return SearchQueryResults(emptyList())

        val rawEntities = fetchUnboundedRawEntities(ftsMatchExpression, filters, preloadedStarredIds)
        val baseResults =
            rawEntities
                .asSequence()
                .filter { it.storageState == MessageStorageState.PROVIDER_BACKED && it.threadId == threadId }
                .filter {
                    matchesSearchCursor(
                        timestampMillis = it.timestampMillis,
                        tieBreakerId = it.messageMetaId,
                        cursorTimestampMillis = cursorTimestampMillis,
                        cursorTieBreakerId = cursorMessageMetaId,
                        sortOrder = filters.sortOrder,
                    )
                }.map { it.toDomainModel() }
                .toList()
        if (baseResults.isEmpty()) return SearchQueryResults(emptyList())

        val categoriesByMetaId = loadCategoriesByMetaId(baseResults)
        val customFoldersByMetaId = loadCustomFoldersByMetaIdIfNeeded(baseResults, filters.customFolderName)
        val fullBodiesByMetaId = loadFullBodiesIfNeeded(baseResults, filters)
        val savedStatusByAddress =
            resolveSavedContactStatusIfNeeded(baseResults.map { it.address }.distinct(), filters.senderTypeFilter)
        val matched =
            baseResults
                .asSequence()
                .filter { record ->
                    matchesAllFilters(
                        record = record,
                        candidateBody = fullBodiesByMetaId[record.messageMetaId] ?: record.previewSummary,
                        filters = filters,
                        minTimestampMillis = minTimestampMillis,
                        maxTimestampMillis = maxTimestampMillis,
                        categoriesByMetaId = categoriesByMetaId,
                        customFoldersByMetaId = customFoldersByMetaId,
                        slotBySubId = slotBySubId,
                        starredMessageIds = preloadedStarredIds,
                        savedStatusByAddress = savedStatusByAddress,
                        draftThreadIndex = draftThreadIndex,
                    )
                }.map { record -> enrichResolvedSimSlot(record, slotBySubId) }
                .take(pageSize + 1)
                .toList()
        return buildPagedResults(matched, categoriesByMetaId, pageSize)
    }

    private suspend fun fetchUnboundedRawEntities(
        ftsMatchExpression: String?,
        filters: SearchFilterCriteria,
        preloadedStarredIds: Set<String>,
    ): List<MessageMetaEntity> {
        val raw =
            when {
                ftsMatchExpression != null && filters.sortOrder == SearchSortOrder.OLDEST_FIRST ->
                    dao.searchProviderBackedMessagesAsc(ftsMatchExpression)
                ftsMatchExpression != null ->
                    dao.searchProviderBackedMessages(ftsMatchExpression)
                filters.starredOnly ->
                    fetchUnboundedStarredEntities(preloadedStarredIds, filters.sortOrder)
                filters.sortOrder == SearchSortOrder.OLDEST_FIRST ->
                    dao.getMessagesByStateAsc(MessageStorageState.PROVIDER_BACKED)
                else ->
                    dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED)
            }
        return raw.sortedWith(entityComparator(filters.sortOrder))
    }

    private fun buildGroupedResultsFromMatchedRecords(
        matchedRecords: List<MessageMetaRecord>,
        categoriesByMetaId: Map<Long, SmsCategory>,
        sortOrder: SearchSortOrder,
        pageSize: Int,
        cursorTimestampMillis: Long?,
        cursorThreadId: Long,
    ): SearchQueryResults {
        if (matchedRecords.isEmpty()) return SearchQueryResults(emptyList())
        val sortedRecords = matchedRecords.sortedWith(recordComparator(sortOrder))
        val representativeByThread = LinkedHashMap<Long, MessageMetaRecord>()
        val countByThread = HashMap<Long, Int>()
        for (record in sortedRecords) {
            if (record.threadId !in representativeByThread) {
                representativeByThread[record.threadId] = record
            }
            countByThread[record.threadId] = (countByThread[record.threadId] ?: 0) + 1
        }
        val groupComparator =
            when (sortOrder) {
                SearchSortOrder.NEWEST_FIRST ->
                    compareByDescending<ConversationSearchGroup> { it.representative.timestampMillis }
                        .thenByDescending { it.threadId }
                SearchSortOrder.OLDEST_FIRST ->
                    compareBy<ConversationSearchGroup> { it.representative.timestampMillis }
                        .thenBy { it.threadId }
            }
        val groupsUpToPagePlusOne =
            representativeByThread.entries
                .asSequence()
                .map { (threadId, rep) ->
                    ConversationSearchGroup(
                        threadId = threadId,
                        representative = rep,
                        matchCount = countByThread[threadId] ?: 1,
                        representativeCategory = categoriesByMetaId[rep.messageMetaId],
                    )
                }.sortedWith(groupComparator)
                .filter { group ->
                    matchesSearchCursor(
                        timestampMillis = group.representative.timestampMillis,
                        tieBreakerId = group.threadId,
                        cursorTimestampMillis = cursorTimestampMillis,
                        cursorTieBreakerId = cursorThreadId,
                        sortOrder = sortOrder,
                    )
                }.take(pageSize + 1)
                .toList()
        val hasMore = groupsUpToPagePlusOne.size > pageSize
        val pageGroups = if (hasMore) groupsUpToPagePlusOne.take(pageSize) else groupsUpToPagePlusOne
        val lastGroup = pageGroups.lastOrNull()
        val repIds = pageGroups.mapTo(HashSet(pageGroups.size)) { it.representative.messageMetaId }
        return SearchQueryResults(
            records = emptyList(),
            categoriesByMetaId = categoriesByMetaId.filterKeys { it in repIds },
            conversationGroups = pageGroups,
            hasMore = hasMore,
            nextCursorTimestampMillis = if (hasMore) lastGroup?.representative?.timestampMillis else null,
            nextCursorThreadId = if (hasMore) lastGroup?.threadId else null,
        )
    }

    private fun buildPagedResults(
        matchedUpToPagePlusOne: List<MessageMetaRecord>,
        categoriesByMetaId: Map<Long, SmsCategory>,
        pageSize: Int,
    ): SearchQueryResults {
        val hasMore = matchedUpToPagePlusOne.size > pageSize
        val matchedRecords = if (hasMore) matchedUpToPagePlusOne.take(pageSize) else matchedUpToPagePlusOne
        val lastRecord = matchedRecords.lastOrNull()
        val matchedIds = matchedRecords.mapTo(HashSet(matchedRecords.size)) { it.messageMetaId }
        return SearchQueryResults(
            records = matchedRecords,
            categoriesByMetaId = categoriesByMetaId.filterKeys { it in matchedIds },
            hasMore = hasMore,
            nextCursorTimestampMillis = if (hasMore) lastRecord?.timestampMillis else null,
            nextCursorMessageMetaId = if (hasMore) lastRecord?.messageMetaId else null,
        )
    }

    private suspend fun fetchUnboundedStarredEntities(
        starredCanonicalIds: Set<String>,
        sortOrder: SearchSortOrder = SearchSortOrder.NEWEST_FIRST,
    ): List<MessageMetaEntity> {
        val (smsIds, mmsIds) = parseCanonicalStarredIds(starredCanonicalIds)
        if (smsIds.isEmpty() && mmsIds.isEmpty()) return emptyList()
        val entities = ArrayList<MessageMetaEntity>(smsIds.size + mmsIds.size)
        for (smsId in smsIds) {
            val entity = dao.findByProviderMessage(MessageProtocol.SMS, smsId)
            if (entity != null && entity.storageState == MessageStorageState.PROVIDER_BACKED) {
                entities += entity
            }
        }
        for (mmsId in mmsIds) {
            val entity = dao.findByProviderMessage(MessageProtocol.MMS, mmsId)
            if (entity != null && entity.storageState == MessageStorageState.PROVIDER_BACKED) {
                entities += entity
            }
        }
        entities.sortWith(entityComparator(sortOrder))
        return entities
    }

    private fun parseCanonicalStarredIds(canonicalIds: Collection<String>): Pair<List<Long>, List<Long>> {
        val smsIds = LinkedHashSet<Long>()
        val mmsIds = LinkedHashSet<Long>()
        for (canonicalId in canonicalIds) {
            when {
                canonicalId.startsWith(SMS_CANONICAL_PREFIX) ->
                    canonicalId.removePrefix(SMS_CANONICAL_PREFIX).toLongOrNull()?.let { smsIds += it }
                canonicalId.startsWith(MMS_CANONICAL_PREFIX) ->
                    canonicalId.removePrefix(MMS_CANONICAL_PREFIX).toLongOrNull()?.let { mmsIds += it }
            }
        }
        return smsIds.toList() to mmsIds.toList()
    }

    private fun requiresFullBody(filters: SearchFilterCriteria): Boolean =
        filters.amountOnly || filters.linksOnly || filters.mediaFilter == SearchMediaFilter.VIDEOS

    private suspend fun loadFullBodiesIfNeeded(
        records: List<MessageMetaRecord>,
        filters: SearchFilterCriteria,
    ): Map<Long, String> =
        if (requiresFullBody(filters)) {
            dao
                .getFtsSearchableBodiesByIds(records.map { it.messageMetaId })
                .associate { it.messageMetaId to it.searchableBody }
        } else {
            emptyMap()
        }

    private data class BoundedSqlFilterParams(
        val minTimestampMillis: Long?,
        val maxTimestampMillis: Long?,
        val simSlot: Int?,
        val hasFallbackSubIds: Boolean,
        val fallbackSubIds: List<Int>,
        val attachmentsOnly: Boolean,
        val imagesOnly: Boolean,
        val unreadOnly: Boolean,
        val contactFilterPattern: String?,
        val isOutbound: Boolean?,
        val amountOnly: Boolean,
        val linksOnly: Boolean,
        val category: String?,
        val customFolderName: String?,
        val starredOnly: Boolean,
    )

    private fun buildBoundedSqlFilterParams(
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
    ): BoundedSqlFilterParams {
        val sqlSimSlot =
            when (filters.simFilter) {
                SearchSimFilter.ANY -> null
                SearchSimFilter.SIM_1 -> 1
                SearchSimFilter.SIM_2 -> 2
            }
        val matchingFallbackSubIds =
            if (sqlSimSlot != null) {
                slotBySubId
                    .asSequence()
                    .filter { (subId, slot) -> subId >= 0 && slot == sqlSimSlot }
                    .map { (subId, _) -> subId }
                    .toList()
            } else {
                emptyList()
            }
        val hasFallbackSubIds = matchingFallbackSubIds.isNotEmpty()
        val trimmedContact = filters.contactFilter.trim()
        val sqlContactPattern =
            if (trimmedContact.isNotEmpty() && trimmedContact.all { it.code < ASCII_MAX_CODE }) {
                "%${escapeSqlLikeLiteral(trimmedContact)}%"
            } else {
                null
            }
        val normalizedFilters = filters.normalizedDestination()
        return BoundedSqlFilterParams(
            minTimestampMillis = minTimestampMillis,
            maxTimestampMillis = maxTimestampMillis,
            simSlot = sqlSimSlot,
            hasFallbackSubIds = hasFallbackSubIds,
            fallbackSubIds = if (hasFallbackSubIds) matchingFallbackSubIds else BoundedMessageQueryDao.EMPTY_SUB_ID_SENTINEL,
            attachmentsOnly =
                normalizedFilters.attachmentsOnly ||
                    normalizedFilters.mediaFilter == SearchMediaFilter.ATTACHMENTS ||
                    normalizedFilters.mediaFilter == SearchMediaFilter.VIDEOS,
            imagesOnly = normalizedFilters.mediaFilter == SearchMediaFilter.IMAGES,
            unreadOnly = normalizedFilters.unreadOnly,
            contactFilterPattern = sqlContactPattern,
            isOutbound =
                when (normalizedFilters.directionFilter) {
                    SearchDirectionFilter.ANY -> null
                    SearchDirectionFilter.SENT -> true
                    SearchDirectionFilter.RECEIVED -> false
                },
            amountOnly = normalizedFilters.amountOnly,
            linksOnly = normalizedFilters.linksOnly,
            category = normalizedFilters.category?.name,
            customFolderName = normalizedFilters.normalizedCustomFolderName,
            starredOnly = normalizedFilters.starredOnly,
        )
    }

    private suspend fun fetchBoundedSearchPage(
        boundedDao: BoundedMessageQueryDao,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        useFullBody: Boolean,
        sortOrder: SearchSortOrder,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        pageSize: Int,
    ): List<ProviderBackedSearchRow> =
        if (useFullBody) {
            fetchBoundedSearchPageWithBody(
                boundedDao = boundedDao,
                ftsMatchExpression = ftsMatchExpression,
                params = params,
                sortOrder = sortOrder,
                cursorTimestamp = cursorTimestamp,
                cursorMetaId = cursorMetaId,
                pageSize = pageSize,
            )
        } else {
            fetchBoundedSearchMetadataPage(
                boundedDao = boundedDao,
                ftsMatchExpression = ftsMatchExpression,
                params = params,
                sortOrder = sortOrder,
                cursorTimestamp = cursorTimestamp,
                cursorMetaId = cursorMetaId,
                pageSize = pageSize,
            )
        }

    private suspend fun fetchBoundedSearchMetadataPage(
        boundedDao: BoundedMessageQueryDao,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        sortOrder: SearchSortOrder,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        pageSize: Int,
    ): List<ProviderBackedSearchRow> {
        val entities =
            when {
                ftsMatchExpression != null && sortOrder == SearchSortOrder.OLDEST_FIRST ->
                    boundedDao.searchProviderBackedFtsPageAsc(
                        ftsQuery = ftsMatchExpression,
                        minTimestampMillis = params.minTimestampMillis,
                        maxTimestampMillis = params.maxTimestampMillis,
                        simSlot = params.simSlot,
                        hasFallbackSubIds = params.hasFallbackSubIds,
                        fallbackSubIds = params.fallbackSubIds,
                        attachmentsOnly = params.attachmentsOnly,
                        imagesOnly = params.imagesOnly,
                        unreadOnly = params.unreadOnly,
                        contactFilterPattern = params.contactFilterPattern,
                        isOutbound = params.isOutbound,
                        category = params.category,
                        customFolderName = params.customFolderName,
                        starredOnly = params.starredOnly,
                        cursorTimestampMillis = cursorTimestamp,
                        cursorMessageMetaId = cursorMetaId,
                        limit = pageSize,
                    )
                ftsMatchExpression != null ->
                    boundedDao.searchProviderBackedFtsPage(
                        ftsQuery = ftsMatchExpression,
                        minTimestampMillis = params.minTimestampMillis,
                        maxTimestampMillis = params.maxTimestampMillis,
                        simSlot = params.simSlot,
                        hasFallbackSubIds = params.hasFallbackSubIds,
                        fallbackSubIds = params.fallbackSubIds,
                        attachmentsOnly = params.attachmentsOnly,
                        imagesOnly = params.imagesOnly,
                        unreadOnly = params.unreadOnly,
                        contactFilterPattern = params.contactFilterPattern,
                        isOutbound = params.isOutbound,
                        category = params.category,
                        customFolderName = params.customFolderName,
                        starredOnly = params.starredOnly,
                        cursorTimestampMillis = cursorTimestamp,
                        cursorMessageMetaId = cursorMetaId,
                        limit = pageSize,
                    )
                else ->
                    fetchBoundedFilteredMetadataPage(
                        boundedDao = boundedDao,
                        params = params,
                        sortOrder = sortOrder,
                        cursorTimestamp = cursorTimestamp,
                        cursorMetaId = cursorMetaId,
                        pageSize = pageSize,
                    )
            }
        return entities.map { entity -> ProviderBackedSearchRow(meta = entity, searchableBody = null) }
    }

    @Suppress("LongMethod")
    private suspend fun fetchBoundedFilteredMetadataPage(
        boundedDao: BoundedMessageQueryDao,
        params: BoundedSqlFilterParams,
        sortOrder: SearchSortOrder,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        pageSize: Int,
    ): List<MessageMetaEntity> {
        val isOutbound = params.isOutbound
        return when {
            isOutbound != null && sortOrder == SearchSortOrder.OLDEST_FIRST ->
                boundedDao.queryProviderBackedOutboundFilteredPageAsc(
                    isOutbound = isOutbound,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            isOutbound != null ->
                boundedDao.queryProviderBackedOutboundFilteredPage(
                    isOutbound = isOutbound,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            sortOrder == SearchSortOrder.OLDEST_FIRST ->
                boundedDao.queryProviderBackedFilteredPageAsc(
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = null,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            else ->
                boundedDao.queryProviderBackedFilteredPage(
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = null,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
        }
    }

    private suspend fun fetchBoundedSearchPageWithBody(
        boundedDao: BoundedMessageQueryDao,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        sortOrder: SearchSortOrder,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        pageSize: Int,
    ): List<ProviderBackedSearchRow> =
        when {
            ftsMatchExpression != null && sortOrder == SearchSortOrder.OLDEST_FIRST ->
                boundedDao.searchProviderBackedFtsWithBodyPageAsc(
                    ftsQuery = ftsMatchExpression,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            ftsMatchExpression != null ->
                boundedDao.searchProviderBackedFtsWithBodyPage(
                    ftsQuery = ftsMatchExpression,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            else ->
                fetchBoundedFilteredPageWithBody(
                    boundedDao = boundedDao,
                    params = params,
                    sortOrder = sortOrder,
                    cursorTimestamp = cursorTimestamp,
                    cursorMetaId = cursorMetaId,
                    pageSize = pageSize,
                )
        }

    @Suppress("LongMethod")
    private suspend fun fetchBoundedFilteredPageWithBody(
        boundedDao: BoundedMessageQueryDao,
        params: BoundedSqlFilterParams,
        sortOrder: SearchSortOrder,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        pageSize: Int,
    ): List<ProviderBackedSearchRow> {
        val isOutbound = params.isOutbound
        return when {
            isOutbound != null && sortOrder == SearchSortOrder.OLDEST_FIRST ->
                boundedDao.queryProviderBackedOutboundFilteredWithBodyPageAsc(
                    isOutbound = isOutbound,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            isOutbound != null ->
                boundedDao.queryProviderBackedOutboundFilteredWithBodyPage(
                    isOutbound = isOutbound,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            sortOrder == SearchSortOrder.OLDEST_FIRST ->
                boundedDao.queryProviderBackedFilteredWithBodyPageAsc(
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = null,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            else ->
                boundedDao.queryProviderBackedFilteredWithBodyPage(
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = null,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
        }
    }

    @Suppress("LongMethod")
    private suspend fun fetchBoundedGroupedSearchPage(
        boundedDao: BoundedMessageQueryDao,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        sortOrder: SearchSortOrder,
        cursorTimestamp: Long?,
        cursorThreadId: Long,
        pageSize: Int,
    ): List<ProviderBackedConversationSearchRow> {
        val isAsc = sortOrder == SearchSortOrder.OLDEST_FIRST
        val isOutbound = params.isOutbound
        return when {
            ftsMatchExpression != null && isAsc ->
                boundedDao.searchProviderBackedFtsGroupedPageAsc(
                    ftsQuery = ftsMatchExpression,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
            ftsMatchExpression != null ->
                boundedDao.searchProviderBackedFtsGroupedPageDesc(
                    ftsQuery = ftsMatchExpression,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
            params.amountOnly || params.linksOnly ->
                fetchBoundedGroupedFilteredWithBodyPage(
                    boundedDao = boundedDao,
                    params = params,
                    isAsc = isAsc,
                    cursorTimestamp = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    pageSize = pageSize,
                )
            else ->
                fetchBoundedGroupedFilteredMetadataPage(
                    boundedDao = boundedDao,
                    params = params,
                    isAsc = isAsc,
                    cursorTimestamp = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    pageSize = pageSize,
                )
        }
    }

    @Suppress("LongMethod")
    private suspend fun fetchBoundedGroupedFilteredMetadataPage(
        boundedDao: BoundedMessageQueryDao,
        params: BoundedSqlFilterParams,
        isAsc: Boolean,
        cursorTimestamp: Long?,
        cursorThreadId: Long,
        pageSize: Int,
    ): List<ProviderBackedConversationSearchRow> {
        val isOutbound = params.isOutbound
        return when {
            isOutbound != null && isAsc ->
                boundedDao.queryProviderBackedOutboundFilteredGroupedPageAsc(
                    isOutbound = isOutbound,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
            isOutbound != null ->
                boundedDao.queryProviderBackedOutboundFilteredGroupedPageDesc(
                    isOutbound = isOutbound,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
            isAsc ->
                boundedDao.queryProviderBackedFilteredGroupedPageAsc(
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = null,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
            else ->
                boundedDao.queryProviderBackedFilteredGroupedPageDesc(
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = null,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
        }
    }

    @Suppress("LongMethod")
    private suspend fun fetchBoundedGroupedFilteredWithBodyPage(
        boundedDao: BoundedMessageQueryDao,
        params: BoundedSqlFilterParams,
        isAsc: Boolean,
        cursorTimestamp: Long?,
        cursorThreadId: Long,
        pageSize: Int,
    ): List<ProviderBackedConversationSearchRow> {
        val isOutbound = params.isOutbound
        return when {
            isOutbound != null && isAsc ->
                boundedDao.queryProviderBackedOutboundFilteredWithBodyGroupedPageAsc(
                    isOutbound = isOutbound,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
            isOutbound != null ->
                boundedDao.queryProviderBackedOutboundFilteredWithBodyGroupedPageDesc(
                    isOutbound = isOutbound,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
            isAsc ->
                boundedDao.queryProviderBackedFilteredWithBodyGroupedPageAsc(
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = null,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
            else ->
                boundedDao.queryProviderBackedFilteredWithBodyGroupedPageDesc(
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = null,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorThreadId = cursorThreadId,
                    limit = pageSize,
                )
        }
    }

    @Suppress("LongMethod")
    private suspend fun fetchBoundedThreadPage(
        boundedDao: BoundedMessageQueryDao,
        threadId: Long,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        sortOrder: SearchSortOrder,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        pageSize: Int,
    ): List<ProviderBackedSearchRow> {
        val isAsc = sortOrder == SearchSortOrder.OLDEST_FIRST
        return when {
            ftsMatchExpression != null && isAsc ->
                boundedDao.searchProviderBackedThreadFtsWithBodyPageAsc(
                    threadId = threadId,
                    ftsQuery = ftsMatchExpression,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            ftsMatchExpression != null ->
                boundedDao.searchProviderBackedThreadFtsWithBodyPageDesc(
                    threadId = threadId,
                    ftsQuery = ftsMatchExpression,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            isAsc ->
                boundedDao.queryProviderBackedThreadFilteredWithBodyPageAsc(
                    threadId = threadId,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
            else ->
                boundedDao.queryProviderBackedThreadFilteredWithBodyPageDesc(
                    threadId = threadId,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    cursorTimestampMillis = cursorTimestamp,
                    cursorMessageMetaId = cursorMetaId,
                    limit = pageSize,
                )
        }
    }

    @Suppress("LongMethod")
    private suspend fun fetchBoundedThreadsBatch(
        boundedDao: BoundedMessageQueryDao,
        threadIds: List<Long>,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        sortOrder: SearchSortOrder,
        limit: Int,
    ): List<ProviderBackedSearchRow> {
        val isAsc = sortOrder == SearchSortOrder.OLDEST_FIRST
        return when {
            ftsMatchExpression != null && isAsc ->
                boundedDao.searchProviderBackedThreadsFtsWithBodyAsc(
                    threadIds = threadIds,
                    ftsQuery = ftsMatchExpression,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    limit = limit,
                )
            ftsMatchExpression != null ->
                boundedDao.searchProviderBackedThreadsFtsWithBodyDesc(
                    threadIds = threadIds,
                    ftsQuery = ftsMatchExpression,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    limit = limit,
                )
            isAsc ->
                boundedDao.queryProviderBackedThreadsFilteredWithBodyAsc(
                    threadIds = threadIds,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    limit = limit,
                )
            else ->
                boundedDao.queryProviderBackedThreadsFilteredWithBodyDesc(
                    threadIds = threadIds,
                    minTimestampMillis = params.minTimestampMillis,
                    maxTimestampMillis = params.maxTimestampMillis,
                    simSlot = params.simSlot,
                    hasFallbackSubIds = params.hasFallbackSubIds,
                    fallbackSubIds = params.fallbackSubIds,
                    attachmentsOnly = params.attachmentsOnly,
                    imagesOnly = params.imagesOnly,
                    unreadOnly = params.unreadOnly,
                    contactFilterPattern = params.contactFilterPattern,
                    isOutbound = params.isOutbound,
                    amountOnly = params.amountOnly,
                    linksOnly = params.linksOnly,
                    category = params.category,
                    customFolderName = params.customFolderName,
                    starredOnly = params.starredOnly,
                    limit = limit,
                )
        }
    }

    private data class BoundedScanCursorState(
        var cursorTimestamp: Long?,
        var cursorMetaId: Long,
        var hasMore: Boolean = false,
        var nextCursorTimestamp: Long? = null,
        var nextCursorMetaId: Long? = null,
    )

    private fun advanceBoundedScanCursor(
        rawPage: List<ProviderBackedSearchRow>,
        lastProcessedIndex: Int,
        pageSize: Int,
        collectedSize: Int,
        scannedPages: Int,
        maxScannedPages: Int,
        state: BoundedScanCursorState,
    ): Boolean {
        if (lastProcessedIndex in 0 until rawPage.lastIndex) {
            val stoppedAt = rawPage[lastProcessedIndex].meta
            state.hasMore = true
            state.nextCursorTimestamp = stoppedAt.timestampMillis
            state.nextCursorMetaId = stoppedAt.messageMetaId
            return false
        }
        if (rawPage.size < pageSize) return false
        val last = rawPage.last().meta
        if (state.cursorTimestamp == last.timestampMillis && state.cursorMetaId == last.messageMetaId) return false
        state.cursorTimestamp = last.timestampMillis
        state.cursorMetaId = last.messageMetaId
        if (collectedSize >= pageSize || scannedPages >= maxScannedPages) {
            state.hasMore = true
            state.nextCursorTimestamp = state.cursorTimestamp
            state.nextCursorMetaId = state.cursorMetaId
            return false
        }
        return true
    }

    private suspend fun executeBoundedSearch(
        boundedDao: BoundedMessageQueryDao,
        ftsMatchExpression: String?,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        pageSize: Int,
        initialCursorTimestampMillis: Long?,
        initialCursorMessageMetaId: Long,
        maxScannedPages: Int,
    ): SearchQueryResults {
        val params = buildBoundedSqlFilterParams(filters, minTimestampMillis, maxTimestampMillis, slotBySubId)
        val useFullBody = requiresFullBody(filters)
        val collected = ArrayList<MessageMetaRecord>(pageSize)
        val savedStatusCache = HashMap<String, Boolean>()
        val scanState = BoundedScanCursorState(initialCursorTimestampMillis, initialCursorMessageMetaId)
        var scannedPages = 0

        while (collected.size < pageSize && scannedPages < maxScannedPages) {
            scannedPages++
            val rawPage =
                fetchBoundedSearchPage(
                    boundedDao = boundedDao,
                    ftsMatchExpression = ftsMatchExpression,
                    params = params,
                    useFullBody = useFullBody,
                    sortOrder = filters.sortOrder,
                    cursorTimestamp = scanState.cursorTimestamp,
                    cursorMetaId = scanState.cursorMetaId,
                    pageSize = pageSize,
                )
            if (rawPage.isEmpty()) break

            populateUnseenSavedContactStatuses(rawPage, filters.senderTypeFilter, savedStatusCache)
            val lastProcessedIndex =
                collectMatchingRows(
                    rawPage,
                    filters,
                    minTimestampMillis,
                    maxTimestampMillis,
                    slotBySubId,
                    savedStatusCache,
                    draftThreadIndex,
                    pageSize,
                    collected,
                )
            if (!advanceBoundedScanCursor(
                    rawPage,
                    lastProcessedIndex,
                    pageSize,
                    collected.size,
                    scannedPages,
                    maxScannedPages,
                    scanState,
                )
            ) {
                break
            }
        }

        return SearchQueryResults(
            records = collected,
            categoriesByMetaId = loadCategoriesByMetaId(collected),
            hasMore = scanState.hasMore,
            nextCursorTimestampMillis = scanState.nextCursorTimestamp,
            nextCursorMessageMetaId = scanState.nextCursorMetaId,
        )
    }

    private suspend fun executeBoundedThreadSearch(
        boundedDao: BoundedMessageQueryDao,
        threadId: Long,
        ftsMatchExpression: String?,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        pageSize: Int,
        initialCursorTimestampMillis: Long?,
        initialCursorMessageMetaId: Long,
        maxScannedPages: Int,
    ): SearchQueryResults {
        val params = buildBoundedSqlFilterParams(filters, minTimestampMillis, maxTimestampMillis, slotBySubId)
        val collected = ArrayList<MessageMetaRecord>(pageSize)
        val savedStatusCache = HashMap<String, Boolean>()
        val scanState = BoundedScanCursorState(initialCursorTimestampMillis, initialCursorMessageMetaId)
        var scannedPages = 0

        while (collected.size < pageSize && scannedPages < maxScannedPages) {
            scannedPages++
            val rawPage =
                fetchBoundedThreadPage(
                    boundedDao = boundedDao,
                    threadId = threadId,
                    ftsMatchExpression = ftsMatchExpression,
                    params = params,
                    sortOrder = filters.sortOrder,
                    cursorTimestamp = scanState.cursorTimestamp,
                    cursorMetaId = scanState.cursorMetaId,
                    pageSize = pageSize,
                )
            if (rawPage.isEmpty()) break

            populateUnseenSavedContactStatuses(rawPage, filters.senderTypeFilter, savedStatusCache)
            val lastProcessedIndex =
                collectMatchingRows(
                    rawPage = rawPage,
                    filters = filters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    savedStatusByAddress = savedStatusCache,
                    draftThreadIndex = draftThreadIndex,
                    pageSize = pageSize,
                    collected = collected,
                )
            if (!advanceBoundedScanCursor(
                    rawPage = rawPage,
                    lastProcessedIndex = lastProcessedIndex,
                    pageSize = pageSize,
                    collectedSize = collected.size,
                    scannedPages = scannedPages,
                    maxScannedPages = maxScannedPages,
                    state = scanState,
                )
            ) {
                break
            }
        }

        return SearchQueryResults(
            records = collected,
            categoriesByMetaId = loadCategoriesByMetaId(collected),
            hasMore = scanState.hasMore,
            nextCursorTimestampMillis = scanState.nextCursorTimestamp,
            nextCursorMessageMetaId = scanState.nextCursorMetaId,
        )
    }

    private fun requiresGroupedKotlinReconciliation(
        filters: SearchFilterCriteria,
        params: BoundedSqlFilterParams,
    ): Boolean =
        filters.amountOnly ||
            filters.linksOnly ||
            filters.mediaFilter == SearchMediaFilter.VIDEOS ||
            filters.senderTypeFilter != SearchSenderTypeFilter.ANY ||
            filters.draftsOnly ||
            (filters.contactFilter.isNotBlank() && params.contactFilterPattern == null)

    @Suppress("LongMethod")
    private suspend fun executeBoundedGroupedSearch(
        boundedDao: BoundedMessageQueryDao,
        ftsMatchExpression: String?,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        pageSize: Int,
        initialCursorTimestampMillis: Long?,
        initialCursorThreadId: Long,
        maxScannedPages: Int,
    ): SearchQueryResults {
        val params = buildBoundedSqlFilterParams(filters, minTimestampMillis, maxTimestampMillis, slotBySubId)
        val needsReconciliation = requiresGroupedKotlinReconciliation(filters, params)
        val collected = ArrayList<ConversationSearchGroup>(pageSize)
        val savedStatusCache = HashMap<String, Boolean>()
        val scanState = BoundedScanCursorState(initialCursorTimestampMillis, initialCursorThreadId)
        var scannedPages = 0

        while (collected.size < pageSize && scannedPages < maxScannedPages) {
            scannedPages++
            val rawPage =
                fetchBoundedGroupedSearchPage(
                    boundedDao = boundedDao,
                    ftsMatchExpression = ftsMatchExpression,
                    params = params,
                    sortOrder = filters.sortOrder,
                    cursorTimestamp = scanState.cursorTimestamp,
                    cursorThreadId = scanState.cursorMetaId,
                    pageSize = pageSize,
                )
            if (rawPage.isEmpty()) break

            val lastProcessedIndex =
                collectGroupedRows(
                    boundedDao = boundedDao,
                    rawPage = rawPage,
                    ftsMatchExpression = ftsMatchExpression,
                    params = params,
                    filters = filters,
                    needsReconciliation = needsReconciliation,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    savedStatusCache = savedStatusCache,
                    draftThreadIndex = draftThreadIndex,
                    pageSize = pageSize,
                    collected = collected,
                )
            if (!advanceBoundedGroupedScanCursor(
                    rawPage = rawPage,
                    lastProcessedIndex = lastProcessedIndex,
                    pageSize = pageSize,
                    collectedSize = collected.size,
                    scannedPages = scannedPages,
                    maxScannedPages = maxScannedPages,
                    state = scanState,
                )
            ) {
                break
            }
        }

        val representatives = collected.map { it.representative }
        val categoriesByMetaId = loadCategoriesByMetaId(representatives)
        val enrichedGroups =
            collected.map { group ->
                group.copy(representativeCategory = categoriesByMetaId[group.representative.messageMetaId])
            }
        return SearchQueryResults(
            records = emptyList(),
            categoriesByMetaId = categoriesByMetaId,
            conversationGroups = enrichedGroups,
            hasMore = scanState.hasMore,
            nextCursorTimestampMillis = scanState.nextCursorTimestamp,
            nextCursorThreadId = scanState.nextCursorMetaId,
        )
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private suspend fun collectGroupedRows(
        boundedDao: BoundedMessageQueryDao,
        rawPage: List<ProviderBackedConversationSearchRow>,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        filters: SearchFilterCriteria,
        needsReconciliation: Boolean,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        savedStatusCache: MutableMap<String, Boolean>,
        draftThreadIndex: DraftThreadIndex,
        pageSize: Int,
        collected: MutableList<ConversationSearchGroup>,
    ): Int {
        val batchedRowsByThreadId =
            if (needsReconciliation) {
                loadBatchedReconciliationRows(
                    boundedDao = boundedDao,
                    rawPage = rawPage,
                    ftsMatchExpression = ftsMatchExpression,
                    params = params,
                    filters = filters,
                    savedStatusCache = savedStatusCache,
                    draftThreadIndex = draftThreadIndex,
                )
            } else {
                emptyMap()
            }
        var lastProcessedIndex = -1
        for (index in rawPage.indices) {
            lastProcessedIndex = index
            val row = rawPage[index]
            if (row.representative.storageState != MessageStorageState.PROVIDER_BACKED) continue
            val threadId = row.representative.threadId
            val group =
                if (!needsReconciliation) {
                    ConversationSearchGroup(
                        threadId = threadId,
                        representative = enrichResolvedSimSlot(row.representative.toDomainModel(), slotBySubId),
                        matchCount = row.matchCount,
                    )
                } else if (isExcludedByDraftOnlyFilter(filters, threadId, draftThreadIndex)) {
                    null
                } else {
                    val batchedRows = batchedRowsByThreadId[threadId]
                    if (batchedRows != null) {
                        val accumulator = ReconciledThreadAccumulator()
                        accumulateMatchedThreadRows(
                            rows = batchedRows,
                            filters = filters,
                            minTimestampMillis = minTimestampMillis,
                            maxTimestampMillis = maxTimestampMillis,
                            slotBySubId = slotBySubId,
                            savedStatusCache = savedStatusCache,
                            draftThreadIndex = draftThreadIndex,
                            accumulator = accumulator,
                        )
                        accumulator.toGroupOrNull(threadId)
                    } else {
                        reconcileGroupedThread(
                            boundedDao = boundedDao,
                            threadId = threadId,
                            ftsMatchExpression = ftsMatchExpression,
                            params = params,
                            filters = filters,
                            minTimestampMillis = minTimestampMillis,
                            maxTimestampMillis = maxTimestampMillis,
                            slotBySubId = slotBySubId,
                            savedStatusCache = savedStatusCache,
                            draftThreadIndex = draftThreadIndex,
                        )
                    }
                }
            if (group != null) {
                collected += group
                if (collected.size >= pageSize) break
            }
        }
        return lastProcessedIndex
    }

    private fun buildBatchedCandidateThreadChunks(
        rawPage: List<ProviderBackedConversationSearchRow>,
        filters: SearchFilterCriteria,
        draftThreadIndex: DraftThreadIndex,
    ): List<List<Long>> {
        val chunks = ArrayList<List<Long>>()
        var currentChunk = ArrayList<Long>()
        var currentRowBudget = 0
        val seenThreadIds = HashSet<Long>(rawPage.size)

        for (row in rawPage) {
            if (row.representative.storageState != MessageStorageState.PROVIDER_BACKED) continue
            val threadId = row.representative.threadId
            if (!seenThreadIds.add(threadId)) continue
            if (isExcludedByDraftOnlyFilter(filters, threadId, draftThreadIndex)) continue
            if (row.matchCount > BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT) continue

            val estimatedRows = maxOf(1, row.matchCount)
            if (currentChunk.isNotEmpty() && currentRowBudget + estimatedRows > BATCH_RECONCILIATION_ROW_BUDGET) {
                chunks += currentChunk
                currentChunk = ArrayList()
                currentRowBudget = 0
            }
            currentChunk += threadId
            currentRowBudget += estimatedRows
        }
        if (currentChunk.isNotEmpty()) {
            chunks += currentChunk
        }
        return chunks
    }

    private suspend fun loadBatchedReconciliationRows(
        boundedDao: BoundedMessageQueryDao,
        rawPage: List<ProviderBackedConversationSearchRow>,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        filters: SearchFilterCriteria,
        savedStatusCache: MutableMap<String, Boolean>,
        draftThreadIndex: DraftThreadIndex,
    ): Map<Long, List<ProviderBackedSearchRow>> {
        val threadChunks = buildBatchedCandidateThreadChunks(rawPage, filters, draftThreadIndex)
        if (threadChunks.isEmpty()) return emptyMap()

        val completedRowsByThreadId = HashMap<Long, MutableList<ProviderBackedSearchRow>>()
        val isAsc = filters.sortOrder == SearchSortOrder.OLDEST_FIRST

        for (chunk in threadChunks) {
            val batchRows =
                fetchBoundedThreadsBatch(
                    boundedDao = boundedDao,
                    threadIds = chunk,
                    ftsMatchExpression = ftsMatchExpression,
                    params = params,
                    sortOrder = filters.sortOrder,
                    limit = BATCH_RECONCILIATION_ROW_BUDGET + 1,
                )
            populateUnseenSavedContactStatuses(batchRows, filters.senderTypeFilter, savedStatusCache)
            val truncated = batchRows.size > BATCH_RECONCILIATION_ROW_BUDGET
            val boundaryThreadId = if (truncated) batchRows.last().meta.threadId else null

            for (threadId in chunk) {
                val isComplete =
                    boundaryThreadId == null ||
                        (isAsc && threadId < boundaryThreadId) ||
                        (!isAsc && threadId > boundaryThreadId)
                if (isComplete) {
                    completedRowsByThreadId[threadId] = ArrayList()
                }
            }
            for (row in batchRows) {
                completedRowsByThreadId[row.meta.threadId]?.add(row)
            }
        }
        return completedRowsByThreadId
    }

    private class ReconciledThreadAccumulator(
        var representative: MessageMetaRecord? = null,
        var matchCount: Int = 0,
    ) {
        fun toGroupOrNull(threadId: Long): ConversationSearchGroup? {
            val resolvedRepresentative = representative ?: return null
            return ConversationSearchGroup(
                threadId = threadId,
                representative = resolvedRepresentative,
                matchCount = matchCount,
            )
        }
    }

    @Suppress("LongParameterList")
    private fun accumulateMatchedThreadRows(
        rows: List<ProviderBackedSearchRow>,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        savedStatusCache: Map<String, Boolean>,
        draftThreadIndex: DraftThreadIndex,
        accumulator: ReconciledThreadAccumulator,
    ) {
        for (row in rows) {
            if (row.meta.storageState != MessageStorageState.PROVIDER_BACKED) continue
            val record = row.meta.toDomainModel()
            val candidateBody = row.searchableBody ?: record.previewSummary
            val matched =
                matchesPostFilters(
                    record = record,
                    candidateBody = candidateBody,
                    filters = filters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    savedStatusByAddress = savedStatusCache,
                    draftThreadIndex = draftThreadIndex,
                )
            if (!matched) continue
            if (accumulator.representative == null) {
                accumulator.representative = enrichResolvedSimSlot(record, slotBySubId)
            }
            accumulator.matchCount++
        }
    }

    private fun isExcludedByDraftOnlyFilter(
        filters: SearchFilterCriteria,
        threadId: Long,
        draftThreadIndex: DraftThreadIndex,
    ): Boolean {
        if (!filters.draftsOnly || threadId <= 0L) return false
        return threadId !in draftThreadIndex.threadIds && draftThreadIndex.addressOnlyTargets.isEmpty()
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private suspend fun reconcileGroupedThread(
        boundedDao: BoundedMessageQueryDao,
        threadId: Long,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        savedStatusCache: MutableMap<String, Boolean>,
        draftThreadIndex: DraftThreadIndex,
    ): ConversationSearchGroup? {
        if (isExcludedByDraftOnlyFilter(filters, threadId, draftThreadIndex)) {
            return null
        }
        var cursorTs: Long? = null
        var cursorMetaId = defaultCursorId(filters.sortOrder)
        val accumulator = ReconciledThreadAccumulator()
        var scannedPages = 0

        while (scannedPages < MAX_THREAD_RECONCILIATION_PAGES) {
            scannedPages++
            val threadPage =
                fetchBoundedThreadPage(
                    boundedDao = boundedDao,
                    threadId = threadId,
                    ftsMatchExpression = ftsMatchExpression,
                    params = params,
                    sortOrder = filters.sortOrder,
                    cursorTimestamp = cursorTs,
                    cursorMetaId = cursorMetaId,
                    pageSize = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
                )
            if (threadPage.isEmpty()) break
            populateUnseenSavedContactStatuses(threadPage, filters.senderTypeFilter, savedStatusCache)
            accumulateMatchedThreadRows(
                rows = threadPage,
                filters = filters,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                slotBySubId = slotBySubId,
                savedStatusCache = savedStatusCache,
                draftThreadIndex = draftThreadIndex,
                accumulator = accumulator,
            )
            if (threadPage.size < BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT) break
            val last = threadPage.last().meta
            if (cursorTs == last.timestampMillis && cursorMetaId == last.messageMetaId) break
            cursorTs = last.timestampMillis
            cursorMetaId = last.messageMetaId
        }

        return accumulator.toGroupOrNull(threadId)
    }

    private fun advanceBoundedGroupedScanCursor(
        rawPage: List<ProviderBackedConversationSearchRow>,
        lastProcessedIndex: Int,
        pageSize: Int,
        collectedSize: Int,
        scannedPages: Int,
        maxScannedPages: Int,
        state: BoundedScanCursorState,
    ): Boolean {
        if (lastProcessedIndex in 0 until rawPage.lastIndex) {
            val stoppedAt = rawPage[lastProcessedIndex]
            state.hasMore = true
            state.nextCursorTimestamp = stoppedAt.groupTimestampMillis
            state.nextCursorMetaId = stoppedAt.representative.threadId
            return false
        }
        if (rawPage.size < pageSize) return false
        val last = rawPage.last()
        if (state.cursorTimestamp == last.groupTimestampMillis && state.cursorMetaId == last.representative.threadId) {
            return false
        }
        state.cursorTimestamp = last.groupTimestampMillis
        state.cursorMetaId = last.representative.threadId
        if (collectedSize >= pageSize || scannedPages >= maxScannedPages) {
            state.hasMore = true
            state.nextCursorTimestamp = state.cursorTimestamp
            state.nextCursorMetaId = state.cursorMetaId
            return false
        }
        return true
    }

    private fun populateUnseenSavedContactStatuses(
        rawPage: List<ProviderBackedSearchRow>,
        senderTypeFilter: SearchSenderTypeFilter,
        savedStatusCache: MutableMap<String, Boolean>,
    ) {
        if (senderTypeFilter == SearchSenderTypeFilter.ANY) return
        val unseenAddresses =
            rawPage
                .asSequence()
                .map { it.meta.address }
                .filter { it !in savedStatusCache }
                .distinct()
                .toList()
        if (unseenAddresses.isEmpty()) return
        val resolved =
            resolveSavedContactStatusIfNeeded(
                addresses = unseenAddresses,
                senderTypeFilter = senderTypeFilter,
            )
        for (address in unseenAddresses) {
            savedStatusCache[address] = resolved[address] == true
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private suspend fun executeBoundedCustomFolderSearch(
        boundedDao: BoundedMessageQueryDao,
        customFolderName: String,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        pageSize: Int,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = defaultCursorId(filters.sortOrder),
        cursorThreadId: Long = defaultCursorId(filters.sortOrder),
    ): SearchQueryResults {
        val canonicalIds = loadAuditCanonicalIdsForCustomFolder(boundedDao, customFolderName)
        if (canonicalIds.isEmpty()) return SearchQueryResults(emptyList())
        val (smsIds, mmsIds) = parseCanonicalStarredIds(canonicalIds)
        if (smsIds.isEmpty() && mmsIds.isEmpty()) return SearchQueryResults(emptyList())

        val isGrouped = filters.resultGrouping == SearchResultGrouping.CONVERSATIONS
        val rows =
            fetchBoundedStarredRows(boundedDao, smsIds, mmsIds, requiresFullBody(filters), filters.sortOrder)
                .filter {
                    isGrouped ||
                        matchesSearchCursor(
                            timestampMillis = it.meta.timestampMillis,
                            tieBreakerId = it.meta.messageMetaId,
                            cursorTimestampMillis = cursorTimestampMillis,
                            cursorTieBreakerId = cursorMessageMetaId,
                            sortOrder = filters.sortOrder,
                        )
                }
        if (rows.isEmpty()) return SearchQueryResults(emptyList())

        val domainRecords = rows.map { it.meta.toDomainModel() }
        val categoriesByMetaId = loadCategoriesByMetaId(domainRecords)
        val customFoldersByMetaId = domainRecords.associate { it.messageMetaId to customFolderName }
        val savedStatusByAddress =
            resolveSavedContactStatusIfNeeded(domainRecords.map { it.address }.distinct(), filters.senderTypeFilter)

        val matchedRecords = ArrayList<MessageMetaRecord>(if (isGrouped) rows.size else minOf(rows.size, pageSize + 1))
        for (index in rows.indices) {
            val record = domainRecords[index]
            val candidateBody = rows[index].searchableBody ?: record.previewSummary
            val matched =
                matchesAllFilters(
                    record = record,
                    candidateBody = candidateBody,
                    filters = filters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    categoriesByMetaId = categoriesByMetaId,
                    customFoldersByMetaId = customFoldersByMetaId,
                    slotBySubId = slotBySubId,
                    savedStatusByAddress = savedStatusByAddress,
                    draftThreadIndex = draftThreadIndex,
                )
            if (!matched) continue
            matchedRecords += enrichResolvedSimSlot(record, slotBySubId)
            if (!isGrouped && matchedRecords.size > pageSize) break
        }
        return if (isGrouped) {
            buildGroupedResultsFromMatchedRecords(
                matchedRecords = matchedRecords,
                categoriesByMetaId = categoriesByMetaId,
                sortOrder = filters.sortOrder,
                pageSize = pageSize,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorThreadId = cursorThreadId,
            )
        } else {
            buildPagedResults(matchedRecords, categoriesByMetaId, pageSize)
        }
    }

    private suspend fun loadAuditCanonicalIdsForCustomFolder(
        boundedDao: BoundedMessageQueryDao,
        customFolderName: String,
    ): List<String> {
        val canonicalIds = ArrayList<String>()
        var afterMessageId = ""
        while (true) {
            val page =
                boundedDao.getAuditMessageIdsByCustomFolderNamePage(
                    customFolderName = customFolderName,
                    afterMessageId = afterMessageId,
                    limit = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
                )
            if (page.isEmpty()) break
            canonicalIds += page
            if (page.size < BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT) break
            val lastId = page.last()
            if (lastId == afterMessageId) break
            afterMessageId = lastId
        }
        return canonicalIds
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private suspend fun executeBoundedStarredSearch(
        boundedDao: BoundedMessageQueryDao,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        pageSize: Int,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = defaultCursorId(filters.sortOrder),
        cursorThreadId: Long = defaultCursorId(filters.sortOrder),
    ): SearchQueryResults {
        val starredCanonicalIds = starredMessageDao?.getStarredMessageIds() ?: boundedDao.getStarredCanonicalMessageIds()
        if (starredCanonicalIds.isEmpty()) return SearchQueryResults(emptyList())
        val (smsIds, mmsIds) = parseCanonicalStarredIds(starredCanonicalIds)
        if (smsIds.isEmpty() && mmsIds.isEmpty()) return SearchQueryResults(emptyList())

        val isGrouped = filters.resultGrouping == SearchResultGrouping.CONVERSATIONS
        val rows =
            fetchBoundedStarredRows(boundedDao, smsIds, mmsIds, requiresFullBody(filters), filters.sortOrder)
                .filter {
                    isGrouped ||
                        matchesSearchCursor(
                            timestampMillis = it.meta.timestampMillis,
                            tieBreakerId = it.meta.messageMetaId,
                            cursorTimestampMillis = cursorTimestampMillis,
                            cursorTieBreakerId = cursorMessageMetaId,
                            sortOrder = filters.sortOrder,
                        )
                }
        if (rows.isEmpty()) return SearchQueryResults(emptyList())

        val starredIdSet = starredCanonicalIds.toHashSet()
        val domainRecords = rows.map { it.meta.toDomainModel() }
        val categoriesByMetaId = loadCategoriesByMetaId(domainRecords)
        val customFoldersByMetaId = loadCustomFoldersByMetaIdIfNeeded(domainRecords, filters.customFolderName)
        val savedStatusByAddress =
            resolveSavedContactStatusIfNeeded(domainRecords.map { it.address }.distinct(), filters.senderTypeFilter)

        val matchedRecords = ArrayList<MessageMetaRecord>(if (isGrouped) rows.size else minOf(rows.size, pageSize + 1))
        for (index in rows.indices) {
            val record = domainRecords[index]
            val candidateBody = rows[index].searchableBody ?: record.previewSummary
            val matched =
                matchesAllFilters(
                    record = record,
                    candidateBody = candidateBody,
                    filters = filters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    categoriesByMetaId = categoriesByMetaId,
                    customFoldersByMetaId = customFoldersByMetaId,
                    slotBySubId = slotBySubId,
                    starredMessageIds = starredIdSet,
                    savedStatusByAddress = savedStatusByAddress,
                    draftThreadIndex = draftThreadIndex,
                )
            if (!matched) continue
            matchedRecords += enrichResolvedSimSlot(record, slotBySubId)
            if (!isGrouped && matchedRecords.size > pageSize) break
        }
        return if (isGrouped) {
            buildGroupedResultsFromMatchedRecords(
                matchedRecords = matchedRecords,
                categoriesByMetaId = categoriesByMetaId,
                sortOrder = filters.sortOrder,
                pageSize = pageSize,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorThreadId = cursorThreadId,
            )
        } else {
            buildPagedResults(matchedRecords, categoriesByMetaId, pageSize)
        }
    }

    private fun matchesSearchCursor(
        timestampMillis: Long,
        tieBreakerId: Long,
        cursorTimestampMillis: Long?,
        cursorTieBreakerId: Long,
        sortOrder: SearchSortOrder,
    ): Boolean {
        if (cursorTimestampMillis == null) return true
        return when (sortOrder) {
            SearchSortOrder.NEWEST_FIRST ->
                timestampMillis < cursorTimestampMillis ||
                    (timestampMillis == cursorTimestampMillis && tieBreakerId < cursorTieBreakerId)
            SearchSortOrder.OLDEST_FIRST ->
                timestampMillis > cursorTimestampMillis ||
                    (timestampMillis == cursorTimestampMillis && tieBreakerId > cursorTieBreakerId)
        }
    }

    private fun entityComparator(sortOrder: SearchSortOrder): Comparator<MessageMetaEntity> =
        when (sortOrder) {
            SearchSortOrder.NEWEST_FIRST ->
                compareByDescending<MessageMetaEntity> { it.timestampMillis }
                    .thenByDescending { it.messageMetaId }
            SearchSortOrder.OLDEST_FIRST ->
                compareBy<MessageMetaEntity> { it.timestampMillis }
                    .thenBy { it.messageMetaId }
        }

    private fun recordComparator(sortOrder: SearchSortOrder): Comparator<MessageMetaRecord> =
        when (sortOrder) {
            SearchSortOrder.NEWEST_FIRST ->
                compareByDescending<MessageMetaRecord> { it.timestampMillis }
                    .thenByDescending { it.messageMetaId }
            SearchSortOrder.OLDEST_FIRST ->
                compareBy<MessageMetaRecord> { it.timestampMillis }
                    .thenBy { it.messageMetaId }
        }

    private suspend fun fetchBoundedStarredRows(
        boundedDao: BoundedMessageQueryDao,
        smsIds: List<Long>,
        mmsIds: List<Long>,
        useFullBody: Boolean,
        sortOrder: SearchSortOrder = SearchSortOrder.NEWEST_FIRST,
    ): List<ProviderBackedSearchRow> {
        val rows = ArrayList<ProviderBackedSearchRow>(smsIds.size + mmsIds.size)
        if (smsIds.isNotEmpty()) {
            if (useFullBody) {
                rows += boundedDao.getProviderBackedWithBodyByProtocolAndProviderIds(MessageProtocol.SMS, smsIds)
            } else {
                boundedDao
                    .getProviderBackedByProtocolAndProviderIds(MessageProtocol.SMS, smsIds)
                    .mapTo(rows) { ProviderBackedSearchRow(meta = it, searchableBody = null) }
            }
        }
        if (mmsIds.isNotEmpty()) {
            if (useFullBody) {
                rows += boundedDao.getProviderBackedWithBodyByProtocolAndProviderIds(MessageProtocol.MMS, mmsIds)
            } else {
                boundedDao
                    .getProviderBackedByProtocolAndProviderIds(MessageProtocol.MMS, mmsIds)
                    .mapTo(rows) { ProviderBackedSearchRow(meta = it, searchableBody = null) }
            }
        }
        val rowComparator =
            when (sortOrder) {
                SearchSortOrder.NEWEST_FIRST ->
                    compareByDescending<ProviderBackedSearchRow> { it.meta.timestampMillis }
                        .thenByDescending { it.meta.messageMetaId }
                SearchSortOrder.OLDEST_FIRST ->
                    compareBy<ProviderBackedSearchRow> { it.meta.timestampMillis }
                        .thenBy { it.meta.messageMetaId }
            }
        rows.sortWith(rowComparator)
        return rows
    }

    private fun collectMatchingRows(
        rawPage: List<ProviderBackedSearchRow>,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        savedStatusByAddress: Map<String, Boolean>,
        draftThreadIndex: DraftThreadIndex,
        pageSize: Int,
        collected: MutableList<MessageMetaRecord>,
    ): Int {
        var lastProcessedIndex = -1
        for (index in rawPage.indices) {
            lastProcessedIndex = index
            val row = rawPage[index]
            val entity = row.meta
            if (entity.storageState != MessageStorageState.PROVIDER_BACKED) continue
            val record = entity.toDomainModel()
            val candidateBody = row.searchableBody ?: record.previewSummary
            val matched =
                matchesPostFilters(
                    record = record,
                    candidateBody = candidateBody,
                    filters = filters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    savedStatusByAddress = savedStatusByAddress,
                    draftThreadIndex = draftThreadIndex,
                )
            if (!matched) continue
            collected += enrichResolvedSimSlot(record, slotBySubId)
            if (collected.size >= pageSize) break
        }
        return lastProcessedIndex
    }

    private fun resolveSavedContactStatusIfNeeded(
        addresses: Collection<String>,
        senderTypeFilter: SearchSenderTypeFilter,
    ): Map<String, Boolean> {
        if (senderTypeFilter == SearchSenderTypeFilter.ANY || addresses.isEmpty()) {
            return emptyMap()
        }
        if (!contactsResolver.hasReadContactsPermission()) {
            return emptyMap()
        }
        return runCatching { contactsResolver.resolveSavedContactStatus(addresses) }
            .onFailure { error ->
                if (error is CancellationException) throw error
            }.getOrDefault(emptyMap())
    }

    private fun escapeSqlLikeLiteral(value: String): String =
        buildString(value.length) {
            for (ch in value) {
                if (ch == '\\' || ch == '%' || ch == '_') {
                    append('\\')
                }
                append(ch)
            }
        }

    private fun buildFtsMatchExpression(rawQuery: String): String? {
        val tokens =
            rawQuery
                .trim()
                .split(FTS_WHITESPACE_REGEX)
                .map { it.replace(FTS_DISALLOWED_TOKEN_CHARS_REGEX, "") }
                .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" ") { "$it*" }
    }

    private fun enrichResolvedSimSlot(
        record: MessageMetaRecord,
        slotBySubId: Map<Int, Int>,
    ): MessageMetaRecord {
        val resolvedSlot = resolveSimSlot(record, slotBySubId)
        return if (record.simSlot == null && resolvedSlot != null) {
            record.copy(simSlot = resolvedSlot)
        } else {
            record
        }
    }

    fun observeRecentQueries(limit: Int = MAX_RECENT_QUERIES): Flow<List<String>> {
        val boundedLimit = limit.coerceIn(1, MAX_RECENT_QUERIES)
        val recentDao =
            recentSearchQueryDao
                ?: return inMemoryRecentQueries.map { items -> items.take(boundedLimit) }
        return recentDao.observeRecentQueries(boundedLimit).map { entities ->
            entities.map { it.queryText }
        }
    }

    suspend fun recordRecentQuery(
        rawQuery: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val trimmed = rawQuery.trim()
        if (trimmed.length < 2) return
        val normalized = trimmed.lowercase(Locale.ROOT)
        val recentDao = recentSearchQueryDao
        if (recentDao == null) {
            inMemoryRecentQueries.update { current ->
                val deduplicated = current.filterNot { it.trim().lowercase(Locale.ROOT) == normalized }
                (listOf(trimmed) + deduplicated).take(MAX_RECENT_QUERIES)
            }
            return
        }
        recentDao.upsertQuery(
            RecentSearchQueryEntity(
                normalizedQuery = normalized,
                queryText = trimmed,
                lastUsedEpochMillis = nowMillis,
            ),
        )
    }

    suspend fun deleteRecentQuery(rawQuery: String) {
        val normalized = rawQuery.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        val recentDao = recentSearchQueryDao
        if (recentDao == null) {
            inMemoryRecentQueries.update { current ->
                current.filterNot { it.trim().lowercase(Locale.ROOT) == normalized }
            }
            return
        }
        recentDao.deleteByNormalizedQuery(normalized)
    }

    suspend fun clearRecentQueries() {
        val recentDao = recentSearchQueryDao
        if (recentDao == null) {
            inMemoryRecentQueries.value = emptyList()
            return
        }
        recentDao.clearAll()
    }

    suspend fun restoreRecentQueries(
        queries: List<String>,
        baseNowMillis: Long = System.currentTimeMillis(),
    ) {
        val cleaned =
            buildList {
                val seen = HashSet<String>()
                for (raw in queries) {
                    val trimmed = raw.trim()
                    if (trimmed.length >= 2 && seen.add(trimmed.lowercase(Locale.ROOT))) {
                        add(trimmed)
                    }
                }
            }.take(MAX_RECENT_QUERIES)
        if (cleaned.isEmpty()) return

        val recentDao = recentSearchQueryDao
        if (recentDao == null) {
            inMemoryRecentQueries.update { current ->
                val seen = HashSet<String>()
                buildList {
                    for (item in current) {
                        val trimmed = item.trim()
                        if (trimmed.length >= 2 && seen.add(trimmed.lowercase(Locale.ROOT))) {
                            add(trimmed)
                        }
                    }
                    for (item in cleaned) {
                        if (seen.add(item.lowercase(Locale.ROOT))) {
                            add(item)
                        }
                    }
                }.take(MAX_RECENT_QUERIES)
            }
            return
        }

        cleaned.forEachIndexed { index, queryText ->
            recentDao.upsertQuery(
                RecentSearchQueryEntity(
                    normalizedQuery = queryText.lowercase(Locale.ROOT),
                    queryText = queryText,
                    lastUsedEpochMillis = (baseNowMillis - index.toLong()).coerceAtLeast(0L),
                ),
            )
        }
    }

    private suspend fun loadCategoriesByMetaId(records: List<MessageMetaRecord>): Map<Long, SmsCategory> {
        if (classificationAuditDao == null && singleMessageOverrideDao == null) return emptyMap()
        val canonicalIdByMetaId = LinkedHashMap<Long, String>(records.size)
        for (record in records) {
            val canonicalId = record.canonicalMessageId() ?: continue
            canonicalIdByMetaId[record.messageMetaId] = canonicalId
        }
        if (canonicalIdByMetaId.isEmpty()) return emptyMap()

        val categoryByCanonicalId = loadCategoryMapByCanonicalIds(canonicalIdByMetaId.values.distinct())
        val resolved = HashMap<Long, SmsCategory>(canonicalIdByMetaId.size)
        for ((metaId, canonicalId) in canonicalIdByMetaId) {
            val category = categoryByCanonicalId[canonicalId] ?: continue
            resolved[metaId] = category
        }
        return resolved
    }

    private suspend fun loadCategoryMapByCanonicalIds(distinctIds: List<String>): Map<String, SmsCategory> {
        val categoryByCanonicalId = HashMap<String, SmsCategory>(distinctIds.size)
        for (chunk in distinctIds.chunked(AUDIT_QUERY_CHUNK_SIZE)) {
            classificationAuditDao?.getByMessageIds(chunk)?.forEach { audit ->
                parseSmsCategoryOrNull(audit.category)?.let { categoryByCanonicalId[audit.messageId] = it }
            }
            singleMessageOverrideDao?.getByMessageIds(chunk)?.forEach { override ->
                parseSmsCategoryOrNull(override.targetCategory)?.let { categoryByCanonicalId[override.messageId] = it }
            }
        }
        return categoryByCanonicalId
    }

    private fun parseSmsCategoryOrNull(raw: String): SmsCategory? = runCatching { SmsCategory.valueOf(raw) }.getOrNull()

    private suspend fun loadCustomFoldersByMetaIdIfNeeded(
        records: List<MessageMetaRecord>,
        customFolderName: String?,
    ): Map<Long, String> {
        if (customFolderName.isNullOrBlank() || classificationAuditDao == null) return emptyMap()
        val canonicalIdByMetaId = LinkedHashMap<Long, String>(records.size)
        for (record in records) {
            val canonicalId = record.canonicalMessageId() ?: continue
            canonicalIdByMetaId[record.messageMetaId] = canonicalId
        }
        if (canonicalIdByMetaId.isEmpty()) return emptyMap()
        val folderByCanonicalId = HashMap<String, String>(canonicalIdByMetaId.size)
        for (chunk in canonicalIdByMetaId.values.distinct().chunked(AUDIT_QUERY_CHUNK_SIZE)) {
            classificationAuditDao.getByMessageIds(chunk).forEach { audit ->
                val folder = audit.customFolderName?.trim()?.takeIf { it.isNotEmpty() }
                if (folder != null) {
                    folderByCanonicalId[audit.messageId] = folder
                }
            }
        }
        val resolved = HashMap<Long, String>(canonicalIdByMetaId.size)
        for ((metaId, canonicalId) in canonicalIdByMetaId) {
            val folder = folderByCanonicalId[canonicalId] ?: continue
            resolved[metaId] = folder
        }
        return resolved
    }

    private fun matchesAllFilters(
        record: MessageMetaRecord,
        candidateBody: String,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        categoriesByMetaId: Map<Long, SmsCategory>,
        customFoldersByMetaId: Map<Long, String> = emptyMap(),
        slotBySubId: Map<Int, Int>,
        starredMessageIds: Set<String> = emptySet(),
        savedStatusByAddress: Map<String, Boolean> = emptyMap(),
        draftThreadIndex: DraftThreadIndex = DraftThreadIndex.Empty,
    ): Boolean {
        val normalizedFilters = filters.normalizedDestination()
        if (record.storageState != MessageStorageState.PROVIDER_BACKED) return false
        if (normalizedFilters.attachmentsOnly && !hasAttachment(record)) return false
        if (normalizedFilters.category != null && !matchesCategory(record, normalizedFilters.category, categoriesByMetaId)) {
            return false
        }
        val targetCustomFolder = normalizedFilters.normalizedCustomFolderName
        if (targetCustomFolder != null && !matchesCustomFolder(record, targetCustomFolder, customFoldersByMetaId)) {
            return false
        }
        if (normalizedFilters.starredOnly) {
            val canonicalId = record.canonicalMessageId()
            if (canonicalId == null || canonicalId !in starredMessageIds) return false
        }
        return matchesPostFilters(
            record = record,
            candidateBody = candidateBody,
            filters = normalizedFilters,
            minTimestampMillis = minTimestampMillis,
            maxTimestampMillis = maxTimestampMillis,
            slotBySubId = slotBySubId,
            savedStatusByAddress = savedStatusByAddress,
            draftThreadIndex = draftThreadIndex,
        )
    }

    @Suppress("CyclomaticComplexMethod")
    private fun matchesPostFilters(
        record: MessageMetaRecord,
        candidateBody: String,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        savedStatusByAddress: Map<String, Boolean> = emptyMap(),
        draftThreadIndex: DraftThreadIndex = DraftThreadIndex.Empty,
    ): Boolean {
        if (minTimestampMillis != null && record.timestampMillis < minTimestampMillis) return false
        if (maxTimestampMillis != null && record.timestampMillis > maxTimestampMillis) return false
        if (filters.directionFilter != SearchDirectionFilter.ANY && !matchesDirection(record, filters.directionFilter)) {
            return false
        }
        if (filters.amountOnly && !containsAmount(candidateBody)) return false
        if (filters.unreadOnly && record.isRead) return false
        if (filters.draftsOnly && !draftThreadIndex.matches(record)) return false
        if (filters.linksOnly && !containsLink(candidateBody)) return false
        if (filters.mediaFilter != SearchMediaFilter.ANY && !matchesMediaFilter(record, candidateBody, filters.mediaFilter)) {
            return false
        }
        if (filters.senderTypeFilter != SearchSenderTypeFilter.ANY &&
            !matchesSenderType(record, filters.senderTypeFilter, savedStatusByAddress)
        ) {
            return false
        }
        if (filters.contactFilter.isNotBlank() && !matchesContact(record, filters.contactFilter)) {
            return false
        }
        if (filters.simFilter != SearchSimFilter.ANY && !matchesSim(record, filters.simFilter, slotBySubId)) {
            return false
        }
        return true
    }

    private fun hasAttachment(record: MessageMetaRecord): Boolean = record.attachmentCount > 0 || record.mmsPhotoCount > 0

    private fun matchesMediaFilter(
        record: MessageMetaRecord,
        candidateBody: String,
        mediaFilter: SearchMediaFilter,
    ): Boolean =
        when (mediaFilter) {
            SearchMediaFilter.ANY -> true
            SearchMediaFilter.IMAGES -> record.mmsPhotoCount > 0
            SearchMediaFilter.VIDEOS -> isVideoMessage(record, candidateBody)
            SearchMediaFilter.ATTACHMENTS -> hasAttachment(record)
        }

    private fun isVideoMessage(
        record: MessageMetaRecord,
        candidateBody: String,
    ): Boolean {
        if (!hasAttachment(record)) return false
        return hasVideoMarker(record.previewSummary) || hasVideoMarker(candidateBody)
    }

    private fun hasVideoMarker(text: String): Boolean {
        if (text.isBlank()) return false
        return text.contains(MMS_VIDEO_MARKER, ignoreCase = true) ||
            text.contains(VIDEO_MIME_PREFIX, ignoreCase = true) ||
            VIDEO_FILE_EXTENSION_REGEX.containsMatchIn(text)
    }

    private fun matchesSenderType(
        record: MessageMetaRecord,
        senderTypeFilter: SearchSenderTypeFilter,
        savedStatusByAddress: Map<String, Boolean>,
    ): Boolean {
        val isSaved = savedStatusByAddress[record.address] == true
        return when (senderTypeFilter) {
            SearchSenderTypeFilter.ANY -> true
            SearchSenderTypeFilter.KNOWN -> isSaved
            SearchSenderTypeFilter.UNKNOWN -> !isSaved
        }
    }

    private fun containsAmount(preview: String): Boolean = AMOUNT_REGEX.containsMatchIn(preview)

    private fun containsLink(preview: String): Boolean = LINK_REGEX.containsMatchIn(preview)

    private fun matchesContact(
        record: MessageMetaRecord,
        contactFilter: String,
    ): Boolean {
        val needle = contactFilter.trim()
        if (needle.isEmpty()) return true
        return record.displayTitle.contains(needle, ignoreCase = true) ||
            record.address.contains(needle, ignoreCase = true)
    }

    private fun matchesCategory(
        record: MessageMetaRecord,
        category: SmsCategory,
        categoriesByMetaId: Map<Long, SmsCategory>,
    ): Boolean {
        val persistedCategory = categoriesByMetaId[record.messageMetaId] ?: return false
        return persistedCategory == category
    }

    private fun matchesDirection(
        record: MessageMetaRecord,
        directionFilter: SearchDirectionFilter,
    ): Boolean =
        when (directionFilter) {
            SearchDirectionFilter.ANY -> true
            SearchDirectionFilter.SENT -> record.isOutbound == true
            SearchDirectionFilter.RECEIVED -> record.isOutbound == false
        }

    private fun matchesCustomFolder(
        record: MessageMetaRecord,
        targetFolderName: String,
        customFoldersByMetaId: Map<Long, String>,
    ): Boolean {
        val assignedFolder = customFoldersByMetaId[record.messageMetaId] ?: return false
        return assignedFolder.equals(targetFolderName, ignoreCase = true)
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

    private suspend fun loadActiveDraftThreadIndex(): DraftThreadIndex {
        val threadIds = HashSet<Long>()
        val addressOnlyTargets = HashSet<String>()
        val allAddresses = HashSet<String>()
        collectProviderDraftTargets(
            draftsByThreadKey = backgroundInboxSorter?.draftsByThreadKey?.value.orEmpty(),
            threadIds = threadIds,
            addressOnlyTargets = addressOnlyTargets,
            allAddresses = allAddresses,
        )
        val fallbackRows =
            appMetadataDao
                ?.let { dao ->
                    runCatching { dao.getByKeyPrefix(REPLY_DRAFT_KEY_PREFIX) }
                        .onFailure { error -> if (error is CancellationException) throw error }
                        .getOrDefault(emptyList())
                }.orEmpty()
        collectMetadataDraftTargets(
            rows = fallbackRows,
            threadIds = threadIds,
            addressOnlyTargets = addressOnlyTargets,
            allAddresses = allAddresses,
        )
        return DraftThreadIndex(
            threadIds = threadIds,
            addressOnlyTargets = addressOnlyTargets,
            allAddresses = allAddresses,
        )
    }

    private fun buildDraftThreadIndexFromMetadata(rows: List<AppMetadataEntity>): DraftThreadIndex {
        val threadIds = HashSet<Long>()
        val addressOnlyTargets = HashSet<String>()
        val allAddresses = HashSet<String>()
        collectMetadataDraftTargets(
            rows = rows,
            threadIds = threadIds,
            addressOnlyTargets = addressOnlyTargets,
            allAddresses = allAddresses,
        )
        return DraftThreadIndex(
            threadIds = threadIds,
            addressOnlyTargets = addressOnlyTargets,
            allAddresses = allAddresses,
        )
    }

    private fun collectMetadataDraftTargets(
        rows: List<AppMetadataEntity>,
        threadIds: MutableSet<Long>,
        addressOnlyTargets: MutableSet<String>,
        allAddresses: MutableSet<String>,
    ) {
        for (row in rows) {
            if (row.metadataValue.isBlank()) continue
            val key = row.metadataKey
            when {
                key.startsWith(REPLY_DRAFT_THREAD_PREFIX) -> {
                    key
                        .removePrefix(REPLY_DRAFT_THREAD_PREFIX)
                        .toLongOrNull()
                        ?.takeIf { it > 0L }
                        ?.let { threadIds += it }
                }
                key.startsWith(REPLY_DRAFT_ADDR_PREFIX) -> {
                    val normalized = key.removePrefix(REPLY_DRAFT_ADDR_PREFIX).trim().lowercase(Locale.ROOT)
                    if (normalized.isNotEmpty()) {
                        addressOnlyTargets += normalized
                        allAddresses += normalized
                    }
                }
            }
        }
    }

    private fun collectProviderDraftTargets(
        draftsByThreadKey: Map<String, ThreadDraftSummary>,
        threadIds: MutableSet<Long>,
        addressOnlyTargets: MutableSet<String>,
        allAddresses: MutableSet<String>,
    ) {
        for (draft in draftsByThreadKey.values) {
            if (draft.draftBody.isBlank()) continue
            val resolvedThreadId =
                draft.threadId?.takeIf { it > 0L }
                    ?: draft.threadKey
                        .removePrefix(THREAD_KEY_PREFIX)
                        .toLongOrNull()
                        ?.takeIf { it > 0L }
            val normalizedAddress = draft.senderAddress.trim().lowercase(Locale.ROOT)
            if (resolvedThreadId != null) {
                threadIds += resolvedThreadId
                if (normalizedAddress.isNotEmpty()) allAddresses += normalizedAddress
            } else if (normalizedAddress.isNotEmpty()) {
                addressOnlyTargets += normalizedAddress
                allAddresses += normalizedAddress
            }
        }
    }

    private data class DraftThreadIndex(
        val threadIds: Set<Long> = emptySet(),
        val addressOnlyTargets: Set<String> = emptySet(),
        val allAddresses: Set<String> = emptySet(),
    ) {
        fun isEmpty(): Boolean = threadIds.isEmpty() && addressOnlyTargets.isEmpty() && allAddresses.isEmpty()

        fun matches(record: MessageMetaRecord): Boolean {
            if (record.threadId > 0L && record.threadId in threadIds) return true
            val normalizedAddress = record.address.trim().lowercase(Locale.ROOT)
            if (normalizedAddress.isEmpty()) return false
            return if (record.threadId > 0L) {
                normalizedAddress in addressOnlyTargets
            } else {
                normalizedAddress in allAddresses
            }
        }

        companion object {
            val Empty = DraftThreadIndex()
        }
    }

    companion object {
        const val DEFAULT_SEARCH_PAGE_LIMIT = 200
        const val DEFAULT_THREAD_DRILLDOWN_PAGE_LIMIT = 50
        const val MAX_SCANNED_PAGES_PER_SEARCH = 10
        private const val MAX_THREAD_RECONCILIATION_PAGES = 20
        private const val BATCH_RECONCILIATION_ROW_BUDGET = BoundedMessageQueryDao.DEFAULT_THREAD_BATCH_LIMIT

        internal fun defaultCursorId(sortOrder: SearchSortOrder): Long =
            when (sortOrder) {
                SearchSortOrder.NEWEST_FIRST -> Long.MAX_VALUE
                SearchSortOrder.OLDEST_FIRST -> Long.MIN_VALUE
            }

        internal val SEARCH_INVALIDATION_TABLES =
            arrayOf(
                "message_meta",
                "message_search_fts",
                "starred_messages",
                "single_message_overrides",
                "classification_audit_records",
            )
        private const val APP_METADATA_TABLE = "app_metadata"
        private const val REPLY_DRAFT_KEY_PREFIX = "reply_draft:"
        private const val REPLY_DRAFT_THREAD_PREFIX = "reply_draft:thread:"
        private const val REPLY_DRAFT_ADDR_PREFIX = "reply_draft:addr:"
        private const val THREAD_KEY_PREFIX = "thread:"
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        private const val AUDIT_QUERY_CHUNK_SIZE = 500
        private const val ASCII_MAX_CODE = 128
        private const val MAX_RECENT_QUERIES = 10
        private const val MMS_VIDEO_MARKER = "mms video"
        private const val VIDEO_MIME_PREFIX = "video/"
        private const val SMS_CANONICAL_PREFIX = "sms:"
        private const val MMS_CANONICAL_PREFIX = "mms:"
        private val FTS_WHITESPACE_REGEX = Regex("\\s+")
        private val FTS_DISALLOWED_TOKEN_CHARS_REGEX = Regex("[^\\p{L}\\p{N}_+-]")
        private val VIDEO_FILE_EXTENSION_REGEX = Regex("""(?i)\b\S+\.(?:mp4|mov|mkv|webm|3gp|m4v)\b""")
        private val AMOUNT_REGEX =
            Regex(
                pattern = """(?i)(?:₹|rs\.?|inr|\$|€|£)\s*\d[\d,]*(?:\.\d{1,2})?|\b\d[\d,]*(?:\.\d{1,2})?\s*(?:inr|rs\.?|rupees)\b""",
            )
        private val LINK_REGEX =
            Regex(
                pattern =
                    """(?i)\b(?:https?://|www\.)\S+|\b[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.(?:com|in|co\.in|org|net|gov\.in|io|app|me|ly)(?:/\S*)?\b""",
            )
    }
}
