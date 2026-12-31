package com.mysmsapp.privatesms.core.notifications

import android.content.ContentUris
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.CancellationException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight offline callback for checking whether an incoming sender belongs to the user's
 * saved phonebook contacts without coupling `:core:notifications` or `:core:database` to
 * Android `ContactsContract` / `:core:telephony`.
 */
fun interface SavedContactMembershipChecker {
    fun isSavedContact(senderAddress: String): Boolean

    fun isSavedContactBatch(addresses: Collection<String>): Map<String, Boolean> = addresses.associateWith { isSavedContact(it) }

    companion object {
        val EMPTY: SavedContactMembershipChecker = SavedContactMembershipChecker { false }
    }
}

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
    private val savedContactMembershipChecker: SavedContactMembershipChecker = SavedContactMembershipChecker.EMPTY,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {
    @Inject
    constructor(
        dao: VaultTrashDao,
        threadTriageStateDao: ThreadTriageStateDao,
        blockRuleMatcher: BlockRuleMatcher,
        conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
        appMetadataDao: AppMetadataDao,
        savedContactMembershipChecker: SavedContactMembershipChecker,
    ) : this(
        dao = dao,
        threadTriageStateDao = threadTriageStateDao,
        blockRuleMatcher = blockRuleMatcher,
        conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
        appMetadataDao = appMetadataDao,
        clockMillis = System::currentTimeMillis,
        savedContactMembershipChecker = savedContactMembershipChecker,
        internalMarker = 0,
    )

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
        savedContactMembershipChecker = SavedContactMembershipChecker.EMPTY,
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
        savedContactMembershipChecker: SavedContactMembershipChecker = SavedContactMembershipChecker.EMPTY,
    ) : this(
        dao = dao,
        threadTriageStateDao = threadTriageStateDao,
        blockRuleMatcher = blockRuleMatcher,
        conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
        appMetadataDao = appMetadataDao,
        clockMillis = clockMillis,
        savedContactMembershipChecker = savedContactMembershipChecker,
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

    private val vaultMembershipResolver =
        VaultMembershipResolver(
            vaultTrashDao = dao,
            appMetadataDao = appMetadataDao,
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
     * for any vaulted thread, pre-registered private contact, muted thread, matching block rule,
     * active suppression tombstone, or non-`PROVIDER_BACKED` message metadata.
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    suspend fun shouldPostIncomingNotification(
        threadId: Long? = null,
        senderAddress: String? = null,
        providerMessageUri: String? = null,
        messageBody: String? = null,
    ): Boolean {
        if (isThreadOrSenderVaultedInRules(threadId = threadId, senderAddress = senderAddress)) {
            return false
        }
        val preloadedMetadata =
            preloadPrivacyMetadataOrNull(
                threadId = threadId,
                senderAddress = senderAddress,
            )
        if (preloadedMetadata == null && appMetadataDao != null && !senderAddress.isNullOrBlank()) {
            // Fail closed if app_metadata could not be read while verifying pre-registered contacts.
            return false
        }
        if (preloadedMetadata != null && !senderAddress.isNullOrBlank()) {
            val isPreRegistered =
                vaultMembershipResolver.isPreRegisteredAddressStrictOrDefault(
                    senderAddress = senderAddress,
                    rawJson = preloadedMetadata[VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS]?.metadataValue,
                    failClosedDefault = true,
                )
            if (isPreRegistered) {
                return false
            }
        }
        if (isThreadOrSenderMuted(threadId, senderAddress, preloadedMetadataByKey = preloadedMetadata)) {
            return false
        }
        if (isMessageBlockedByRule(blockRuleMatcher, savedContactMembershipChecker, senderAddress, messageBody)) {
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
     * pre-registered private contacts, block rules, trusted senders, muted triage states,
     * snooze/mode metadata, conversation preferences, and message tombstones/storage states once
     * per batch instead of per thread.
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
            savedContactMembershipChecker = savedContactMembershipChecker,
        ).evaluate(candidates)

    /**
     * Evaluates whether an opt-in discreet Vault alert is permitted for a vaulted conversation.
     *
     * Returns `true` ONLY when the thread/sender/message belongs to the Vault (via
     * `vaulted_thread_rule`, `VAULT_OWNED` metadata, or [VaultPreRegisteredContactsStore]) AND is
     * NOT muted, snoozed, blocked, trashed, or tombstone-suppressed. Normal inbox notifications
     * must continue using [shouldPostIncomingNotification], which always returns `false` for
     * vaulted threads and pre-registered contacts.
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    suspend fun shouldPostDiscreetVaultNotification(
        threadId: Long? = null,
        senderAddress: String? = null,
        providerMessageUri: String? = null,
        messageBody: String? = null,
    ): Boolean {
        val preloadedMetadata =
            preloadPrivacyMetadataOrNull(
                threadId = threadId,
                senderAddress = senderAddress,
            )
        if (isThreadOrSenderMuted(threadId, senderAddress, preloadedMetadataByKey = preloadedMetadata)) {
            return false
        }
        if (isMessageBlockedByRule(blockRuleMatcher, savedContactMembershipChecker, senderAddress, messageBody)) {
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
        if (isVaultOwnedMeta) return true
        return isThreadOrSenderVaulted(
            threadId = threadId,
            senderAddress = senderAddress,
            preloadedMetadata = preloadedMetadata,
            failClosed = false,
        )
    }

    /**
     * Evaluates whether a failed outbound SMS or MMS notification is permitted for [threadId],
     * [recipientAddress], and [providerMessageUri]. Suppresses notifications when the thread or
     * any recipient token in [recipientAddress] (including comma-/semicolon-separated group MMS
     * summaries) is vaulted or pre-registered in Private Vault, when [providerMessageUri] has an
     * active suppression tombstone, or when [providerMessageUri] resolves to `VAULT_OWNED` or
     * `TRASH_OWNED`.
     */
    suspend fun shouldPostFailedMessageNotification(
        threadId: Long? = null,
        recipientAddress: String? = null,
        providerMessageUri: String? = null,
    ): Boolean {
        val vaulted =
            vaultMembershipResolver.isThreadOrAddressesVaulted(
                threadId = threadId,
                recipientAddress = recipientAddress,
                failClosed = true,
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

    private suspend fun isThreadOrSenderVaultedInRules(
        threadId: Long?,
        senderAddress: String?,
    ): Boolean =
        dao.isThreadOrNormalizedAddressesVaulted(
            threadId = threadId,
            normalizedAddressKeys = VaultMembershipResolver.buildVaultedAddressCandidateKeys(senderAddress),
        )

    @Suppress("ReturnCount")
    private suspend fun isThreadOrSenderVaulted(
        threadId: Long?,
        senderAddress: String?,
        preloadedMetadata: Map<String, AppMetadataEntity>? = null,
        failClosed: Boolean = true,
    ): Boolean {
        if (isThreadOrSenderVaultedInRules(threadId = threadId, senderAddress = senderAddress)) {
            return true
        }
        if (senderAddress.isNullOrBlank() || appMetadataDao == null) {
            return false
        }
        val rawJson =
            if (preloadedMetadata != null) {
                preloadedMetadata[VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS]?.metadataValue
            } else {
                return vaultMembershipResolver.isThreadOrAddressVaulted(
                    threadId = threadId,
                    address = senderAddress,
                    failClosed = failClosed,
                )
            }
        return vaultMembershipResolver.isPreRegisteredAddressStrictOrDefault(
            senderAddress = senderAddress,
            rawJson = rawJson,
            failClosedDefault = failClosed,
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun preloadPrivacyMetadataOrNull(
        threadId: Long?,
        senderAddress: String?,
    ): Map<String, AppMetadataEntity>? {
        val metadataDao = appMetadataDao ?: return null
        val snoozeKeys =
            PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(
                threadId = threadId,
                sender = senderAddress,
            )
        val notifModeKeys =
            PerThreadNotificationChannelManager
                .candidateNotificationModeMetadataKeys(
                    threadId = threadId,
                    sender = senderAddress,
                ).map { it.first }
        val keys = LinkedHashSet<String>(snoozeKeys.size + notifModeKeys.size + 1)
        keys.addAll(snoozeKeys)
        keys.addAll(notifModeKeys)
        if (!senderAddress.isNullOrBlank()) {
            keys.add(VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS)
        }
        if (keys.isEmpty()) return emptyMap()
        return try {
            metadataDao.getByKeys(keys.toList()).associateBy { it.metadataKey }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Evaluates whether [threadId] or [senderAddress] is currently muted or actively snoozed,
     * reconciling any expired timed mutes or snoozes (and clearing leaked triage mute flags)
     * before reading [ThreadTriageStateDao].
     */
    suspend fun isThreadOrSenderMuted(
        threadId: Long?,
        senderAddress: String?,
    ): Boolean =
        isThreadOrSenderMuted(
            threadId = threadId,
            senderAddress = senderAddress,
            preloadedMetadataByKey = null,
        )

    @Suppress("ReturnCount")
    private suspend fun isThreadOrSenderMuted(
        threadId: Long?,
        senderAddress: String?,
        preloadedMetadataByKey: Map<String, AppMetadataEntity>?,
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
                preloadedMetadataByKey = preloadedMetadataByKey,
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

    companion object {
        private val FAILED_SUPPRESSED_STORAGE_STATES =
            setOf(
                MessageStorageState.VAULT_OWNED,
                MessageStorageState.TRASH_OWNED,
            )
    }
}

private suspend fun isMessageBlockedByRule(
    blockRuleMatcher: BlockRuleMatcher?,
    savedContactMembershipChecker: SavedContactMembershipChecker,
    senderAddress: String?,
    messageBody: String?,
): Boolean {
    val matcher = blockRuleMatcher ?: return false
    val isSavedContact =
        !senderAddress.isNullOrBlank() && savedContactMembershipChecker.isSavedContact(senderAddress)
    return matcher.isBlocked(senderAddress, messageBody, isSavedContact = isSavedContact)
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

@Suppress("TooGenericExceptionCaught")
private fun VaultMembershipResolver.isPreRegisteredAddressStrictOrDefault(
    senderAddress: String,
    rawJson: String?,
    failClosedDefault: Boolean,
): Boolean =
    try {
        isAddressPreRegisteredStrict(
            address = senderAddress,
            preloadedRawJson = rawJson,
        )
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        failClosedDefault
    }
