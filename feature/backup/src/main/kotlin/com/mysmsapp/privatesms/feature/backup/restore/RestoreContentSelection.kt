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
    val conflictingMessageCount: Int = 0,
    val schemaVersion: Int = 1,
    val simSubscriptions: List<SimSubscriptionBackupRecord> = emptyList(),
    val simRemappingReport: RestoreSimRemappingReport = RestoreSimRemappingReport(),
    val conversations: List<RestoreConversationSummary> = emptyList(),
    val earliestTimestampEpochMs: Long? = null,
    val latestTimestampEpochMs: Long? = null,
) {
    val totalMessageCount: Int
        get() = smsCount + mmsCount + vaultAndTrashCount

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
     * Dynamically estimates the number of messages matching [selection] using the bounded Pass 1
     * conversation summaries without retaining individual message records in memory.
     */
    fun estimatedSelectedMessageCount(selection: RestoreContentSelection): Int {
        if (!selection.includeSms) return 0
        if (!selection.hasMessageFilter || conversations.isEmpty()) return totalMessageCount
        val startBound = selection.dateRangeStartEpochMs
        val endBound = selection.dateRangeEndEpochMs
        return conversations.sumOf { conversation ->
            val matchesConversation = selection.matchesConversation(conversation.conversationKey)
            val overlapsStart = startBound == null || conversation.latestTimestampEpochMs >= startBound
            val overlapsEnd = endBound == null || conversation.earliestTimestampEpochMs <= endBound
            if (matchesConversation && overlapsStart && overlapsEnd) {
                conversation.messageCount
            } else {
                0
            }
        }
    }
}
