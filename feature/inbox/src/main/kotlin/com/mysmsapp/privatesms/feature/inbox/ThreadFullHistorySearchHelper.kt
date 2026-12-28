package com.mysmsapp.privatesms.feature.inbox

import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale

internal data class ThreadSearchHit(
    val messageId: String,
    val timestampEpochMs: Long,
    val snippet: String = "",
    val senderAddress: String = "",
    val isOutbound: Boolean = false,
) {
    fun toResultItem(): ThreadSearchResultItem =
        ThreadSearchResultItem(
            messageId = messageId,
            timestampEpochMs = timestampEpochMs,
            snippet = snippet,
            senderAddress = senderAddress,
            isOutbound = isOutbound,
        )
}

internal data class IndexedThreadSearchCursor(
    val timestampMillis: Long,
    val messageMetaId: Long,
)

internal data class ThreadFullHistorySearchRequest(
    val threadId: Long,
    val fallbackAddress: String,
    val query: String,
    val inMemoryMessages: List<EvaluatedSmsMessage>,
    val oldestLoadedCursor: ThreadMessageCursor?,
    val hasMoreOlderMessages: Boolean,
    val pageSize: Int = TelephonyThreadRepository.DEFAULT_THREAD_PAGE_SIZE,
    val telephonyStartCursor: ThreadMessageCursor? = oldestLoadedCursor,
    val indexedStartCursor: IndexedThreadSearchCursor? = null,
    val includeInMemory: Boolean = true,
    val includeIndexed: Boolean = true,
    val isBaselineHydrationVerified: Boolean = false,
    val indexedPageLimit: Int = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
    val maxIndexedPages: Int = ThreadFullHistorySearchHelper.DEFAULT_MAX_INDEXED_PAGES,
    val maxTelephonyScanPages: Int = ThreadFullHistorySearchHelper.DEFAULT_MAX_TELEPHONY_SCAN_PAGES,
    val outboundMessageIds: Set<String> = emptySet(),
    val isOutboundFilter: Boolean? = null,
    val senderNormalizedAddressFilter: String? = null,
    val minTimestampMillis: Long? = null,
    val maxTimestampMillis: Long? = null,
    val isVaultOwnedThread: Boolean = false,
) {
    val hasActiveFilters: Boolean
        get() =
            isOutboundFilter != null ||
                !senderNormalizedAddressFilter.isNullOrEmpty() ||
                minTimestampMillis != null ||
                maxTimestampMillis != null
}

internal data class ThreadFullHistorySearchResult(
    val matchIds: List<String>,
    val isTruncated: Boolean = false,
    val nextTelephonyScanCursor: ThreadMessageCursor? = null,
    val nextIndexedScanCursor: IndexedThreadSearchCursor? = null,
    val matchTimestampsById: Map<String, Long> = emptyMap(),
    val hits: List<ThreadSearchHit> = emptyList(),
)

private data class IndexedSubstringScanResult(
    val hits: List<ThreadSearchHit>,
    val isTruncated: Boolean,
    val nextCursor: IndexedThreadSearchCursor? = null,
    val failed: Boolean = false,
)

private data class TelephonyScanResult(
    val hits: List<ThreadSearchHit>,
    val isTruncated: Boolean,
    val nextCursor: ThreadMessageCursor?,
)

internal object ThreadFullHistorySearchHelper {
    internal const val DEFAULT_MAX_INDEXED_PAGES = 10
    internal const val DEFAULT_MAX_TELEPHONY_SCAN_PAGES = 20

    fun buildSubstringLikePattern(rawQuery: String): String? {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return null
        return BoundedMessageQueryDao.buildEscapedLikePattern(trimmed)
    }

