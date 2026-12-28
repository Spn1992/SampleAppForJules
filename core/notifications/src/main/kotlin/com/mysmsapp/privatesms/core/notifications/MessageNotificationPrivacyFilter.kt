package com.mysmsapp.privatesms.core.notifications

import android.content.ContentUris
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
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
     * Whether this filter is configured with a [ThreadTriageStateDao] to evaluate triage-level
     * mute flags during [shouldPostIncomingNotification], [shouldPostDiscreetVaultNotification],
     * and [isThreadOrSenderMuted].
     */
    val checksTriageMuteState: Boolean
        get() = threadTriageStateDao != null

    /**
     * Whether this filter is configured with a [BlockRuleMatcher] to evaluate blocklist rules
     * during [shouldPostIncomingNotification] and [shouldPostDiscreetVaultNotification].
     */
    val checksBlockRules: Boolean
        get() = blockRuleMatcher != null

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
        if (isThreadOrSenderVaulted(threadId = threadId, senderAddress = senderAddress)) {
            return false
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
                runCatching { ContentUris.parseId(providerMessageUri.toUri()) }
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

    /**
     * Evaluates whether a failed outbound SMS or MMS notification is permitted for [threadId],
     * [recipientAddress], and [providerMessageUri]. Suppresses notifications when the thread or
     * any recipient token in [recipientAddress] (including comma-/semicolon-separated group MMS
     * summaries) is vaulted, when [providerMessageUri] has an active suppression tombstone, or
     * when [providerMessageUri] resolves to `VAULT_OWNED` or `TRASH_OWNED`.
     */
    suspend fun shouldPostFailedMessageNotification(
        threadId: Long? = null,
        recipientAddress: String? = null,
        providerMessageUri: String? = null,
    ): Boolean {
        val vaulted =
            dao.isThreadOrNormalizedAddressesVaulted(
                threadId = threadId,
                normalizedAddressKeys = buildMultiRecipientVaultedAddressCandidateKeys(recipientAddress),
            )
        val suppressedByUri =
            !providerMessageUri.isNullOrBlank() &&
                (
                    dao.findTombstoneByUri(providerMessageUri) != null ||
                        resolveMessageMetaStorageState(providerMessageUri) in FAILED_SUPPRESSED_STORAGE_STATES
                )
        return !vaulted && !suppressedByUri
    }

    private suspend fun resolveMessageMetaStorageState(providerMessageUri: String): MessageStorageState? {
        val parsedId =
            runCatching { ContentUris.parseId(providerMessageUri.toUri()) }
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
    ): Boolean =
        dao.isThreadOrNormalizedAddressesVaulted(
            threadId = threadId,
            normalizedAddressKeys = buildVaultedAddressCandidateKeys(senderAddress),
        )

    private fun buildMultiRecipientVaultedAddressCandidateKeys(recipientAddress: String?): List<String> {
        if (recipientAddress.isNullOrBlank()) return emptyList()
        val keys = LinkedHashSet<String>()
        keys.addAll(buildVaultedAddressCandidateKeys(recipientAddress))
        for (token in recipientAddress.split(',', ';')) {
            if (token.isNotBlank()) {
                keys.addAll(buildVaultedAddressCandidateKeys(token))
            }
        }
        return keys.toList()
    }

    private fun buildVaultedAddressCandidateKeys(senderAddress: String?): List<String> {
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(senderAddress)
        if (normalizedSender.isEmpty()) return emptyList()
        val trimmedSender = senderAddress.orEmpty().trim()
        return if (trimmedSender.isNotEmpty() && trimmedSender != normalizedSender) {
            listOf(normalizedSender, trimmedSender)
        } else {
            listOf(normalizedSender)
        }
    }

    /**
     * Evaluates whether [threadId] or [senderAddress] is currently muted or actively snoozed,
     * reconciling any expired timed mutes or snoozes (and clearing leaked triage mute flags)
     * before reading [ThreadTriageStateDao].
     */
    @Suppress("ReturnCount")
    suspend fun isThreadOrSenderMuted(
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
        val notifModeCandidates =
            PerThreadNotificationChannelManager.candidateNotificationModeMetadataKeys(
                threadId = threadId,
                sender = senderAddress,
            )
        val reconciliation =
            PerThreadNotificationChannelManager.reconcileChatSnoozeStateWithSnapshot(
                appMetadataDao = appMetadataDao,
                threadTriageStateDao = threadTriageStateDao,
                conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
                threadId = threadId,
                sender = senderAddress,
                nowMillis = nowMillis,
                additionalMetadataKeys = notifModeCandidates.map { it.first },
            )
        if (reconciliation.status == ChatSnoozeStatus.ACTIVE) {
            return true
        }
        if (reconciliation.preferences.any { it.isEffectivelyMutedAt(nowMillis) }) {
            return true
        }

        val metadataMode =
            notifModeCandidates.firstNotNullOfOrNull { (metadataKey, _) ->
                reconciliation.metadataByKey[metadataKey]?.metadataValue
            }
        if (PerThreadNotificationChannelManager.parseAlertLevel(metadataMode) == ConversationAlertLevel.MUTED) {
            return true
        }

        val triageDao = threadTriageStateDao ?: return false
        val trimmedSender = senderAddress.orEmpty().trim()
        val triageKeys = buildTriageCandidateKeys(candidateKeys = candidateKeys, trimmedSender = trimmedSender)
        if (trimmedSender.isEmpty()) {
            return triageDao.getByThreadKeys(triageKeys).any { it.isMuted }
        }
        val lowerSender = trimmedSender.lowercase(Locale.ROOT)
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
        val triageKeySet = triageKeys.toSet()
        return triageDao.getMutedByThreadKeysOrNonThreadRows(triageKeys).any { entity ->
            entity.isMuted &&
                (
                    entity.threadKey in triageKeySet ||
                        matchesMutedSenderKey(entity.threadKey, lowerSender, normalizedSender)
                )
        }
    }

    private fun buildTriageCandidateKeys(
        candidateKeys: List<String>,
        trimmedSender: String,
    ): List<String> {
        if (trimmedSender.isEmpty()) return candidateKeys
        val keys = LinkedHashSet<String>(candidateKeys.size + 4)
        keys.addAll(candidateKeys)
        val lowerSender = trimmedSender.lowercase(Locale.ROOT)
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
        keys.add("sender:$trimmedSender")
        keys.add(lowerSender)
        keys.add(trimmedSender)
        if (normalizedSender.isNotEmpty()) {
            keys.add(normalizedSender)
        }
        return keys.toList()
    }

    companion object {
        private val FAILED_SUPPRESSED_STORAGE_STATES =
            setOf(
                MessageStorageState.VAULT_OWNED,
                MessageStorageState.TRASH_OWNED,
            )
    }
}
