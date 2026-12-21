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

internal data class ThreadFullHistorySearchRequest(
    val threadId: Long,
    val fallbackAddress: String,
    val query: String,
    val inMemoryMessages: List<EvaluatedSmsMessage>,
    val oldestLoadedCursor: ThreadMessageCursor?,
    val hasMoreOlderMessages: Boolean,
    val pageSize: Int = TelephonyThreadRepository.DEFAULT_THREAD_PAGE_SIZE,
    val telephonyStartCursor: ThreadMessageCursor? = oldestLoadedCursor,
    val includeInMemory: Boolean = true,
    val includeFts: Boolean = true,
)

internal data class ThreadFullHistorySearchResult(
    val matchIds: List<String>,
    val isTruncated: Boolean = false,
    val nextTelephonyScanCursor: ThreadMessageCursor? = null,
)

private data class FtsScanResult(
    val hits: List<ThreadSearchHit>,
    val isTruncated: Boolean,
)

private data class TelephonyScanResult(
    val hits: List<ThreadSearchHit>,
    val isTruncated: Boolean,
    val nextCursor: ThreadMessageCursor?,
)

internal object ThreadFullHistorySearchHelper {
    private const val FTS_PAGE_LIMIT = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT
    private const val MAX_FTS_PAGES = 10
    private const val MAX_TELEPHONY_SCAN_PAGES = 20
    private val FTS_WHITESPACE_REGEX = Regex("\\s+")
    private val FTS_DISALLOWED_TOKEN_CHARS_REGEX = Regex("[^\\p{L}\\p{Nd}_]+")