    suspend fun searchFullThreadHistoryWithMetadata(
        request: ThreadFullHistorySearchRequest,
        boundedMessageQueryDao: BoundedMessageQueryDao?,
        telephonyThreadRepository: TelephonyThreadRepository,
    ): ThreadFullHistorySearchResult {
        val trimmed = request.query.trim()
        if (trimmed.isEmpty() && !request.hasActiveFilters) {
            return ThreadFullHistorySearchResult(matchIds = emptyList())
        }

        val inMemoryHits =
            if (request.includeInMemory) collectInMemoryHits(request, trimmed) else emptyList()
        if (request.isVaultOwnedThread) {
            val merged = mergeAndDeduplicateHits(inMemoryHits)
            return ThreadFullHistorySearchResult(
                matchIds = merged.matchIds,
                matchTimestampsById = merged.timestampsById,
                hits = merged.hits,
            )
        }
        val offlineResult =
            if (request.includeIndexed) {
                queryOfflineSubstringHits(request, trimmed, boundedMessageQueryDao)
            } else {
                IndexedSubstringScanResult(hits = emptyList(), isTruncated = false)
            }

        val shouldRunTelephonyFallback =
            request.hasMoreOlderMessages &&
                request.telephonyStartCursor != null &&
                shouldFallbackToTelephony(request, request.telephonyStartCursor, boundedMessageQueryDao, offlineResult.failed)

        val telephonyResult =
            if (shouldRunTelephonyFallback) {
                scanOlderTelephonyPages(request, requireNotNull(request.telephonyStartCursor), trimmed, telephonyThreadRepository)
            } else {
                TelephonyScanResult(hits = emptyList(), isTruncated = false, nextCursor = null)
            }

        val merged = mergeAndDeduplicateHits(inMemoryHits, offlineResult.hits, telephonyResult.hits)
        return ThreadFullHistorySearchResult(
            matchIds = merged.matchIds,
            isTruncated = offlineResult.isTruncated || telephonyResult.isTruncated,
            nextTelephonyScanCursor = telephonyResult.nextCursor,
            nextIndexedScanCursor = offlineResult.nextCursor,
            matchTimestampsById = merged.timestampsById,
            hits = merged.hits,
        )
    }

    internal fun mergeAndDeduplicateHitsWithTimestamps(vararg hitLists: List<ThreadSearchHit>): Pair<List<String>, Map<String, Long>> {
        val merged = mergeAndDeduplicateHits(*hitLists)
        return merged.matchIds to merged.timestampsById
    }

    internal fun mergeAndDeduplicateHits(vararg hitLists: List<ThreadSearchHit>): MergedThreadSearchHits {
        val byId = LinkedHashMap<String, ThreadSearchHit>()
        for (list in hitLists) {
            for (hit in list) {
                val existing = byId[hit.messageId]
                byId[hit.messageId] =
                    if (existing == null) {
                        hit
                    } else {
                        mergeTwoHits(existing, hit)
                    }
            }
        }
        val sortedHits =
            byId.values.sortedWith(compareBy<ThreadSearchHit> { it.timestampEpochMs }.thenBy { it.messageId })
        val matchIds = sortedHits.map { it.messageId }
        val timestampsById = LinkedHashMap<String, Long>(sortedHits.size)
        for (hit in sortedHits) {
            timestampsById[hit.messageId] = hit.timestampEpochMs
        }
        return MergedThreadSearchHits(
            matchIds = matchIds,
            timestampsById = timestampsById,
            hits = sortedHits,
        )
    }

    private fun collectInMemoryHits(
        request: ThreadFullHistorySearchRequest,
        trimmedQuery: String,
    ): List<ThreadSearchHit> {
        val lowerQuery = trimmedQuery.lowercase(Locale.ROOT)
        val filterBounds =
            ThreadSearchFilterBounds(
                isOutbound = request.isOutboundFilter,
                senderNormalizedAddress = request.senderNormalizedAddressFilter,
                minTimestampMillis = request.minTimestampMillis,
                maxTimestampMillis = request.maxTimestampMillis,
            )
        return request.inMemoryMessages
            .asSequence()
            .filter { message ->
                val isOutbound = message.sms.messageId in request.outboundMessageIds
                (
                    lowerQuery.isEmpty() ||
                        message.sms.body
                            .lowercase(Locale.ROOT)
                            .contains(lowerQuery)
                ) &&
                    matchesThreadSearchFilterBounds(
                        isOutbound = isOutbound,
                        senderAddress = message.sms.sender,
                        timestampEpochMs = message.sms.timestampEpochMs,
                        bounds = filterBounds,
                    )
            }.map { message ->
                ThreadSearchHit(
                    messageId = message.sms.messageId,
                    timestampEpochMs = message.sms.timestampEpochMs,
                    snippet = buildBoundedThreadSearchSnippet(message.sms.body, trimmedQuery),
                    senderAddress = message.sms.sender,
                    isOutbound = message.sms.messageId in request.outboundMessageIds,
                )
            }.toList()
    }

    private suspend fun queryOfflineSubstringHits(
        request: ThreadFullHistorySearchRequest,
        trimmedQuery: String,
        boundedMessageQueryDao: BoundedMessageQueryDao?,
    ): IndexedSubstringScanResult {
        val dao = boundedMessageQueryDao ?: return EMPTY_INDEXED_SCAN_RESULT
        val likePattern = buildSubstringLikePattern(trimmedQuery)
        if (!canRunIndexedScan(likePattern, request)) {
            return EMPTY_INDEXED_SCAN_RESULT
        }
        val threadScope =
            ThreadSubstringScope(
                threadId = request.threadId,
                normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(request.fallbackAddress.trim()),
            )
        return scanIndexedSubstringPages(dao, likePattern, threadScope, request, trimmedQuery)
    }

