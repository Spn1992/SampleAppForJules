package com.mysmsapp.privatesms.feature.inbox

import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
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
)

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
)

internal data class ThreadFullHistorySearchResult(
    val matchIds: List<String>,
    val isTruncated: Boolean = false,
    val nextTelephonyScanCursor: ThreadMessageCursor? = null,
    val nextIndexedScanCursor: IndexedThreadSearchCursor? = null,
    val matchTimestampsById: Map<String, Long> = emptyMap(),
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
        if (trimmed.isEmpty()) {
            return ThreadFullHistorySearchResult(matchIds = emptyList())
        }

        val inMemoryHits =
            if (request.includeInMemory) {
                collectInMemoryHits(request.inMemoryMessages, trimmed)
            } else {
                emptyList()
            }
        val offlineResult =
            if (request.includeIndexed) {
                queryOfflineSubstringHits(
                    request = request,
                    trimmedQuery = trimmed,
                    boundedMessageQueryDao = boundedMessageQueryDao,
                )
            } else {
                IndexedSubstringScanResult(hits = emptyList(), isTruncated = false)
            }

        val shouldRunTelephonyFallback =
            request.hasMoreOlderMessages &&
                request.telephonyStartCursor != null &&
                shouldFallbackToTelephony(
                    request = request,
                    startCursor = request.telephonyStartCursor,
                    boundedMessageQueryDao = boundedMessageQueryDao,
                    offlineQueryFailed = offlineResult.failed,
                )

        val telephonyResult =
            if (shouldRunTelephonyFallback) {
                scanOlderTelephonyPages(
                    request = request,
                    startCursor = requireNotNull(request.telephonyStartCursor),
                    trimmedQuery = trimmed,
                    telephonyThreadRepository = telephonyThreadRepository,
                )
            } else {
                TelephonyScanResult(hits = emptyList(), isTruncated = false, nextCursor = null)
            }

        val (matchIds, matchTimestampsById) =
            mergeAndDeduplicateHitsWithTimestamps(inMemoryHits, offlineResult.hits, telephonyResult.hits)
        return ThreadFullHistorySearchResult(
            matchIds = matchIds,
            isTruncated = offlineResult.isTruncated || telephonyResult.isTruncated,
            nextTelephonyScanCursor = telephonyResult.nextCursor,
            nextIndexedScanCursor = offlineResult.nextCursor,
            matchTimestampsById = matchTimestampsById,
        )
    }

    fun mergeAndDeduplicateHits(vararg hitLists: List<ThreadSearchHit>): List<String> =
        mergeAndDeduplicateHitsWithTimestamps(*hitLists).first

    internal fun mergeAndDeduplicateHitsWithTimestamps(vararg hitLists: List<ThreadSearchHit>): Pair<List<String>, Map<String, Long>> {
        val byId = LinkedHashMap<String, Long>()
        for (list in hitLists) {
            for (hit in list) {
                val existing = byId[hit.messageId]
                if (existing == null || hit.timestampEpochMs < existing) {
                    byId[hit.messageId] = hit.timestampEpochMs
                }
            }
        }
        val sortedEntries =
            byId.entries.sortedWith(compareBy<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
        val matchIds = sortedEntries.map { it.key }
        val timestampsById = LinkedHashMap<String, Long>(sortedEntries.size)
        for (entry in sortedEntries) {
            timestampsById[entry.key] = entry.value
        }
        return matchIds to timestampsById
    }

    private fun collectInMemoryHits(
        messages: List<EvaluatedSmsMessage>,
        trimmedQuery: String,
    ): List<ThreadSearchHit> {
        val lowerQuery = trimmedQuery.lowercase(Locale.ROOT)
        return messages
            .asSequence()
            .filter {
                it.sms.body
                    .lowercase(Locale.ROOT)
                    .contains(lowerQuery)
            }.map { ThreadSearchHit(messageId = it.sms.messageId, timestampEpochMs = it.sms.timestampEpochMs) }
            .toList()
    }

    private suspend fun queryOfflineSubstringHits(
        request: ThreadFullHistorySearchRequest,
        trimmedQuery: String,
        boundedMessageQueryDao: BoundedMessageQueryDao?,
    ): IndexedSubstringScanResult {
        val dao = boundedMessageQueryDao ?: return IndexedSubstringScanResult(hits = emptyList(), isTruncated = false)
        val likePattern =
            buildSubstringLikePattern(trimmedQuery)
                ?: return IndexedSubstringScanResult(hits = emptyList(), isTruncated = false)
        val rawAddress = request.fallbackAddress.trim()
        val threadScope =
            ThreadSubstringScope(
                threadId = request.threadId,
                normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(rawAddress),
            )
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
            appendMatchingSubstringHits(pageRows, request.threadId, request.fallbackAddress, hits)

            if (!hasMore) break
            val nextCursor = pageRows.last().toIndexedSearchCursor()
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

        while (pagesRemaining-- > 0) {
            currentCoroutineContext().ensureActive()
            val page = fetchTelephonySearchPageSafely(request, cursor, trimmedQuery, telephonyThreadRepository) ?: break
            page.matches.forEach { match ->
                hits += ThreadSearchHit(messageId = match.stableMessageId, timestampEpochMs = match.timestampEpochMs)
            }

            val nextCursor = page.nextCursor
            val isAdvancing =
                nextCursor != null &&
                    nextCursor != cursor &&
                    cursor.isStrictlyAfter(
                        timestampEpochMs = nextCursor.timestampEpochMs,
                        providerId = nextCursor.providerId,
                        isMms = nextCursor.isMms,
                    )
            if (!page.hasMoreOlder || !isAdvancing) break
            cursor = requireNotNull(nextCursor)
            if (pagesRemaining == 0) {
                isTruncated = true
                continuationCursor = cursor
            }
        }
        return TelephonyScanResult(
            hits = hits,
            isTruncated = isTruncated,
            nextCursor = continuationCursor,
        )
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

internal fun mergeLoadedThreadMatchIds(
    existingMatchIds: List<String>,
    evaluatedMessages: List<EvaluatedSmsMessage>,
    query: String,
): List<String> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return emptyList()
    val inMemoryMatches = computeThreadSearchMatchIds(evaluatedMessages, trimmed)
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
    pageRows: List<MessageMetaEntity>,
    threadId: Long,
    fallbackAddress: String,
    destination: MutableList<ThreadSearchHit>,
) {
    pageRows
        .asSequence()
        .filter { matchesActiveProviderBackedThread(it, threadId, fallbackAddress) }
        .mapNotNull { entity ->
            entity.toCanonicalStableMessageIdOrNull()?.let { stableId ->
                ThreadSearchHit(messageId = stableId, timestampEpochMs = entity.timestampMillis)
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
    likePattern: String,
    threadScope: ThreadSubstringScope,
    cursorTimestamp: Long?,
    cursorMetaId: Long,
    limit: Int,
): List<MessageMetaEntity>? =
    runCatching {
        if (threadScope.threadId > 0L) {
            dao.searchProviderBackedSubstringForThreadIdPage(
                likePattern = likePattern,
                threadId = threadScope.threadId,
                cursorTimestampMillis = cursorTimestamp,
                cursorMessageMetaId = cursorMetaId,
                limit = limit,
            )
        } else if (threadScope.normalizedAddress.isEmpty()) {
            emptyList()
        } else {
            dao.searchProviderBackedSubstringForAddressPage(
                likePattern = likePattern,
                normalizedAddress = threadScope.normalizedAddress,
                cursorTimestampMillis = cursorTimestamp,
                cursorMessageMetaId = cursorMetaId,
                limit = limit,
            )
        }
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