    fun buildFtsMatchExpression(rawQuery: String): String? {
        val tokens =
            rawQuery
                .trim()
                .split(FTS_WHITESPACE_REGEX)
                .map { it.replace(FTS_DISALLOWED_TOKEN_CHARS_REGEX, "") }
                .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" ") { "$it*" }
    }

    suspend fun searchFullThreadHistory(
        request: ThreadFullHistorySearchRequest,
        boundedMessageQueryDao: BoundedMessageQueryDao?,
        telephonyThreadRepository: TelephonyThreadRepository,
    ): List<String> =
        searchFullThreadHistoryWithMetadata(
            request = request,
            boundedMessageQueryDao = boundedMessageQueryDao,
            telephonyThreadRepository = telephonyThreadRepository,
        ).matchIds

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
            if (request.includeFts) {
                queryOfflineFtsHits(
                    threadId = request.threadId,
                    fallbackAddress = request.fallbackAddress,
                    query = trimmed,
                    boundedMessageQueryDao = boundedMessageQueryDao,
                )
            } else {
                FtsScanResult(hits = emptyList(), isTruncated = false)
            }

        val shouldRunTelephonyFallback =
            request.hasMoreOlderMessages &&
                request.telephonyStartCursor != null &&
                shouldFallbackToTelephony(
                    request = request,
                    startCursor = request.telephonyStartCursor,
                    boundedMessageQueryDao = boundedMessageQueryDao,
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

        return ThreadFullHistorySearchResult(
            matchIds = mergeAndDeduplicateHits(inMemoryHits, offlineResult.hits, telephonyResult.hits),
            isTruncated = offlineResult.isTruncated || telephonyResult.isTruncated,
            nextTelephonyScanCursor = telephonyResult.nextCursor,
        )
    }

    fun mergeAndDeduplicateHits(vararg hitLists: List<ThreadSearchHit>): List<String> {
        val byId = LinkedHashMap<String, Long>()
        for (list in hitLists) {
            for (hit in list) {
                val existing = byId[hit.messageId]
                if (existing == null || hit.timestampEpochMs < existing) {
                    byId[hit.messageId] = hit.timestampEpochMs
                }
            }
        }
        return byId.entries
            .sortedWith(compareBy<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .map { it.key }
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

    private suspend fun queryOfflineFtsHits(
        threadId: Long,
        fallbackAddress: String,
        query: String,
        boundedMessageQueryDao: BoundedMessageQueryDao?,
    ): FtsScanResult {
        val dao = boundedMessageQueryDao ?: return FtsScanResult(hits = emptyList(), isTruncated = false)
        val ftsExpression = buildFtsMatchExpression(query) ?: return FtsScanResult(hits = emptyList(), isTruncated = false)
        val rawAddress = fallbackAddress.trim()
        val normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(rawAddress)
        val hits = ArrayList<ThreadSearchHit>()
        var cursorTimestamp: Long? = null
        var cursorMetaId = Long.MAX_VALUE
        var pagesRemaining = MAX_FTS_PAGES
        var reachedCapWithMore = false

        while (pagesRemaining-- > 0) {
            currentCoroutineContext().ensureActive()
            val page =
                fetchThreadFtsPageSafely(
                    dao = dao,
                    ftsExpression = ftsExpression,
                    threadScope = ThreadFtsScope(threadId, rawAddress, normalizedAddress),
                    cursorTimestamp = cursorTimestamp,
                    cursorMetaId = cursorMetaId,
                ) ?: break
            if (page.isEmpty()) break

            page
                .asSequence()
                .filter { matchesActiveProviderBackedThread(it, threadId, fallbackAddress) }
                .mapNotNull { entity ->
                    entity.toCanonicalStableMessageIdOrNull()?.let { stableId ->
                        ThreadSearchHit(messageId = stableId, timestampEpochMs = entity.timestampMillis)
                    }
                }.toCollection(hits)

            if (page.size < FTS_PAGE_LIMIT) break
            if (pagesRemaining == 0) {
                reachedCapWithMore = true
                break
            }
            val last = page.last()
            cursorTimestamp = last.timestampMillis
            cursorMetaId = last.messageMetaId
        }
        return FtsScanResult(hits = hits, isTruncated = reachedCapWithMore)
    }

    private suspend fun scanOlderTelephonyPages(
        request: ThreadFullHistorySearchRequest,
        startCursor: ThreadMessageCursor,
        trimmedQuery: String,
        telephonyThreadRepository: TelephonyThreadRepository,
    ): TelephonyScanResult {
        var cursor = startCursor
        val hits = ArrayList<ThreadSearchHit>()
        var pagesRemaining = MAX_TELEPHONY_SCAN_PAGES
        var isTruncated = false
        var continuationCursor: ThreadMessageCursor? = null

        while (pagesRemaining-- > 0) {
            currentCoroutineContext().ensureActive()
            val page = fetchTelephonySearchPageSafely(request, cursor, trimmedQuery, telephonyThreadRepository) ?: break
            page.matches.forEach { match ->
                hits += ThreadSearchHit(messageId = match.stableMessageId, timestampEpochMs = match.timestampEpochMs)
            }

            val nextCursor = page.nextCursor
            if (!page.hasMoreOlder || nextCursor == null || nextCursor == cursor) break
            cursor = nextCursor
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

private data class ThreadFtsScope(
    val threadId: Long,
    val rawAddress: String,
    val normalizedAddress: String,
)

private suspend fun shouldFallbackToTelephony(
    request: ThreadFullHistorySearchRequest,
    startCursor: ThreadMessageCursor,
    boundedMessageQueryDao: BoundedMessageQueryDao?,
): Boolean {
    if (boundedMessageQueryDao == null || !request.includeFts) {
        return true
    }
    val rawAddress = request.fallbackAddress.trim()
    val normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(rawAddress)
    val hasIndexedOlder =
        runCatching {
            if (request.threadId > 0L) {
                boundedMessageQueryDao.hasProviderBackedMessageOlderThanForThreadId(
                    threadId = request.threadId,
                    beforeTimestampMillis = startCursor.timestampEpochMs,
                )
            } else {
                boundedMessageQueryDao.hasProviderBackedMessageOlderThanForAddress(
                    rawAddress = rawAddress.takeIf { it.isNotEmpty() },
                    normalizedAddress = normalizedAddress.takeIf { it.isNotEmpty() },
                    beforeTimestampMillis = startCursor.timestampEpochMs,
                )
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
    return !hasIndexedOlder
}

private suspend fun fetchThreadFtsPageSafely(
    dao: BoundedMessageQueryDao,
    ftsExpression: String,
    threadScope: ThreadFtsScope,
    cursorTimestamp: Long?,
    cursorMetaId: Long,
): List<MessageMetaEntity>? =
    runCatching {
        dao.searchProviderBackedFtsForThreadPage(
            ftsQuery = ftsExpression,
            threadId = threadScope.threadId,
            rawAddress = threadScope.rawAddress.takeIf { it.isNotEmpty() },
            normalizedAddress = threadScope.normalizedAddress.takeIf { it.isNotEmpty() },
            cursorTimestampMillis = cursorTimestamp,
            cursorMessageMetaId = cursorMetaId,
            limit = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
        )
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
