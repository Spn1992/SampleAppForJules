package com.mysmsapp.privatesms.core.notifications

import android.content.ContentUris
import android.net.Uri
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import java.util.Locale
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
 * `VAULT_OWNED` and `TRASH_OWNED` messages (and any conversation locked in `vaulted_thread_rule`),
 * muted threads (`thread_triage_state.is_muted = 1`), and senders/messages matching saved
 * `block_rules` (`SENDER`, `HEADER`, `PREFIX`, `KEYWORD`) are strictly excluded from inbox
 * notifications and lock-screen previews.
 */
@Singleton
class MessageNotificationPrivacyFilter private constructor(
    private val dao: VaultTrashDao,
    private val threadTriageStateDao: ThreadTriageStateDao?,
    private val blockRuleMatcher: BlockRuleMatcher?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {
    @Inject
    constructor(
        dao: VaultTrashDao,
        threadTriageStateDao: ThreadTriageStateDao,
        blockRuleMatcher: BlockRuleMatcher,
    ) : this(
        dao = dao,
        threadTriageStateDao = threadTriageStateDao,
        blockRuleMatcher = blockRuleMatcher,
        internalMarker = 0,
    )

    constructor(dao: VaultTrashDao) : this(
        dao = dao,
        threadTriageStateDao = null,
        blockRuleMatcher = null,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        threadTriageStateDao: ThreadTriageStateDao?,
        blockRuleDao: BlockRuleDao?,
    ) : this(
        dao = dao,
        threadTriageStateDao = threadTriageStateDao,
        blockRuleMatcher = blockRuleDao?.let(::BlockRuleMatcher),
        internalMarker = 0,
    )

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
        if (isThreadOrSenderMuted(record.threadId, record.address)) {
            return false
        }
        if (blockRuleMatcher?.isBlocked(record.address, record.previewSummary) == true) {
            return false
        }
        return true
    }

    /**
     * Evaluates whether an incoming SMS or MMS notification is permitted for [threadId],
     * [senderAddress], [providerMessageUri], and optional [messageBody]. Suppresses notifications
     * for any vaulted thread, muted thread, matching block rule, active suppression tombstone, or
     * non-`PROVIDER_BACKED` message metadata.
     */
    @Suppress("CyclomaticComplexMethod")
    suspend fun shouldPostIncomingNotification(
        threadId: Long? = null,
        senderAddress: String? = null,
        providerMessageUri: String? = null,
        messageBody: String? = null,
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
        if (isThreadOrSenderMuted(threadId, senderAddress)) {
            return false
        }
        if (blockRuleMatcher?.isBlocked(senderAddress, messageBody) == true) {
            return false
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
                !isThreadOrSenderMuted(candidate.threadId, candidate.senderDisplay) &&
                blockRuleMatcher?.isBlocked(candidate.senderDisplay, candidate.bodyPreview) != true &&
                dao.getMessageMetaById(candidate.messageMetaId)?.storageState == MessageStorageState.PROVIDER_BACKED
        }
    }

    private suspend fun isThreadOrSenderMuted(
        threadId: Long?,
        senderAddress: String?,
    ): Boolean {
        val triageDao = threadTriageStateDao ?: return false
        if (threadId != null && threadId > 0L) {
            if (triageDao.getByThreadKey("thread:$threadId")?.isMuted == true) {
                return true
            }
        }
        val trimmedSender = senderAddress.orEmpty().trim()
        if (trimmedSender.isEmpty()) return false
        val lowerSender = trimmedSender.lowercase(Locale.ROOT)
        val lowerSenderKey = "sender:$lowerSender"
        if (triageDao.getByThreadKey(lowerSenderKey)?.isMuted == true) {
            return true
        }
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
        if (normalizedSender.isNotEmpty()) {
            val normalizedKey = "sender:$normalizedSender"
            if (normalizedKey != lowerSenderKey && triageDao.getByThreadKey(normalizedKey)?.isMuted == true) {
                return true
            }
        }
        return matchesAnyMutedSenderRow(triageDao, lowerSender, normalizedSender)
    }

    private suspend fun matchesAnyMutedSenderRow(
        triageDao: ThreadTriageStateDao,
        lowerSender: String,
        normalizedSender: String,
    ): Boolean =
        triageDao.getMutedStates().any { entity ->
            if (!entity.isMuted) return@any false
            val rawKey = entity.threadKey.trim()
            if (rawKey.startsWith("thread:", ignoreCase = true)) return@any false
            val candidateSender =
                if (rawKey.startsWith("sender:", ignoreCase = true)) {
                    rawKey.substring("sender:".length).trim()
                } else {
                    rawKey
                }
            if (candidateSender.isEmpty()) return@any false
            if (candidateSender.equals(lowerSender, ignoreCase = true)) return@any true
            if (normalizedSender.isEmpty()) return@any false
            val normalizedCandidate = SenderAddressNormalizer.DEFAULT.normalize(candidateSender)
            normalizedCandidate.isNotEmpty() && normalizedCandidate == normalizedSender
        }
}
