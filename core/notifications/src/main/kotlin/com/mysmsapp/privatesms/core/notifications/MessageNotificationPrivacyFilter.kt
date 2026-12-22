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
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.CancellationException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Input candidate for batched incoming notification / widget privacy evaluation via
 * [MessageNotificationPrivacyFilter.evaluateIncomingNotifications].
 */
data class IncomingNotificationCandidate(
    val threadId: Long? = null,
    val senderAddress: String? = null,
    val providerMessageUri: String? = null,
    val messageBody: String? = null,
)

/**
 * Enforces `SPEC.md` Sections 4.12, 4.15 & 5.3:
 * `VAULT_OWNED` and `TRASH_OWNED` messages (and any conversation locked in `vaulted_thread_rule`),
 * muted threads (`thread_triage_state.is_muted = 1`), and senders/messages matching saved
 * `block_rules` (`SENDER`, `HEADER`, `PREFIX`, `KEYWORD`, `WILDCARD`, `NON_NUMERIC`,
 * `INTERNATIONAL_PREFIX`) are strictly excluded from inbox notifications and lock-screen previews
 * unless allowlisted in `trusted_senders`.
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

    /**
     * Batched equivalent of [shouldPostIncomingNotification] that preloads vaulted threads,
     * block rules, trusted senders, muted triage states, snooze/mode metadata, conversation
     * preferences, and message tombstones/storage states once per batch instead of per thread.
     *
     * Preserves exact parity with [shouldPostIncomingNotification], including expired snooze
     * cleanup for non-vaulted candidates whose preloaded snooze timestamps have expired.
     */
    suspend fun evaluateIncomingNotifications(candidates: List<IncomingNotificationCandidate>): List<Boolean> =
        BatchedNotificationPrivacyEvaluator(
            dao = dao,
            threadTriageStateDao = threadTriageStateDao,
            blockRuleMatcher = blockRuleMatcher,
            conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
            appMetadataDao = appMetadataDao,
            clockMillis = clockMillis,
        ).evaluate(candidates)

    /**
     * Evaluates whether an opt-in discreet Vault alert is permitted for a vaulted conversation.
     *
     * Returns `true` ONLY when the thread/sender/message belongs to the Vault AND is NOT muted,
     * snoozed, blocked, trashed, or tombstone-suppressed. Normal inbox notifications must
     * continue using [shouldPostIncomingNotification], which always returns `false` for vaulted
     * threads.
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    suspend fun shouldPostDiscreetVaultNotification(
        threadId: Long? = null,
        senderAddress: String? = null,
        providerMessageUri: String? = null,
        messageBody: String? = null,
    ): Boolean {
        if (isThreadOrSenderMuted(threadId, senderAddress)) {
            return false
        }
        if (blockRuleMatcher?.isBlocked(senderAddress, messageBody) == true) {
            return false
        }
        var isVaultOwnedMeta = false
        if (!providerMessageUri.isNullOrBlank()) {
            if (dao.findTombstoneByUri(providerMessageUri) != null) {
                return false
            }
            val storageState = resolveMessageMetaStorageState(providerMessageUri)
            if (storageState == MessageStorageState.TRASH_OWNED) {
                return false
            }
            isVaultOwnedMeta = storageState == MessageStorageState.VAULT_OWNED
        }
        return isVaultOwnedMeta || isThreadOrSenderVaulted(threadId = threadId, senderAddress = senderAddress)
    }

    private suspend fun resolveMessageMetaStorageState(providerMessageUri: String): MessageStorageState? {
        val parsedId =
            runCatching { ContentUris.parseId(Uri.parse(providerMessageUri)) }
                .getOrNull()
                ?.takeIf { it > 0L }
                ?: return null
        val protocol =
            if (providerMessageUri.contains("/mms", ignoreCase = true)) {
                MessageProtocol.MMS
            } else {
                MessageProtocol.SMS
            }
        return dao.findByProviderMessage(protocol, parsedId)?.storageState
    }

    private suspend fun isThreadOrSenderVaulted(
        threadId: Long?,
        senderAddress: String?,
    ): Boolean {
        if (threadId != null && threadId > 0L && dao.getVaultedThread(threadId) != null) {
            return true
        }
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(senderAddress)
        if (normalizedSender.isEmpty()) return false
        val vaultedThreads = dao.getAllVaultedThreads()
        return vaultedThreads.any {
            val normalizedVaulted = SenderAddressNormalizer.DEFAULT.normalize(it.normalizedAddressKey)
            normalizedVaulted.isNotEmpty() && normalizedVaulted == normalizedSender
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

        val nowMillis = clockMillis()
        val snoozeStatus =
            PerThreadNotificationChannelManager.reconcileChatSnoozeState(
                appMetadataDao = appMetadataDao,
                threadTriageStateDao = threadTriageStateDao,
                conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
                threadId = threadId,
                sender = senderAddress,
                nowMillis = nowMillis,
            )
        if (snoozeStatus == ChatSnoozeStatus.ACTIVE) {
            return true
        }

        val prefDao = conversationNotificationPreferenceDao
        if (prefDao != null && prefDao.getByThreadKeys(candidateKeys).any { it.isEffectivelyMutedAt(nowMillis) }) {
            return true
        }

        val metadataMode =
            appMetadataDao?.let { metadataDao ->
                PerThreadNotificationChannelManager
                    .candidateNotificationModeMetadataKeys(threadId = threadId, sender = senderAddress)
                    .firstNotNullOfOrNull { (metadataKey, _) ->
                        runCatching { metadataDao.getByKey(metadataKey)?.metadataValue }
                            .onFailure { throwable ->
                                if (throwable is CancellationException) throw throwable
                            }.getOrNull()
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
