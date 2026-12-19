package com.mysmsapp.privatesms.core.notifications

import android.content.ContentUris
import android.net.Uri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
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
@Suppress("LongParameterList")
class MessageNotificationPrivacyFilter private constructor(
    private val dao: VaultTrashDao,
    private val threadTriageStateDao: ThreadTriageStateDao?,
    private val blockRuleMatcher: BlockRuleMatcher?,
    private val conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao? = null,
    private val appMetadataDao: AppMetadataDao? = null,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {
    @Inject
    constructor(
        dao: VaultTrashDao,
        threadTriageStateDao: ThreadTriageStateDao,
        blockRuleMatcher: BlockRuleMatcher,
        conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
        appMetadataDao: AppMetadataDao,
    ) : this(
        dao = dao,
        threadTriageStateDao = threadTriageStateDao,
        blockRuleMatcher = blockRuleMatcher,
        conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
        appMetadataDao = appMetadataDao,
        clockMillis = System::currentTimeMillis,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        threadTriageStateDao: ThreadTriageStateDao,
        blockRuleMatcher: BlockRuleMatcher,
        conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
    ) : this(
        dao = dao,
        threadTriageStateDao = threadTriageStateDao,
        blockRuleMatcher = blockRuleMatcher,
        conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
        appMetadataDao = null,
        clockMillis = System::currentTimeMillis,
        internalMarker = 0,
    )

    @Suppress("LongParameterList")
    constructor(
        dao: VaultTrashDao,
        threadTriageStateDao: ThreadTriageStateDao?,
        blockRuleMatcher: BlockRuleMatcher?,
        conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao?,
        appMetadataDao: AppMetadataDao?,
        clockMillis: () -> Long = System::currentTimeMillis,
    ) : this(
        dao = dao,
        threadTriageStateDao = threadTriageStateDao,
        blockRuleMatcher = blockRuleMatcher,
        conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
        appMetadataDao = appMetadataDao,
        clockMillis = clockMillis,
        internalMarker = 0,
    )

    constructor(
        dao: VaultTrashDao,
        threadTriageStateDao: ThreadTriageStateDao,
        blockRuleMatcher: BlockRuleMatcher,
    ) : this(
        dao = dao,
        threadTriageStateDao = threadTriageStateDao,
        blockRuleMatcher = blockRuleMatcher,
        conversationNotificationPreferenceDao = null,
        appMetadataDao = null,
        clockMillis = System::currentTimeMillis,
        internalMarker = 0,
    )

    constructor(dao: VaultTrashDao) : this(
        dao = dao,
        threadTriageStateDao = null,
        blockRuleMatcher = null,
        conversationNotificationPreferenceDao = null,
        appMetadataDao = null,
        clockMillis = System::currentTimeMillis,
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
        conversationNotificationPreferenceDao = null,
        appMetadataDao = null,
        clockMillis = System::currentTimeMillis,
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

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    suspend fun filterEligibleNotifications(candidates: List<NotificationPayloadCandidate>): List<NotificationPayloadCandidate> {
        if (candidates.isEmpty()) return emptyList()
        val vaultedThreadIds = dao.getAllVaultedThreads().map { it.threadId }.toSet()
        val preFiltered =
            candidates.filter { candidate ->
                candidate.storageState == MessageStorageState.PROVIDER_BACKED &&
                    candidate.threadId !in vaultedThreadIds
            }
        if (preFiltered.isEmpty()) return emptyList()

        val persistedById =
            dao
                .getMessageMetasByIds(preFiltered.map { it.messageMetaId })
                .associateBy { it.messageMetaId }

        val nowMillis = clockMillis()
        val snoozeStatuses =
            if (appMetadataDao != null) {
                preFiltered.map { candidate ->
                    PerThreadNotificationChannelManager.reconcileChatSnoozeState(
                        appMetadataDao = appMetadataDao,
                        threadTriageStateDao = threadTriageStateDao,
                        conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
                        threadId = candidate.threadId,
                        sender = candidate.senderDisplay,
                        nowMillis = nowMillis,
                    )
                }
            } else {
                List(preFiltered.size) { ChatSnoozeStatus.NONE }
            }

        val candidateKeysByItem =
            preFiltered.map { candidate ->
                PerThreadNotificationChannelManager.candidateThreadKeys(
                    threadId = candidate.threadId,
                    sender = candidate.senderDisplay,
                )
            }
        val allLookupKeys = candidateKeysByItem.flatten().distinct()
        val triageByKey =
            if (threadTriageStateDao != null && allLookupKeys.isNotEmpty()) {
                threadTriageStateDao.getByThreadKeysMap(allLookupKeys)
            } else {
                emptyMap()
            }
        val prefByKey =
            if (conversationNotificationPreferenceDao != null && allLookupKeys.isNotEmpty()) {
                conversationNotificationPreferenceDao.getByThreadKeys(allLookupKeys).associateBy { it.threadKey }
            } else {
                emptyMap()
            }
        var cachedMutedSenderRows: List<ThreadTriageStateEntity>? = null

        return preFiltered.filterIndexed { index, candidate ->
            if (snoozeStatuses[index] == ChatSnoozeStatus.ACTIVE) {
                return@filterIndexed false
            }
            if (persistedById[candidate.messageMetaId]?.storageState != MessageStorageState.PROVIDER_BACKED) {
                return@filterIndexed false
            }
            val keys = candidateKeysByItem[index]
            if (keys.any { key -> triageByKey[key]?.isMuted == true || prefByKey[key]?.isEffectivelyMuted() == true }) {
                return@filterIndexed false
            }
            if (threadTriageStateDao != null) {
                val trimmedSender = candidate.senderDisplay.trim()
                if (trimmedSender.isNotEmpty()) {
                    val lowerSender = trimmedSender.lowercase(Locale.ROOT)
                    val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
                    val mutedRows =
                        cachedMutedSenderRows ?: threadTriageStateDao.getMutedSenderStatesBounded().also {
                            cachedMutedSenderRows = it
                        }
                    if (matchesMutedSenderRows(mutedRows, lowerSender, normalizedSender)) {
                        return@filterIndexed false
                    }
                }
            }
            blockRuleMatcher?.isBlocked(candidate.senderDisplay, candidate.bodyPreview) != true
        }
    }

    @Suppress("ReturnCount")
    private suspend fun isThreadOrSenderMuted(
        threadId: Long?,
        senderAddress: String?,
    ): Boolean {
        val candidateKeys =
            PerThreadNotificationChannelManager.candidateThreadKeys(
                threadId = threadId,
                sender = senderAddress,
            )
        if (candidateKeys.isEmpty()) return false

        val snoozeStatus =
            PerThreadNotificationChannelManager.reconcileChatSnoozeState(
                appMetadataDao = appMetadataDao,
                threadTriageStateDao = threadTriageStateDao,
                conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
                threadId = threadId,
                sender = senderAddress,
                nowMillis = clockMillis(),
            )
        if (snoozeStatus == ChatSnoozeStatus.ACTIVE) {
            return true
        }

        val prefDao = conversationNotificationPreferenceDao
        if (prefDao != null && prefDao.getByThreadKeys(candidateKeys).any { it.isEffectivelyMuted() }) {
            return true
        }

        val metadataMode =
            appMetadataDao?.let { metadataDao ->
                PerThreadNotificationChannelManager
                    .candidateNotificationModeMetadataKeys(threadId = threadId, sender = senderAddress)
                    .firstNotNullOfOrNull { (metadataKey, _) ->
                        runCatching { metadataDao.getByKey(metadataKey)?.metadataValue }.getOrNull()
                    }
            }
        if (PerThreadNotificationChannelManager.parseAlertLevel(metadataMode) == ConversationAlertLevel.MUTED) {
            return true
        }

        val triageDao = threadTriageStateDao ?: return false
        if (candidateKeys.any { key -> triageDao.getByThreadKey(key)?.isMuted == true }) {
            return true
        }

        val trimmedSender = senderAddress.orEmpty().trim()
        if (trimmedSender.isEmpty()) return false
        val lowerSender = trimmedSender.lowercase(Locale.ROOT)
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
        return matchesMutedSenderRows(
            mutedSenderRows = triageDao.getMutedStates(),
            lowerSender = lowerSender,
            normalizedSender = normalizedSender,
        )
    }

    private fun matchesMutedSenderRows(
        mutedSenderRows: List<ThreadTriageStateEntity>,
        lowerSender: String,
        normalizedSender: String,
    ): Boolean =
        mutedSenderRows.any { entity ->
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
