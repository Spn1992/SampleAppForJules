package com.mysmsapp.privatesms

import android.telephony.PhoneNumberUtils
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol

/**
 * Snapshot of `PROVIDER_BACKED` threads that contain at least one message starred in
 * [StarredMessageDao]. Used alongside thread-level [InboxThreadSummary.isStarred] so
 * `InboxFilterTab.STARRED` surfaces both starred conversations and conversations containing
 * individually starred messages.
 */
data class StarredMessageThreadIndex(
    val threadIds: Set<Long> = emptySet(),
    val fallbackAddresses: Set<String> = emptySet(),
) {
    fun matches(thread: InboxThreadSummary): Boolean {
        if (thread.threadId > 0L && thread.threadId in threadIds) {
            return true
        }
        val normalizedAddress = thread.senderAddress.trim().lowercase()
        return normalizedAddress.isNotEmpty() && normalizedAddress in fallbackAddresses
    }

    companion object {
        val Empty = StarredMessageThreadIndex()
    }
}

internal fun threadHasStarredContent(
    thread: InboxThreadSummary,
    starredMessageIndex: StarredMessageThreadIndex,
): Boolean = thread.isStarred || starredMessageIndex.matches(thread)

internal fun threadMatchesInboxFilter(
    thread: InboxThreadSummary,
    tab: InboxFilterTab,
    unreadOnly: Boolean,
    starredMessageIndex: StarredMessageThreadIndex = StarredMessageThreadIndex.Empty,
): Boolean {
    val tabMatches =
        when (tab) {
            InboxFilterTab.STARRED -> !thread.isArchived && threadHasStarredContent(thread, starredMessageIndex)
            else -> thread.matchesFilter(tab)
        }
    return tabMatches && (!unreadOnly || thread.isUnread)
}

internal suspend fun loadStarredMessageThreadIndex(
    starredMessageDao: StarredMessageDao,
    boundedMessageQueryDao: BoundedMessageQueryDao,
    pageSize: Int = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
): StarredMessageThreadIndex {
    if (starredMessageDao.getStarredMessageIds().isEmpty()) {
        return StarredMessageThreadIndex.Empty
    }
    val effectivePageSize = pageSize.coerceAtLeast(1)
    val threadIds = LinkedHashSet<Long>()
    val fallbackAddresses = LinkedHashSet<String>()
    var cursorTimestamp: Long? = null
    var cursorMetaId = Long.MAX_VALUE

    while (true) {
        val page =
            boundedMessageQueryDao.queryProviderBackedFilteredPage(
                starredOnly = true,
                cursorTimestampMillis = cursorTimestamp,
                cursorMessageMetaId = cursorMetaId,
                limit = effectivePageSize,
            )
        if (page.isEmpty()) break
        accumulateStarredPage(page, threadIds, fallbackAddresses)
        if (page.size < effectivePageSize) break
        val last = page.last()
        cursorTimestamp = last.timestampMillis
        cursorMetaId = last.messageMetaId
    }

    return StarredMessageThreadIndex(
        threadIds = threadIds,
        fallbackAddresses = fallbackAddresses,
    )
}

private fun accumulateStarredPage(
    page: List<MessageMetaEntity>,
    threadIds: MutableSet<Long>,
    fallbackAddresses: MutableSet<String>,
) {
    for (meta in page) {
        if (meta.threadId > 0L) {
            threadIds += meta.threadId
        } else {
            val normalized = meta.address.trim().lowercase()
            if (normalized.isNotEmpty()) {
                fallbackAddresses += normalized
            }
        }
    }
}

internal fun parseCanonicalProviderMessageId(messageId: String): Pair<MessageProtocol, Long>? {
    val trimmed = messageId.trim()
    val (protocol, providerId) =
        when {
            trimmed.startsWith("sms:") -> MessageProtocol.SMS to trimmed.removePrefix("sms:").toLongOrNull()
            trimmed.startsWith("mms:") -> MessageProtocol.MMS to trimmed.removePrefix("mms:").toLongOrNull()
            else -> null to null
        }
    if (protocol == null || providerId == null || providerId <= 0L) {
        return null
    }
    return protocol to providerId
}

/**
 * Selects `PROVIDER_BACKED` [MessageMetaEntity.messageMetaId]s belonging to a conversation.
 * Prefers exact [MessageMetaEntity.threadId] matching whenever [threadId] > 0L so group MMS
 * threads and multi-thread senders stay isolated; falls back to case-insensitive address matching
 * only when [threadId] <= 0L.
 */
internal fun selectConversationMetaIdsForVaultTrash(
    providerBackedMessages: List<MessageMetaEntity>,
    senderAddress: String,
    threadId: Long,
): List<Long> {
    val normalized = senderAddress.trim()
    if (threadId <= 0L && normalized.isEmpty()) return emptyList()
    return providerBackedMessages
        .filter { meta ->
            if (threadId > 0L) {
                meta.threadId == threadId
            } else {
                meta.address.equals(normalized, ignoreCase = true)
            }
        }.map { it.messageMetaId }
}

/**
 * Looks up an existing 1:1 thread ID for [participantAddress] without creating a new thread.
 * Excludes [excludeThreadId] (the active group MMS thread) and ignores multi-recipient group
 * thread summaries.
 */
internal suspend fun findExistingOneToOneThreadId(
    participantAddress: String,
    excludeThreadId: Long,
    cachedThreads: List<InboxThreadSummary>,
    boundedMessageQueryDao: BoundedMessageQueryDao,
): Long? {
    val normalizedTarget = participantAddress.trim()
    if (normalizedTarget.isEmpty()) return null

    val fromCachedThreads =
        cachedThreads
            .firstOrNull { thread ->
                thread.threadId > 0L &&
                    thread.threadId != excludeThreadId &&
                    isSingleAddressMatch(thread.senderAddress, normalizedTarget)
            }?.threadId
    if (fromCachedThreads != null) {
        return fromCachedThreads
    }

    return runCatching {
        boundedMessageQueryDao
            .getProviderBackedByAddress(normalizedTarget)
            .firstOrNull { meta -> meta.threadId > 0L && meta.threadId != excludeThreadId }
            ?.threadId
    }.getOrNull()
}

private fun isSingleAddressMatch(
    candidateAddress: String,
    targetAddress: String,
): Boolean {
    val candidate = candidateAddress.trim()
    if (candidate.isEmpty() || candidate.contains(',') || candidate.contains(';')) {
        return false
    }
    return candidate.equals(targetAddress, ignoreCase = true) ||
        PhoneNumberUtils.compare(candidate, targetAddress)
}
