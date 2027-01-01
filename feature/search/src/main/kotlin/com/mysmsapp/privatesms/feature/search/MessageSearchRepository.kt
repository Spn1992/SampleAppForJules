package com.mysmsapp.privatesms.feature.search

import androidx.room.InvalidationTracker
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.GroupedCandidateScanCursor
import com.mysmsapp.privatesms.core.database.GroupedFilterQuerySpec
import com.mysmsapp.privatesms.core.database.GroupedFilterSearchSqlBuilder
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedConversationSearchRow
import com.mysmsapp.privatesms.core.database.ProviderBackedRecentSenderProjection
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.database.RecentSearchQueryDao
import com.mysmsapp.privatesms.core.database.RecentSearchQueryEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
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

enum class SearchArchiveFilter(
    val label: String,
) {
    ALL("All"),
    ACTIVE_ONLY("Active only"),
    ARCHIVED_ONLY("Archived only"),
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
    val failedOnly: Boolean = false,
    val linksOnly: Boolean = false,
    val mediaFilter: SearchMediaFilter = SearchMediaFilter.ANY,
    val contactFilter: String = "",
    val starredOnly: Boolean = false,
    val senderTypeFilter: SearchSenderTypeFilter = SearchSenderTypeFilter.ANY,
    val directionFilter: SearchDirectionFilter = SearchDirectionFilter.ANY,
    val archiveFilter: SearchArchiveFilter = SearchArchiveFilter.ALL,
    val customFolderName: String? = null,
    val customStartMillis: Long? = null,
    val customEndMillis: Long? = null,
    val minAmount: Double? = null,
    val maxAmount: Double? = null,
    val currencyCode: String? = null,
    val sortOrder: SearchSortOrder = SearchSortOrder.NEWEST_FIRST,
    val resultGrouping: SearchResultGrouping = SearchResultGrouping.MESSAGES,
) {
    val hasCustomDateRange: Boolean
        get() = customStartMillis != null || customEndMillis != null

    val hasAmountRange: Boolean
        get() {
            val (normalizedMin, normalizedMax) = normalizeAmountBounds(minAmount, maxAmount)
            return normalizedMin != null || normalizedMax != null
        }

    val normalizedCurrencyCode: String?
        get() = normalizeAmountCurrencyCode(currencyCode)

    val hasAmountFilter: Boolean
        get() = amountOnly || hasAmountRange || normalizedCurrencyCode != null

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
            if (archiveFilter != SearchArchiveFilter.ALL) count++
            if (contactFilter.isNotBlank()) count++
            if (starredOnly) count++
            if (unreadOnly) count++
            if (draftsOnly) count++
            if (failedOnly) count++
            if (linksOnly) count++
            if (hasAmountFilter) count++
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

internal fun normalizeAmountBounds(
    minAmount: Double?,
    maxAmount: Double?,
): Pair<Double?, Double?> {
    val cleanMin = minAmount?.takeIf { it.isFinite() && it >= 0.0 }?.let { if (it == 0.0) 0.0 else it }
    val cleanMax = maxAmount?.takeIf { it.isFinite() && it >= 0.0 }?.let { if (it == 0.0) 0.0 else it }
    return if (cleanMin != null && cleanMax != null && cleanMin > cleanMax) {
        cleanMax to cleanMin
    } else {
        cleanMin to cleanMax
    }
}

internal val SUPPORTED_AMOUNT_CURRENCY_CODES: List<String> = listOf("INR", "USD", "EUR", "GBP")

internal fun normalizeAmountCurrencyCode(raw: String?): String? {
    val normalized = raw?.trim()?.uppercase(Locale.ROOT) ?: return null
    return normalized.takeIf { it in SUPPORTED_AMOUNT_CURRENCY_CODES }
}

internal data class CurrencyAmountMatch(
    val value: Double,
    val currencyCode: String,
)

internal data class ResolvedAmountFilter(
    val minAmount: Double?,
    val maxAmount: Double?,
    val requiredCurrencyCode: String?,
)

internal fun resolveAmountFilter(filters: SearchFilterCriteria): ResolvedAmountFilter? {
    val (minAmount, maxAmount) = normalizeAmountBounds(filters.minAmount, filters.maxAmount)
    val requiredCurrencyCode = filters.normalizedCurrencyCode
    val isActive = filters.amountOnly || minAmount != null || maxAmount != null || requiredCurrencyCode != null
    if (!isActive) return null
    return ResolvedAmountFilter(
        minAmount = minAmount,
        maxAmount = maxAmount,
        requiredCurrencyCode = requiredCurrencyCode,
    )
}

internal fun extractCurrencyAmountEntries(
    text: String,
    locale: Locale = Locale.getDefault(),
): List<CurrencyAmountMatch> = SearchAmountParser.extractCurrencyAmountEntries(text, locale)

internal fun extractCurrencyAmounts(
    text: String,
    locale: Locale = Locale.getDefault(),
): List<Double> = extractCurrencyAmountEntries(text, locale).map { it.value }

data class SearchContactSuggestion(
    val threadId: Long,
    val address: String,
    val normalizedAddress: String,
    val displayName: String,
    val filterQueryValue: String = displayName.trim().ifEmpty { address.trim() },
    val photoThumbnailUri: String? = null,
    val latestTimestampMillis: Long = 0L,
) {
    val avatarInitials: String
        get() = ContactSummary.computeContactInitials(displayName.ifBlank { address })

    val subtitle: String?
        get() {
            val cleanAddress = address.trim()
            val cleanName = displayName.trim()
            return cleanAddress.takeIf { it.isNotEmpty() && !it.equals(cleanName, ignoreCase = true) }
        }
}

enum class ContactSuggestionScopeHint {
    CONTACTS_PERMISSION_DENIED,
    FALLBACK_SCAN_CAP_REACHED,
}

data class ContactSuggestionMatchResult(
    val suggestions: List<SearchContactSuggestion> = emptyList(),
    val scopeHint: ContactSuggestionScopeHint? = null,
) {
    companion object {
        val Empty = ContactSuggestionMatchResult()
    }
}

data class ConversationSearchGroup(
    val threadId: Long,
    val representative: MessageMetaRecord,
    val matchCount: Int,
    val representativeCategory: SmsCategory? = null,
    val isArchived: Boolean = false,
)

data class SearchQueryResults(
    val records: List<MessageMetaRecord>,
    val categoriesByMetaId: Map<Long, SmsCategory> = emptyMap(),
    val archivedMetaIds: Set<Long> = emptySet(),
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
    private val threadTriageStateDao: ThreadTriageStateDao? = null,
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
        threadTriageStateDao: ThreadTriageStateDao,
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
        threadTriageStateDao = threadTriageStateDao,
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
        threadTriageStateDao = database.threadTriageStateDao(),
        database = database,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        boundedQueryDao: BoundedMessageQueryDao?,
        threadTriageStateDao: ThreadTriageStateDao?,
        database: PrivateSmsDatabase? = null,
    ) : this(
        dao = dao,
        boundedQueryDao = boundedQueryDao,
        recentSearchQueryDao = database?.recentSearchQueryDao(),
        classificationAuditDao = database?.classificationAuditDao(),
        activeSimProvider = EmptyActiveSimProvider,
        starredMessageDao = database?.starredMessageDao(),
        contactsResolver = EmptyContactsResolver,
        singleMessageOverrideDao = database?.singleMessageOverrideDao(),
        appMetadataDao = database?.appMetadataDao(),
        backgroundInboxSorter = null,
        threadTriageStateDao = threadTriageStateDao,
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
        threadTriageStateDao = database.threadTriageStateDao(),
        database = database,
        internalMarker = 0,
    )

    private val inMemoryRecentQueries = MutableStateFlow<List<String>>(emptyList())
    private val vaultMembershipResolver: VaultMembershipResolver = VaultMembershipResolver(dao, appMetadataDao)
    private val contactPoolInvalidationGeneration = AtomicLong(0L)
    private val cachedRecentContactPool = AtomicReference<CachedRecentContactPool?>(null)
    private val contactPoolObserverRegistered = AtomicBoolean(false)
    private val contactPoolObserverLock = Any()
    private val contactPoolLoadMutex = Mutex()
    private val contactPoolInvalidationObserver =
        object : InvalidationTracker.Observer(CONTACT_POOL_INVALIDATION_TABLES) {
            override fun onInvalidated(tables: Set<String>) {
                invalidateContactSuggestionCache()
            }
        }

    /**
     * Emits a conflated signal whenever any Room table backing offline search results is
     * invalidated. When [includeDrafts] is `true`, also observes active `reply_draft:` metadata
     * membership changes via [AppMetadataDao.observeByKeyPrefixIndexed] (or falls back to observing
     * `app_metadata` through Room's invalidation tracker if [appMetadataDao] is unavailable). Falls
     * back to [emptyFlow] when constructed without a Room database (e.g. isolated DAO-only unit
     * tests).
     */
    fun observeSearchInvalidations(
        includeDrafts: Boolean = false,
        includeFailed: Boolean = false,
    ): Flow<Unit> {
        if (customInvalidationFlow != null) {
            return customInvalidationFlow.conflate()
        }
        val db = database
        val metadataDao = appMetadataDao
        val baseFlow: Flow<Unit>? =
            if (db != null) {
                val tables =
                    buildList {
                        addAll(SEARCH_INVALIDATION_TABLES)
                        if (includeDrafts && metadataDao == null) {
                            add(APP_METADATA_TABLE)
                        }
                        if (includeFailed) {
                            add(INBOX_THREAD_SUMMARIES_TABLE)
                        }
                    }.toTypedArray()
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
        val vaultPreRegisteredFlow: Flow<Unit>? =
            if (metadataDao != null) {
                observePreRegisteredVaultInvalidations(metadataDao)
            } else {
                null
            }
        val triageFlow: Flow<Unit>? =
            if (db == null && threadTriageStateDao != null) {
                observeArchivedTriageInvalidations(threadTriageStateDao)
            } else {
                null
            }
        val flows = listOfNotNull(baseFlow, draftFlow, vaultPreRegisteredFlow, triageFlow)
        return when (flows.size) {
            0 -> emptyFlow()
            1 -> flows.first().conflate()
            else -> merge(*flows.toTypedArray()).conflate()
        }
    }

    private fun observeArchivedTriageInvalidations(triageDao: ThreadTriageStateDao): Flow<Unit> =
        triageDao
            .observeArchivedThreadKeys()
            .map { keys -> keys.toSet() }
            .distinctUntilChanged()
            .drop(1)
            .map { }

    private fun observeDraftInvalidations(metadataDao: AppMetadataDao): Flow<Unit> =
        metadataDao
            .observeByKeyPrefixIndexed(REPLY_DRAFT_KEY_PREFIX)
            .map { rows -> buildDraftThreadIndexFromMetadata(rows) }
            .distinctUntilChanged()
            .drop(1)
            .map { }

    private fun observePreRegisteredVaultInvalidations(metadataDao: AppMetadataDao): Flow<Unit> =
        metadataDao
            .observeByKey(VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS)
            .map { it?.metadataValue }
            .distinctUntilChanged()
            .drop(1)
            .map { }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loadVaultSnapshotOrNull(): VaultMembershipSnapshot? =
        try {
            vaultMembershipResolver.loadSnapshot()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

    private fun isExcludedByVault(
        entity: MessageMetaEntity,
        vaultSnapshot: VaultMembershipSnapshot,
    ): Boolean {
        if (vaultSnapshot.isEmpty) return false
        if (entity.normalizedAddress.isNotEmpty() && entity.normalizedAddress in vaultSnapshot.vaultedNormalizedAddresses) {
            return true
        }
        return vaultSnapshot.isVaulted(threadId = entity.threadId, address = entity.address)
    }

    /**
     * Loads recent distinct `PROVIDER_BACKED` senders ordered by latest message timestamp,
     * filtered fail-closed through [VaultMembershipResolver.loadSnapshot] and batch-enriched
     * via [ContactsResolver.lookupBatchByPhoneNumbers].
     *
     * Any Vault snapshot read or JSON decode failure returns an empty list so vaulted or
     * pre-registered contacts can never leak into search suggestions.
     */
    suspend fun loadSuggestedContacts(limit: Int = DEFAULT_SUGGESTED_CONTACTS_LIMIT): List<SearchContactSuggestion> {
        val boundedLimit = limit.coerceIn(1, MAX_SUGGESTED_CONTACTS_LIMIT)
        return loadRecentContactSuggestionPool().take(boundedLimit)
    }

    /**
     * Loads distinct `PROVIDER_BACKED` contact suggestions matching [rawQuery] by enriched display
     * name, local `displayTitle`, raw address, or normalized phone digits. Enforces the same
     * fail-closed Private Vault and Trash exclusion as [loadSuggestedContacts].
     */
    suspend fun loadMatchingContactSuggestions(
        rawQuery: String,
        limit: Int = DEFAULT_MATCHING_CONTACTS_LIMIT,
    ): List<SearchContactSuggestion> = loadMatchingContactSuggestionsWithScope(rawQuery = rawQuery, limit = limit).suggestions

    /**
     * Two-tier contact suggestion lookup with scope metadata for UI hints.
     *
     * Tier 1 filters the cached recent-sender pool (`loadRecentContactSuggestionPool`).
     * When tier 1 returns fewer than [limit] matches and older senders may exist outside the
     * recent pool, tier 2 runs bounded `ContactsResolver.searchContacts` + indexed
     * `normalized_address` lookup alongside a bounded SQL fallback on `display_title`,
     * `address`, and `normalized_address`, all filtered fail-closed through
     * [VaultMembershipResolver.loadSnapshot].
     */
    suspend fun loadMatchingContactSuggestionsWithScope(
        rawQuery: String,
        limit: Int = DEFAULT_MATCHING_CONTACTS_LIMIT,
    ): ContactSuggestionMatchResult {
        val needle = rawQuery.trim()
        if (needle.isEmpty()) return ContactSuggestionMatchResult.Empty
        val boundedLimit = limit.coerceIn(1, MAX_SUGGESTED_CONTACTS_LIMIT)
        val poolState = loadRecentContactPoolState()
        if (poolState.failedClosed) return ContactSuggestionMatchResult.Empty

        val needleDigits = needle.filter { it.isDigit() }
        val tier1Matches =
            poolState.suggestions.filter { suggestion ->
                matchesContactSuggestionQuery(suggestion, needle, needleDigits)
            }
        if (tier1Matches.size >= boundedLimit || !poolState.poolMayBeIncomplete) {
            val ranked = rankContactSuggestions(tier1Matches, needle, needleDigits, boundedLimit)
            val hint =
                resolveContactSuggestionScopeHint(
                    hasContactsPermission = poolState.hasReadContactsPermission,
                    reachedFallbackScanCap = false,
                )
            return ContactSuggestionMatchResult(suggestions = ranked, scopeHint = hint)
        }

        return runTier2ContactSuggestionFallback(
            needle = needle,
            needleDigits = needleDigits,
            tier1Matches = tier1Matches,
            boundedLimit = boundedLimit,
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runTier2ContactSuggestionFallback(
        needle: String,
        needleDigits: String,
        tier1Matches: List<SearchContactSuggestion>,
        boundedLimit: Int,
    ): ContactSuggestionMatchResult {
        val vaultSnapshot = loadVaultSnapshotOrNull()
        if (vaultSnapshot == null) {
            invalidateContactSuggestionCache()
            return ContactSuggestionMatchResult.Empty
        }
        val hasContactsPermission = readContactsPermissionState()
        val tier2Lookup =
            try {
                queryTier2FallbackSenders(
                    needle = needle,
                    needleDigits = needleDigits,
                    vaultSnapshot = vaultSnapshot,
                    hasContactsPermission = hasContactsPermission,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                invalidateContactSuggestionCache()
                return ContactSuggestionMatchResult.Empty
            }

        val tier1Keys = tier1Matches.mapTo(HashSet(tier1Matches.size)) { canonicalSuggestionKey(it.normalizedAddress, it.address) }
        val newCandidates =
            deduplicateSenderCandidates(
                tier2Lookup.candidates.filter { row ->
                    row.address.isNotBlank() &&
                        !isSenderExcludedByVault(row, vaultSnapshot) &&
                        canonicalSuggestionKey(row.normalizedAddress, row.address) !in tier1Keys
                },
            )
        val enrichedTier2 =
            enrichContactSuggestions(newCandidates)
                .filter { suggestion -> matchesContactSuggestionQuery(suggestion, needle, needleDigits) }
        val merged = deduplicateSuggestions(tier1Matches + enrichedTier2)
        val ranked = rankContactSuggestions(merged, needle, needleDigits, boundedLimit)
        val scopeHint =
            resolveContactSuggestionScopeHint(
                hasContactsPermission = hasContactsPermission,
                reachedFallbackScanCap = tier2Lookup.reachedScanCap,
            )
        return ContactSuggestionMatchResult(suggestions = ranked, scopeHint = scopeHint)
    }

    private suspend fun queryTier2FallbackSenders(
        needle: String,
        needleDigits: String,
        vaultSnapshot: VaultMembershipSnapshot,
        hasContactsPermission: Boolean,
    ): Tier2FallbackLookup {
        val sqlExcluded = resolveSqlExcludedVaultAddresses(vaultSnapshot)
        val bySavedContacts =
            if (hasContactsPermission) {
                queryTier2SendersFromSavedContacts(
                    needle = needle,
                    vaultSnapshot = vaultSnapshot,
                    sqlExcluded = sqlExcluded,
                )
            } else {
                emptyList()
            }
        val sqlFallback =
            queryTier2SendersBySqlFallback(
                needle = needle,
                needleDigits = needleDigits,
                vaultSnapshot = vaultSnapshot,
                sqlExcluded = sqlExcluded,
            )
        val reachedScanCap =
            hasMessagesBeyondScanLimit(
                vaultSnapshot = vaultSnapshot,
                sqlExcluded = sqlExcluded,
                scanLimit = TIER2_SQL_FALLBACK_SCAN_LIMIT,
            )
        return Tier2FallbackLookup(
            candidates = bySavedContacts + sqlFallback,
            reachedScanCap = reachedScanCap,
        )
    }

    private suspend fun queryTier2SendersFromSavedContacts(
        needle: String,
        vaultSnapshot: VaultMembershipSnapshot,
        sqlExcluded: List<String>,
    ): List<ProviderBackedRecentSenderProjection> {
        val contactMatches =
            runCatching {
                contactsResolver.searchContacts(query = needle, limit = TIER2_CONTACTS_SEARCH_LIMIT)
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }.getOrDefault(emptyList())
        val normalizedAddresses =
            contactMatches
                .asSequence()
                .map { SenderAddressNormalizer.DEFAULT.normalize(it.phoneNumber) }
                .filter { it.isNotEmpty() && it !in vaultSnapshot.vaultedNormalizedAddresses }
                .distinct()
                .take(TIER2_NORMALIZED_ADDRESS_LIMIT)
                .toList()
        if (normalizedAddresses.isEmpty()) return emptyList()
        return if (boundedQueryDao != null) {
            boundedQueryDao.getProviderBackedSendersByNormalizedAddresses(
                normalizedAddresses = normalizedAddresses,
                hasExcludedVaultAddresses = sqlExcluded.isNotEmpty(),
                excludedVaultAddresses = sqlExcluded.ifEmpty { BoundedMessageQueryDao.EMPTY_VAULT_ADDRESS_SENTINEL },
                limit = TIER2_SQL_FALLBACK_RESULT_LIMIT,
            )
        } else {
            val addressSet = normalizedAddresses.toHashSet()
            dao
                .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .asSequence()
                .filter { entity ->
                    entity.storageState == MessageStorageState.PROVIDER_BACKED &&
                        entity.address.isNotBlank() &&
                        entity.normalizedAddress in addressSet &&
                        !isExcludedByVault(entity, vaultSnapshot)
                }.map(::toRecentSenderProjection)
                .toList()
        }
    }

    private suspend fun queryTier2SendersBySqlFallback(
        needle: String,
        needleDigits: String,
        vaultSnapshot: VaultMembershipSnapshot,
        sqlExcluded: List<String>,
    ): List<ProviderBackedRecentSenderProjection> {
        val textLikePattern = "%${escapeSqlLikeLiteral(needle)}%"
        val digitLikePattern =
            if (needleDigits.length >= MIN_PHONE_DIGIT_MATCH_LENGTH && needleDigits != needle) {
                "%${escapeSqlLikeLiteral(needleDigits)}%"
            } else {
                null
            }
        return if (boundedQueryDao != null) {
            boundedQueryDao.searchProviderBackedSendersFallback(
                contactLikePattern = textLikePattern,
                digitLikePattern = digitLikePattern,
                hasExcludedVaultAddresses = sqlExcluded.isNotEmpty(),
                excludedVaultAddresses = sqlExcluded.ifEmpty { BoundedMessageQueryDao.EMPTY_VAULT_ADDRESS_SENTINEL },
                scanLimit = TIER2_SQL_FALLBACK_SCAN_LIMIT,
                limit = TIER2_SQL_FALLBACK_RESULT_LIMIT,
            )
        } else {
            dao
                .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .asSequence()
                .filter { entity ->
                    entity.storageState == MessageStorageState.PROVIDER_BACKED &&
                        entity.address.isNotBlank() &&
                        !isExcludedByVault(entity, vaultSnapshot)
                }.sortedWith(compareByDescending<MessageMetaEntity> { it.timestampMillis }.thenByDescending { it.messageMetaId })
                .take(TIER2_SQL_FALLBACK_SCAN_LIMIT)
                .filter { entity -> matchesRawEntityFallback(entity, needle, needleDigits) }
                .map(::toRecentSenderProjection)
                .toList()
        }
    }

    private suspend fun hasMessagesBeyondScanLimit(
        vaultSnapshot: VaultMembershipSnapshot,
        sqlExcluded: List<String>,
        scanLimit: Int,
    ): Boolean =
        if (boundedQueryDao != null) {
            boundedQueryDao.hasProviderBackedMessagesBeyondScanLimit(
                hasExcludedVaultAddresses = sqlExcluded.isNotEmpty(),
                excludedVaultAddresses = sqlExcluded.ifEmpty { BoundedMessageQueryDao.EMPTY_VAULT_ADDRESS_SENTINEL },
                scanLimit = scanLimit,
            )
        } else {
            dao
                .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .asSequence()
                .filter { entity ->
                    entity.storageState == MessageStorageState.PROVIDER_BACKED &&
                        entity.address.isNotBlank() &&
                        !isExcludedByVault(entity, vaultSnapshot)
                }.drop(scanLimit)
                .any()
        }

    private fun matchesRawEntityFallback(
        entity: MessageMetaEntity,
        needle: String,
        needleDigits: String,
    ): Boolean =
        entity.displayTitle.contains(needle, ignoreCase = true) ||
            entity.address.contains(needle, ignoreCase = true) ||
            entity.normalizedAddress.contains(needle, ignoreCase = true) ||
            (needleDigits.length >= MIN_PHONE_DIGIT_MATCH_LENGTH && entity.normalizedAddress.contains(needleDigits))

    private fun toRecentSenderProjection(entity: MessageMetaEntity): ProviderBackedRecentSenderProjection =
        ProviderBackedRecentSenderProjection(
            threadId = entity.threadId,
            address = entity.address,
            normalizedAddress = entity.normalizedAddress,
            displayTitle = entity.displayTitle,
            latestTimestampMillis = entity.timestampMillis,
        )

    private fun resolveContactSuggestionScopeHint(
        hasContactsPermission: Boolean,
        reachedFallbackScanCap: Boolean,
    ): ContactSuggestionScopeHint? =
        when {
            !hasContactsPermission -> ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED
            reachedFallbackScanCap -> ContactSuggestionScopeHint.FALLBACK_SCAN_CAP_REACHED
            else -> null
        }

    private fun rankContactSuggestions(
        suggestions: List<SearchContactSuggestion>,
        needle: String,
        needleDigits: String,
        limit: Int,
    ): List<SearchContactSuggestion> =
        suggestions
            .sortedWith(
                compareBy<SearchContactSuggestion> { contactSuggestionMatchRank(it, needle, needleDigits) }
                    .thenByDescending { it.latestTimestampMillis },
            ).take(limit)

    private fun deduplicateSuggestions(suggestions: List<SearchContactSuggestion>): List<SearchContactSuggestion> {
        if (suggestions.size <= 1) return suggestions
        val bestByKey = LinkedHashMap<String, SearchContactSuggestion>(suggestions.size)
        for (suggestion in suggestions) {
            val key = canonicalSuggestionKey(suggestion.normalizedAddress, suggestion.address)
            val existing = bestByKey[key]
            if (existing == null || suggestion.latestTimestampMillis > existing.latestTimestampMillis) {
                bestByKey[key] = suggestion
            }
        }
        return bestByKey.values.toList()
    }

    private fun canonicalSuggestionKey(
        normalizedAddress: String,
        address: String,
    ): String {
        val trimmedAddress = address.trim()
        return normalizedAddress
            .trim()
            .ifEmpty { SenderAddressNormalizer.DEFAULT.normalize(trimmedAddress) }
            .ifEmpty { trimmedAddress.lowercase(Locale.ROOT) }
    }

    private data class Tier2FallbackLookup(
        val candidates: List<ProviderBackedRecentSenderProjection>,
        val reachedScanCap: Boolean,
    )

    internal fun invalidateContactSuggestionCache() {
        contactPoolInvalidationGeneration.incrementAndGet()
        cachedRecentContactPool.set(null)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun ensureContactPoolInvalidationObserverRegistered(): Boolean {
        val db = database ?: return false
        if (contactPoolObserverRegistered.get()) return true
        return synchronized(contactPoolObserverLock) {
            if (contactPoolObserverRegistered.get()) return@synchronized true
            try {
                db.invalidationTracker.addObserver(contactPoolInvalidationObserver)
                contactPoolObserverRegistered.set(true)
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun readContactsPermissionState(): Boolean =
        try {
            contactsResolver.hasReadContactsPermission()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }

    private fun readValidCachedContactPool(
        canCache: Boolean,
        hasReadContactsPermission: Boolean,
        clearOnPermissionMismatch: Boolean = false,
    ): CachedRecentContactPool? {
        if (!canCache) return null
        val currentGeneration = contactPoolInvalidationGeneration.get()
        val cached = cachedRecentContactPool.get() ?: return null
        if (cached.generation == currentGeneration && cached.hasReadContactsPermission == hasReadContactsPermission) {
            return cached
        }
        if (clearOnPermissionMismatch && cached.hasReadContactsPermission != hasReadContactsPermission) {
            cachedRecentContactPool.compareAndSet(cached, null)
        }
        return null
    }

    private suspend fun loadRecentContactSuggestionPool(): List<SearchContactSuggestion> = loadRecentContactPoolState().suggestions

    private suspend fun loadRecentContactPoolState(): RecentContactPoolLoadState {
        val canCache = ensureContactPoolInvalidationObserverRegistered()
        readValidCachedContactPool(
            canCache = canCache,
            hasReadContactsPermission = readContactsPermissionState(),
        )?.let { cached ->
            return RecentContactPoolLoadState(
                suggestions = cached.suggestions,
                hasReadContactsPermission = cached.hasReadContactsPermission,
                poolMayBeIncomplete = cached.poolMayBeIncomplete,
                failedClosed = false,
            )
        }
        return contactPoolLoadMutex.withLock {
            val permissionNow = readContactsPermissionState()
            readValidCachedContactPool(
                canCache = canCache,
                hasReadContactsPermission = permissionNow,
                clearOnPermissionMismatch = true,
            )?.let { cached ->
                return@withLock RecentContactPoolLoadState(
                    suggestions = cached.suggestions,
                    hasReadContactsPermission = cached.hasReadContactsPermission,
                    poolMayBeIncomplete = cached.poolMayBeIncomplete,
                    failedClosed = false,
                )
            }
            fetchAndCacheRecentContactPool(
                canCache = canCache,
                hasReadContactsPermission = permissionNow,
            )
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun fetchAndCacheRecentContactPool(
        canCache: Boolean,
        hasReadContactsPermission: Boolean,
    ): RecentContactPoolLoadState {
        val loadGeneration = contactPoolInvalidationGeneration.get()
        val vaultSnapshot = loadVaultSnapshotOrNull()
        if (vaultSnapshot == null) {
            invalidateContactSuggestionCache()
            return RecentContactPoolLoadState.FailedClosed
        }
        val sqlExcluded = resolveSqlExcludedVaultAddresses(vaultSnapshot)
        val candidates =
            try {
                querySafeProviderBackedSenders(
                    contactLikePattern = null,
                    vaultSnapshot = vaultSnapshot,
                    scanLimit = MATCHING_CONTACTS_SCAN_LIMIT,
                    limit = RECENT_ENRICH_MATCH_POOL_LIMIT,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                invalidateContactSuggestionCache()
                return RecentContactPoolLoadState.FailedClosed
            }
        val poolMayBeIncomplete =
            candidates.size >= RECENT_ENRICH_MATCH_POOL_LIMIT ||
                try {
                    hasMessagesBeyondScanLimit(
                        vaultSnapshot = vaultSnapshot,
                        sqlExcluded = sqlExcluded,
                        scanLimit = MATCHING_CONTACTS_SCAN_LIMIT,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    true
                }
        val enriched = enrichContactSuggestions(candidates)
        if (canCache &&
            contactPoolInvalidationGeneration.get() == loadGeneration &&
            readContactsPermissionState() == hasReadContactsPermission
        ) {
            cachedRecentContactPool.set(
                CachedRecentContactPool(
                    generation = loadGeneration,
                    hasReadContactsPermission = hasReadContactsPermission,
                    poolMayBeIncomplete = poolMayBeIncomplete,
                    suggestions = enriched,
                ),
            )
        }
        return RecentContactPoolLoadState(
            suggestions = enriched,
            hasReadContactsPermission = hasReadContactsPermission,
            poolMayBeIncomplete = poolMayBeIncomplete,
            failedClosed = false,
        )
    }

    private data class CachedRecentContactPool(
        val generation: Long,
        val hasReadContactsPermission: Boolean,
        val poolMayBeIncomplete: Boolean,
        val suggestions: List<SearchContactSuggestion>,
    )

    private data class RecentContactPoolLoadState(
        val suggestions: List<SearchContactSuggestion>,
        val hasReadContactsPermission: Boolean,
        val poolMayBeIncomplete: Boolean,
        val failedClosed: Boolean,
    ) {
        companion object {
            val FailedClosed =
                RecentContactPoolLoadState(
                    suggestions = emptyList(),
                    hasReadContactsPermission = false,
                    poolMayBeIncomplete = false,
                    failedClosed = true,
                )
        }
    }

    private suspend fun querySafeProviderBackedSenders(
        contactLikePattern: String?,
        vaultSnapshot: VaultMembershipSnapshot,
        scanLimit: Int,
        limit: Int,
    ): List<ProviderBackedRecentSenderProjection> {
        val rawRows =
            if (boundedQueryDao != null) {
                val sqlExcluded = resolveSqlExcludedVaultAddresses(vaultSnapshot)
                boundedQueryDao.getRecentProviderBackedSenders(
                    contactLikePattern = contactLikePattern,
                    hasExcludedVaultAddresses = sqlExcluded.isNotEmpty(),
                    excludedVaultAddresses = sqlExcluded.ifEmpty { BoundedMessageQueryDao.EMPTY_VAULT_ADDRESS_SENTINEL },
                    scanLimit = scanLimit,
                    limit = limit,
                )
            } else {
                dao
                    .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                    .asSequence()
                    .filter { entity ->
                        entity.storageState == MessageStorageState.PROVIDER_BACKED &&
                            entity.address.isNotBlank() &&
                            !isExcludedByVault(entity, vaultSnapshot)
                    }.sortedWith(compareByDescending<MessageMetaEntity> { it.timestampMillis }.thenByDescending { it.messageMetaId })
                    .take(scanLimit)
                    .map(::toRecentSenderProjection)
                    .toList()
            }
        return deduplicateSenderCandidates(
            rawRows.filter { row -> row.address.isNotBlank() && !isSenderExcludedByVault(row, vaultSnapshot) },
        ).take(limit)
    }

    private fun isSenderExcludedByVault(
        candidate: ProviderBackedRecentSenderProjection,
        vaultSnapshot: VaultMembershipSnapshot,
    ): Boolean {
        if (vaultSnapshot.isEmpty) return false
        val normalized =
            candidate.normalizedAddress.ifEmpty {
                SenderAddressNormalizer.DEFAULT.normalize(candidate.address)
            }
        if (normalized.isNotEmpty() && normalized in vaultSnapshot.vaultedNormalizedAddresses) {
            return true
        }
        return vaultSnapshot.isVaulted(threadId = candidate.threadId, address = candidate.address)
    }

    private fun deduplicateSenderCandidates(
        candidates: List<ProviderBackedRecentSenderProjection>,
    ): List<ProviderBackedRecentSenderProjection> {
        if (candidates.isEmpty()) return emptyList()
        val bestByKey = LinkedHashMap<String, ProviderBackedRecentSenderProjection>(candidates.size)
        for (candidate in candidates) {
            val trimmedAddress = candidate.address.trim()
            if (trimmedAddress.isEmpty()) continue
            val canonicalKey =
                candidate.normalizedAddress
                    .trim()
                    .ifEmpty { SenderAddressNormalizer.DEFAULT.normalize(trimmedAddress) }
                    .ifEmpty { trimmedAddress.lowercase(Locale.ROOT) }
            val existing = bestByKey[canonicalKey]
            if (existing == null || candidate.latestTimestampMillis > existing.latestTimestampMillis) {
                bestByKey[canonicalKey] = candidate
            }
        }
        return bestByKey.values.sortedByDescending { it.latestTimestampMillis }
    }

    private fun enrichContactSuggestions(candidates: List<ProviderBackedRecentSenderProjection>): List<SearchContactSuggestion> {
        if (candidates.isEmpty()) return emptyList()
        val resolvedByAddress =
            runCatching {
                contactsResolver.lookupBatchByPhoneNumbers(candidates.map { it.address })
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }.getOrDefault(emptyMap())
        return candidates.map { candidate ->
            val summary = resolvedByAddress[candidate.address]
            val localTitle = candidate.displayTitle.trim()
            val trimmedAddress = candidate.address.trim()
            val displayName =
                summary
                    ?.displayName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: localTitle.ifEmpty { trimmedAddress }
            val filterValue =
                if (localTitle.isNotEmpty() && localTitle.contains(displayName, ignoreCase = true)) {
                    displayName
                } else if (trimmedAddress.isNotEmpty()) {
                    trimmedAddress
                } else {
                    displayName
                }
            val normalized =
                candidate.normalizedAddress
                    .trim()
                    .ifEmpty { SenderAddressNormalizer.DEFAULT.normalize(trimmedAddress) }
            SearchContactSuggestion(
                threadId = candidate.threadId,
                address = trimmedAddress,
                normalizedAddress = normalized,
                displayName = displayName,
                filterQueryValue = filterValue,
                photoThumbnailUri = summary?.photoThumbnailUri?.trim()?.takeIf { it.isNotEmpty() },
                latestTimestampMillis = candidate.latestTimestampMillis,
            )
        }
    }

    private fun matchesContactSuggestionQuery(
        suggestion: SearchContactSuggestion,
        needle: String,
        needleDigits: String,
    ): Boolean {
        if (suggestion.displayName.contains(needle, ignoreCase = true) ||
            suggestion.address.contains(needle, ignoreCase = true) ||
            suggestion.normalizedAddress.contains(needle, ignoreCase = true)
        ) {
            return true
        }
        if (needleDigits.length >= MIN_PHONE_DIGIT_MATCH_LENGTH) {
            val addressDigits = suggestion.address.filter { it.isDigit() }
            val normalizedDigits = suggestion.normalizedAddress.filter { it.isDigit() }
            if (addressDigits.contains(needleDigits) || normalizedDigits.contains(needleDigits)) {
                return true
            }
        }
        return false
    }

    private fun contactSuggestionMatchRank(
        suggestion: SearchContactSuggestion,
        needle: String,
        needleDigits: String,
    ): Int =
        when {
            suggestion.displayName.startsWith(needle, ignoreCase = true) -> 0
            suggestion.address.startsWith(needle, ignoreCase = true) -> 1
            needleDigits.length >= MIN_PHONE_DIGIT_MATCH_LENGTH &&
                suggestion.normalizedAddress.filter { it.isDigit() }.endsWith(needleDigits) -> 2
            else -> 3
        }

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
        val vaultSnapshot = loadVaultSnapshotOrNull() ?: return SearchQueryResults(emptyList())
        val draftThreadIndex = resolveDraftThreadIndexOrNull(normalizedFilters.draftsOnly) ?: return SearchQueryResults(emptyList())
        val failedThreadIndex = resolveFailedThreadIndexOrNull(normalizedFilters.failedOnly) ?: return SearchQueryResults(emptyList())
        val archivedThreadIndex = loadArchivedThreadIndex()
        if (normalizedFilters.archiveFilter == SearchArchiveFilter.ARCHIVED_ONLY && archivedThreadIndex.isEmpty()) {
            return SearchQueryResults(emptyList())
        }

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
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    vaultSnapshot = vaultSnapshot,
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
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    vaultSnapshot = vaultSnapshot,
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
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    vaultSnapshot = vaultSnapshot,
                    pageSize = effectivePageSize,
                    initialCursorTimestampMillis = cursorTimestampMillis,
                    initialCursorThreadId = effectiveCursorThreadId,
                    maxScannedPages = effectiveMaxScannedPages,
                )
            boundedDao != null -> {
                val useFullBody = requiresFullBody(normalizedFilters)
                executeBoundedRowSearch(
                    filters = normalizedFilters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    draftThreadIndex = draftThreadIndex,
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    vaultSnapshot = vaultSnapshot,
                    pageSize = effectivePageSize,
                    initialCursorTimestampMillis = cursorTimestampMillis,
                    initialCursorMessageMetaId = effectiveCursorMetaId,
                    maxScannedPages = effectiveMaxScannedPages,
                ) { params, cursorTimestamp, cursorMetaId ->
                    fetchBoundedSearchPage(
                        boundedDao = boundedDao,
                        ftsMatchExpression = ftsMatchExpression,
                        params = params,
                        useFullBody = useFullBody,
                        sortOrder = normalizedFilters.sortOrder,
                        cursorTimestamp = cursorTimestamp,
                        cursorMetaId = cursorMetaId,
                        pageSize = effectivePageSize,
                    )
                }
            }
            else ->
                executeUnboundedSearch(
                    ftsMatchExpression = ftsMatchExpression,
                    filters = normalizedFilters,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    slotBySubId = slotBySubId,
                    draftThreadIndex = draftThreadIndex,
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    vaultSnapshot = vaultSnapshot,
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
        if (!canExecuteSearch(trimmed, normalizedFilters)) return SearchQueryResults(emptyList())
        val ftsMatchExpression = if (trimmed.isNotEmpty()) buildFtsMatchExpression(trimmed) else null
        if (trimmed.isNotEmpty() && ftsMatchExpression == null) return SearchQueryResults(emptyList())
        val vaultSnapshot = loadVaultSnapshotOrNull() ?: return SearchQueryResults(emptyList())
        if (threadId > 0L && threadId in vaultSnapshot.vaultedThreadIds) return SearchQueryResults(emptyList())
        val draftThreadIndex = resolveDraftThreadIndexOrNull(normalizedFilters.draftsOnly) ?: return SearchQueryResults(emptyList())
        val failedThreadIndex = resolveFailedThreadIndexOrNull(normalizedFilters.failedOnly) ?: return SearchQueryResults(emptyList())
        val archivedThreadIndex =
            resolveArchivedThreadIndexOrNull(normalizedFilters.archiveFilter) ?: return SearchQueryResults(emptyList())
        val effectivePageSize = pageSize.coerceAtLeast(1)
        val slotBySubId = activeSimProvider.getActiveSims().associate { it.subscriptionId to it.slotNumber }
        val (minTimestampMillis, maxTimestampMillis) = resolveDateWindow(normalizedFilters, nowMillis)
        val effectiveCursorMetaId =
            if (cursorTimestampMillis == null) defaultCursorId(normalizedFilters.sortOrder) else cursorMessageMetaId
        return executeThreadSearch(
            threadId = threadId,
            ftsMatchExpression = ftsMatchExpression,
            filters = normalizedFilters,
            minTimestampMillis = minTimestampMillis,
            maxTimestampMillis = maxTimestampMillis,
            slotBySubId = slotBySubId,
            draftThreadIndex = draftThreadIndex,
            failedThreadIndex = failedThreadIndex,
            archivedThreadIndex = archivedThreadIndex,
            vaultSnapshot = vaultSnapshot,
            pageSize = effectivePageSize,
            cursorTimestampMillis = cursorTimestampMillis,
            cursorMessageMetaId = effectiveCursorMetaId,
            maxScannedPages = maxScannedPages.coerceAtLeast(1),
        )
    }

    @Suppress("LongParameterList")
    private suspend fun executeThreadSearch(
        threadId: Long,
        ftsMatchExpression: String?,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex,
        vaultSnapshot: VaultMembershipSnapshot,
        pageSize: Int,
        cursorTimestampMillis: Long?,
        cursorMessageMetaId: Long,
        maxScannedPages: Int,
    ): SearchQueryResults {
        val boundedDao = boundedQueryDao
        return if (boundedDao != null) {
            executeBoundedRowSearch(
                filters = filters,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                slotBySubId = slotBySubId,
                draftThreadIndex = draftThreadIndex,
                failedThreadIndex = failedThreadIndex,
                archivedThreadIndex = archivedThreadIndex,
                vaultSnapshot = vaultSnapshot,
                pageSize = pageSize,
                initialCursorTimestampMillis = cursorTimestampMillis,
                initialCursorMessageMetaId = cursorMessageMetaId,
                maxScannedPages = maxScannedPages,
            ) { params, cursorTimestamp, cursorMetaId ->
                fetchBoundedThreadPage(
                    boundedDao = boundedDao,
                    threadId = threadId,
                    ftsMatchExpression = ftsMatchExpression,
                    params = params,
                    sortOrder = filters.sortOrder,
                    cursorTimestamp = cursorTimestamp,
                    cursorMetaId = cursorMetaId,
                    pageSize = pageSize,
                )
            }
        } else {
            executeUnboundedSearch(
                ftsMatchExpression = ftsMatchExpression,
                filters = filters,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                slotBySubId = slotBySubId,
                draftThreadIndex = draftThreadIndex,
                failedThreadIndex = failedThreadIndex,
                archivedThreadIndex = archivedThreadIndex,
                vaultSnapshot = vaultSnapshot,
                pageSize = pageSize,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                threadId = threadId,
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

    private suspend fun resolveFailedThreadIndexOrNull(failedOnly: Boolean): FailedThreadIndex? {
        if (!failedOnly) return FailedThreadIndex.Empty
        val index = loadFailedThreadIndex()
        return index.takeUnless { it.isEmpty() }
    }

    private suspend fun resolveArchivedThreadIndexOrNull(archiveFilter: SearchArchiveFilter): ArchivedThreadIndex? {
        val index = loadArchivedThreadIndex()
        if (archiveFilter == SearchArchiveFilter.ARCHIVED_ONLY && index.isEmpty()) {
            return null
        }
        return index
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

    @Suppress("LongMethod")
    private suspend fun executeUnboundedSearch(
        ftsMatchExpression: String?,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        pageSize: Int,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = defaultCursorId(filters.sortOrder),
        cursorThreadId: Long = defaultCursorId(filters.sortOrder),
        threadId: Long? = null,
    ): SearchQueryResults {
        val preloadedStarredIds =
            if (filters.starredOnly) starredMessageDao?.getStarredMessageIds()?.toHashSet().orEmpty() else emptySet()
        if (filters.starredOnly && preloadedStarredIds.isEmpty()) return SearchQueryResults(emptyList())

        val isGrouped = threadId == null && filters.resultGrouping == SearchResultGrouping.CONVERSATIONS
        val baseResults =
            filterUnboundedBaseResults(
                rawEntities = fetchUnboundedRawEntities(ftsMatchExpression, filters, preloadedStarredIds),
                threadId = threadId,
                isGrouped = isGrouped,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                sortOrder = filters.sortOrder,
                vaultSnapshot = vaultSnapshot,
            )
        if (baseResults.isEmpty()) return SearchQueryResults(emptyList())

        val categoriesByMetaId = loadCategoriesByMetaId(baseResults)
        val customFoldersByMetaId = loadCustomFoldersByMetaIdIfNeeded(baseResults, filters.customFolderName)
        val fullBodiesByMetaId = loadFullBodiesIfNeeded(baseResults, filters)
        val savedStatusByAddress =
            resolveSavedContactStatusIfNeeded(baseResults.map { it.address }.distinct(), filters.senderTypeFilter)
        val resolvedAmountFilter = resolveAmountFilter(filters)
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
                        failedThreadIndex = failedThreadIndex,
                        archivedThreadIndex = archivedThreadIndex,
                        resolvedAmountFilter = resolvedAmountFilter,
                    )
                }.map { record -> enrichResolvedSimSlot(record, slotBySubId) }
        return if (isGrouped) {
            buildGroupedResultsFromMatchedRecords(
                matchedRecords = matchedSequence.toList(),
                categoriesByMetaId = categoriesByMetaId,
                archivedThreadIndex = archivedThreadIndex,
                sortOrder = filters.sortOrder,
                pageSize = pageSize,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorThreadId = cursorThreadId,
            )
        } else {
            buildPagedResults(
                matchedUpToPagePlusOne = matchedSequence.take(pageSize + 1).toList(),
                categoriesByMetaId = categoriesByMetaId,
                archivedThreadIndex = archivedThreadIndex,
                pageSize = pageSize,
            )
        }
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

    private fun filterUnboundedBaseResults(
        rawEntities: List<MessageMetaEntity>,
        threadId: Long?,
        isGrouped: Boolean,
        cursorTimestampMillis: Long?,
        cursorMessageMetaId: Long,
        sortOrder: SearchSortOrder,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
    ): List<MessageMetaRecord> =
        rawEntities
            .asSequence()
            .filter {
                it.storageState == MessageStorageState.PROVIDER_BACKED &&
                    (threadId == null || it.threadId == threadId) &&
                    !isExcludedByVault(it, vaultSnapshot)
            }.filter {
                isGrouped ||
                    matchesSearchCursor(
                        timestampMillis = it.timestampMillis,
                        tieBreakerId = it.messageMetaId,
                        cursorTimestampMillis = cursorTimestampMillis,
                        cursorTieBreakerId = cursorMessageMetaId,
                        sortOrder = sortOrder,
                    )
            }.map { it.toDomainModel() }
            .toList()

    private fun buildGroupedResultsFromMatchedRecords(
        matchedRecords: List<MessageMetaRecord>,
        categoriesByMetaId: Map<Long, SmsCategory>,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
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
                        isArchived = archivedThreadIndex.isArchived(threadId, rep.address),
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
            archivedMetaIds = computeArchivedMetaIds(pageGroups.map { it.representative }, archivedThreadIndex),
            conversationGroups = pageGroups,
            hasMore = hasMore,
            nextCursorTimestampMillis = if (hasMore) lastGroup?.representative?.timestampMillis else null,
            nextCursorThreadId = if (hasMore) lastGroup?.threadId else null,
        )
    }

    private fun buildPagedResults(
        matchedUpToPagePlusOne: List<MessageMetaRecord>,
        categoriesByMetaId: Map<Long, SmsCategory>,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
        pageSize: Int,
    ): SearchQueryResults {
        val hasMore = matchedUpToPagePlusOne.size > pageSize
        val matchedRecords = if (hasMore) matchedUpToPagePlusOne.take(pageSize) else matchedUpToPagePlusOne
        val lastRecord = matchedRecords.lastOrNull()
        val matchedIds = matchedRecords.mapTo(HashSet(matchedRecords.size)) { it.messageMetaId }
        return SearchQueryResults(
            records = matchedRecords,
            categoriesByMetaId = categoriesByMetaId.filterKeys { it in matchedIds },
            archivedMetaIds = computeArchivedMetaIds(matchedRecords, archivedThreadIndex),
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
        filters.hasAmountFilter || filters.linksOnly || filters.mediaFilter == SearchMediaFilter.VIDEOS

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
        val hasExcludedVaultAddresses: Boolean,
        val excludedVaultAddresses: List<String>,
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
        val archiveFilterMode: Int = BoundedMessageQueryDao.ARCHIVE_FILTER_NONE,
        val archivedThreadIds: List<Long> = BoundedMessageQueryDao.EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
    )

    @Suppress("LongParameterList")
    private fun buildBoundedSqlFilterParams(
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
    ): BoundedSqlFilterParams {
        val sqlSimSlot = resolveSqlSimSlot(filters.simFilter)
        val matchingFallbackSubIds = resolveMatchingFallbackSubIds(sqlSimSlot, slotBySubId)
        val sqlExcludedVaultAddresses = resolveSqlExcludedVaultAddresses(vaultSnapshot)
        val (archiveFilterMode, sqlArchivedThreadIds) = resolveSqlArchiveFilter(filters.archiveFilter, archivedThreadIndex)
        val normalizedFilters = filters.normalizedDestination()
        return BoundedSqlFilterParams(
            minTimestampMillis = minTimestampMillis,
            maxTimestampMillis = maxTimestampMillis,
            simSlot = sqlSimSlot,
            hasFallbackSubIds = matchingFallbackSubIds.isNotEmpty(),
            fallbackSubIds = matchingFallbackSubIds.ifEmpty { BoundedMessageQueryDao.EMPTY_SUB_ID_SENTINEL },
            hasExcludedVaultAddresses = sqlExcludedVaultAddresses.isNotEmpty(),
            excludedVaultAddresses = sqlExcludedVaultAddresses.ifEmpty { BoundedMessageQueryDao.EMPTY_VAULT_ADDRESS_SENTINEL },
            attachmentsOnly =
                normalizedFilters.attachmentsOnly ||
                    normalizedFilters.mediaFilter == SearchMediaFilter.ATTACHMENTS ||
                    normalizedFilters.mediaFilter == SearchMediaFilter.VIDEOS,
            imagesOnly = normalizedFilters.mediaFilter == SearchMediaFilter.IMAGES,
            unreadOnly = normalizedFilters.unreadOnly,
            contactFilterPattern = buildAsciiSqlContactPattern(filters.contactFilter),
            isOutbound = resolveSqlOutboundFlag(normalizedFilters.directionFilter),
            amountOnly = normalizedFilters.hasAmountFilter,
            linksOnly = normalizedFilters.linksOnly,
            category = normalizedFilters.category?.name,
            customFolderName = normalizedFilters.normalizedCustomFolderName,
            starredOnly = normalizedFilters.starredOnly,
            archiveFilterMode = archiveFilterMode,
            archivedThreadIds = sqlArchivedThreadIds,
        )
    }

    private fun resolveSqlArchiveFilter(
        archiveFilter: SearchArchiveFilter,
        archivedThreadIndex: ArchivedThreadIndex,
    ): Pair<Int, List<Long>> =
        when (archiveFilter) {
            SearchArchiveFilter.ALL ->
                BoundedMessageQueryDao.ARCHIVE_FILTER_NONE to BoundedMessageQueryDao.EMPTY_ARCHIVED_THREAD_ID_SENTINEL
            SearchArchiveFilter.ACTIVE_ONLY ->
                if (archivedThreadIndex.archivedThreadIds.isEmpty()) {
                    BoundedMessageQueryDao.ARCHIVE_FILTER_NONE to BoundedMessageQueryDao.EMPTY_ARCHIVED_THREAD_ID_SENTINEL
                } else {
                    BoundedMessageQueryDao.ARCHIVE_FILTER_ACTIVE_ONLY to BoundedMessageQueryDao.EMPTY_ARCHIVED_THREAD_ID_SENTINEL
                }
            SearchArchiveFilter.ARCHIVED_ONLY ->
                when {
                    archivedThreadIndex.hasLegacySenderKeys || archivedThreadIndex.archivedThreadIds.isEmpty() ->
                        BoundedMessageQueryDao.ARCHIVE_FILTER_NONE to BoundedMessageQueryDao.EMPTY_ARCHIVED_THREAD_ID_SENTINEL
                    archivedThreadIndex.archivedThreadIds.size <= BoundedMessageQueryDao.MAX_SQL_ARCHIVED_THREAD_IDS ->
                        BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_THREAD_IDS to
                            archivedThreadIndex.archivedThreadIds.sorted()
                    else ->
                        BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_EXISTS to
                            BoundedMessageQueryDao.EMPTY_ARCHIVED_THREAD_ID_SENTINEL
                }
        }

    private fun resolveSqlSimSlot(simFilter: SearchSimFilter): Int? =
        when (simFilter) {
            SearchSimFilter.ANY -> null
            SearchSimFilter.SIM_1 -> 1
            SearchSimFilter.SIM_2 -> 2
        }

    private fun resolveMatchingFallbackSubIds(
        sqlSimSlot: Int?,
        slotBySubId: Map<Int, Int>,
    ): List<Int> {
        if (sqlSimSlot == null) return emptyList()
        return slotBySubId
            .asSequence()
            .filter { (subId, slot) -> subId >= 0 && slot == sqlSimSlot }
            .map { it.key }
            .toList()
    }

    private fun resolveSqlExcludedVaultAddresses(vaultSnapshot: VaultMembershipSnapshot): List<String> =
        vaultSnapshot.vaultedNormalizedAddresses
            .asSequence()
            .filter { it.isNotEmpty() }
            .take(BoundedMessageQueryDao.MAX_SQL_EXCLUDED_VAULT_ADDRESSES)
            .toList()

    private fun buildAsciiSqlContactPattern(rawContactFilter: String): String? {
        val trimmedContact = rawContactFilter.trim()
        return if (trimmedContact.isNotEmpty() && trimmedContact.all { it.code < ASCII_MAX_CODE }) {
            "%${escapeSqlLikeLiteral(trimmedContact)}%"
        } else {
            null
        }
    }

    private fun resolveSqlOutboundFlag(directionFilter: SearchDirectionFilter): Boolean? =
        when (directionFilter) {
            SearchDirectionFilter.ANY -> null
            SearchDirectionFilter.SENT -> true
            SearchDirectionFilter.RECEIVED -> false
        }

    private data class BoundedPageCursor(
        val timestamp: Long?,
        val id: Long,
        val limit: Int,
    )

    private suspend fun fetchBoundedSearchPage(
        boundedDao: BoundedMessageQueryDao,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        useFullBody: Boolean,
        sortOrder: SearchSortOrder,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        pageSize: Int,
    ): List<ProviderBackedSearchRow> {
        val isAsc = sortOrder == SearchSortOrder.OLDEST_FIRST
        val cursor = BoundedPageCursor(timestamp = cursorTimestamp, id = cursorMetaId, limit = pageSize)
        if (ftsMatchExpression != null) {
            return if (useFullBody) {
                invokeFtsWithBodyQuery(boundedDao, isAsc, ftsMatchExpression, params, cursor)
            } else {
                invokeFtsMetadataQuery(boundedDao, isAsc, ftsMatchExpression, params, cursor)
                    .map { entity -> ProviderBackedSearchRow(meta = entity, searchableBody = null) }
            }
        }
        return fetchBoundedFilteredPage(
            boundedDao = boundedDao,
            params = params,
            useFullBody = useFullBody,
            isAsc = isAsc,
            cursorTimestamp = cursorTimestamp,
            cursorMetaId = cursorMetaId,
            pageSize = pageSize,
        )
    }

    private suspend fun fetchBoundedFilteredPage(
        boundedDao: BoundedMessageQueryDao,
        params: BoundedSqlFilterParams,
        useFullBody: Boolean,
        isAsc: Boolean,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        pageSize: Int,
    ): List<ProviderBackedSearchRow> {
        if (params.archiveFilterMode == BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_THREAD_IDS) {
            return if (useFullBody) {
                val query =
                    if (isAsc) {
                        boundedDao::queryProviderBackedArchivedThreadsFilteredWithBodyPageAsc
                    } else {
                        boundedDao::queryProviderBackedArchivedThreadsFilteredWithBodyPage
                    }
                invokeArchivedThreadsWithBodyQuery(query, params, cursorTimestamp, cursorMetaId, pageSize)
            } else {
                val query =
                    if (isAsc) {
                        boundedDao::queryProviderBackedArchivedThreadsFilteredPageAsc
                    } else {
                        boundedDao::queryProviderBackedArchivedThreadsFilteredPage
                    }
                invokeArchivedThreadsMetadataQuery(query, params, cursorTimestamp, cursorMetaId, pageSize)
                    .map { entity -> ProviderBackedSearchRow(meta = entity, searchableBody = null) }
            }
        }
        val isOutbound = params.isOutbound
        val cursor = BoundedPageCursor(timestamp = cursorTimestamp, id = cursorMetaId, limit = pageSize)
        return when {
            useFullBody && isOutbound != null -> {
                invokeOutboundWithBodyQuery(boundedDao, isAsc, isOutbound, params, cursor)
            }
            useFullBody -> {
                invokeFilteredWithBodyQuery(boundedDao, isAsc, params, cursor)
            }
            isOutbound != null -> {
                invokeOutboundMetadataQuery(boundedDao, isAsc, isOutbound, params, cursor)
                    .map { entity -> ProviderBackedSearchRow(meta = entity, searchableBody = null) }
            }
            else -> {
                invokeFilteredMetadataQuery(boundedDao, isAsc, params, cursor)
                    .map { entity -> ProviderBackedSearchRow(meta = entity, searchableBody = null) }
            }
        }
    }

    private data class GroupedSearchPageFetchResult(
        val rows: List<ProviderBackedConversationSearchRow>,
        val chunksScanned: Int,
        val exhausted: Boolean,
    )

    private suspend fun fetchBoundedGroupedSearchPage(
        boundedDao: BoundedMessageQueryDao,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        sortOrder: SearchSortOrder,
        cursorTimestamp: Long?,
        cursorThreadId: Long,
        pageSize: Int,
        remainingScanBudget: Int,
    ): GroupedSearchPageFetchResult {
        val isAsc = sortOrder == SearchSortOrder.OLDEST_FIRST
        if (ftsMatchExpression != null) {
            val cursor = BoundedPageCursor(timestamp = cursorTimestamp, id = cursorThreadId, limit = pageSize)
            val rows = invokeFtsGroupedQuery(boundedDao, isAsc, ftsMatchExpression, params, cursor)
            return GroupedSearchPageFetchResult(
                rows = rows,
                chunksScanned = 1,
                exhausted = rows.size < pageSize,
            )
        }
        return fetchTwoPhaseGroupedFilteredPage(
            boundedDao = boundedDao,
            params = params,
            isAsc = isAsc,
            cursorTimestamp = cursorTimestamp,
            cursorThreadId = cursorThreadId,
            pageSize = pageSize,
            remainingScanBudget = remainingScanBudget,
        )
    }

    private data class Phase1CandidateScanState(
        val candidatesByThreadId: LinkedHashMap<Long, MessageMetaEntity>,
        var scanCursorTs: Long?,
        var scanCursorMetaId: Long? = null,
        var boundaryTimestampMillis: Long? = null,
        var chunksScanned: Int = 0,
        var sawRowBeyondBoundary: Boolean = false,
        var reachedEof: Boolean = false,
    )

    private fun absorbGroupedCandidateChunk(
        chunk: List<MessageMetaEntity>,
        pageSize: Int,
        state: Phase1CandidateScanState,
    ) {
        for (row in chunk) {
            val boundary = state.boundaryTimestampMillis
            if (boundary != null && row.timestampMillis != boundary) {
                state.sawRowBeyondBoundary = true
                return
            }
            state.candidatesByThreadId.putIfAbsent(row.threadId, row)
            if (boundary == null && state.candidatesByThreadId.size >= pageSize) {
                state.boundaryTimestampMillis = row.timestampMillis
            }
        }
    }

    private suspend fun scanPhase1GroupedCandidates(
        boundedDao: BoundedMessageQueryDao,
        spec: GroupedFilterQuerySpec,
        isAsc: Boolean,
        cursorTimestamp: Long?,
        cursorThreadId: Long,
        pageSize: Int,
        remainingScanBudget: Int,
    ): Phase1CandidateScanState {
        val chunkSize = maxOf(pageSize * 2, GROUPED_CANDIDATE_MIN_CHUNK_SIZE)
        val state =
            Phase1CandidateScanState(
                candidatesByThreadId = LinkedHashMap(pageSize * 2),
                scanCursorTs = cursorTimestamp,
            )
        while (state.chunksScanned < remainingScanBudget) {
            state.chunksScanned++
            val chunk =
                boundedDao.queryProviderBackedGroupedCandidatesRaw(
                    GroupedFilterSearchSqlBuilder.buildCandidateScanQuery(
                        spec = spec,
                        cursor =
                            GroupedCandidateScanCursor(
                                isAsc = isAsc,
                                pageCursorTimestampMillis = cursorTimestamp,
                                pageCursorThreadId = cursorThreadId,
                                scanCursorTimestampMillis = state.scanCursorTs,
                                scanCursorMessageMetaId = state.scanCursorMetaId,
                                limit = chunkSize,
                            ),
                    ),
                )
            if (chunk.isEmpty()) {
                state.reachedEof = true
                break
            }
            absorbGroupedCandidateChunk(chunk, pageSize, state)
            if (state.sawRowBeyondBoundary) break
            val last = chunk.last()
            val stalled = state.scanCursorTs == last.timestampMillis && state.scanCursorMetaId == last.messageMetaId
            if (chunk.size < chunkSize || stalled) {
                state.reachedEof = true
                break
            }
            state.scanCursorTs = last.timestampMillis
            state.scanCursorMetaId = last.messageMetaId
        }
        return state
    }

    private suspend fun fetchTwoPhaseGroupedFilteredPage(
        boundedDao: BoundedMessageQueryDao,
        params: BoundedSqlFilterParams,
        isAsc: Boolean,
        cursorTimestamp: Long?,
        cursorThreadId: Long,
        pageSize: Int,
        remainingScanBudget: Int,
    ): GroupedSearchPageFetchResult {
        val spec = params.toGroupedFilterQuerySpec()
        val state =
            scanPhase1GroupedCandidates(
                boundedDao = boundedDao,
                spec = spec,
                isAsc = isAsc,
                cursorTimestamp = cursorTimestamp,
                cursorThreadId = cursorThreadId,
                pageSize = pageSize,
                remainingScanBudget = remainingScanBudget,
            )
        if (state.candidatesByThreadId.isEmpty()) {
            return GroupedSearchPageFetchResult(
                rows = emptyList(),
                chunksScanned = state.chunksScanned,
                exhausted = state.reachedEof,
            )
        }
        val sortedCandidates = sortGroupedCandidates(state.candidatesByThreadId.values, isAsc)
        val winning = sortedCandidates.take(pageSize)
        val countByThreadId = fetchBatchedGroupedMatchCounts(boundedDao, spec, winning.map { it.threadId })
        val rows =
            winning.map { representative ->
                ProviderBackedConversationSearchRow(
                    representative = representative,
                    matchCount = countByThreadId[representative.threadId] ?: 1,
                    groupTimestampMillis = representative.timestampMillis,
                )
            }
        val hasMoreBeyondPage = sortedCandidates.size > pageSize || state.sawRowBeyondBoundary || !state.reachedEof
        return GroupedSearchPageFetchResult(
            rows = rows,
            chunksScanned = state.chunksScanned,
            exhausted = !hasMoreBeyondPage,
        )
    }

    private fun BoundedSqlFilterParams.toGroupedFilterQuerySpec(): GroupedFilterQuerySpec =
        GroupedFilterQuerySpec(
            minTimestampMillis = minTimestampMillis,
            maxTimestampMillis = maxTimestampMillis,
            simSlot = simSlot,
            hasFallbackSubIds = hasFallbackSubIds,
            fallbackSubIds = fallbackSubIds,
            attachmentsOnly = attachmentsOnly,
            imagesOnly = imagesOnly,
            unreadOnly = unreadOnly,
            contactFilterPattern = contactFilterPattern,
            isOutbound = isOutbound,
            amountOnly = amountOnly,
            linksOnly = linksOnly,
            category = category,
            customFolderName = customFolderName,
            starredOnly = starredOnly,
            excludedVaultAddresses = if (hasExcludedVaultAddresses) excludedVaultAddresses else emptyList(),
            archiveFilterMode = archiveFilterMode,
            archivedThreadIds =
                if (archiveFilterMode == BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_THREAD_IDS) {
                    archivedThreadIds
                } else {
                    emptyList()
                },
        )

    private fun sortGroupedCandidates(
        candidates: Collection<MessageMetaEntity>,
        isAsc: Boolean,
    ): List<MessageMetaEntity> =
        if (isAsc) {
            candidates.sortedWith(compareBy<MessageMetaEntity> { it.timestampMillis }.thenBy { it.threadId })
        } else {
            candidates.sortedWith(compareByDescending<MessageMetaEntity> { it.timestampMillis }.thenByDescending { it.threadId })
        }

    private suspend fun fetchBatchedGroupedMatchCounts(
        boundedDao: BoundedMessageQueryDao,
        spec: GroupedFilterQuerySpec,
        threadIds: List<Long>,
    ): Map<Long, Int> {
        if (threadIds.isEmpty()) return emptyMap()
        val counts = HashMap<Long, Int>(threadIds.size)
        for (chunk in threadIds.chunked(AUDIT_QUERY_CHUNK_SIZE)) {
            val rows =
                boundedDao.countProviderBackedGroupedMatchesRaw(
                    GroupedFilterSearchSqlBuilder.buildBatchedMatchCountQuery(spec, chunk),
                )
            for (row in rows) {
                counts[row.threadId] = row.matchCount
            }
        }
        return counts
    }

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
        return if (ftsMatchExpression != null) {
            invokeThreadFtsWithBodyQuery(
                boundedDao = boundedDao,
                isAsc = isAsc,
                threadId = threadId,
                ftsQuery = ftsMatchExpression,
                params = params,
                cursorTimestamp = cursorTimestamp,
                cursorMetaId = cursorMetaId,
                limit = pageSize,
            )
        } else {
            val query =
                if (isAsc) {
                    boundedDao::queryProviderBackedThreadFilteredWithBodyPageAsc
                } else {
                    boundedDao::queryProviderBackedThreadFilteredWithBodyPageDesc
                }
            invokeThreadFilteredWithBodyQuery(query, threadId, params, cursorTimestamp, cursorMetaId, pageSize)
        }
    }

    private suspend fun fetchBoundedThreadsBatch(
        boundedDao: BoundedMessageQueryDao,
        threadIds: List<Long>,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        sortOrder: SearchSortOrder,
        limit: Int,
    ): List<ProviderBackedSearchRow> {
        val isAsc = sortOrder == SearchSortOrder.OLDEST_FIRST
        return if (ftsMatchExpression != null) {
            val query =
                if (isAsc) {
                    boundedDao::searchProviderBackedThreadsFtsWithBodyAsc
                } else {
                    boundedDao::searchProviderBackedThreadsFtsWithBodyDesc
                }
            invokeThreadsBatchFtsWithBodyQuery(query, threadIds, ftsMatchExpression, params, limit)
        } else {
            val query =
                if (isAsc) {
                    boundedDao::queryProviderBackedThreadsFilteredWithBodyAsc
                } else {
                    boundedDao::queryProviderBackedThreadsFilteredWithBodyDesc
                }
            invokeThreadsBatchFilteredWithBodyQuery(query, threadIds, params, limit)
        }
    }

    private suspend fun invokeFtsMetadataQuery(
        boundedDao: BoundedMessageQueryDao,
        isAsc: Boolean,
        ftsQuery: String,
        params: BoundedSqlFilterParams,
        cursor: BoundedPageCursor,
    ): List<MessageMetaEntity> {
        val query =
            if (isAsc) {
                boundedDao::searchProviderBackedFtsPageAsc
            } else {
                boundedDao::searchProviderBackedFtsPage
            }
        return query(
            ftsQuery,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.isOutbound,
            params.category,
            params.customFolderName,
            params.starredOnly,
            params.archiveFilterMode,
            params.archivedThreadIds,
            cursor.timestamp,
            cursor.id,
            cursor.limit,
        )
    }

    private fun interface FtsWithBodyPageQuery<R> {
        @Suppress("LongParameterList")
        suspend operator fun invoke(
            ftsQuery: String,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            amountOnly: Boolean,
            linksOnly: Boolean,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            archiveFilterMode: Int,
            archivedThreadIds: List<Long>,
            cursorTimestampMillis: Long?,
            cursorId: Long,
            limit: Int,
        ): List<R>
    }

    private fun interface OutboundWithBodyPageQuery {
        @Suppress("LongParameterList")
        suspend operator fun invoke(
            isOutbound: Boolean,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            amountOnly: Boolean,
            linksOnly: Boolean,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            archiveFilterMode: Int,
            archivedThreadIds: List<Long>,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedSearchRow>
    }

    private fun interface FilteredWithBodyPageQuery {
        @Suppress("LongParameterList")
        suspend operator fun invoke(
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            amountOnly: Boolean,
            linksOnly: Boolean,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            archiveFilterMode: Int,
            archivedThreadIds: List<Long>,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedSearchRow>
    }

    private fun interface ThreadFtsWithBodyPageQuery {
        @Suppress("LongParameterList")
        suspend operator fun invoke(
            threadId: Long,
            ftsQuery: String,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            simSlot: Int?,
            hasFallbackSubIds: Boolean,
            fallbackSubIds: List<Int>,
            hasExcludedVaultAddresses: Boolean,
            excludedVaultAddresses: List<String>,
            attachmentsOnly: Boolean,
            imagesOnly: Boolean,
            unreadOnly: Boolean,
            contactFilterPattern: String?,
            isOutbound: Boolean?,
            amountOnly: Boolean,
            linksOnly: Boolean,
            category: String?,
            customFolderName: String?,
            starredOnly: Boolean,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedSearchRow>
    }

    private suspend fun invokeFtsWithBodyQuery(
        boundedDao: BoundedMessageQueryDao,
        isAsc: Boolean,
        ftsQuery: String,
        params: BoundedSqlFilterParams,
        cursor: BoundedPageCursor,
    ): List<ProviderBackedSearchRow> {
        val query =
            if (isAsc) {
                FtsWithBodyPageQuery(boundedDao::searchProviderBackedFtsWithBodyPageAsc)
            } else {
                FtsWithBodyPageQuery(boundedDao::searchProviderBackedFtsWithBodyPage)
            }
        return query(
            ftsQuery,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.isOutbound,
            params.amountOnly,
            params.linksOnly,
            params.category,
            params.customFolderName,
            params.starredOnly,
            params.archiveFilterMode,
            params.archivedThreadIds,
            cursor.timestamp,
            cursor.id,
            cursor.limit,
        )
    }

    private suspend fun invokeFtsGroupedQuery(
        boundedDao: BoundedMessageQueryDao,
        isAsc: Boolean,
        ftsQuery: String,
        params: BoundedSqlFilterParams,
        cursor: BoundedPageCursor,
    ): List<ProviderBackedConversationSearchRow> {
        val query =
            if (isAsc) {
                FtsWithBodyPageQuery(boundedDao::searchProviderBackedFtsGroupedPageAsc)
            } else {
                FtsWithBodyPageQuery(boundedDao::searchProviderBackedFtsGroupedPageDesc)
            }
        return query(
            ftsQuery,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.isOutbound,
            params.amountOnly,
            params.linksOnly,
            params.category,
            params.customFolderName,
            params.starredOnly,
            params.archiveFilterMode,
            params.archivedThreadIds,
            cursor.timestamp,
            cursor.id,
            cursor.limit,
        )
    }

    private suspend fun invokeOutboundMetadataQuery(
        boundedDao: BoundedMessageQueryDao,
        isAsc: Boolean,
        isOutbound: Boolean,
        params: BoundedSqlFilterParams,
        cursor: BoundedPageCursor,
    ): List<MessageMetaEntity> {
        val query =
            if (isAsc) {
                boundedDao::queryProviderBackedOutboundFilteredPageAsc
            } else {
                boundedDao::queryProviderBackedOutboundFilteredPage
            }
        return query(
            isOutbound,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.category,
            params.customFolderName,
            params.starredOnly,
            params.archiveFilterMode,
            params.archivedThreadIds,
            cursor.timestamp,
            cursor.id,
            cursor.limit,
        )
    }

    private suspend fun invokeFilteredMetadataQuery(
        boundedDao: BoundedMessageQueryDao,
        isAsc: Boolean,
        params: BoundedSqlFilterParams,
        cursor: BoundedPageCursor,
    ): List<MessageMetaEntity> {
        val query =
            if (isAsc) {
                boundedDao::queryProviderBackedFilteredPageAsc
            } else {
                boundedDao::queryProviderBackedFilteredPage
            }
        return query(
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            null,
            params.category,
            params.customFolderName,
            params.starredOnly,
            params.archiveFilterMode,
            params.archivedThreadIds,
            cursor.timestamp,
            cursor.id,
            cursor.limit,
        )
    }

    private suspend fun invokeOutboundWithBodyQuery(
        boundedDao: BoundedMessageQueryDao,
        isAsc: Boolean,
        isOutbound: Boolean,
        params: BoundedSqlFilterParams,
        cursor: BoundedPageCursor,
    ): List<ProviderBackedSearchRow> {
        val query =
            if (isAsc) {
                OutboundWithBodyPageQuery(boundedDao::queryProviderBackedOutboundFilteredWithBodyPageAsc)
            } else {
                OutboundWithBodyPageQuery(boundedDao::queryProviderBackedOutboundFilteredWithBodyPage)
            }
        return query(
            isOutbound,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.amountOnly,
            params.linksOnly,
            params.category,
            params.customFolderName,
            params.starredOnly,
            params.archiveFilterMode,
            params.archivedThreadIds,
            cursor.timestamp,
            cursor.id,
            cursor.limit,
        )
    }

    private suspend fun invokeFilteredWithBodyQuery(
        boundedDao: BoundedMessageQueryDao,
        isAsc: Boolean,
        params: BoundedSqlFilterParams,
        cursor: BoundedPageCursor,
    ): List<ProviderBackedSearchRow> {
        val query =
            if (isAsc) {
                FilteredWithBodyPageQuery(boundedDao::queryProviderBackedFilteredWithBodyPageAsc)
            } else {
                FilteredWithBodyPageQuery(boundedDao::queryProviderBackedFilteredWithBodyPage)
            }
        return query(
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            null,
            params.amountOnly,
            params.linksOnly,
            params.category,
            params.customFolderName,
            params.starredOnly,
            params.archiveFilterMode,
            params.archivedThreadIds,
            cursor.timestamp,
            cursor.id,
            cursor.limit,
        )
    }

    private suspend fun invokeArchivedThreadsMetadataQuery(
        query: ArchivedThreadsMetadataPageQuery,
        params: BoundedSqlFilterParams,
        cursorTimestamp: Long?,
        cursorId: Long,
        limit: Int,
    ): List<MessageMetaEntity> =
        query(
            params.archivedThreadIds,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.isOutbound,
            params.category,
            params.customFolderName,
            params.starredOnly,
            cursorTimestamp,
            cursorId,
            limit,
        )

    private suspend fun invokeArchivedThreadsWithBodyQuery(
        query: ArchivedThreadsWithBodyPageQuery,
        params: BoundedSqlFilterParams,
        cursorTimestamp: Long?,
        cursorId: Long,
        limit: Int,
    ): List<ProviderBackedSearchRow> =
        query(
            params.archivedThreadIds,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.isOutbound,
            params.amountOnly,
            params.linksOnly,
            params.category,
            params.customFolderName,
            params.starredOnly,
            cursorTimestamp,
            cursorId,
            limit,
        )

    private suspend fun invokeThreadFtsWithBodyQuery(
        boundedDao: BoundedMessageQueryDao,
        isAsc: Boolean,
        threadId: Long,
        ftsQuery: String,
        params: BoundedSqlFilterParams,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        limit: Int,
    ): List<ProviderBackedSearchRow> {
        val query =
            if (isAsc) {
                ThreadFtsWithBodyPageQuery(boundedDao::searchProviderBackedThreadFtsWithBodyPageAsc)
            } else {
                ThreadFtsWithBodyPageQuery(boundedDao::searchProviderBackedThreadFtsWithBodyPageDesc)
            }
        return query(
            threadId,
            ftsQuery,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.isOutbound,
            params.amountOnly,
            params.linksOnly,
            params.category,
            params.customFolderName,
            params.starredOnly,
            cursorTimestamp,
            cursorMetaId,
            limit,
        )
    }

    private suspend fun invokeThreadFilteredWithBodyQuery(
        query: ThreadFilteredWithBodyPageQuery,
        threadId: Long,
        params: BoundedSqlFilterParams,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
        limit: Int,
    ): List<ProviderBackedSearchRow> =
        query(
            threadId,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.isOutbound,
            params.amountOnly,
            params.linksOnly,
            params.category,
            params.customFolderName,
            params.starredOnly,
            cursorTimestamp,
            cursorMetaId,
            limit,
        )

    private suspend fun invokeThreadsBatchFtsWithBodyQuery(
        query: ThreadsBatchFtsWithBodyQuery,
        threadIds: List<Long>,
        ftsQuery: String,
        params: BoundedSqlFilterParams,
        limit: Int,
    ): List<ProviderBackedSearchRow> =
        query(
            threadIds,
            ftsQuery,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.isOutbound,
            params.amountOnly,
            params.linksOnly,
            params.category,
            params.customFolderName,
            params.starredOnly,
            limit,
        )

    private suspend fun invokeThreadsBatchFilteredWithBodyQuery(
        query: ThreadsBatchFilteredWithBodyQuery,
        threadIds: List<Long>,
        params: BoundedSqlFilterParams,
        limit: Int,
    ): List<ProviderBackedSearchRow> =
        query(
            threadIds,
            params.minTimestampMillis,
            params.maxTimestampMillis,
            params.simSlot,
            params.hasFallbackSubIds,
            params.fallbackSubIds,
            params.hasExcludedVaultAddresses,
            params.excludedVaultAddresses,
            params.attachmentsOnly,
            params.imagesOnly,
            params.unreadOnly,
            params.contactFilterPattern,
            params.isOutbound,
            params.amountOnly,
            params.linksOnly,
            params.category,
            params.customFolderName,
            params.starredOnly,
            limit,
        )

    private data class BoundedScanCursorState(
        var cursorTimestamp: Long?,
        var cursorMetaId: Long,
        var hasMore: Boolean = false,
        var nextCursorTimestamp: Long? = null,
        var nextCursorMetaId: Long? = null,
    )

    private inline fun <T> advanceBoundedCursor(
        rawPage: List<T>,
        lastProcessedIndex: Int,
        pageSize: Int,
        collectedSize: Int,
        scannedPages: Int,
        maxScannedPages: Int,
        state: BoundedScanCursorState,
        exhausted: Boolean = rawPage.size < pageSize,
        timestampOf: (T) -> Long,
        tieBreakerIdOf: (T) -> Long,
    ): Boolean {
        if (lastProcessedIndex in 0 until rawPage.lastIndex) {
            val stoppedAt = rawPage[lastProcessedIndex]
            state.hasMore = true
            state.nextCursorTimestamp = timestampOf(stoppedAt)
            state.nextCursorMetaId = tieBreakerIdOf(stoppedAt)
            return false
        }
        if (exhausted) return false
        val last = rawPage.last()
        val lastTimestamp = timestampOf(last)
        val lastTieBreakerId = tieBreakerIdOf(last)
        if (state.cursorTimestamp == lastTimestamp && state.cursorMetaId == lastTieBreakerId) {
            return false
        }
        state.cursorTimestamp = lastTimestamp
        state.cursorMetaId = lastTieBreakerId
        if (collectedSize >= pageSize || scannedPages >= maxScannedPages) {
            state.hasMore = true
            state.nextCursorTimestamp = state.cursorTimestamp
            state.nextCursorMetaId = state.cursorMetaId
            return false
        }
        return true
    }

    @Suppress("LongMethod")
    private suspend fun executeBoundedRowSearch(
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        pageSize: Int,
        initialCursorTimestampMillis: Long?,
        initialCursorMessageMetaId: Long,
        maxScannedPages: Int,
        fetchPage: suspend (
            params: BoundedSqlFilterParams,
            cursorTimestamp: Long?,
            cursorMetaId: Long,
        ) -> List<ProviderBackedSearchRow>,
    ): SearchQueryResults {
        val params =
            buildBoundedSqlFilterParams(
                filters = filters,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                slotBySubId = slotBySubId,
                vaultSnapshot = vaultSnapshot,
                archivedThreadIndex = archivedThreadIndex,
            )
        val resolvedAmountFilter = resolveAmountFilter(filters)
        val collected = ArrayList<MessageMetaRecord>(pageSize)
        val savedStatusCache = HashMap<String, Boolean>()
        val scanState = BoundedScanCursorState(initialCursorTimestampMillis, initialCursorMessageMetaId)
        var scannedPages = 0

        while (collected.size < pageSize && scannedPages < maxScannedPages) {
            scannedPages++
            val rawPage = fetchPage(params, scanState.cursorTimestamp, scanState.cursorMetaId)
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
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    vaultSnapshot = vaultSnapshot,
                    resolvedAmountFilter = resolvedAmountFilter,
                    pageSize = pageSize,
                    collected = collected,
                )
            if (!advanceBoundedCursor(
                    rawPage = rawPage,
                    lastProcessedIndex = lastProcessedIndex,
                    pageSize = pageSize,
                    collectedSize = collected.size,
                    scannedPages = scannedPages,
                    maxScannedPages = maxScannedPages,
                    state = scanState,
                    timestampOf = { it.meta.timestampMillis },
                    tieBreakerIdOf = { it.meta.messageMetaId },
                )
            ) {
                break
            }
        }

        return SearchQueryResults(
            records = collected,
            categoriesByMetaId = loadCategoriesByMetaId(collected),
            archivedMetaIds = computeArchivedMetaIds(collected, archivedThreadIndex),
            hasMore = scanState.hasMore,
            nextCursorTimestampMillis = scanState.nextCursorTimestamp,
            nextCursorMessageMetaId = scanState.nextCursorMetaId,
        )
    }

    private fun requiresGroupedKotlinReconciliation(
        filters: SearchFilterCriteria,
        params: BoundedSqlFilterParams,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
    ): Boolean =
        filters.hasAmountFilter ||
            filters.linksOnly ||
            filters.mediaFilter == SearchMediaFilter.VIDEOS ||
            filters.senderTypeFilter != SearchSenderTypeFilter.ANY ||
            filters.draftsOnly ||
            filters.failedOnly ||
            (filters.contactFilter.isNotBlank() && params.contactFilterPattern == null) ||
            vaultSnapshot.vaultedNormalizedAddresses.size > BoundedMessageQueryDao.MAX_SQL_EXCLUDED_VAULT_ADDRESSES ||
            (filters.archiveFilter != SearchArchiveFilter.ALL && archivedThreadIndex.hasLegacySenderKeys)

    @Suppress("LongMethod")
    private suspend fun executeBoundedGroupedSearch(
        boundedDao: BoundedMessageQueryDao,
        ftsMatchExpression: String?,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        pageSize: Int,
        initialCursorTimestampMillis: Long?,
        initialCursorThreadId: Long,
        maxScannedPages: Int,
    ): SearchQueryResults {
        val params =
            buildBoundedSqlFilterParams(
                filters = filters,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                slotBySubId = slotBySubId,
                vaultSnapshot = vaultSnapshot,
                archivedThreadIndex = archivedThreadIndex,
            )
        val needsReconciliation =
            requiresGroupedKotlinReconciliation(filters, params, vaultSnapshot, archivedThreadIndex)
        val resolvedAmountFilter = resolveAmountFilter(filters)
        val collected = ArrayList<ConversationSearchGroup>(pageSize)
        val savedStatusCache = HashMap<String, Boolean>()
        val scanState = BoundedScanCursorState(initialCursorTimestampMillis, initialCursorThreadId)
        var scannedPages = 0

        while (collected.size < pageSize && scannedPages < maxScannedPages) {
            val remainingBudget = (maxScannedPages - scannedPages).coerceAtLeast(1)
            val fetchResult =
                fetchBoundedGroupedSearchPage(
                    boundedDao = boundedDao,
                    ftsMatchExpression = ftsMatchExpression,
                    params = params,
                    sortOrder = filters.sortOrder,
                    cursorTimestamp = scanState.cursorTimestamp,
                    cursorThreadId = scanState.cursorMetaId,
                    pageSize = pageSize,
                    remainingScanBudget = remainingBudget,
                )
            scannedPages += fetchResult.chunksScanned
            val rawPage = fetchResult.rows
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
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    vaultSnapshot = vaultSnapshot,
                    resolvedAmountFilter = resolvedAmountFilter,
                    pageSize = pageSize,
                    collected = collected,
                )
            if (!advanceBoundedCursor(
                    rawPage = rawPage,
                    lastProcessedIndex = lastProcessedIndex,
                    exhausted = fetchResult.exhausted,
                    pageSize = pageSize,
                    collectedSize = collected.size,
                    scannedPages = scannedPages,
                    maxScannedPages = maxScannedPages,
                    state = scanState,
                    timestampOf = { it.groupTimestampMillis },
                    tieBreakerIdOf = { it.representative.threadId },
                )
            ) {
                break
            }
        }

        val representatives = collected.map { it.representative }
        val categoriesByMetaId = loadCategoriesByMetaId(representatives)
        val enrichedGroups =
            collected.map { group ->
                group.copy(
                    representativeCategory = categoriesByMetaId[group.representative.messageMetaId],
                    isArchived = archivedThreadIndex.isArchived(group.threadId, group.representative.address),
                )
            }
        return SearchQueryResults(
            records = emptyList(),
            categoriesByMetaId = categoriesByMetaId,
            archivedMetaIds = computeArchivedMetaIds(representatives, archivedThreadIndex),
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
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        resolvedAmountFilter: ResolvedAmountFilter? = resolveAmountFilter(filters),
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
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    vaultSnapshot = vaultSnapshot,
                )
            } else {
                emptyMap()
            }
        var lastProcessedIndex = -1
        for (index in rawPage.indices) {
            lastProcessedIndex = index
            val row = rawPage[index]
            if (row.representative.storageState != MessageStorageState.PROVIDER_BACKED) continue
            if (isExcludedByVault(row.representative, vaultSnapshot)) continue
            val threadId = row.representative.threadId
            if (isExcludedByArchiveFilter(filters.archiveFilter, threadId, row.representative.address, archivedThreadIndex)) {
                continue
            }
            val group =
                if (!needsReconciliation) {
                    ConversationSearchGroup(
                        threadId = threadId,
                        representative = enrichResolvedSimSlot(row.representative.toDomainModel(), slotBySubId),
                        matchCount = row.matchCount,
                        isArchived = archivedThreadIndex.isArchived(threadId, row.representative.address),
                    )
                } else if (
                    isExcludedByDraftOnlyFilter(filters, threadId, draftThreadIndex) ||
                    isExcludedByFailedOnlyFilter(filters, threadId, failedThreadIndex)
                ) {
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
                            failedThreadIndex = failedThreadIndex,
                            archivedThreadIndex = archivedThreadIndex,
                            vaultSnapshot = vaultSnapshot,
                            resolvedAmountFilter = resolvedAmountFilter,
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
                            failedThreadIndex = failedThreadIndex,
                            archivedThreadIndex = archivedThreadIndex,
                            vaultSnapshot = vaultSnapshot,
                            resolvedAmountFilter = resolvedAmountFilter,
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
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
    ): List<List<Long>> {
        val chunks = ArrayList<List<Long>>()
        var currentChunk = ArrayList<Long>()
        var currentRowBudget = 0
        val seenThreadIds = HashSet<Long>(rawPage.size)

        for (row in rawPage) {
            if (
                !isEligibleForBatchedReconciliation(
                    row = row,
                    seenThreadIds = seenThreadIds,
                    filters = filters,
                    draftThreadIndex = draftThreadIndex,
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    vaultSnapshot = vaultSnapshot,
                )
            ) {
                continue
            }
            val threadId = row.representative.threadId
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

    private fun isEligibleForBatchedReconciliation(
        row: ProviderBackedConversationSearchRow,
        seenThreadIds: MutableSet<Long>,
        filters: SearchFilterCriteria,
        draftThreadIndex: DraftThreadIndex,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
    ): Boolean {
        if (row.representative.storageState != MessageStorageState.PROVIDER_BACKED) return false
        if (isExcludedByVault(row.representative, vaultSnapshot)) return false
        val threadId = row.representative.threadId
        if (!seenThreadIds.add(threadId)) return false
        if (isExcludedByArchiveFilter(filters.archiveFilter, threadId, row.representative.address, archivedThreadIndex)) return false
        if (isExcludedByDraftOnlyFilter(filters, threadId, draftThreadIndex)) return false
        if (isExcludedByFailedOnlyFilter(filters, threadId, failedThreadIndex)) return false
        return row.matchCount <= BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT
    }

    private suspend fun loadBatchedReconciliationRows(
        boundedDao: BoundedMessageQueryDao,
        rawPage: List<ProviderBackedConversationSearchRow>,
        ftsMatchExpression: String?,
        params: BoundedSqlFilterParams,
        filters: SearchFilterCriteria,
        savedStatusCache: MutableMap<String, Boolean>,
        draftThreadIndex: DraftThreadIndex,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
    ): Map<Long, List<ProviderBackedSearchRow>> {
        val threadChunks =
            buildBatchedCandidateThreadChunks(
                rawPage = rawPage,
                filters = filters,
                draftThreadIndex = draftThreadIndex,
                failedThreadIndex = failedThreadIndex,
                archivedThreadIndex = archivedThreadIndex,
                vaultSnapshot = vaultSnapshot,
            )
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
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        resolvedAmountFilter: ResolvedAmountFilter? = resolveAmountFilter(filters),
        accumulator: ReconciledThreadAccumulator,
    ) {
        for (row in rows) {
            if (row.meta.storageState != MessageStorageState.PROVIDER_BACKED) continue
            if (isExcludedByVault(row.meta, vaultSnapshot)) continue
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
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    resolvedAmountFilter = resolvedAmountFilter,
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

    private fun isExcludedByFailedOnlyFilter(
        filters: SearchFilterCriteria,
        threadId: Long,
        failedThreadIndex: FailedThreadIndex,
    ): Boolean {
        if (!filters.failedOnly || threadId <= 0L) return false
        return threadId !in failedThreadIndex.threadIds && failedThreadIndex.addressOnlyTargets.isEmpty()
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
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        resolvedAmountFilter: ResolvedAmountFilter? = resolveAmountFilter(filters),
    ): ConversationSearchGroup? {
        if (
            isExcludedByDraftOnlyFilter(filters, threadId, draftThreadIndex) ||
            isExcludedByFailedOnlyFilter(filters, threadId, failedThreadIndex)
        ) {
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
                failedThreadIndex = failedThreadIndex,
                archivedThreadIndex = archivedThreadIndex,
                vaultSnapshot = vaultSnapshot,
                resolvedAmountFilter = resolvedAmountFilter,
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

    private suspend fun executeBoundedCustomFolderSearch(
        boundedDao: BoundedMessageQueryDao,
        customFolderName: String,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        pageSize: Int,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = defaultCursorId(filters.sortOrder),
        cursorThreadId: Long = defaultCursorId(filters.sortOrder),
    ): SearchQueryResults {
        val canonicalIds = loadAuditCanonicalIdsForCustomFolder(boundedDao, customFolderName)
        return executeBoundedCanonicalIdSearch(
            canonicalIds = canonicalIds,
            boundedDao = boundedDao,
            filters = filters,
            minTimestampMillis = minTimestampMillis,
            maxTimestampMillis = maxTimestampMillis,
            slotBySubId = slotBySubId,
            draftThreadIndex = draftThreadIndex,
            failedThreadIndex = failedThreadIndex,
            archivedThreadIndex = archivedThreadIndex,
            vaultSnapshot = vaultSnapshot,
            pageSize = pageSize,
            cursorTimestampMillis = cursorTimestampMillis,
            cursorMessageMetaId = cursorMessageMetaId,
            cursorThreadId = cursorThreadId,
            fixedCustomFolderName = customFolderName,
        )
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

    private suspend fun executeBoundedStarredSearch(
        boundedDao: BoundedMessageQueryDao,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        pageSize: Int,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = defaultCursorId(filters.sortOrder),
        cursorThreadId: Long = defaultCursorId(filters.sortOrder),
    ): SearchQueryResults {
        val starredCanonicalIds = starredMessageDao?.getStarredMessageIds() ?: boundedDao.getStarredCanonicalMessageIds()
        if (starredCanonicalIds.isEmpty()) return SearchQueryResults(emptyList())
        return executeBoundedCanonicalIdSearch(
            canonicalIds = starredCanonicalIds,
            boundedDao = boundedDao,
            filters = filters,
            minTimestampMillis = minTimestampMillis,
            maxTimestampMillis = maxTimestampMillis,
            slotBySubId = slotBySubId,
            draftThreadIndex = draftThreadIndex,
            failedThreadIndex = failedThreadIndex,
            archivedThreadIndex = archivedThreadIndex,
            vaultSnapshot = vaultSnapshot,
            pageSize = pageSize,
            cursorTimestampMillis = cursorTimestampMillis,
            cursorMessageMetaId = cursorMessageMetaId,
            cursorThreadId = cursorThreadId,
            starredMessageIds = starredCanonicalIds.toHashSet(),
        )
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private suspend fun executeBoundedCanonicalIdSearch(
        canonicalIds: List<String>,
        boundedDao: BoundedMessageQueryDao,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        draftThreadIndex: DraftThreadIndex,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        pageSize: Int,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = defaultCursorId(filters.sortOrder),
        cursorThreadId: Long = defaultCursorId(filters.sortOrder),
        fixedCustomFolderName: String? = null,
        starredMessageIds: Set<String> = emptySet(),
    ): SearchQueryResults {
        if (canonicalIds.isEmpty()) return SearchQueryResults(emptyList())
        val (smsIds, mmsIds) = parseCanonicalStarredIds(canonicalIds)
        if (smsIds.isEmpty() && mmsIds.isEmpty()) return SearchQueryResults(emptyList())

        val isGrouped = filters.resultGrouping == SearchResultGrouping.CONVERSATIONS
        val rows =
            fetchBoundedStarredRows(boundedDao, smsIds, mmsIds, requiresFullBody(filters), filters.sortOrder)
                .filter {
                    !isExcludedByVault(it.meta, vaultSnapshot) &&
                        (
                            isGrouped ||
                                matchesSearchCursor(
                                    timestampMillis = it.meta.timestampMillis,
                                    tieBreakerId = it.meta.messageMetaId,
                                    cursorTimestampMillis = cursorTimestampMillis,
                                    cursorTieBreakerId = cursorMessageMetaId,
                                    sortOrder = filters.sortOrder,
                                )
                        )
                }
        if (rows.isEmpty()) return SearchQueryResults(emptyList())

        val domainRecords = rows.map { it.meta.toDomainModel() }
        val categoriesByMetaId = loadCategoriesByMetaId(domainRecords)
        val customFoldersByMetaId =
            if (fixedCustomFolderName != null) {
                domainRecords.associate { it.messageMetaId to fixedCustomFolderName }
            } else {
                loadCustomFoldersByMetaIdIfNeeded(domainRecords, filters.customFolderName)
            }
        val savedStatusByAddress =
            resolveSavedContactStatusIfNeeded(domainRecords.map { it.address }.distinct(), filters.senderTypeFilter)

        val resolvedAmountFilter = resolveAmountFilter(filters)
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
                    starredMessageIds = starredMessageIds,
                    savedStatusByAddress = savedStatusByAddress,
                    draftThreadIndex = draftThreadIndex,
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    resolvedAmountFilter = resolvedAmountFilter,
                )
            if (!matched) continue
            matchedRecords += enrichResolvedSimSlot(record, slotBySubId)
            if (!isGrouped && matchedRecords.size > pageSize) break
        }
        return if (isGrouped) {
            buildGroupedResultsFromMatchedRecords(
                matchedRecords = matchedRecords,
                categoriesByMetaId = categoriesByMetaId,
                archivedThreadIndex = archivedThreadIndex,
                sortOrder = filters.sortOrder,
                pageSize = pageSize,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorThreadId = cursorThreadId,
            )
        } else {
            buildPagedResults(
                matchedUpToPagePlusOne = matchedRecords,
                categoriesByMetaId = categoriesByMetaId,
                archivedThreadIndex = archivedThreadIndex,
                pageSize = pageSize,
            )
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
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex,
        vaultSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
        resolvedAmountFilter: ResolvedAmountFilter? = resolveAmountFilter(filters),
        pageSize: Int,
        collected: MutableList<MessageMetaRecord>,
    ): Int {
        var lastProcessedIndex = -1
        for (index in rawPage.indices) {
            lastProcessedIndex = index
            val row = rawPage[index]
            val entity = row.meta
            if (entity.storageState != MessageStorageState.PROVIDER_BACKED) continue
            if (isExcludedByVault(entity, vaultSnapshot)) continue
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
                    failedThreadIndex = failedThreadIndex,
                    archivedThreadIndex = archivedThreadIndex,
                    resolvedAmountFilter = resolvedAmountFilter,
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
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
        resolvedAmountFilter: ResolvedAmountFilter? = resolveAmountFilter(filters),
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
            failedThreadIndex = failedThreadIndex,
            archivedThreadIndex = archivedThreadIndex,
            resolvedAmountFilter = resolvedAmountFilter,
        )
    }

    @Suppress("CyclomaticComplexMethod")
    internal fun matchesPostFilters(
        record: MessageMetaRecord,
        candidateBody: String,
        filters: SearchFilterCriteria,
        minTimestampMillis: Long?,
        maxTimestampMillis: Long?,
        slotBySubId: Map<Int, Int>,
        savedStatusByAddress: Map<String, Boolean> = emptyMap(),
        draftThreadIndex: DraftThreadIndex = DraftThreadIndex.Empty,
        failedThreadIndex: FailedThreadIndex = FailedThreadIndex.Empty,
        archivedThreadIndex: ArchivedThreadIndex = ArchivedThreadIndex.Empty,
        resolvedAmountFilter: ResolvedAmountFilter? = resolveAmountFilter(filters),
        amountFilterEvaluator: ((String, ResolvedAmountFilter) -> Boolean)? = null,
    ): Boolean {
        if (minTimestampMillis != null && record.timestampMillis < minTimestampMillis) return false
        if (maxTimestampMillis != null && record.timestampMillis > maxTimestampMillis) return false
        if (filters.directionFilter != SearchDirectionFilter.ANY && !matchesDirection(record, filters.directionFilter)) {
            return false
        }
        if (filters.archiveFilter != SearchArchiveFilter.ALL &&
            !matchesArchiveFilter(record, filters.archiveFilter, archivedThreadIndex)
        ) {
            return false
        }
        if (filters.unreadOnly && record.isRead) return false
        if (filters.draftsOnly && !draftThreadIndex.matches(record)) return false
        if (filters.failedOnly && !failedThreadIndex.matches(record)) return false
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
        if (resolvedAmountFilter != null) {
            val amountMatched =
                amountFilterEvaluator?.invoke(candidateBody, resolvedAmountFilter)
                    ?: matchesAmountFilter(candidateBody, resolvedAmountFilter)
            if (!amountMatched) return false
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

    private fun matchesAmountFilter(
        candidateBody: String,
        resolvedAmountFilter: ResolvedAmountFilter,
    ): Boolean =
        SearchAmountParser.hasMatchingCurrencyAmount(
            text = candidateBody,
            minAmount = resolvedAmountFilter.minAmount,
            maxAmount = resolvedAmountFilter.maxAmount,
            requiredCurrencyCode = resolvedAmountFilter.requiredCurrencyCode,
        )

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

    private suspend fun loadFailedThreadIndex(): FailedThreadIndex {
        val summaryDao = database?.inboxThreadSummaryDao() ?: return FailedThreadIndex.Empty
        val summaries =
            runCatching { summaryDao.getAll() }
                .onFailure { error -> if (error is CancellationException) throw error }
                .getOrDefault(emptyList())
        if (summaries.isEmpty()) return FailedThreadIndex.Empty
        val threadIds = HashSet<Long>()
        val addressOnlyTargets = HashSet<String>()
        val allAddresses = HashSet<String>()
        for (summary in summaries) {
            if (summary.failedMessageCount <= 0) continue
            val normalizedAddress = summary.senderAddress.trim().lowercase(Locale.ROOT)
            if (summary.threadId > 0L) {
                threadIds += summary.threadId
                if (normalizedAddress.isNotEmpty()) {
                    allAddresses += normalizedAddress
                }
            } else if (normalizedAddress.isNotEmpty()) {
                addressOnlyTargets += normalizedAddress
                allAddresses += normalizedAddress
            }
        }
        return FailedThreadIndex(
            threadIds = threadIds,
            addressOnlyTargets = addressOnlyTargets,
            allAddresses = allAddresses,
        )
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

    private suspend fun loadArchivedThreadIndex(): ArchivedThreadIndex {
        val dao = threadTriageStateDao ?: return ArchivedThreadIndex.Empty
        val archivedKeys =
            runCatching { dao.getArchivedThreadKeys() }
                .onFailure { error -> if (error is CancellationException) throw error }
                .getOrDefault(emptyList())
        return ArchivedThreadIndex.fromKeys(archivedKeys)
    }

    private fun matchesArchiveFilter(
        record: MessageMetaRecord,
        archiveFilter: SearchArchiveFilter,
        archivedThreadIndex: ArchivedThreadIndex,
    ): Boolean = !isExcludedByArchiveFilter(archiveFilter, record.threadId, record.address, archivedThreadIndex)

    private fun isExcludedByArchiveFilter(
        archiveFilter: SearchArchiveFilter,
        threadId: Long,
        address: String,
        archivedThreadIndex: ArchivedThreadIndex,
    ): Boolean =
        when (archiveFilter) {
            SearchArchiveFilter.ALL -> false
            SearchArchiveFilter.ACTIVE_ONLY -> archivedThreadIndex.isArchived(threadId, address)
            SearchArchiveFilter.ARCHIVED_ONLY -> !archivedThreadIndex.isArchived(threadId, address)
        }

    private fun computeArchivedMetaIds(
        records: List<MessageMetaRecord>,
        archivedThreadIndex: ArchivedThreadIndex,
    ): Set<Long> {
        if (records.isEmpty() || archivedThreadIndex.isEmpty()) return emptySet()
        val archivedIds = HashSet<Long>()
        for (record in records) {
            if (archivedThreadIndex.isArchived(record.threadId, record.address)) {
                archivedIds += record.messageMetaId
            }
        }
        return archivedIds
    }

    internal data class ArchivedThreadIndex(
        val archivedThreadIds: Set<Long> = emptySet(),
        val archivedSenderKeys: Set<String> = emptySet(),
    ) {
        fun isEmpty(): Boolean = archivedThreadIds.isEmpty() && archivedSenderKeys.isEmpty()

        val hasLegacySenderKeys: Boolean
            get() = archivedSenderKeys.isNotEmpty()

        fun isArchived(
            threadId: Long,
            address: String,
        ): Boolean {
            if (isEmpty()) return false
            if (threadId > 0L && threadId in archivedThreadIds) return true
            if (archivedSenderKeys.isEmpty()) return false
            val candidateKeys =
                SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                    threadId = threadId,
                    senderAddress = address,
                    includeSenderKeysWithThreadId = true,
                    includeLowercaseRawSender = true,
                )
            return candidateKeys.any { it in archivedSenderKeys }
        }

        companion object {
            val Empty = ArchivedThreadIndex()

            fun fromKeys(archivedKeys: Collection<String>): ArchivedThreadIndex {
                if (archivedKeys.isEmpty()) return Empty
                val threadIds = HashSet<Long>()
                val senderKeys = HashSet<String>()
                for (key in archivedKeys) {
                    val parsedThreadId =
                        if (key.startsWith(THREAD_KEY_PREFIX)) {
                            key
                                .removePrefix(THREAD_KEY_PREFIX)
                                .toLongOrNull()
                                ?.takeIf { it > 0L && "$THREAD_KEY_PREFIX$it" == key }
                        } else {
                            null
                        }
                    if (parsedThreadId != null) {
                        threadIds += parsedThreadId
                    } else {
                        senderKeys += key
                    }
                }
                return if (threadIds.isEmpty() && senderKeys.isEmpty()) {
                    Empty
                } else {
                    ArchivedThreadIndex(
                        archivedThreadIds = threadIds,
                        archivedSenderKeys = senderKeys,
                    )
                }
            }
        }
    }

    internal data class DraftThreadIndex(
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

    internal data class FailedThreadIndex(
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
            val Empty = FailedThreadIndex()
        }
    }

    companion object {
        const val DEFAULT_SEARCH_PAGE_LIMIT = 200
        const val DEFAULT_THREAD_DRILLDOWN_PAGE_LIMIT = 50
        const val DEFAULT_SUGGESTED_CONTACTS_LIMIT = 10
        const val DEFAULT_MATCHING_CONTACTS_LIMIT = 3
        private const val MAX_SUGGESTED_CONTACTS_LIMIT = 20
        private const val MATCHING_CONTACTS_SCAN_LIMIT = 500
        private const val RECENT_ENRICH_MATCH_POOL_LIMIT = 40
        private const val TIER2_CONTACTS_SEARCH_LIMIT = 25
        private const val TIER2_NORMALIZED_ADDRESS_LIMIT = 25
        private const val TIER2_SQL_FALLBACK_SCAN_LIMIT = BoundedMessageQueryDao.DEFAULT_FALLBACK_SENDER_SCAN_LIMIT
        private const val TIER2_SQL_FALLBACK_RESULT_LIMIT = 20
        private const val MIN_PHONE_DIGIT_MATCH_LENGTH = 2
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
                "thread_triage_state",
                "vaulted_thread_rule",
            )
        private const val APP_METADATA_TABLE = "app_metadata"
        private const val INBOX_THREAD_SUMMARIES_TABLE = "inbox_thread_summaries"
        private val CONTACT_POOL_INVALIDATION_TABLES =
            arrayOf(
                "message_meta",
                "vaulted_thread_rule",
                APP_METADATA_TABLE,
            )
        private const val REPLY_DRAFT_KEY_PREFIX = "reply_draft:"
        private const val REPLY_DRAFT_THREAD_PREFIX = "reply_draft:thread:"
        private const val REPLY_DRAFT_ADDR_PREFIX = "reply_draft:addr:"
        private const val THREAD_KEY_PREFIX = "thread:"
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        private const val AUDIT_QUERY_CHUNK_SIZE = 500
        private const val GROUPED_CANDIDATE_MIN_CHUNK_SIZE = 60
        private const val ASCII_MAX_CODE = 128
        private const val MAX_RECENT_QUERIES = 10
        private const val MMS_VIDEO_MARKER = "mms video"
        private const val VIDEO_MIME_PREFIX = "video/"
        private const val SMS_CANONICAL_PREFIX = "sms:"
        private const val MMS_CANONICAL_PREFIX = "mms:"
        private val FTS_WHITESPACE_REGEX = Regex("\\s+")
        private val FTS_DISALLOWED_TOKEN_CHARS_REGEX = Regex("[^\\p{L}\\p{N}_+-]")
        private val VIDEO_FILE_EXTENSION_REGEX = Regex("""(?i)\b\S+\.(?:mp4|mov|mkv|webm|3gp|m4v)\b""")
        internal val AMOUNT_REGEX: Regex
            get() = SearchAmountParser.AMOUNT_REGEX
        private val LINK_REGEX =
            Regex(
                pattern =
                    """(?i)\b(?:https?://|www\.)\S+|\b[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.(?:com|in|co\.in|org|net|gov\.in|io|app|me|ly)(?:/\S*)?\b""",
            )
    }
}

private typealias ArchivedThreadsMetadataPageQuery =
    suspend (
        List<Long>,
        Long?,
        Long?,
        Int?,
        Boolean,
        List<Int>,
        Boolean,
        List<String>,
        Boolean,
        Boolean,
        Boolean,
        String?,
        Boolean?,
        String?,
        String?,
        Boolean,
        Long?,
        Long,
        Int,
    ) -> List<MessageMetaEntity>

private typealias ArchivedThreadsWithBodyPageQuery =
    suspend (
        List<Long>,
        Long?,
        Long?,
        Int?,
        Boolean,
        List<Int>,
        Boolean,
        List<String>,
        Boolean,
        Boolean,
        Boolean,
        String?,
        Boolean?,
        Boolean,
        Boolean,
        String?,
        String?,
        Boolean,
        Long?,
        Long,
        Int,
    ) -> List<ProviderBackedSearchRow>

private typealias ThreadFilteredWithBodyPageQuery =
    suspend (
        Long,
        Long?,
        Long?,
        Int?,
        Boolean,
        List<Int>,
        Boolean,
        List<String>,
        Boolean,
        Boolean,
        Boolean,
        String?,
        Boolean?,
        Boolean,
        Boolean,
        String?,
        String?,
        Boolean,
        Long?,
        Long,
        Int,
    ) -> List<ProviderBackedSearchRow>

private typealias ThreadsBatchFtsWithBodyQuery =
    suspend (
        List<Long>,
        String,
        Long?,
        Long?,
        Int?,
        Boolean,
        List<Int>,
        Boolean,
        List<String>,
        Boolean,
        Boolean,
        Boolean,
        String?,
        Boolean?,
        Boolean,
        Boolean,
        String?,
        String?,
        Boolean,
        Int,
    ) -> List<ProviderBackedSearchRow>

private typealias ThreadsBatchFilteredWithBodyQuery =
    suspend (
        List<Long>,
        Long?,
        Long?,
        Int?,
        Boolean,
        List<Int>,
        Boolean,
        List<String>,
        Boolean,
        Boolean,
        Boolean,
        String?,
        Boolean?,
        Boolean,
        Boolean,
        String?,
        String?,
        Boolean,
        Int,
    ) -> List<ProviderBackedSearchRow>
