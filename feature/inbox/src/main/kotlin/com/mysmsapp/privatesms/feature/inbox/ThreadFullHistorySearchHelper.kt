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
    ): List<String> {
        val trimmed = request.query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val inMemoryHits = collectInMemoryHits(request.inMemoryMessages, trimmed)
        val offlineHits =
            queryOfflineFtsHits(
                threadId = request.threadId,
                fallbackAddress = request.fallbackAddress,
                query = trimmed,
                boundedMessageQueryDao = boundedMessageQueryDao,
            )

        val shouldScanTelephonyPages =
            request.hasMoreOlderMessages &&
                (boundedMessageQueryDao == null || offlineHits.isEmpty())
        val telephonyHits =
            if (shouldScanTelephonyPages) {
                scanOlderTelephonyPages(
                    request = request,
                    trimmedQuery = trimmed,
                    telephonyThreadRepository = telephonyThreadRepository,
                )
            } else {
                emptyList()
            }

        return mergeAndDeduplicateHits(inMemoryHits, offlineHits, telephonyHits)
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
    ): List<ThreadSearchHit> {
        val dao = boundedMessageQueryDao ?: return emptyList()
        val ftsExpression = buildFtsMatchExpression(query) ?: return emptyList()
        val hits = ArrayList<ThreadSearchHit>()
        var cursorTimestamp: Long? = null
        var cursorMetaId = Long.MAX_VALUE
        var pagesRemaining = MAX_FTS_PAGES

        while (pagesRemaining-- > 0) {
            currentCoroutineContext().ensureActive()
            val page = fetchFtsPageSafely(dao, ftsExpression, cursorTimestamp, cursorMetaId) ?: break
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
            val last = page.last()
            cursorTimestamp = last.timestampMillis
            cursorMetaId = last.messageMetaId
        }
        return hits
    }

    private suspend fun fetchFtsPageSafely(
        dao: BoundedMessageQueryDao,
        ftsExpression: String,
        cursorTimestamp: Long?,
        cursorMetaId: Long,
    ): List<MessageMetaEntity>? =
        runCatching {
            dao.searchProviderBackedFtsPage(
                ftsQuery = ftsExpression,
                cursorTimestampMillis = cursorTimestamp,
                cursorMessageMetaId = cursorMetaId,
                limit = FTS_PAGE_LIMIT,
            )
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    private suspend fun scanOlderTelephonyPages(
        request: ThreadFullHistorySearchRequest,
        trimmedQuery: String,
        telephonyThreadRepository: TelephonyThreadRepository,
    ): List<ThreadSearchHit> {
        var cursor = request.oldestLoadedCursor ?: return emptyList()
        val lowerQuery = trimmedQuery.lowercase(Locale.ROOT)
        val hits = ArrayList<ThreadSearchHit>()
        var pagesRemaining = MAX_TELEPHONY_SCAN_PAGES

        while (pagesRemaining-- > 0) {
            currentCoroutineContext().ensureActive()
            val page = fetchTelephonyPageSafely(request, cursor, telephonyThreadRepository) ?: break
            if (page.records.isEmpty()) break

            page.records.forEach { record ->
                if (record.body.lowercase(Locale.ROOT).contains(lowerQuery)) {
                    hits += ThreadSearchHit(messageId = record.stableMessageId, timestampEpochMs = record.timestampEpochMs)
                }
            }

            val nextCursor = page.records.firstOrNull()?.toCursor() ?: break
            if (!page.hasMoreOlder || nextCursor == cursor) break
            cursor = nextCursor
        }
        return hits
    }

    private suspend fun fetchTelephonyPageSafely(
        request: ThreadFullHistorySearchRequest,
        cursor: ThreadMessageCursor,
        telephonyThreadRepository: TelephonyThreadRepository,
    ) = runCatching {
        telephonyThreadRepository.loadMessagesPageForThread(
            threadId = request.threadId,
            fallbackAddress = request.fallbackAddress,
            beforeTimestampEpochMs = cursor.timestampEpochMs,
            pageSize = request.pageSize,
            beforeCursor = cursor,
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
