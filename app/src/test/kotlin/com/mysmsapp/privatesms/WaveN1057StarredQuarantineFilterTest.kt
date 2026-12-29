package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.feature.blocking.BlockRuleItem
import com.mysmsapp.privatesms.feature.blocking.BlockingRuleKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN1057StarredQuarantineFilterTest {
    @Test
    fun `blocked sender starred messages are excluded from Starred tab and restored on unblock`() {
        val blockedRule =
            BlockRuleItem(
                ruleId = "r1",
                type = BlockRuleType.SENDER,
                pattern = "+919820144110",
                createdAtEpochMillis = 1_000L,
                kind = BlockingRuleKind.SENDER,
                isEnabled = true,
            )
        val filter =
            InboxBlockedSenderFilter.compile(
                rules = listOf(blockedRule),
                trustedSenders = emptyList(),
            )
        val starred =
            listOf(
                sampleStarred(messageId = "sms:1", threadId = 1L, sender = "+91 98201 44110", body = "Blocked starred"),
                sampleStarred(messageId = "sms:2", threadId = 2L, sender = "+919811122233", body = "Allowed starred"),
            )

        val filtered = filter.filterVisibleStarredMessages(starred)
        assertEquals(listOf("sms:2"), filtered.map { it.messageId })

        val unblockedFilter =
            InboxBlockedSenderFilter.compile(
                rules = listOf(blockedRule.copy(isEnabled = false)),
                trustedSenders = emptyList(),
            )
        val restored = unblockedFilter.filterVisibleStarredMessages(starred)
        assertEquals(listOf("sms:1", "sms:2"), restored.map { it.messageId })
    }

    @Test
    fun `filterVisibleStarredMessages excludes blocked sender even when parentThread is null or present`() {
        val blockedRule =
            BlockRuleItem(
                ruleId = "r2",
                type = BlockRuleType.SENDER,
                pattern = "AD-SPAMBK",
                createdAtEpochMillis = 1_000L,
                kind = BlockingRuleKind.SENDER,
                isEnabled = true,
            )
        val filter =
            InboxBlockedSenderFilter.compile(
                rules = listOf(blockedRule),
                trustedSenders = emptyList(),
            )
        val starred =
            listOf(
                sampleStarred(messageId = "sms:10", threadId = 10L, sender = "AD-SPAMBK", body = "No parent thread"),
                sampleStarred(messageId = "sms:11", threadId = 11L, sender = "+919900011122", body = "Active allowed"),
                sampleStarred(messageId = "sms:12", threadId = 12L, sender = "+919900022233", body = "Null parent allowed"),
                sampleStarred(messageId = "sms:13", threadId = 13L, sender = "+919900033344", body = "Archived excluded"),
            )
        val activeThread =
            sampleThread(threadId = 11L, sender = "+919900011122", snippet = "Active allowed", isArchived = false)
        val archivedThread =
            sampleThread(threadId = 13L, sender = "+919900033344", snippet = "Archived excluded", isArchived = true)

        val visible =
            filterVisibleStarredMessages(
                starredMessages = starred,
                threadLookup = buildStarredThreadLookup(listOf(activeThread, archivedThread)),
                criteria =
                    StarredMessageFilterCriteria(
                        unreadOnly = false,
                        blockedSenderFilter = filter,
                    ),
            )

        assertEquals(listOf("sms:12", "sms:11"), visible.map { it.messageId })
    }

    @Test
    fun `trusted sender overrides block rule in starred filter while untrusted sender is excluded`() {
        val senderRule =
            BlockRuleItem(
                ruleId = "r3",
                type = BlockRuleType.SENDER,
                pattern = "+919811122233",
                createdAtEpochMillis = 1_000L,
                kind = BlockingRuleKind.SENDER,
                isEnabled = true,
            )
        val filter =
            InboxBlockedSenderFilter.compile(
                rules = listOf(senderRule),
                trustedSenders = listOf("+919811122233"),
            )
        val starred =
            listOf(
                sampleStarred(messageId = "sms:20", threadId = 20L, sender = "+919811122233", body = "Trusted override"),
            )

        val filtered = filter.filterVisibleStarredMessages(starred)
        assertEquals(listOf("sms:20"), filtered.map { it.messageId })
        assertTrue(filtered.isNotEmpty())
    }

    private fun sampleStarred(
        messageId: String,
        threadId: Long,
        sender: String,
        body: String,
    ): InboxStarredMessageItem =
        InboxStarredMessageItem(
            messageId = messageId,
            threadId = threadId,
            senderAddress = sender,
            senderDisplayName = sender,
            bodySnippet = body,
            timestampEpochMs = 1_760_000_000_000L,
            formattedTimestamp = "10:00 AM",
        )

    private fun sampleThread(
        threadId: Long,
        sender: String,
        snippet: String,
        isArchived: Boolean = false,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = sender,
            displayTitle = sender,
            avatarInitials = "S",
            snippet = snippet,
            isMms = false,
            timestampEpochMs = 1_760_000_000_000L,
            formattedTimestamp = "10:00 AM",
            unreadCount = 0,
            category = SmsCategory.PERSONAL,
            isArchived = isArchived,
        )
}
