package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.telephony.ContactsResolver

private const val SYNTHETIC_THREAD_ANCHOR_PREFIX = "thread_anchor:"

/**
 * Resolves canonical [IncomingSms] move anchors for inbox thread list actions.
 *
 * Prefers [InboxThreadSummary.latestMessageId] and the real stored message body from
 * [ScopedInboxRepository.loadStoredMessagesByIds] rather than fabricating synthetic
 * `thread_anchor:` identifiers. Threads without a canonical message ID are skipped for
 * [RuleScope.JUST_THIS_MESSAGE] and use a blank ID for sender-scoped rules so rules can
 * still be persisted and rematerialized without polluting override, audit, Passbook, or
 * offer tables with synthetic IDs.
 */
internal suspend fun resolveInboxMoveAnchorMessages(
    threads: List<InboxThreadSummary>,
    scope: RuleScope,
    contactsResolver: ContactsResolver,
    scopedInboxRepository: ScopedInboxRepository,
): List<IncomingSms> {
    if (threads.isEmpty()) return emptyList()
    val savedStatusBySender =
        contactsResolver.resolveSavedContactStatus(threads.map { it.senderAddress })
    val canonicalIds =
        threads.mapNotNull { thread ->
            canonicalMessageIdOrNull(thread.latestMessageId)
        }
    val storedById =
        if (canonicalIds.isEmpty()) {
            emptyMap()
        } else {
            scopedInboxRepository.loadStoredMessagesByIds(canonicalIds)
        }
    return threads.mapNotNull { thread ->
        val canonicalId = canonicalMessageIdOrNull(thread.latestMessageId)
        if (canonicalId == null && scope == RuleScope.JUST_THIS_MESSAGE) {
            return@mapNotNull null
        }
        val stored = canonicalId?.let { storedById[it] }
        IncomingSms(
            messageId = canonicalId.orEmpty(),
            sender = thread.senderAddress.ifBlank { stored?.sender.orEmpty() },
            body = stored?.body?.takeIf { it.isNotBlank() } ?: thread.snippet,
            timestampEpochMs = stored?.timestampEpochMs?.takeIf { it > 0L } ?: thread.timestampEpochMs,
            formattedTime = thread.formattedTimestamp,
            isSavedContact = savedStatusBySender[thread.senderAddress] == true,
            simSlot = stored?.simSlot ?: 0,
        )
    }
}

private fun canonicalMessageIdOrNull(rawMessageId: String?): String? {
    val trimmed = rawMessageId?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.startsWith(SYNTHETIC_THREAD_ANCHOR_PREFIX)) {
        return null
    }
    return trimmed
}
