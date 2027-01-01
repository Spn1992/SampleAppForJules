package com.mysmsapp.privatesms.core.notifications

import android.content.ContentUris
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.CompiledBlockRuleSnapshot
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.CancellationException
import java.util.Locale

@Suppress("LongParameterList")
internal class BatchedNotificationPrivacyEvaluator(
    private val dao: VaultTrashDao,
    private val threadTriageStateDao: ThreadTriageStateDao?,
    private val blockRuleMatcher: BlockRuleMatcher?,
    private val conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao?,
    private val appMetadataDao: AppMetadataDao?,
    private val clockMillis: () -> Long,
    private val savedContactMembershipChecker: SavedContactMembershipChecker = SavedContactMembershipChecker.EMPTY,
) {
    suspend fun evaluate(candidates: List<IncomingNotificationCandidate>): List<Boolean> {
        if (candidates.isEmpty()) return emptyList()
        val prepared = candidates.map(::prepareCandidate)
        val state = preloadPrivacyState(prepared)
        val nowMillis = clockMillis()
        val results = ArrayList<Boolean>(prepared.size)
        for (item in prepared) {
            results += isCandidateAllowed(item = item, state = state, nowMillis = nowMillis)
        }
        return results
    }

    private suspend fun preloadPrivacyState(prepared: List<PreparedCandidate>): PreloadedPrivacyState {
        val metadataSnapshot = preloadMetadataSnapshot()
        val vaultState = preloadVaultState(metadataSnapshot)
        val blockRuleSnapshot = blockRuleMatcher?.loadCompiledSnapshot()
        val savedContactsBySender =
            if (blockRuleSnapshot != null && !blockRuleSnapshot.isEmpty) {
                val uniqueSenders =
                    prepared
                        .mapNotNull { it.candidate.senderAddress?.takeIf(String::isNotBlank) }
                        .distinct()
                if (uniqueSenders.isEmpty()) {
                    emptyMap()
                } else {
                    savedContactMembershipChecker.isSavedContactBatch(uniqueSenders)
                }
            } else {
                emptyMap()
            }
        val muteState = preloadMuteState(prepared, metadataSnapshot)
        val messageLookup = preloadMessageLookups(prepared)
        return PreloadedPrivacyState(
            vaultState = vaultState,
            blockRuleSnapshot = blockRuleSnapshot,
            savedContactsBySender = savedContactsBySender,
            muteState = muteState,
            messageLookup = messageLookup,
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun preloadMetadataSnapshot(): PreloadedMetadataSnapshot {
        val metadataDao = appMetadataDao ?: return PreloadedMetadataSnapshot.EMPTY
        val rows =
            try {
                metadataDao.getByKeyAndTwoPrefixes(
                    exactKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    prefix1 = PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX,
                    prefix2 = PerThreadNotificationChannelManager.CHAT_NOTIF_MODE_METADATA_PREFIX,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                return PreloadedMetadataSnapshot.LOAD_FAILED
            }
        var preRegisteredContactsRawJson: String? = null
        val snoozeUntilByKey = HashMap<String, Long>()
        val notifModeByKey = HashMap<String, String>()
        for (entry in rows) {
            val key = entry.metadataKey
            when {
                key == VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS ->
                    preRegisteredContactsRawJson = entry.metadataValue
                key.startsWith(PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX) ->
                    entry.metadataValue
                        .trim()
                        .toLongOrNull()
                        ?.let { snoozeUntilByKey[key] = it }
                key.startsWith(PerThreadNotificationChannelManager.CHAT_NOTIF_MODE_METADATA_PREFIX) ->
                    notifModeByKey[key] = entry.metadataValue
            }
        }
        return PreloadedMetadataSnapshot(
            preRegisteredContactsRawJson = preRegisteredContactsRawJson,
            snoozeUntilByKey = snoozeUntilByKey,
            notifModeByKey = notifModeByKey,
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun preloadVaultState(metadataSnapshot: PreloadedMetadataSnapshot): VaultLookupState {
        if (metadataSnapshot.loadFailed) {
            return VaultLookupState.FAIL_CLOSED
        }
        return try {
            val resolver =
                VaultMembershipResolver(
                    vaultTrashDao = dao,
                    appMetadataDao = appMetadataDao,
                )
            val snapshot =
                if (appMetadataDao == null) {
                    resolver.loadSnapshot()
                } else {
                    resolver.loadSnapshotWithPreloadedPreRegisteredJson(
                        preloadedRawJson = metadataSnapshot.preRegisteredContactsRawJson,
                    )
                }
            VaultLookupState(
                vaultedThreadIds = snapshot.vaultedThreadIds,
                vaultedNormalizedAddresses = snapshot.vaultedNormalizedAddresses,
                failClosedAll = false,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            VaultLookupState.FAIL_CLOSED
        }
    }

    private suspend fun preloadMuteState(
        prepared: List<PreparedCandidate>,
        metadataSnapshot: PreloadedMetadataSnapshot,
    ): MuteLookupState {
        val mutedTriageRows = threadTriageStateDao?.getMutedStates()?.toMutableList() ?: mutableListOf()
        val mutedTriageKeys =
            mutedTriageRows
                .filter { it.isMuted }
                .mapTo(HashSet(mutedTriageRows.size)) { it.threadKey }

        val allCandidateKeys = prepared.flatMapTo(LinkedHashSet()) { it.candidateKeys }.toList()
        val nowMillis = clockMillis()
        val mutedPreferenceKeys = HashSet<String>()
        val expiredTimedPrefKeys = HashSet<String>()
        if (conversationNotificationPreferenceDao != null && allCandidateKeys.isNotEmpty()) {
            for (pref in conversationNotificationPreferenceDao.getByThreadKeys(allCandidateKeys)) {
                if (pref.isTimedMuteExpired(nowMillis)) {
                    expiredTimedPrefKeys += pref.threadKey
                } else if (pref.isEffectivelyMutedAt(nowMillis)) {
                    mutedPreferenceKeys += pref.threadKey
                }
            }
        }
        return MuteLookupState(
            snoozeUntilByKey = metadataSnapshot.snoozeUntilByKey,
            notifModeByKey = metadataSnapshot.notifModeByKey,
            mutedPreferenceKeys = mutedPreferenceKeys,
            expiredTimedPrefKeys = expiredTimedPrefKeys,
            mutedTriageKeys = mutedTriageKeys,
            mutedTriageRows = mutedTriageRows,
        )
    }

    private suspend fun preloadMessageLookups(prepared: List<PreparedCandidate>): MessageLookupState {
        val smsIds = LinkedHashSet<Long>()
        val mmsIds = LinkedHashSet<Long>()
        val unparsedUris = LinkedHashSet<String>()

        for (item in prepared) {
            val uri = item.nonBlankUri ?: continue
            val parsedId = item.parsedProviderId
            if (parsedId != null) {
                when (item.protocol) {
                    MessageProtocol.MMS -> mmsIds += parsedId
                    MessageProtocol.SMS -> smsIds += parsedId
                    null -> unparsedUris += uri
                }
            } else {
                unparsedUris += uri
            }
        }

        val tombstonedUris = HashSet<String>()
        val storageStateByProviderMessage = HashMap<Pair<MessageProtocol, Long>, MessageStorageState>()

        loadProtocolLookups(MessageProtocol.SMS, smsIds.toList(), tombstonedUris, storageStateByProviderMessage)
        loadProtocolLookups(MessageProtocol.MMS, mmsIds.toList(), tombstonedUris, storageStateByProviderMessage)
        if (unparsedUris.isNotEmpty()) {
            dao.findTombstonesByUris(unparsedUris.toList()).forEach { tombstone ->
                tombstonedUris += tombstone.suppressedProviderUri
            }
        }
        return MessageLookupState(
            tombstonedUris = tombstonedUris,
            storageStateByProviderMessage = storageStateByProviderMessage,
        )
    }

    private suspend fun loadProtocolLookups(
        protocol: MessageProtocol,
        providerIds: List<Long>,
        tombstonedUris: MutableSet<String>,
        storageStateByProviderMessage: MutableMap<Pair<MessageProtocol, Long>, MessageStorageState>,
    ) {
        if (providerIds.isEmpty()) return
        dao.findTombstonesByProviderIds(protocol, providerIds).forEach { tombstone ->
            tombstonedUris += tombstone.suppressedProviderUri
        }
        dao.findByProviderMessages(protocol, providerIds).forEach { meta ->
            val providerId = meta.providerMessageId ?: return@forEach
            storageStateByProviderMessage.putIfAbsent(meta.protocol to providerId, meta.storageState)
        }
    }

    @Suppress("ReturnCount")
    private suspend fun isCandidateAllowed(
        item: PreparedCandidate,
        state: PreloadedPrivacyState,
        nowMillis: Long,
    ): Boolean {
        if (state.vaultState.isVaulted(item)) return false
        if (isThreadOrSenderMuted(item = item, muteState = state.muteState, nowMillis = nowMillis)) return false
        val snapshot = state.blockRuleSnapshot
        if (snapshot != null && blockRuleMatcher != null) {
            val sender = item.candidate.senderAddress
            val isSavedContact = !sender.isNullOrBlank() && state.savedContactsBySender[sender] == true
            if (blockRuleMatcher.isBlocked(snapshot, sender, item.candidate.messageBody, isSavedContact = isSavedContact)) {
                return false
            }
        }
        return !state.messageLookup.isSuppressed(item)
    }

    @Suppress("ReturnCount")
    private suspend fun isThreadOrSenderMuted(
        item: PreparedCandidate,
        muteState: MuteLookupState,
        nowMillis: Long,
    ): Boolean {
        if (item.candidateKeys.isEmpty()) return false
        if (checkAndReconcileSnooze(item = item, muteState = muteState, nowMillis = nowMillis)) {
            return true
        }
        if (item.candidateKeys.any { it in muteState.mutedPreferenceKeys }) {
            return true
        }
        val metadataMode =
            PerThreadNotificationChannelManager
                .candidateNotificationModeMetadataKeys(
                    threadId = item.candidate.threadId,
                    sender = item.candidate.senderAddress,
                ).firstNotNullOfOrNull { (metadataKey, _) -> muteState.notifModeByKey[metadataKey] }
        if (PerThreadNotificationChannelManager.parseAlertLevel(metadataMode) == ConversationAlertLevel.MUTED) {
            return true
        }
        return threadTriageStateDao != null && muteState.isTriageMuted(item)
    }

    @Suppress("ReturnCount")
    private suspend fun checkAndReconcileSnooze(
        item: PreparedCandidate,
        muteState: MuteLookupState,
        nowMillis: Long,
    ): Boolean {
        val snoozeKeys =
            PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(
                threadId = item.candidate.threadId,
                sender = item.candidate.senderAddress,
            )
        var hasActiveSnooze = false
        val expiredKeys = mutableListOf<String>()
        if (appMetadataDao != null) {
            for (key in snoozeKeys) {
                val storedUntil = muteState.snoozeUntilByKey[key] ?: continue
                if (storedUntil > nowMillis) {
                    hasActiveSnooze = true
                } else {
                    expiredKeys.add(key)
                }
            }
        }
        val hasExpiredTimedPref = item.candidateKeys.any { it in muteState.expiredTimedPrefKeys }
        if (hasActiveSnooze) return true
        if (expiredKeys.isEmpty() && !hasExpiredTimedPref) return false

        PerThreadNotificationChannelManager.reconcileChatSnoozeState(
            appMetadataDao = appMetadataDao,
            threadTriageStateDao = threadTriageStateDao,
            conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
            threadId = item.candidate.threadId,
            sender = item.candidate.senderAddress,
            nowMillis = nowMillis,
        )
        muteState.clearExpiredSnooze(
            expiredKeys = expiredKeys,
            candidateKeys = item.candidateKeys,
            senderAddress = item.candidate.senderAddress,
        )
        return false
    }
}

private data class PreparedCandidate(
    val candidate: IncomingNotificationCandidate,
    val candidateKeys: List<String>,
    val normalizedSender: String,
    val nonBlankUri: String?,
    val protocol: MessageProtocol?,
    val parsedProviderId: Long?,
)

private class VaultLookupState(
    private val vaultedThreadIds: Set<Long>,
    private val vaultedNormalizedAddresses: Set<String>,
    private val failClosedAll: Boolean = false,
) {
    fun isVaulted(item: PreparedCandidate): Boolean {
        if (failClosedAll) return true
        val threadId = item.candidate.threadId
        if (threadId != null && threadId > 0L && threadId in vaultedThreadIds) {
            return true
        }
        return item.normalizedSender.isNotEmpty() && item.normalizedSender in vaultedNormalizedAddresses
    }

    companion object {
        val FAIL_CLOSED =
            VaultLookupState(
                vaultedThreadIds = emptySet(),
                vaultedNormalizedAddresses = emptySet(),
                failClosedAll = true,
            )
    }
}

private class MessageLookupState(
    private val tombstonedUris: Set<String>,
    private val storageStateByProviderMessage: Map<Pair<MessageProtocol, Long>, MessageStorageState>,
) {
    @Suppress("ReturnCount")
    fun isSuppressed(item: PreparedCandidate): Boolean {
        val uri = item.nonBlankUri ?: return false
        if (uri in tombstonedUris) return true
        val parsedId = item.parsedProviderId ?: return false
        val protocol = item.protocol ?: return false
        val storageState = storageStateByProviderMessage[protocol to parsedId]
        return storageState != null && storageState != MessageStorageState.PROVIDER_BACKED
    }
}

private class MuteLookupState(
    val snoozeUntilByKey: MutableMap<String, Long>,
    val notifModeByKey: Map<String, String>,
    val mutedPreferenceKeys: MutableSet<String>,
    val expiredTimedPrefKeys: MutableSet<String>,
    private val mutedTriageKeys: MutableSet<String>,
    private val mutedTriageRows: MutableList<ThreadTriageStateEntity>,
) {
    fun isTriageMuted(item: PreparedCandidate): Boolean {
        if (item.candidateKeys.any { it in mutedTriageKeys }) {
            return true
        }
        val trimmedSender =
            item.candidate.senderAddress
                .orEmpty()
                .trim()
        if (trimmedSender.isEmpty()) return false
        val lowerSender = trimmedSender.lowercase(Locale.ROOT)
        return mutedTriageRows.any { entity ->
            entity.isMuted && matchesMutedSenderKey(entity.threadKey, lowerSender, item.normalizedSender)
        }
    }

    fun clearExpiredSnooze(
        expiredKeys: List<String>,
        candidateKeys: List<String>,
        senderAddress: String?,
    ) {
        expiredKeys.forEach(snoozeUntilByKey::remove)
        val candidateKeySet = candidateKeys.toSet()
        mutedPreferenceKeys.removeAll(candidateKeySet)
        expiredTimedPrefKeys.removeAll(candidateKeySet)
        mutedTriageKeys.removeAll(candidateKeySet)
        val trimmedSender = senderAddress.orEmpty().trim()
        val lowerSender = trimmedSender.lowercase(Locale.ROOT)
        val normalizedSender =
            if (trimmedSender.isNotEmpty()) SenderAddressNormalizer.DEFAULT.normalize(trimmedSender) else ""
        val iterator = mutedTriageRows.iterator()
        while (iterator.hasNext()) {
            val row = iterator.next()
            val matches =
                row.threadKey in candidateKeySet ||
                    (trimmedSender.isNotEmpty() && matchesMutedSenderKey(row.threadKey, lowerSender, normalizedSender))
            if (matches) {
                iterator.remove()
                mutedTriageKeys.remove(row.threadKey)
            }
        }
    }
}

private class PreloadedMetadataSnapshot(
    val preRegisteredContactsRawJson: String?,
    val snoozeUntilByKey: MutableMap<String, Long>,
    val notifModeByKey: Map<String, String>,
    val loadFailed: Boolean = false,
) {
    companion object {
        val EMPTY =
            PreloadedMetadataSnapshot(
                preRegisteredContactsRawJson = null,
                snoozeUntilByKey = HashMap(),
                notifModeByKey = emptyMap(),
                loadFailed = false,
            )

        val LOAD_FAILED =
            PreloadedMetadataSnapshot(
                preRegisteredContactsRawJson = null,
                snoozeUntilByKey = HashMap(),
                notifModeByKey = emptyMap(),
                loadFailed = true,
            )
    }
}

private class PreloadedPrivacyState(
    val vaultState: VaultLookupState,
    val blockRuleSnapshot: CompiledBlockRuleSnapshot?,
    val savedContactsBySender: Map<String, Boolean>,
    val muteState: MuteLookupState,
    val messageLookup: MessageLookupState,
)

private fun prepareCandidate(candidate: IncomingNotificationCandidate): PreparedCandidate {
    val candidateKeys =
        PerThreadNotificationChannelManager.candidateThreadKeys(
            threadId = candidate.threadId,
            sender = candidate.senderAddress,
        )
    val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(candidate.senderAddress)
    val uri = candidate.providerMessageUri?.takeIf { it.isNotBlank() }
    val parsedId =
        uri?.let { nonBlankUri ->
            runCatching { ContentUris.parseId(nonBlankUri.toUri()) }
                .getOrNull()
                ?.takeIf { it > 0L }
        }
    val protocol =
        if (uri != null && parsedId != null) {
            if (uri.contains("/mms", ignoreCase = true)) {
                MessageProtocol.MMS
            } else {
                MessageProtocol.SMS
            }
        } else {
            null
        }
    return PreparedCandidate(
        candidate = candidate,
        candidateKeys = candidateKeys,
        normalizedSender = normalizedSender,
        nonBlankUri = uri,
        protocol = protocol,
        parsedProviderId = parsedId,
    )
}
