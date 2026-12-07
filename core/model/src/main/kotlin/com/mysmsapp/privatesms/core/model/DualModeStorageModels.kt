package com.mysmsapp.privatesms.core.model

import kotlin.math.ceil

enum class MessageProtocol {
    SMS,
    MMS,
}

enum class MessageCustodyMode {
    ACTIVE_INBOX,
    TRASHED_SOFT_HIDDEN,
    PRIVATE_VAULT,
}

/**
 * UI and domain projection of a soft-deleted message or conversation row inside the 30-day Recycle Bin.
 *
 * Soft-deleted items remain inside Android's `TelephonyProvider` until [purgeAfterEpochMillis]
 * (or until the user taps "Delete permanently now") so trashed chats survive app uninstall or
 * switching default SMS apps (`SPEC.md` Sections 4.1 & 5.1).
 */
data class TrashedItemSummary(
    val messageId: Long,
    val conversationKey: String,
    val displayTitle: String,
    val relativeTimeLabel: String,
    val previewSnippet: String,
    val protocol: MessageProtocol,
    val attachmentCount: Int = 0,
    val trashedAtEpochMillis: Long,
    val purgeAfterEpochMillis: Long,
) {
    fun daysRemaining(nowEpochMillis: Long): Int {
        val remainingMs = (purgeAfterEpochMillis - nowEpochMillis).coerceAtLeast(0L)
        if (remainingMs == 0L) return 0
        val millisPerDay = 24.0 * 60.0 * 60.0 * 1_000.0
        return ceil(remainingMs / millisPerDay).toInt().coerceIn(0, 30)
    }

    fun formatDaysLeftBadge(nowEpochMillis: Long): String {
        val days = daysRemaining(nowEpochMillis)
        return when (days) {
            0 -> "Expires today"
            1 -> "1 day left"
            else -> "$days days left"
        }
    }
}

/**
 * Summary shown inside the explicit `Move to Private Vault?` confirmation sheet before migrating
 * a conversation out of `TelephonyProvider` into SQLCipher + Tink encrypted storage.
 */
data class VaultCandidateSummary(
    val conversationKey: String,
    val displayTitle: String,
    val messageCount: Int,
    val mmsAttachmentCount: Int,
    val hasMms: Boolean = mmsAttachmentCount > 0,
) {
    fun formatThreadSummaryLine(): String {
        val detail = when {
            mmsAttachmentCount == 1 -> "1 MMS attachment"
            mmsAttachmentCount > 1 -> "$mmsAttachmentCount MMS attachments"
            messageCount == 1 -> "1 SMS message"
            else -> "$messageCount messages"
        }
        return "$displayTitle · $detail"
    }
}

/**
 * Projection of an encrypted conversation residing exclusively inside Private Conversations
 * (`SQLCipher` + `Tink` encrypted media blobs, zero cleartext residue in `TelephonyProvider`).
 */
data class VaultThreadSummary(
    val conversationKey: String,
    val displayTitle: String,
    val previewSnippet: String,
    val messageCount: Int,
    val mmsAttachmentCount: Int,
    val lastMessageAtEpochMillis: Long,
)
