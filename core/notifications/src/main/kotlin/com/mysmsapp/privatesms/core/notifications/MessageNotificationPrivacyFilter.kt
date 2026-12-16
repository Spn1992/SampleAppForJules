package com.mysmsapp.privatesms.core.notifications

import android.content.ContentUris
import android.net.Uri
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import javax.inject.Inject
import javax.inject.Singleton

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
@Singleton
class MessageNotificationPrivacyFilter
    @Inject
    constructor(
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

        /**
         * Evaluates whether an incoming SMS or MMS notification is permitted for [threadId],
         * [senderAddress], and [providerMessageUri]. Suppresses notifications for any vaulted thread,
         * active suppression tombstone, or non-`PROVIDER_BACKED` message metadata.
         */
        suspend fun shouldPostIncomingNotification(
            threadId: Long? = null,
            senderAddress: String? = null,
            providerMessageUri: String? = null,
        ): Boolean {
            if (threadId != null && threadId > 0L && dao.getVaultedThread(threadId) != null) {
                return false
            }
            val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(senderAddress)
            if (normalizedSender.isNotEmpty()) {
                val vaultedThreads = dao.getAllVaultedThreads()
                if (vaultedThreads.any {
                        val normalizedVaulted = SenderAddressNormalizer.DEFAULT.normalize(it.normalizedAddressKey)
                        normalizedVaulted.isNotEmpty() && normalizedVaulted == normalizedSender
                    }
                ) {
                    return false
                }
            }
            if (!providerMessageUri.isNullOrBlank()) {
                if (dao.findTombstoneByUri(providerMessageUri) != null) {
                    return false
                }
                val parsedId =
                    runCatching { ContentUris.parseId(Uri.parse(providerMessageUri)) }
                        .getOrNull()
                        ?.takeIf { it > 0L }
                if (parsedId != null) {
                    val protocol =
                        if (providerMessageUri.contains("/mms", ignoreCase = true)) {
                            MessageProtocol.MMS
                        } else {
                            MessageProtocol.SMS
                        }
                    val existingMeta = dao.findByProviderMessage(protocol, parsedId)
                    if (existingMeta != null && existingMeta.storageState != MessageStorageState.PROVIDER_BACKED) {
                        return false
                    }
                }
            }
            return true
        }

        suspend fun filterEligibleNotifications(candidates: List<NotificationPayloadCandidate>): List<NotificationPayloadCandidate> {
            val vaultedThreadIds = dao.getAllVaultedThreads().map { it.threadId }.toSet()
            return candidates.filter { candidate ->
                candidate.storageState == MessageStorageState.PROVIDER_BACKED &&
                    candidate.threadId !in vaultedThreadIds &&
                    dao.getMessageMetaById(candidate.messageMetaId)?.storageState == MessageStorageState.PROVIDER_BACKED
            }
        }
    }
