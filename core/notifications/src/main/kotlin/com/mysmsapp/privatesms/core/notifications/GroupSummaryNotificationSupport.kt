package com.mysmsapp.privatesms.core.notifications

import android.content.Context

internal data class GroupSummaryThreadSnapshot(
    val notificationId: Int,
    val threadId: Long?,
    val sender: String,
    val displayTitle: String,
    val latestPreviewText: String,
    val messageCount: Int,
    val latestTimestampMs: Long,
)

internal data class GroupSummaryMarkAllPayload(
    val threadIds: LongArray,
    val senders: Array<String>,
    val notificationIds: IntArray,
)

internal data class GroupSummaryPresentation(
    val summaryText: String,
    val inboxLines: List<String>,
    val markAllPayload: GroupSummaryMarkAllPayload?,
)

internal object GroupSummaryNotificationSupport {
    private const val MAX_INBOX_LINES = 5

    fun buildPresentation(
        context: Context,
        activeChildIds: Set<Int>,
        trackedSnapshots: List<GroupSummaryThreadSnapshot>,
        previewPrivacyMode: NotificationPreviewPrivacyMode,
        isLocked: Boolean,
    ): GroupSummaryPresentation {
        val reconciled =
            trackedSnapshots
                .filter { it.notificationId in activeChildIds }
                .sortedByDescending { it.latestTimestampMs }
        val hideDetails = isLocked || previewPrivacyMode.hidesSenderIdentity
        val chatCount = maxOf(reconciled.size, activeChildIds.size)
        val untrackedChildCount = (activeChildIds.size - reconciled.size).coerceAtLeast(0)
        val messageCount = reconciled.sumOf { it.messageCount.coerceAtLeast(1) } + untrackedChildCount
        val summaryText = formatSummaryText(context, messageCount = messageCount, chatCount = chatCount)
        val inboxLines =
            if (hideDetails) {
                emptyList()
            } else {
                buildInboxLines(context, reconciled, previewPrivacyMode)
            }
        val markAllPayload =
            if (hideDetails) {
                null
            } else {
                buildMarkAllPayload(reconciled)
            }
        return GroupSummaryPresentation(
            summaryText = summaryText,
            inboxLines = inboxLines,
            markAllPayload = markAllPayload,
        )
    }

    private fun formatSummaryText(
        context: Context,
        messageCount: Int,
        chatCount: Int,
    ): String {
        if (messageCount <= 0) {
            return context.getString(R.string.notification_group_summary_text)
        }
        val messagesPart =
            context.resources.getQuantityString(
                R.plurals.notification_group_summary_messages,
                messageCount,
                messageCount,
            )
        if (chatCount <= 1) {
            return messagesPart
        }
        val chatsPart =
            context.resources.getQuantityString(
                R.plurals.notification_group_summary_chats,
                chatCount,
                chatCount,
            )
        return context.getString(
            R.string.notification_group_summary_messages_from_chats,
            messagesPart,
            chatsPart,
        )
    }

    private fun buildInboxLines(
        context: Context,
        reconciled: List<GroupSummaryThreadSnapshot>,
        previewPrivacyMode: NotificationPreviewPrivacyMode,
    ): List<String> =
        reconciled.take(MAX_INBOX_LINES).mapNotNull { entry ->
            val senderLabel = entry.displayTitle.trim()
            if (senderLabel.isEmpty()) return@mapNotNull null
            if (previewPrivacyMode.hidesMessageContent) {
                return@mapNotNull senderLabel
            }
            val rawPreview = entry.latestPreviewText.trim()
            val preview =
                if (previewPrivacyMode.masksOtpCodes) {
                    maskOtpCodesInPreviewText(rawPreview)
                } else {
                    rawPreview
                }
            if (preview.isEmpty()) {
                senderLabel
            } else {
                context.getString(R.string.notification_group_summary_line_format, senderLabel, preview)
            }
        }

    private fun buildMarkAllPayload(reconciled: List<GroupSummaryThreadSnapshot>): GroupSummaryMarkAllPayload? {
        val actionable =
            reconciled.filter { entry ->
                val hasValidThreadId = entry.threadId != null && entry.threadId > 0L
                hasValidThreadId || entry.sender.isNotBlank()
            }
        if (actionable.isEmpty()) return null
        return GroupSummaryMarkAllPayload(
            threadIds = LongArray(actionable.size) { index -> actionable[index].threadId ?: -1L },
            senders = Array(actionable.size) { index -> actionable[index].sender },
            notificationIds = IntArray(actionable.size) { index -> actionable[index].notificationId },
        )
    }
}
