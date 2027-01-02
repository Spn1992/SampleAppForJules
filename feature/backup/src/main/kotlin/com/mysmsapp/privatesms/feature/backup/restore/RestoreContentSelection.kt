package com.mysmsapp.privatesms.feature.backup.restore

import com.mysmsapp.privatesms.feature.backup.RestoreSimRemappingReport
import com.mysmsapp.privatesms.feature.backup.SimSubscriptionBackupRecord

/**
 * Bounded per-conversation summary computed during streaming Pass 1 scanning of `.psmsbak`
 * archives or SyncTech `.xml` exports.
 *
 * Preserves bounded memory safety: [latestSnippet] is strictly truncated and full message bodies
 * or attachment payloads are never retained in RAM.
 */
data class RestoreConversationSummary(
    val conversationKey: String,
    val displayLabel: String,
    val messageCount: Int,
    val earliestTimestampEpochMs: Long,
    val latestTimestampEpochMs: Long,
    val latestSnippet: String = "",
    val isProtected: Boolean = false,
    val newMessageCount: Int = 0,
    val duplicateMessageCount: Int = 0,
)

/**
 * User-configurable dataset and message-level filter selection for selective restore from
 * `.psmsbak` archives and SyncTech `.xml` imports.
 *
 * Defaults to restoring all datasets, all conversations ([selectedConversationKeys] empty), and
 * the full date range ([dateRangeStartEpochMs] and [dateRangeEndEpochMs] null) for backwards
 * compatibility with non-interactive callers.
 */
data class RestoreContentSelection(
    val includeSms: Boolean = true,
    val includeMmsAttachments: Boolean = true,
    val includeRules: Boolean = true,
    val includeReminders: Boolean = true,
    val includeFinance: Boolean = true,
    val includeSettings: Boolean = true,
    val selectedConversationKeys: Set<String> = emptySet(),
    val dateRangeStartEpochMs: Long? = null,
    val dateRangeEndEpochMs: Long? = null,
    val includeProtectedVault: Boolean = true,
) {
    val hasAnySelection: Boolean
        get() =
            includeSms ||
                includeMmsAttachments ||
                includeRules ||
                includeReminders ||
                includeFinance ||
                includeSettings

    val hasConversationFilter: Boolean
        get() = selectedConversationKeys.isNotEmpty()

    val hasDateRangeFilter: Boolean
        get() = dateRangeStartEpochMs != null || dateRangeEndEpochMs != null

    val hasMessageFilter: Boolean
        get() = hasConversationFilter || hasDateRangeFilter

    fun matchesConversation(conversationKey: String): Boolean =
        selectedConversationKeys.isEmpty() || conversationKey in selectedConversationKeys

    fun matchesTimestamp(timestampEpochMs: Long): Boolean {
        val matchesStart = dateRangeStartEpochMs == null || timestampEpochMs >= dateRangeStartEpochMs
        val matchesEnd = dateRangeEndEpochMs == null || timestampEpochMs <= dateRangeEndEpochMs
        return matchesStart && matchesEnd
    }

    /**
     * Evaluates conversation and date-range filters as a logical AND.
     */
    fun matchesMessage(
        conversationKey: String,
        timestampEpochMs: Long,
    ): Boolean = matchesConversation(conversationKey) && matchesTimestamp(timestampEpochMs)

    fun clearMessageFilters(): RestoreContentSelection =
        copy(
            selectedConversationKeys = emptySet(),
            dateRangeStartEpochMs = null,
            dateRangeEndEpochMs = null,
        )
}

/**
 * Combined total/new/duplicate message count estimate for a [RestoreContentSelection] computed in a
 * single pass over gated [RestoreConversationSummary] entries.
 */
data class RestoreSelectionMessageEstimate(
    val totalMessageCount: Int,
    val newMessageCount: Int,
    val duplicateMessageCount: Int,
)

/**
 * Post-unlock summary of an authenticated `.psmsbak` archive or scanned SyncTech `.xml` file
 * computed during Pass 1 streaming scan.
 *
 * Preserves zero-knowledge encryption: counts and conversation summaries are computed only after
 * authenticated decryption and are never stored in plaintext headers or Drive metadata.
 */