    private fun canRunIndexedScan(
        likePattern: String?,
        request: ThreadFullHistorySearchRequest,
    ): Boolean = likePattern != null || request.hasActiveFilters

    private suspend fun scanIndexedSubstringPages(
        dao: BoundedMessageQueryDao,
        likePattern: String?,
        threadScope: ThreadSubstringScope,
        request: ThreadFullHistorySearchRequest,
        trimmedQuery: String,
    ): IndexedSubstringScanResult {
        val pageLimit = request.indexedPageLimit.coerceAtLeast(1)
        val hits = ArrayList<ThreadSearchHit>()
        var cursorTimestamp = request.indexedStartCursor?.timestampMillis
        var cursorMetaId = request.indexedStartCursor?.messageMetaId ?: Long.MAX_VALUE
        var pagesRemaining = request.maxIndexedPages.coerceAtLeast(1)
        var continuationCursor: IndexedThreadSearchCursor? = null
        var queryFailed = false

        while (pagesRemaining-- > 0) {
            currentCoroutineContext().ensureActive()
            val page =
                fetchThreadSubstringPageSafely(
                    dao = dao,
                    likePattern = likePattern,
                    threadScope = threadScope,
                    request = request,
                    cursorTimestamp = cursorTimestamp,
                    cursorMetaId = cursorMetaId,
                    limit = pageLimit + 1,
                )
            if (page == null) {
                queryFailed = true
                break
            }
            if (page.isEmpty()) break

            val hasMore = page.size > pageLimit
            val pageRows = if (hasMore) page.take(pageLimit) else page
            appendMatchingSubstringHits(pageRows, request, trimmedQuery, hits)
            if (!hasMore) break
            val nextCursor = pageRows.last().meta.toIndexedSearchCursor()
            if (pagesRemaining == 0) {
                continuationCursor = nextCursor
                break
            }
            cursorTimestamp = nextCursor.timestampMillis
            cursorMetaId = nextCursor.messageMetaId
        }
        return IndexedSubstringScanResult(
            hits = hits,
            isTruncated = continuationCursor != null,
            nextCursor = continuationCursor,
            failed = queryFailed,
        )
    }

    private val EMPTY_INDEXED_SCAN_RESULT = IndexedSubstringScanResult(hits = emptyList(), isTruncated = false)

    private suspend fun scanOlderTelephonyPages(
        request: ThreadFullHistorySearchRequest,
        startCursor: ThreadMessageCursor,
        trimmedQuery: String,
        telephonyThreadRepository: TelephonyThreadRepository,
    ): TelephonyScanResult {
        var cursor = startCursor
        val hits = ArrayList<ThreadSearchHit>()
        var pagesRemaining = request.maxTelephonyScanPages.coerceAtLeast(1)
        var isTruncated = false
        var continuationCursor: ThreadMessageCursor? = null
        val filterBounds =
            ThreadSearchFilterBounds(
                isOutbound = request.isOutboundFilter,
                senderNormalizedAddress = request.senderNormalizedAddressFilter,
                minTimestampMillis = request.minTimestampMillis,
                maxTimestampMillis = request.maxTimestampMillis,
            )

        while (pagesRemaining-- > 0) {
            currentCoroutineContext().ensureActive()
            val page = fetchTelephonySearchPageSafely(request, cursor, trimmedQuery, telephonyThreadRepository) ?: break
            page.matches
                .asSequence()
                .filter { match ->
                    matchesThreadSearchFilterBounds(
                        isOutbound = match.isOutbound,
                        senderAddress = match.address,
                        timestampEpochMs = match.timestampEpochMs,
                        bounds = filterBounds,
                    )
                }.forEach { match ->
                    hits +=
                        ThreadSearchHit(
                            messageId = match.stableMessageId,
                            timestampEpochMs = match.timestampEpochMs,
                            snippet = buildBoundedThreadSearchSnippet(match.body, trimmedQuery),
                            senderAddress = match.address,
                            isOutbound = match.isOutbound,
                        )
                }

            val nextCursor = page.nextCursor
            val isAdvancing =
                nextCursor != null &&
                    nextCursor != cursor &&
                    cursor.isStrictlyAfter(nextCursor.timestampEpochMs, nextCursor.providerId, nextCursor.isMms)
            val reachedMinTimestamp =
                request.minTimestampMillis != null && nextCursor != null && nextCursor.timestampEpochMs < request.minTimestampMillis
            if (!page.hasMoreOlder || !isAdvancing || reachedMinTimestamp) break
            cursor = requireNotNull(nextCursor)
            if (pagesRemaining == 0) {
                isTruncated = true
                continuationCursor = cursor
            }
        }
        return TelephonyScanResult(hits = hits, isTruncated = isTruncated, nextCursor = continuationCursor)
    }

