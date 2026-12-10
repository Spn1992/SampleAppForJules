package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState

data class NotificationPayloadCandidate(
    val messageMetaId: Long,
    val threadId: Long,
    val senderDisplay: String,
    val bodyPreview: String,
    val storageState: MessageStorageState,
)

/**
 * Enforces `SPEC.md` Sections 4.12, 4.15 & 5.3:
 * `VAULT_OWNED` and `TRASH_OWNED` messages (and any conversation locked in `vaulted_thread_rule`)
 * are strictly excluded from inbox notifications and lock-screen previews.
 */
class MessageNotificationPrivacyFilter(
    private val dao: VaultTrashDao,
) {
    suspend fun shouldPostNotification(record: MessageMetaRecord): Boolean {
        if (record.storageState != MessageStorageState.PROVIDER_BACKED) {
            return false
        }
        val persisted = dao.getMessageMetaById(record.messageMetaId) ?: return false
        if (persisted.storageState != MessageStorageState.PROVIDER_BACKED) {
            return false
        }
        if (dao.getVaultedThread(record.threadId) != null) {
            return false
        }
        return true
    }

    suspend fun filterEligibleNotifications(
        candidates: List<NotificationPayloadCandidate>,
    ): List<NotificationPayloadCandidate> {
        val vaultedThreadIds = dao.getAllVaultedThreads().map { it.threadId }.toSet()
        return candidates.filter { candidate ->
            candidate.storageState == MessageStorageState.PROVIDER_BACKED &&
                candidate.threadId !in vaultedThreadIds &&
                dao.getMessageMetaById(candidate.messageMetaId)?.storageState == MessageStorageState.PROVIDER_BACKED
        }
    }
}