data class RestoreArchivePreview(
    val smsCount: Int = 0,
    val mmsCount: Int = 0,
    val attachmentCount: Int = 0,
    val rulesCount: Int = 0,
    val remindersCount: Int = 0,
    val financeCount: Int = 0,
    val settingsCount: Int = 0,
    val vaultAndTrashCount: Int = 0,
    val protectedVaultCount: Int = 0,
    val includesProtectedVault: Boolean = false,
    val conflictingMessageCount: Int = 0,
    val schemaVersion: Int = 1,
    val simSubscriptions: List<SimSubscriptionBackupRecord> = emptyList(),
    val simRemappingReport: RestoreSimRemappingReport = RestoreSimRemappingReport(),
    val conversations: List<RestoreConversationSummary> = emptyList(),
    val earliestTimestampEpochMs: Long? = null,
    val latestTimestampEpochMs: Long? = null,
    val newMessageCount: Int = 0,
    val duplicateMessageCount: Int = 0,
) {
    val totalMessageCount: Int
        get() = smsCount + mmsCount + vaultAndTrashCount

    val hasDuplicateClassification: Boolean
        get() = newMessageCount > 0 || duplicateMessageCount > 0

    fun visibleConversations(includeProtected: Boolean): List<RestoreConversationSummary> =
        if (includeProtected) conversations else conversations.filterNot { it.isProtected }

    fun visibleMessageCount(includeProtected: Boolean): Int {
        if (includeProtected) return totalMessageCount
        var protectedInConversations = 0
        for (conversation in conversations) {
            if (conversation.isProtected) {
                protectedInConversations += conversation.messageCount
            }
        }
        val excludedCount =
            if (includesProtectedVault) {
                maxOf(protectedVaultCount, protectedInConversations)
            } else {
                protectedInConversations
            }
        return (totalMessageCount - excludedCount).coerceAtLeast(0)
    }

    fun withProtectedVaultGating(includeProtected: Boolean): RestoreArchivePreview {
        if (includeProtected) return this
        val filteredConversations = ArrayList<RestoreConversationSummary>(conversations.size)
        var hasProtectedSummaries = false
        var protectedInConversations = 0
        var protectedNew = 0
        var protectedDuplicate = 0
        var effectiveEarliest: Long? = null
        var effectiveLatest: Long? = null
        for (conversation in conversations) {
            if (conversation.isProtected) {
                hasProtectedSummaries = true
                protectedInConversations += conversation.messageCount
                protectedNew += conversation.newMessageCount
                protectedDuplicate += conversation.duplicateMessageCount
            } else {
                filteredConversations.add(conversation)
                effectiveEarliest = minPositiveTimestamp(effectiveEarliest, conversation.earliestTimestampEpochMs)
                effectiveLatest = maxPositiveTimestamp(effectiveLatest, conversation.latestTimestampEpochMs)
            }
        }
        if (!hasProtectedSummaries && !includesProtectedVault) return this
        val excludedCount =
            if (includesProtectedVault) {
                maxOf(protectedVaultCount, protectedInConversations)
            } else {
                protectedInConversations
            }
        val targetTotal = (totalMessageCount - excludedCount).coerceAtLeast(0)
        val removedMessages = (totalMessageCount - targetTotal).coerceAtLeast(0)
        val removedFromVault = minOf(vaultAndTrashCount, removedMessages)
        val remainingAfterVault = removedMessages - removedFromVault
        val removedFromSms = minOf(smsCount, remainingAfterVault)
        val removedFromMms = minOf(mmsCount, remainingAfterVault - removedFromSms)
        val remainingSmsCount = smsCount - removedFromSms
        val gatedNew = (newMessageCount - protectedNew).coerceIn(0, remainingSmsCount)
        val gatedDuplicate =
            (duplicateMessageCount - protectedDuplicate).coerceIn(0, (remainingSmsCount - gatedNew).coerceAtLeast(0))
        return copy(
            smsCount = remainingSmsCount,
            mmsCount = mmsCount - removedFromMms,
            vaultAndTrashCount = vaultAndTrashCount - removedFromVault,
            protectedVaultCount = maxOf(protectedVaultCount, removedMessages),
            includesProtectedVault = false,
            conversations = filteredConversations,
            earliestTimestampEpochMs = if (hasProtectedSummaries) effectiveEarliest else earliestTimestampEpochMs,
            latestTimestampEpochMs = if (hasProtectedSummaries) effectiveLatest else latestTimestampEpochMs,
            newMessageCount = gatedNew,
            duplicateMessageCount = gatedDuplicate,
        )
    }

    fun defaultSelection(): RestoreContentSelection =
        RestoreContentSelection(
            includeSms = totalMessageCount > 0,
            includeMmsAttachments = attachmentCount > 0,
            includeRules = rulesCount > 0,
            includeReminders = remindersCount > 0,
            includeFinance = financeCount > 0,
            includeSettings = settingsCount > 0,
        )

    /**
     * Dynamically estimates total, net-new, and duplicate message counts matching [selection] in a
     * single pass over gated Pass 1 conversation summaries without allocating intermediate lists.
     */
    fun estimateSelectedMessageCounts(
        selection: RestoreContentSelection,
        includeProtected: Boolean = true,
    ): RestoreSelectionMessageEstimate {
        if (!selection.includeSms) {
            return RestoreSelectionMessageEstimate(
                totalMessageCount = 0,
                newMessageCount = 0,
                duplicateMessageCount = 0,
            )
        }
        val gated = withProtectedVaultGating(includeProtected)
        val effectiveConversations = gated.conversations
        if (!selection.hasMessageFilter || effectiveConversations.isEmpty()) {
            return RestoreSelectionMessageEstimate(
                totalMessageCount = gated.totalMessageCount,
                newMessageCount = gated.newMessageCount,
                duplicateMessageCount = gated.duplicateMessageCount,
            )
        }
        val startBound = selection.dateRangeStartEpochMs
        val endBound = selection.dateRangeEndEpochMs
        var total = 0
        var newCount = 0
        var duplicateCount = 0
        for (conversation in effectiveConversations) {
            val matchesConversation = selection.matchesConversation(conversation.conversationKey)
            val overlapsStart = startBound == null || conversation.latestTimestampEpochMs >= startBound
            val overlapsEnd = endBound == null || conversation.earliestTimestampEpochMs <= endBound
            if (matchesConversation && overlapsStart && overlapsEnd) {
                total += conversation.messageCount
                newCount += conversation.newMessageCount
                duplicateCount += conversation.duplicateMessageCount
            }
        }
        return RestoreSelectionMessageEstimate(
            totalMessageCount = total,
            newMessageCount = newCount,
            duplicateMessageCount = duplicateCount,
        )
    }

    /**
     * Dynamically estimates the number of messages matching [selection] using the bounded Pass 1
     * conversation summaries without retaining individual message records in memory.
     */
    fun estimatedSelectedMessageCount(
        selection: RestoreContentSelection,
        includeProtected: Boolean = true,
    ): Int = estimateSelectedMessageCounts(selection, includeProtected).totalMessageCount

    /**
     * Dynamically estimates the number of net-new SMS messages matching [selection] using bounded
     * Pass 1 conversation summaries while respecting Private Vault gating.
     */
    fun estimatedSelectedNewMessageCount(
        selection: RestoreContentSelection,
        includeProtected: Boolean = true,
    ): Int = estimateSelectedMessageCounts(selection, includeProtected).newMessageCount

    /**
     * Dynamically estimates the number of already-on-device duplicate SMS messages matching
     * [selection] using bounded Pass 1 conversation summaries while respecting Private Vault gating.
     */
    fun estimatedSelectedDuplicateMessageCount(
        selection: RestoreContentSelection,
        includeProtected: Boolean = true,
    ): Int = estimateSelectedMessageCounts(selection, includeProtected).duplicateMessageCount
}

private fun minPositiveTimestamp(
    current: Long?,
    candidate: Long,
): Long? =
    when {
        candidate <= 0L -> current
        current == null || candidate < current -> candidate
        else -> current
    }

private fun maxPositiveTimestamp(
    current: Long?,
    candidate: Long,
): Long? =
    when {
        candidate <= 0L -> current
        current == null || candidate > current -> candidate
        else -> current
    }
