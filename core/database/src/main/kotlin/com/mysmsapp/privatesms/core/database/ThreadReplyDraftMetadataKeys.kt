package com.mysmsapp.privatesms.core.database

import java.util.Locale

/**
 * Shared `app_metadata` key builders and limits for per-thread conversation reply drafts.
 *
 * Used by `:feature:compose` (during chat-jump draft handoff), `:feature:inbox` (when loading,
 * saving, and clearing conversation reply drafts), `:core:telephony` (when pruning orphaned staged
 * MMS draft attachment files), and `:app` (when clearing drafts on Vault/Trash/Discard actions).
 */
object ThreadReplyDraftMetadataKeys {
    const val REPLY_DRAFT_KEY_PREFIX: String = "reply_draft:"
    const val REPLY_SUBJECT_DRAFT_KEY_PREFIX: String = "reply_draft_subject:"
    const val REPLY_ATTACHMENTS_DRAFT_KEY_PREFIX: String = "reply_draft_attachments:"
    const val REPLY_DRAFT_HANDOFF_NOTICE_KEY_PREFIX: String = "reply_draft_handoff_notice:"
    const val MAX_THREAD_MMS_ATTACHMENTS: Int = 10

    private const val ATTACHMENT_OVERFLOW_NOTICE_PREFIX: String = "attachments_limit_exceeded:"

    val ALL_REPLY_DRAFT_KEY_PREFIXES: List<String> =
        listOf(
            REPLY_DRAFT_KEY_PREFIX,
            REPLY_SUBJECT_DRAFT_KEY_PREFIX,
            REPLY_ATTACHMENTS_DRAFT_KEY_PREFIX,
            REPLY_DRAFT_HANDOFF_NOTICE_KEY_PREFIX,
        )

    fun replyDraftKey(
        threadId: Long,
        address: String,
    ): String? = buildThreadOrAddressKey(prefix = REPLY_DRAFT_KEY_PREFIX, threadId = threadId, address = address)

    fun replySubjectDraftKey(
        threadId: Long,
        address: String,
    ): String? = buildThreadOrAddressKey(prefix = REPLY_SUBJECT_DRAFT_KEY_PREFIX, threadId = threadId, address = address)

    fun replyAttachmentsDraftKey(
        threadId: Long,
        address: String,
    ): String? = buildThreadOrAddressKey(prefix = REPLY_ATTACHMENTS_DRAFT_KEY_PREFIX, threadId = threadId, address = address)

    fun replyDraftHandoffNoticeKey(
        threadId: Long,
        address: String,
    ): String? = buildThreadOrAddressKey(prefix = REPLY_DRAFT_HANDOFF_NOTICE_KEY_PREFIX, threadId = threadId, address = address)

    fun encodeAttachmentOverflowNotice(
        droppedCount: Int,
        maxAttachments: Int = MAX_THREAD_MMS_ATTACHMENTS,
    ): String = "$ATTACHMENT_OVERFLOW_NOTICE_PREFIX${droppedCount.coerceAtLeast(1)}:${maxAttachments.coerceAtLeast(1)}"

    fun parseAttachmentOverflowNotice(raw: String?): Pair<Int, Int>? {
        val value = raw?.trim().orEmpty()
        if (!value.startsWith(ATTACHMENT_OVERFLOW_NOTICE_PREFIX)) return null
        val payload = value.removePrefix(ATTACHMENT_OVERFLOW_NOTICE_PREFIX)
        val parts = payload.split(':')
        if (parts.size != 2) return null
        val dropped = parts[0].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val max = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return dropped to max
    }

    private fun buildThreadOrAddressKey(
        prefix: String,
        threadId: Long,
        address: String,
    ): String? {
        val trimmed = address.trim()
        return when {
            threadId > 0L -> "${prefix}thread:$threadId"
            trimmed.isNotEmpty() -> "${prefix}addr:${trimmed.lowercase(Locale.ROOT)}"
            else -> null
        }
    }
}