    private suspend fun fetchTelephonySearchPageSafely(
        request: ThreadFullHistorySearchRequest,
        cursor: ThreadMessageCursor,
        trimmedQuery: String,
        telephonyThreadRepository: TelephonyThreadRepository,
    ) = runCatching {
        telephonyThreadRepository.searchSmsMatchesForThread(
            threadId = request.threadId,
            fallbackAddress = request.fallbackAddress,
            query = trimmedQuery,
            beforeCursor = cursor,
            limit = request.pageSize,
        )
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
}

internal data class MergedThreadSearchHits(
    val matchIds: List<String>,
    val timestampsById: Map<String, Long>,
    val hits: List<ThreadSearchHit>,
)

internal fun matchesThreadSearchFilterBounds(
    isOutbound: Boolean,
    senderAddress: String,
    timestampEpochMs: Long,
    bounds: ThreadSearchFilterBounds,
): Boolean {
    if (bounds.isOutbound != null && isOutbound != bounds.isOutbound) return false
    val targetSender = bounds.senderNormalizedAddress?.takeIf { it.isNotEmpty() }
    if (targetSender != null && SenderAddressNormalizer.DEFAULT.normalize(senderAddress) != targetSender) {
        return false
    }
    if (bounds.minTimestampMillis != null && timestampEpochMs < bounds.minTimestampMillis) return false
    if (bounds.maxTimestampMillis != null && timestampEpochMs > bounds.maxTimestampMillis) return false
    return true
}

private fun mergeTwoHits(
    existing: ThreadSearchHit,
    candidate: ThreadSearchHit,
): ThreadSearchHit {
    val earliestTs = minOf(existing.timestampEpochMs, candidate.timestampEpochMs)
    val snippet = existing.snippet.ifBlank { candidate.snippet }
    val senderAddress = existing.senderAddress.ifBlank { candidate.senderAddress }
    val isOutbound = existing.isOutbound || candidate.isOutbound
    return existing.copy(
        timestampEpochMs = earliestTs,
        snippet = snippet,
        senderAddress = senderAddress,
        isOutbound = isOutbound,
    )
}

internal fun mergeLoadedThreadMatchIds(
    existingMatchIds: List<String>,
    evaluatedMessages: List<EvaluatedSmsMessage>,
    query: String,
    outboundMessageIds: Set<String> = emptySet(),
    filterBounds: ThreadSearchFilterBounds = ThreadSearchFilterBounds(),
): List<String> {
    val trimmed = query.trim()
    if (trimmed.isEmpty() && !filterBounds.hasActiveFilters) return emptyList()
    val inMemoryMatches =
        computeThreadSearchMatchIds(
            messages = evaluatedMessages,
            query = trimmed,
            outboundMessageIds = outboundMessageIds,
            filterBounds = filterBounds,
        )
    if (existingMatchIds.isEmpty()) return inMemoryMatches
    val timestampById = evaluatedMessages.associate { it.sms.messageId to it.sms.timestampEpochMs }
    val seen = LinkedHashSet<String>()
    val result = ArrayList<String>(existingMatchIds.size + inMemoryMatches.size)
    for (id in existingMatchIds) {
        if (seen.add(id)) result += id
    }
    for (id in inMemoryMatches) {
        if (seen.add(id)) result += id
    }
    return if (result.all { it in timestampById }) {
        result.sortedWith(compareBy<String> { timestampById[it] ?: 0L }.thenBy { it })
    } else {
        result
    }
}

internal fun hasLoadedRecordWithId(
    records: List<ThreadSmsRecord>,
    messageId: String,
): Boolean = records.any { it.stableMessageId == messageId }

private fun appendMatchingSubstringHits(
    pageRows: List<ProviderBackedSearchRow>,
    request: ThreadFullHistorySearchRequest,
    trimmedQuery: String,
    destination: MutableList<ThreadSearchHit>,
) {
    pageRows
        .asSequence()
        .filter { matchesActiveProviderBackedThread(it.meta, request.threadId, request.fallbackAddress) }
        .mapNotNull { row ->
            val entity = row.meta
            entity.toCanonicalStableMessageIdOrNull()?.let { stableId ->
                val rawBody = row.searchableBody?.takeIf { it.isNotBlank() } ?: entity.previewSummary
                ThreadSearchHit(
                    messageId = stableId,
                    timestampEpochMs = entity.timestampMillis,
                    snippet = buildBoundedThreadSearchSnippet(rawBody, trimmedQuery),
                    senderAddress = entity.address,
                    isOutbound = entity.isOutbound == true,
                )
            }
        }.toCollection(destination)
}

private fun matchesActiveProviderBackedThread(
    entity: MessageMetaEntity,
    threadId: Long,
    fallbackAddress: String,
): Boolean {
    if (entity.storageState != MessageStorageState.PROVIDER_BACKED) return false
    return if (threadId > 0L) {
        entity.threadId == threadId
    } else {
        fallbackAddress.isNotBlank() &&
            SenderAddressNormalizer.DEFAULT.normalize(entity.address) ==
            SenderAddressNormalizer.DEFAULT.normalize(fallbackAddress)
    }
}

private fun MessageMetaEntity.toCanonicalStableMessageIdOrNull(): String? {
    val providerId = providerMessageId?.takeIf { it > 0L } ?: return null
    return when (protocol) {
        MessageProtocol.MMS -> "mms:$providerId"
        MessageProtocol.SMS -> "sms:$providerId"
    }
}

private fun MessageMetaEntity.toIndexedSearchCursor(): IndexedThreadSearchCursor =
    IndexedThreadSearchCursor(
        timestampMillis = timestampMillis,
        messageMetaId = messageMetaId,
    )

private data class ThreadSubstringScope(
    val threadId: Long,
    val normalizedAddress: String,
)

internal suspend fun shouldFallbackToTelephony(
    request: ThreadFullHistorySearchRequest,
    startCursor: ThreadMessageCursor,
    boundedMessageQueryDao: BoundedMessageQueryDao?,
    offlineQueryFailed: Boolean = false,
): Boolean {
    if (boundedMessageQueryDao == null || !request.includeIndexed || offlineQueryFailed) {
        return true
    }
    if (!request.isBaselineHydrationVerified) {
        return true
    }
    val normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(request.fallbackAddress.trim())
    val hasIndexedOlder =
        runCatching {
            if (request.threadId > 0L) {
                boundedMessageQueryDao.hasProviderBackedMessageOlderThanForThreadId(
                    threadId = request.threadId,
                    beforeTimestampMillis = startCursor.timestampEpochMs,
                )
            } else if (normalizedAddress.isEmpty()) {
                false
            } else {
                boundedMessageQueryDao.hasProviderBackedMessageOlderThanForAddress(
                    normalizedAddress = normalizedAddress,
                    beforeTimestampMillis = startCursor.timestampEpochMs,
                )
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
    return !hasIndexedOlder
}

@Suppress("LongParameterList")
private suspend fun fetchThreadSubstringPageSafely(
    dao: BoundedMessageQueryDao,
    likePattern: String?,
    threadScope: ThreadSubstringScope,
    request: ThreadFullHistorySearchRequest,
    cursorTimestamp: Long?,
    cursorMetaId: Long,
    limit: Int,
): List<ProviderBackedSearchRow>? =
    runCatching {
        if (threadScope.threadId > 0L) {
            dao.searchProviderBackedFilteredSubstringForThreadIdPage(
                likePattern = likePattern,
                threadId = threadScope.threadId,
                isOutbound = request.isOutboundFilter,
                senderNormalizedAddress = request.senderNormalizedAddressFilter,
                minTimestampMillis = request.minTimestampMillis,
                maxTimestampMillis = request.maxTimestampMillis,
                cursorTimestampMillis = cursorTimestamp,
                cursorMessageMetaId = cursorMetaId,
                limit = limit,
            )
        } else if (threadScope.normalizedAddress.isEmpty()) {
            emptyList()
        } else {
            dao.searchProviderBackedFilteredSubstringForAddressPage(
                likePattern = likePattern,
                normalizedAddress = threadScope.normalizedAddress,
                isOutbound = request.isOutboundFilter,
                senderNormalizedAddress = request.senderNormalizedAddressFilter,
                minTimestampMillis = request.minTimestampMillis,
                maxTimestampMillis = request.maxTimestampMillis,
                cursorTimestampMillis = cursorTimestamp,
                cursorMessageMetaId = cursorMetaId,
                limit = limit,
            )
        }
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
