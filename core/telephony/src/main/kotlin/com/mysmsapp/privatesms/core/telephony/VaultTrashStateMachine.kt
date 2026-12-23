package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.HiddenMessageInventoryProjection
import com.mysmsapp.privatesms.core.database.HiddenMessageSummaryCounts
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.database.buildMmsDomainEnvelope
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.OffboardingRestoreOutcome
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.model.VaultTrashTransition
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.security.toHexLower
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

class VaultTrashTransitionException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Optional fault-injection seam for verifying SQLCipher transaction failure safety in unit tests.
 */
fun interface DatabaseCommitInterceptor {
    @Throws(Exception::class)
    fun beforeDatabaseCommit(
        transition: VaultTrashTransition,
        messageMetaId: Long,
    )

    companion object {
        val NO_OP = DatabaseCommitInterceptor { _, _ -> }
    }
}

/**
 * Hook invoked after a message transitions into `VAULT_OWNED`, `TRASH_OWNED`, or `PURGED`
 * so derived Passbook tables (`sms_message_meta`, `financial_transactions`, `smart_reminders`,
 * `user_transaction_overrides`, and orphaned `financial_accounts`) cascade-delete matching rows.
 */
fun interface PassbookCleanupHook {
    suspend fun onMessagesHiddenOrPurged(passbookSmsIds: List<String>)

    companion object {
        val NO_OP = PassbookCleanupHook { _ -> }
    }
}

/**
 * Callback invoked after messages transition into `VAULT_OWNED`, `TRASH_OWNED`, or `PURGED`
 * so derived `extracted_offers` rows are deleted independently of [PassbookCleanupHook].
 */
fun interface OfferCleanupHook {
    suspend fun onMessagesHiddenOrPurged(sourceSmsIds: List<String>)

    companion object {
        val NO_OP = OfferCleanupHook { _ -> }
    }
}

/**
 * Callback invoked after messages transition into `VAULT_OWNED`, `TRASH_OWNED`, or `PURGED`
 * so `pinned_messages` rows are removed independently of other cleanup hooks.
 */
fun interface PinnedMessageCleanupHook {
    suspend fun onMessagesHiddenOrPurged(messageIds: List<String>)

    companion object {
        val NO_OP = PinnedMessageCleanupHook { _ -> }
    }
}

/**
 * Callback invoked whenever SMS messages are hidden into Private Vault, soft-deleted to Recycle
 * Bin, or permanently purged so derived reminders, armed alarms, Direct Boot triggers, and posted
 * reminder notifications are deleted and cancelled atomically.
 */
fun interface ReminderCleanupHook {
    suspend fun onMessagesHiddenOrPurged(smsRowIds: List<Long>)

    companion object {
        val NO_OP = ReminderCleanupHook { _ -> }
    }
}

/**
 * Callback invoked whenever messages transition into `VAULT_OWNED` so pending scheduled
 * SMS/MMS rows, Direct Boot trigger entries, armed alarms, and staged MMS attachments for
 * the vaulted threads and normalized addresses are cancelled and removed atomically.
 */
fun interface ScheduledMessageCleanupHook {
    suspend fun onConversationsVaulted(
        threadIds: List<Long>,
        normalizedAddresses: List<String>,
    )

    companion object {
        val NO_OP = ScheduledMessageCleanupHook { _, _ -> }
    }
}

/**
 * Explicit state machine coordinating all eight Private Vault (`VAULT_OWNED`) and
 * 30-day Recycle Bin (`TRASH_OWNED`) transitions across `TelephonyProvider`, SQLCipher,
 * and Google Tink `StreamingAead` app-private media storage.
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class VaultTrashStateMachine(
    private val dao: VaultTrashDao,
    private val providerGateway: TelephonyProviderGateway,
    private val attachmentCrypto: TinkStreamingAttachmentCrypto,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val databaseCommitInterceptor: DatabaseCommitInterceptor = DatabaseCommitInterceptor.NO_OP,
    private val passbookCleanupHook: PassbookCleanupHook = PassbookCleanupHook.NO_OP,
    private val reminderCleanupHook: ReminderCleanupHook = ReminderCleanupHook.NO_OP,
    private val ioDispatcher: CoroutineDispatcher? = null,
    private val scheduledMessageCleanupHook: ScheduledMessageCleanupHook = ScheduledMessageCleanupHook.NO_OP,
    private val offerCleanupHook: OfferCleanupHook = OfferCleanupHook.NO_OP,
    private val pinnedMessageCleanupHook: PinnedMessageCleanupHook = PinnedMessageCleanupHook.NO_OP,
    private val deletionCleanupCoordinator: MessageDeletionCleanupCoordinator? = null,
    private val recycleBinRetentionMillisProvider: suspend () -> Long = {
        VaultTrashTransition.RECYCLE_BIN_RETENTION_MILLIS
    },
) {
    private val transitionMutex = Mutex()

    private suspend fun resolveRecycleBinRetentionMillis(): Long {
        val configured = recycleBinRetentionMillisProvider()
        return if (configured > 0L) configured else VaultTrashTransition.RECYCLE_BIN_RETENTION_MILLIS
    }

    /**
     * Transition 1: `PROVIDER_BACKED -> VAULT_OWNED`
     * Snapshots full SMS/MMS envelope + encrypts/verifies attachments + writes suppression
     * tombstone in SQLCipher BEFORE deleting cleartext rows from `TelephonyProvider`.
     */
    suspend fun lockToVault(messageMetaIds: List<Long>): List<MessageMetaRecord> =
        transitionMutex.withLock {
            executeBulkHideTransition(
                messageMetaIds = messageMetaIds,
                targetState = MessageStorageState.VAULT_OWNED,
                providerTransition = VaultTrashTransition.LOCK_INBOX_TO_VAULT,
                encryptedTransition = VaultTrashTransition.RESTORE_TRASH_TO_VAULT,
            )
        }

    /**
     * Transition 2: `VAULT_OWNED -> PROVIDER_BACKED`
     * Re-materializes archived SMS/MMS `pdu`, `addr`, SMIL `part`, and decrypted `_data` media
     * into `TelephonyProvider`, then updates SQLCipher back to `PROVIDER_BACKED`.
     */
    suspend fun unvaultToInbox(messageMetaIds: List<Long>): List<MessageMetaRecord> =
        transitionMutex.withLock {
            val prefetched =
                if (messageMetaIds.isEmpty()) {
                    emptyMap()
                } else {
                    dao.getMessageMetasByIds(messageMetaIds).associateBy { it.messageMetaId }
                }
            val seen = HashSet<Long>(messageMetaIds.size)
            messageMetaIds.map { id ->
                val current =
                    if (seen.add(id)) {
                        prefetched[id] ?: throw VaultTrashTransitionException("MessageMeta $id does not exist.")
                    } else {
                        requireMeta(id)
                    }
                val transition =
                    VaultTrashTransition.resolve(
                        currentState = current.storageState,
                        targetState = MessageStorageState.PROVIDER_BACKED,
                    )
                rematerializeToProvider(current, transition)
            }
        }

    /**
     * Transitions 3 & 5:
     * - `PROVIDER_BACKED -> TRASH_OWNED` (`TRASH_FROM_INBOX`)
     * - `VAULT_OWNED -> TRASH_OWNED` (`TRASH_FROM_VAULT`)
     */
    suspend fun moveToTrash(messageMetaIds: List<Long>): List<MessageMetaRecord> =
        transitionMutex.withLock {
            executeBulkHideTransition(
                messageMetaIds = messageMetaIds,
                targetState = MessageStorageState.TRASH_OWNED,
                providerTransition = VaultTrashTransition.TRASH_FROM_INBOX,
                encryptedTransition = VaultTrashTransition.TRASH_FROM_VAULT,
            )
        }

    /**
     * Transitions 4 & 6:
     * - `TRASH_OWNED -> PROVIDER_BACKED` (`RESTORE_TRASH_TO_INBOX`)
     * - `TRASH_OWNED -> VAULT_OWNED` (`RESTORE_TRASH_TO_VAULT`)
     *
     * By default, items trashed from `VAULT_OWNED` restore back to `VAULT_OWNED` unless
     * [destinationOverride] explicitly requests `PROVIDER_BACKED` (e.g. during Default-SMS offboarding).
     */
    suspend fun restoreFromTrash(
        messageMetaIds: List<Long>,
        destinationOverride: MessageStorageState? = null,
        allowVaultToCleartext: Boolean = false,
    ): List<MessageMetaRecord> =
        transitionMutex.withLock {
            val prefetched =
                if (messageMetaIds.isEmpty()) {
                    emptyMap()
                } else {
                    dao.getMessageMetasByIds(messageMetaIds).associateBy { it.messageMetaId }
                }
            val seen = HashSet<Long>(messageMetaIds.size)
            messageMetaIds.map { id ->
                val current =
                    if (seen.add(id)) {
                        prefetched[id] ?: throw VaultTrashTransitionException("MessageMeta $id does not exist.")
                    } else {
                        requireMeta(id)
                    }
                if (current.storageState != MessageStorageState.TRASH_OWNED) {
                    throw VaultTrashTransitionException(
                        "Cannot restore message $id from Recycle Bin because its state is ${current.storageState}.",
                    )
                }
                val target =
                    destinationOverride
                        ?: current.originBeforeTrash
                        ?: MessageStorageState.PROVIDER_BACKED
                if (
                    target == MessageStorageState.PROVIDER_BACKED &&
                    current.originBeforeTrash == MessageStorageState.VAULT_OWNED &&
                    !allowVaultToCleartext
                ) {
                    throw VaultTrashTransitionException(
                        "Refusing to restore Vault-originated trashed message $id to cleartext Inbox without explicit Vault authorization.",
                    )
                }
                when (target) {
                    MessageStorageState.PROVIDER_BACKED ->
                        rematerializeToProvider(
                            meta = current,
                            transition = VaultTrashTransition.RESTORE_TRASH_TO_INBOX,
                        )
                    MessageStorageState.VAULT_OWNED ->
                        moveEncryptedInternal(
                            meta = current,
                            transition = VaultTrashTransition.RESTORE_TRASH_TO_VAULT,
                            targetState = MessageStorageState.VAULT_OWNED,
                        )
                    MessageStorageState.TRASH_OWNED -> current.toDomainModel()
                }
            }
        }

    /**
     * Transition 7: `TRASH_OWNED -> PURGED` for items past their 30-day retention window.
     * Never touches `TelephonyProvider`.
     */
    suspend fun purgeExpiredTrash(nowMillis: Long = clockMillis()): Int =
        transitionMutex.withLock {
            val expired = dao.getExpiredTrashMessages(nowMillis)
            purgeOwnedMessagesInternal(
                metas = expired,
                expectedTransition = VaultTrashTransition.PURGE_TRASH_PERMANENTLY,
            )
        }

    /**
     * Transition 7 (manual Empty Bin / permanent delete of selected `TRASH_OWNED` items).
     * Never touches `TelephonyProvider`.
     */
    suspend fun emptyRecycleBin(specificMessageIds: List<Long>? = null): Int =
        transitionMutex.withLock {
            val targets =
                if (specificMessageIds == null) {
                    dao.getMessagesByState(MessageStorageState.TRASH_OWNED)
                } else {
                    dao.getMessageMetasByIds(specificMessageIds).onEach {
                        if (it.storageState != MessageStorageState.TRASH_OWNED) {
                            throw VaultTrashTransitionException(
                                "Message ${it.messageMetaId} is not in TRASH_OWNED state.",
                            )
                        }
                    }
                }
            purgeOwnedMessagesInternal(
                metas = targets,
                expectedTransition = VaultTrashTransition.PURGE_TRASH_PERMANENTLY,
            )
        }

    /**
     * Transition 8: `VAULT_OWNED -> PURGED` without touching `TelephonyProvider`.
     */
    suspend fun purgeVaultMessagesPermanently(messageMetaIds: List<Long>): Int =
        transitionMutex.withLock {
            val targets =
                dao.getMessageMetasByIds(messageMetaIds).onEach {
                    if (it.storageState != MessageStorageState.VAULT_OWNED) {
                        throw VaultTrashTransitionException(
                            "Message ${it.messageMetaId} is not in VAULT_OWNED state.",
                        )
                    }
                }
            val count =
                purgeOwnedMessagesInternal(
                    metas = targets,
                    expectedTransition = VaultTrashTransition.PURGE_VAULT_PERMANENTLY,
                )
            // Clean up vaulted thread rules (by thread ID and sender address) if no vaulted messages remain
            cleanupVaultedThreadRulesIfEmpty(
                threadIds = targets.map { it.threadId },
                senderAddresses = targets.map { it.address },
            )
            count
        }

    /**
     * Guided Default-SMS Offboarding action (Requirement 8 & Acceptance Criterion 5):
     * Re-materializes all messages in the user-chosen hidden threads (`VAULT_OWNED` and/or
     * `TRASH_OWNED`) into `TelephonyProvider` (`PROVIDER_BACKED`) before launching the system
     * default-SMS role picker.
     */
    suspend fun restoreHiddenThreadsForOffboarding(selectedHiddenKeys: Set<HiddenThreadSelectionKey>): OffboardingRestoreOutcome =
        transitionMutex.withLock {
            if (selectedHiddenKeys.isEmpty()) {
                val remaining = countHiddenMessagesBounded()
                return@withLock OffboardingRestoreOutcome(
                    restoredMessageCount = 0,
                    restoredThreadCount = 0,
                    restoredMmsAttachmentCount = 0,
                    remainingHiddenMessageCount = remaining,
                )
            }

            val matchingMessages =
                selectedHiddenKeys
                    .asSequence()
                    .filter {
                        it.storageState == MessageStorageState.VAULT_OWNED ||
                            it.storageState == MessageStorageState.TRASH_OWNED
                    }.groupBy(keySelector = { it.storageState }, valueTransform = { it.threadId })
                    .flatMap { (storageState, threadIds) ->
                        dao.getMessagesByStateAndThreadIds(
                            state = storageState,
                            threadIds = threadIds,
                        )
                    }

            var restoredAttachments = 0
            val restoredThreads = mutableSetOf<Long>()
            matchingMessages.sortedBy { it.timestampMillis }.forEach { meta ->
                val transition =
                    VaultTrashTransition.resolve(
                        currentState = meta.storageState,
                        targetState = MessageStorageState.PROVIDER_BACKED,
                    )
                rematerializeToProvider(meta, transition)
                restoredAttachments += meta.attachmentCount
                restoredThreads += meta.threadId
            }

            val remainingHidden = countHiddenMessagesBounded()

            OffboardingRestoreOutcome(
                restoredMessageCount = matchingMessages.size,
                restoredThreadCount = restoredThreads.size,
                restoredMmsAttachmentCount = restoredAttachments,
                remainingHiddenMessageCount = remainingHidden,
            )
        }

    fun observeInventory(biometricLockedFlow: Flow<Boolean>): Flow<VaultTrashInventory> =
        observeInventory(
            vaultSessionModeFlow =
                biometricLockedFlow.map { isLocked ->
                    if (isLocked) VaultSessionMode.LOCKED else VaultSessionMode.UNLOCKED_REAL
                },
        )

    @JvmName("observeInventoryBySessionMode")
    fun observeInventory(vaultSessionModeFlow: Flow<VaultSessionMode>): Flow<VaultTrashInventory> =
        combine(
            dao.observeAllHiddenMessageInventoryProjections(),
            vaultSessionModeFlow,
        ) { hiddenProjections, sessionMode ->
            buildInventoryFromProjections(
                hiddenProjections = hiddenProjections,
                isBiometricLocked = sessionMode != VaultSessionMode.UNLOCKED_REAL,
            )
        }.distinctUntilChanged().flowOnIoIfConfigured()

    /**
     * Lightweight SQL aggregate flow emitting only hidden message counts off the main thread
     * when [ioDispatcher] is configured.
     */
    fun observeHiddenMessageSummaryCounts(): Flow<HiddenMessageSummaryCounts> =
        dao.observeHiddenMessageSummaryCounts().distinctUntilChanged().flowOnIoIfConfigured()

    /**
     * Lightweight SQL aggregate flow emitting vault/recycle-bin inventory metrics off the main thread
     * when [ioDispatcher] is configured.
     */
    fun observeVaultTrashInventoryMetrics(): Flow<VaultTrashInventoryMetrics> =
        dao.observeVaultTrashInventoryMetrics().distinctUntilChanged().flowOnIoIfConfigured()

    private fun <T> Flow<T>.flowOnIoIfConfigured(): Flow<T> = ioDispatcher?.let { dispatcher -> flowOn(dispatcher) } ?: this

    private suspend fun countHiddenMessagesBounded(): Int = dao.getHiddenMessageSummaryCounts().totalHiddenCount

    // --- Internal Transition Helpers ---

    private data class PrefetchedProviderRecords(
        val smsByProviderId: Map<Long, SmsEnvelope> = emptyMap(),
        val mmsByProviderId: Map<Long, ProviderMmsRecord> = emptyMap(),
    )

    private fun prefetchProviderRecords(metas: Collection<MessageMetaEntity>): PrefetchedProviderRecords {
        val smsIds = ArrayList<Long>()
        val mmsIds = ArrayList<Long>()
        for (meta in metas) {
            if (meta.storageState != MessageStorageState.PROVIDER_BACKED) continue
            val providerId = meta.providerMessageId ?: continue
            when (meta.protocol) {
                MessageProtocol.SMS -> smsIds += providerId
                MessageProtocol.MMS -> mmsIds += providerId
            }
        }
        val smsById =
            if (smsIds.isEmpty()) {
                emptyMap()
            } else {
                providerGateway.readSmsEnvelopesByIds(smsIds).associateBy { it.originalProviderId }
            }
        val mmsById =
            if (mmsIds.isEmpty()) {
                emptyMap()
            } else {
                providerGateway.readMmsRecordsByIds(mmsIds).associateBy { it.pdu.originalPduId }
            }
        return PrefetchedProviderRecords(smsByProviderId = smsById, mmsByProviderId = mmsById)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runCleanupHooksIndependently(vararg blocks: suspend () -> Unit) {
        var firstFailure: Throwable? = null
        for (block in blocks) {
            try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (firstFailure == null) {
                    firstFailure = t
                } else {
                    firstFailure.addSuppressed(t)
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure
        }
    }

    @Suppress("LongParameterList")
    private suspend fun flushDeferredCleanupHooks(
        passbookIds: Set<String>,
        offerSourceSmsIds: Set<String>,
        pinnedMessageIds: Set<String>,
        reminderSmsIds: Set<Long>,
        vaultedThreadIds: Set<Long> = emptySet(),
        vaultedAddresses: Set<String> = emptySet(),
    ) {
        runCleanupHooksIndependently(
            {
                if (passbookIds.isNotEmpty() && deletionCleanupCoordinator != null) {
                    deletionCleanupCoordinator.cleanupDeletedMessages(
                        canonicalMessageIds = passbookIds,
                        includePassbook = true,
                        includeOffers = true,
                    )
                }
            },
            {
                if (passbookIds.isNotEmpty()) {
                    passbookCleanupHook.onMessagesHiddenOrPurged(passbookIds.toList())
                }
            },
            {
                if (offerSourceSmsIds.isNotEmpty()) {
                    offerCleanupHook.onMessagesHiddenOrPurged(offerSourceSmsIds.toList())
                }
            },
            {
                if (pinnedMessageIds.isNotEmpty()) {
                    pinnedMessageCleanupHook.onMessagesHiddenOrPurged(pinnedMessageIds.toList())
                }
            },
            {
                if (reminderSmsIds.isNotEmpty()) {
                    reminderCleanupHook.onMessagesHiddenOrPurged(reminderSmsIds.toList())
                }
            },
            {
                if (vaultedThreadIds.isNotEmpty() || vaultedAddresses.isNotEmpty()) {
                    scheduledMessageCleanupHook.onConversationsVaulted(
                        threadIds = vaultedThreadIds.toList(),
                        normalizedAddresses = vaultedAddresses.toList(),
                    )
                }
            },
        )
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private suspend fun executeBulkHideTransition(
        messageMetaIds: List<Long>,
        targetState: MessageStorageState,
        providerTransition: VaultTrashTransition,
        encryptedTransition: VaultTrashTransition,
    ): List<MessageMetaRecord> {
        if (messageMetaIds.isEmpty()) return emptyList()
        val prefetchedById = dao.getMessageMetasByIds(messageMetaIds).associateBy { it.messageMetaId }
        val distinctIds = messageMetaIds.distinct()
        val hasDuplicates = distinctIds.size != messageMetaIds.size
        val providerPrefetch = prefetchProviderRecords(prefetchedById.values)
        val pendingPassbookIds = LinkedHashSet<String>()
        val pendingOfferSourceSmsIds = LinkedHashSet<String>()
        val pendingPinnedMessageIds = LinkedHashSet<String>()
        val pendingReminderSmsIds = LinkedHashSet<Long>()
        val pendingVaultedThreadIds = LinkedHashSet<Long>()
        val pendingVaultedAddresses = LinkedHashSet<String>()

        val expectedEncryptedSource =
            when (targetState) {
                MessageStorageState.VAULT_OWNED -> MessageStorageState.TRASH_OWNED
                MessageStorageState.TRASH_OWNED -> MessageStorageState.VAULT_OWNED
                MessageStorageState.PROVIDER_BACKED -> error("Unreachable state")
            }

        try {
            if (!hasDuplicates) {
                val orderedMetas =
                    messageMetaIds.map { id ->
                        prefetchedById[id] ?: throw VaultTrashTransitionException("MessageMeta $id does not exist.")
                    }
                val encryptedMetas = orderedMetas.filter { it.storageState == expectedEncryptedSource }
                val encryptedResultsById =
                    if (encryptedMetas.size > 1) {
                        moveEncryptedBatchInternal(
                            metas = encryptedMetas,
                            transition = encryptedTransition,
                            targetState = targetState,
                            deferredPassbookIds = pendingPassbookIds,
                            deferredOfferSourceSmsIds = pendingOfferSourceSmsIds,
                            deferredPinnedMessageIds = pendingPinnedMessageIds,
                            deferredReminderSmsIds = pendingReminderSmsIds,
                            deferredVaultedThreadIds = pendingVaultedThreadIds,
                            deferredVaultedAddresses = pendingVaultedAddresses,
                        ).associateBy { it.messageMetaId }
                    } else {
                        emptyMap()
                    }
                return orderedMetas.map { current ->
                    when (current.storageState) {
                        MessageStorageState.PROVIDER_BACKED ->
                            snapshotAndHideFromProvider(
                                meta = current,
                                transition = providerTransition,
                                targetState = targetState,
                                prefetchedSms = current.providerMessageId?.let { providerPrefetch.smsByProviderId[it] },
                                prefetchedMms = current.providerMessageId?.let { providerPrefetch.mmsByProviderId[it] },
                                deferredPassbookIds = pendingPassbookIds,
                                deferredOfferSourceSmsIds = pendingOfferSourceSmsIds,
                                deferredPinnedMessageIds = pendingPinnedMessageIds,
                                deferredReminderSmsIds = pendingReminderSmsIds,
                                deferredVaultedThreadIds = pendingVaultedThreadIds,
                                deferredVaultedAddresses = pendingVaultedAddresses,
                            )
                        expectedEncryptedSource ->
                            encryptedResultsById[current.messageMetaId]
                                ?: moveEncryptedInternal(
                                    meta = current,
                                    transition = encryptedTransition,
                                    targetState = targetState,
                                    deferredPassbookIds = pendingPassbookIds,
                                    deferredOfferSourceSmsIds = pendingOfferSourceSmsIds,
                                    deferredPinnedMessageIds = pendingPinnedMessageIds,
                                    deferredReminderSmsIds = pendingReminderSmsIds,
                                    deferredVaultedThreadIds = pendingVaultedThreadIds,
                                    deferredVaultedAddresses = pendingVaultedAddresses,
                                )
                        else -> current.toDomainModel()
                    }
                }
            }

            val seen = HashSet<Long>(messageMetaIds.size)
            return messageMetaIds.map { id ->
                val isFirstSeen = seen.add(id)
                val current =
                    if (isFirstSeen) {
                        prefetchedById[id] ?: throw VaultTrashTransitionException("MessageMeta $id does not exist.")
                    } else {
                        requireMeta(id)
                    }
                when (current.storageState) {
                    MessageStorageState.PROVIDER_BACKED ->
                        snapshotAndHideFromProvider(
                            meta = current,
                            transition = providerTransition,
                            targetState = targetState,
                            prefetchedSms =
                                if (isFirstSeen) {
                                    current.providerMessageId?.let { providerPrefetch.smsByProviderId[it] }
                                } else {
                                    null
                                },
                            prefetchedMms =
                                if (isFirstSeen) {
                                    current.providerMessageId?.let { providerPrefetch.mmsByProviderId[it] }
                                } else {
                                    null
                                },
                            deferredPassbookIds = pendingPassbookIds,
                            deferredOfferSourceSmsIds = pendingOfferSourceSmsIds,
                            deferredPinnedMessageIds = pendingPinnedMessageIds,
                            deferredReminderSmsIds = pendingReminderSmsIds,
                            deferredVaultedThreadIds = pendingVaultedThreadIds,
                            deferredVaultedAddresses = pendingVaultedAddresses,
                        )
                    expectedEncryptedSource ->
                        moveEncryptedInternal(
                            meta = current,
                            transition = encryptedTransition,
                            targetState = targetState,
                            deferredPassbookIds = pendingPassbookIds,
                            deferredOfferSourceSmsIds = pendingOfferSourceSmsIds,
                            deferredPinnedMessageIds = pendingPinnedMessageIds,
                            deferredReminderSmsIds = pendingReminderSmsIds,
                            deferredVaultedThreadIds = pendingVaultedThreadIds,
                            deferredVaultedAddresses = pendingVaultedAddresses,
                        )
                    else -> current.toDomainModel()
                }
            }
        } finally {
            flushDeferredCleanupHooks(
                passbookIds = pendingPassbookIds,
                offerSourceSmsIds = pendingOfferSourceSmsIds,
                pinnedMessageIds = pendingPinnedMessageIds,
                reminderSmsIds = pendingReminderSmsIds,
                vaultedThreadIds = pendingVaultedThreadIds,
                vaultedAddresses = pendingVaultedAddresses,
            )
        }
    }

    @Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
    private suspend fun snapshotAndHideFromProvider(
        meta: MessageMetaEntity,
        transition: VaultTrashTransition,
        targetState: MessageStorageState,
        prefetchedSms: SmsEnvelope? = null,
        prefetchedMms: ProviderMmsRecord? = null,
        deferredPassbookIds: MutableSet<String>? = null,
        deferredOfferSourceSmsIds: MutableSet<String>? = null,
        deferredPinnedMessageIds: MutableSet<String>? = null,
        deferredReminderSmsIds: MutableSet<Long>? = null,
        deferredVaultedThreadIds: MutableSet<Long>? = null,
        deferredVaultedAddresses: MutableSet<String>? = null,
    ): MessageMetaRecord {
        require(transition.requiresProviderSnapshotAndDelete)
        val providerId =
            meta.providerMessageId
                ?: throw VaultTrashTransitionException(
                    "Message ${meta.messageMetaId} is PROVIDER_BACKED but missing providerMessageId.",
                )
        val now = clockMillis()
        val newlyEncryptedPaths = mutableListOf<String>()
        val recycleBinRetentionMillis =
            if (targetState == MessageStorageState.TRASH_OWNED) {
                resolveRecycleBinRetentionMillis()
            } else {
                0L
            }

        val updatedMeta =
            meta.copy(
                providerMessageId = null,
                storageState = targetState,
                originBeforeTrash =
                    if (targetState == MessageStorageState.TRASH_OWNED) {
                        MessageStorageState.PROVIDER_BACKED
                    } else {
                        null
                    },
                trashedAtMillis = if (targetState == MessageStorageState.TRASH_OWNED) now else null,
                purgeEligibleAtMillis =
                    if (targetState == MessageStorageState.TRASH_OWNED) {
                        now + recycleBinRetentionMillis
                    } else {
                        null
                    },
                updatedAtMillis = now,
            )

        val vaultRule =
            if (targetState == MessageStorageState.VAULT_OWNED) {
                VaultedThreadEntity(
                    threadId = meta.threadId,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize(meta.address),
                    lockedAtMillis = now,
                )
            } else {
                null
            }

        val savedFts =
            MessageSearchFtsEntity(
                rowId = meta.messageMetaId,
                senderAddress = meta.address,
                displayTitle = meta.displayTitle,
                searchableBody = meta.previewSummary,
            )

        // Phase 1 & 2: Read full provider envelope, encrypt + fsync + checksum-verify attachments,
        // and commit SQLCipher transaction + tombstone BEFORE deleting from TelephonyProvider.
        val committedMeta =
            try {
                when (meta.protocol) {
                    MessageProtocol.SMS -> {
                        val smsEnvelope =
                            prefetchedSms
                                ?: providerGateway.readSmsEnvelope(providerId)
                                ?: throw VaultTrashTransitionException(
                                    "SMS $providerId not found in TelephonyProvider; aborting transition.",
                                )
                        val tombstone =
                            SuppressionTombstoneEntity(
                                messageMetaId = meta.messageMetaId,
                                protocol = MessageProtocol.SMS,
                                suppressedProviderId = providerId,
                                suppressedProviderUri = providerGateway.canonicalUri(MessageProtocol.SMS, providerId),
                                envelopeFingerprint = computeSmsFingerprint(smsEnvelope),
                                ownershipState = targetState,
                                createdAtMillis = now,
                            )
                        databaseCommitInterceptor.beforeDatabaseCommit(transition, meta.messageMetaId)
                        dao.commitSmsSnapshotAndSuppressBeforeProviderDelete(
                            updatedMeta = updatedMeta,
                            smsEnvelope = ArchivedSmsEnvelopeEntity.fromDomain(meta.messageMetaId, smsEnvelope),
                            tombstone = tombstone,
                            vaultThreadRule = vaultRule,
                        )
                        updatedMeta
                    }

                    MessageProtocol.MMS -> {
                        val mmsRecord =
                            prefetchedMms
                                ?: providerGateway.readMmsRecord(providerId)
                                ?: throw VaultTrashTransitionException(
                                    "MMS PDU $providerId not found in TelephonyProvider; aborting transition.",
                                )
                        if (mmsRecord.addresses.isEmpty()) {
                            throw VaultTrashTransitionException(
                                "MMS PDU $providerId has zero addr rows; refusing unsafe snapshot.",
                            )
                        }

                        val archivedParts =
                            mmsRecord.parts.sortedBy { it.seqOrder }.map { part ->
                                val encryptedMeta =
                                    if (part.hasBinaryDataStream) {
                                        val aad = "mms:${meta.messageMetaId}:pdu:$providerId:part:${part.seqOrder}:${part.contentType}"
                                        val fileStem = "${meta.messageMetaId}_${part.seqOrder}_${UUID.randomUUID()}"
                                        providerGateway
                                            .openMmsPartInputStream(part.partId)
                                            .use { input ->
                                                attachmentCrypto.encryptAndVerifyAttachment(
                                                    plaintextSource = input,
                                                    associatedData = aad,
                                                    attachmentFileStem = fileStem,
                                                )
                                            }.also { receipt ->
                                                newlyEncryptedPaths += receipt.relativeFilePath
                                            }
                                    } else {
                                        null
                                    }

                                ArchivedMmsPartEntity(
                                    messageMetaId = meta.messageMetaId,
                                    seqOrder = part.seqOrder,
                                    seq = part.seq,
                                    contentType = part.contentType,
                                    name = part.name,
                                    charset = part.charset,
                                    contentDisposition = part.contentDisposition,
                                    fileName = part.fileName,
                                    contentId = part.contentId,
                                    contentLocation = part.contentLocation,
                                    contentTransferEncoding = part.contentTransferEncoding,
                                    textContent = if (encryptedMeta == null) part.textContent else null,
                                    originalPartId = part.partId,
                                    encryptedFileRelativePath = encryptedMeta?.relativeFilePath,
                                    plaintextSha256 = encryptedMeta?.plaintextSha256,
                                    ciphertextSha256 = encryptedMeta?.ciphertextSha256,
                                    plaintextByteSize = encryptedMeta?.plaintextByteSize,
                                    associatedData = encryptedMeta?.associatedData,
                                )
                            }

                        val archivedAddrs =
                            mmsRecord.addresses.sortedBy { it.seqOrder }.map { addr ->
                                ArchivedMmsAddrEntity(
                                    messageMetaId = meta.messageMetaId,
                                    seqOrder = addr.seqOrder,
                                    address = addr.address,
                                    addrType = addr.addrType,
                                    charset = addr.charset,
                                )
                            }

                        val photoCount =
                            archivedParts.count {
                                it.encryptedFileRelativePath != null &&
                                    it.contentType.startsWith("image/", ignoreCase = true)
                            }
                        val binaryCount = archivedParts.count { it.encryptedFileRelativePath != null }
                        val enrichedMeta =
                            updatedMeta.copy(
                                attachmentCount = binaryCount,
                                mmsPhotoCount = photoCount,
                            )

                        val tombstone =
                            SuppressionTombstoneEntity(
                                messageMetaId = meta.messageMetaId,
                                protocol = MessageProtocol.MMS,
                                suppressedProviderId = providerId,
                                suppressedProviderUri = providerGateway.canonicalUri(MessageProtocol.MMS, providerId),
                                envelopeFingerprint = computeMmsFingerprint(mmsRecord),
                                ownershipState = targetState,
                                createdAtMillis = now,
                            )

                        databaseCommitInterceptor.beforeDatabaseCommit(transition, meta.messageMetaId)
                        dao.commitMmsSnapshotAndSuppressBeforeProviderDelete(
                            updatedMeta = enrichedMeta,
                            pdu = ArchivedMmsPduEntity.fromDomain(meta.messageMetaId, mmsRecord.pdu),
                            addrs = archivedAddrs,
                            parts = archivedParts,
                            tombstone = tombstone,
                            vaultThreadRule = vaultRule,
                        )
                        enrichedMeta
                    }
                }
            } catch (e: VaultTrashTransitionException) {
                // Abort BEFORE any TelephonyProvider delete! Clean up any staged ciphertext files.
                newlyEncryptedPaths.forEach { attachmentCrypto.deleteCiphertextAttachment(it) }
                throw e
            } catch (t: Throwable) {
                // Abort BEFORE any TelephonyProvider delete! Clean up any staged ciphertext files.
                newlyEncryptedPaths.forEach { attachmentCrypto.deleteCiphertextAttachment(it) }
                throw VaultTrashTransitionException(
                    "Aborted provider delete because local SQLCipher or Tink encryption failed.",
                    t,
                )
            }

        // Phase 3: Delete cleartext rows from TelephonyProvider now that encrypted snapshot & tombstone are durable.
        val deletedOk =
            try {
                when (meta.protocol) {
                    MessageProtocol.SMS -> providerGateway.deleteSms(providerId)
                    MessageProtocol.MMS -> providerGateway.deleteMms(providerId)
                }
            } catch (t: Throwable) {
                dao.rollbackToProviderBackedAfterProviderDeleteFailure(meta, savedFts)
                newlyEncryptedPaths.forEach { attachmentCrypto.deleteCiphertextAttachment(it) }
                throw VaultTrashTransitionException(
                    "TelephonyProvider delete threw an error; rolled back SQLCipher state.",
                    t,
                )
            }

        if (!deletedOk) {
            dao.rollbackToProviderBackedAfterProviderDeleteFailure(meta, savedFts)
            newlyEncryptedPaths.forEach { attachmentCrypto.deleteCiphertextAttachment(it) }
            throw VaultTrashTransitionException(
                "TelephonyProvider refused to delete ${meta.protocol} $providerId; rolled back SQLCipher state.",
            )
        }

        // Phase 4: Cascade-delete derived Passbook, offer, reminder, pin, and star rows only after provider deletion succeeded.
        val passbookId = formatPassbookSmsId(meta.protocol, providerId)
        val reminderId = if (meta.protocol == MessageProtocol.SMS && providerId > 0L) providerId else null
        runCleanupHooksIndependently(
            {
                if (deferredPassbookIds == null && deletionCleanupCoordinator != null) {
                    deletionCleanupCoordinator.cleanupDeletedMessages(
                        canonicalMessageIds = listOf(passbookId),
                        includePassbook = true,
                        includeOffers = true,
                    )
                }
            },
            {
                if (deferredPassbookIds != null) {
                    deferredPassbookIds += passbookId
                } else {
                    passbookCleanupHook.onMessagesHiddenOrPurged(listOf(passbookId))
                }
            },
            {
                if (deferredOfferSourceSmsIds != null) {
                    deferredOfferSourceSmsIds += passbookId
                } else {
                    offerCleanupHook.onMessagesHiddenOrPurged(listOf(passbookId))
                }
            },
            {
                if (deferredPinnedMessageIds != null) {
                    deferredPinnedMessageIds += passbookId
                } else {
                    pinnedMessageCleanupHook.onMessagesHiddenOrPurged(listOf(passbookId))
                }
            },
            {
                if (reminderId != null) {
                    if (deferredReminderSmsIds != null) {
                        deferredReminderSmsIds += reminderId
                    } else {
                        reminderCleanupHook.onMessagesHiddenOrPurged(listOf(reminderId))
                    }
                }
            },
            {
                if (targetState == MessageStorageState.VAULT_OWNED) {
                    recordOrDispatchScheduledMessageCleanup(
                        metas = listOf(meta),
                        deferredVaultedThreadIds = deferredVaultedThreadIds,
                        deferredVaultedAddresses = deferredVaultedAddresses,
                    )
                }
            },
        )

        return committedMeta.toDomainModel()
    }

    private suspend fun rematerializeToProvider(
        meta: MessageMetaEntity,
        transition: VaultTrashTransition,
    ): MessageMetaRecord {
        require(transition.requiresProviderRematerialization)
        val now = clockMillis()

        return when (meta.protocol) {
            MessageProtocol.SMS -> {
                val archivedSms =
                    dao.getArchivedSms(meta.messageMetaId)?.toDomainEnvelope()
                        ?: throw VaultTrashTransitionException(
                            "Missing archived SMS envelope for message ${meta.messageMetaId}.",
                        )
                val inserted =
                    try {
                        providerGateway.insertSms(archivedSms)
                    } catch (t: Throwable) {
                        throw VaultTrashTransitionException(
                            "Failed to re-materialize SMS ${meta.messageMetaId} into TelephonyProvider.",
                            t,
                        )
                    }

                // Verify provider row exists before purging encrypted copy
                if (providerGateway.readSmsEnvelope(inserted.providerId) == null) {
                    throw VaultTrashTransitionException(
                        "Post-restore verification failed: SMS ${inserted.providerId} unreadable from provider.",
                    )
                }

                val restoredMeta =
                    meta.copy(
                        threadId = inserted.threadId,
                        providerMessageId = inserted.providerId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        originBeforeTrash = null,
                        trashedAtMillis = null,
                        purgeEligibleAtMillis = null,
                        updatedAtMillis = now,
                    )
                val ftsEntry =
                    MessageSearchFtsEntity(
                        rowId = restoredMeta.messageMetaId,
                        senderAddress = restoredMeta.address,
                        displayTitle = restoredMeta.displayTitle,
                        searchableBody = archivedSms.body,
                    )
                databaseCommitInterceptor.beforeDatabaseCommit(transition, meta.messageMetaId)
                dao.finalizeRematerializationToProviderBacked(
                    restoredMeta = restoredMeta,
                    ftsEntry = ftsEntry,
                    clearVaultThreadIfEmpty = true,
                    originalThreadId = meta.threadId,
                )
                restoredMeta.toDomainModel()
            }

            MessageProtocol.MMS -> {
                val pduEntity =
                    dao.getArchivedMmsPdu(meta.messageMetaId)
                        ?: throw VaultTrashTransitionException(
                            "Missing archived MMS PDU for message ${meta.messageMetaId}.",
                        )
                val addrEntities = dao.getArchivedMmsAddrs(meta.messageMetaId)
                val partEntities = dao.getArchivedMmsParts(meta.messageMetaId)
                val mmsEnvelope: MmsEnvelope = buildMmsDomainEnvelope(pduEntity, addrEntities, partEntities)

                val inserted =
                    try {
                        providerGateway.insertMms(mmsEnvelope) { partEntry, outputStream ->
                            val encryptedMeta =
                                partEntry.encryptedAttachment
                                    ?: throw VaultTrashTransitionException(
                                        "Missing encrypted attachment metadata for binary MMS part.",
                                    )
                            attachmentCrypto.decryptAndVerifyAttachment(encryptedMeta, outputStream)
                        }
                    } catch (e: VaultTrashTransitionException) {
                        throw e
                    } catch (t: Throwable) {
                        throw VaultTrashTransitionException(
                            "Failed to re-materialize MMS ${meta.messageMetaId} into TelephonyProvider.",
                            t,
                        )
                    }

                // Verify provider row & addr/part rows exist before removing encrypted snapshot
                val verifiedRecord = providerGateway.readMmsRecord(inserted.providerId)
                if (verifiedRecord == null || verifiedRecord.addresses.size != mmsEnvelope.addresses.size) {
                    runCatching { providerGateway.deleteMms(inserted.providerId) }
                    throw VaultTrashTransitionException(
                        "Post-restore verification failed for MMS ${inserted.providerId}.",
                    )
                }

                val searchableText =
                    buildString {
                        mmsEnvelope.pdu.subject?.let { append(it).append(' ') }
                        mmsEnvelope.parts
                            .filter { !it.isSmilPart && !it.textContent.isNullOrBlank() }
                            .forEach { append(it.textContent).append(' ') }
                    }.trim().ifEmpty { meta.previewSummary }

                val restoredMeta =
                    meta.copy(
                        threadId = inserted.threadId,
                        providerMessageId = inserted.providerId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        originBeforeTrash = null,
                        trashedAtMillis = null,
                        purgeEligibleAtMillis = null,
                        updatedAtMillis = now,
                    )
                val ftsEntry =
                    MessageSearchFtsEntity(
                        rowId = restoredMeta.messageMetaId,
                        senderAddress = restoredMeta.address,
                        displayTitle = restoredMeta.displayTitle,
                        searchableBody = searchableText,
                    )

                databaseCommitInterceptor.beforeDatabaseCommit(transition, meta.messageMetaId)
                dao.finalizeRematerializationToProviderBacked(
                    restoredMeta = restoredMeta,
                    ftsEntry = ftsEntry,
                    clearVaultThreadIfEmpty = true,
                    originalThreadId = meta.threadId,
                )

                // Remove Tink ciphertext files only after provider + SQLCipher commits succeeded
                partEntities.mapNotNull { it.encryptedFileRelativePath }.forEach { path ->
                    attachmentCrypto.deleteCiphertextAttachment(path)
                }

                restoredMeta.toDomainModel()
            }
        }
    }

    private fun buildEncryptedTransitionMeta(
        meta: MessageMetaEntity,
        targetState: MessageStorageState,
        now: Long,
        recycleBinRetentionMillis: Long,
    ): MessageMetaEntity =
        when (targetState) {
            MessageStorageState.TRASH_OWNED ->
                meta.copy(
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = meta.storageState,
                    trashedAtMillis = now,
                    purgeEligibleAtMillis = now + recycleBinRetentionMillis,
                    updatedAtMillis = now,
                )
            MessageStorageState.VAULT_OWNED ->
                meta.copy(
                    storageState = MessageStorageState.VAULT_OWNED,
                    originBeforeTrash = null,
                    trashedAtMillis = null,
                    purgeEligibleAtMillis = null,
                    updatedAtMillis = now,
                )
            MessageStorageState.PROVIDER_BACKED -> error("Unreachable state")
        }

    @Suppress("LongParameterList")
    private suspend fun moveEncryptedInternal(
        meta: MessageMetaEntity,
        transition: VaultTrashTransition,
        targetState: MessageStorageState,
        deferredPassbookIds: MutableSet<String>? = null,
        deferredOfferSourceSmsIds: MutableSet<String>? = null,
        deferredPinnedMessageIds: MutableSet<String>? = null,
        deferredReminderSmsIds: MutableSet<Long>? = null,
        deferredVaultedThreadIds: MutableSet<Long>? = null,
        deferredVaultedAddresses: MutableSet<String>? = null,
    ): MessageMetaRecord {
        require(!transition.requiresProviderSnapshotAndDelete && !transition.requiresProviderRematerialization)
        val recycleBinRetentionMillis =
            if (targetState == MessageStorageState.TRASH_OWNED) {
                resolveRecycleBinRetentionMillis()
            } else {
                0L
            }
        val updatedMeta = buildEncryptedTransitionMeta(meta, targetState, clockMillis(), recycleBinRetentionMillis)
        databaseCommitInterceptor.beforeDatabaseCommit(transition, meta.messageMetaId)
        dao.transitionEncryptedOwnershipWithoutProviderIo(
            updatedMeta = updatedMeta,
            updatedTombstoneState = targetState,
        )
        if (meta.storageState == MessageStorageState.VAULT_OWNED && targetState == MessageStorageState.TRASH_OWNED) {
            cleanupVaultedThreadRulesIfEmpty(
                threadIds = listOf(meta.threadId),
                senderAddresses = listOf(meta.address),
            )
        }
        val passbookIds = resolvePassbookSmsIds(listOf(meta))
        runCleanupHooksIndependently(
            {
                if (targetState == MessageStorageState.VAULT_OWNED) {
                    recordOrDispatchScheduledMessageCleanup(
                        metas = listOf(meta),
                        deferredVaultedThreadIds = deferredVaultedThreadIds,
                        deferredVaultedAddresses = deferredVaultedAddresses,
                    )
                }
            },
            {
                recordOrDispatchPassbookCleanup(
                    passbookIds = passbookIds,
                    deferredPassbookIds = deferredPassbookIds,
                    deferredOfferSourceSmsIds = deferredOfferSourceSmsIds,
                    deferredPinnedMessageIds = deferredPinnedMessageIds,
                    deferredReminderSmsIds = deferredReminderSmsIds,
                )
            },
        )
        return updatedMeta.toDomainModel()
    }

    @Suppress("LongParameterList")
    private suspend fun moveEncryptedBatchInternal(
        metas: List<MessageMetaEntity>,
        transition: VaultTrashTransition,
        targetState: MessageStorageState,
        deferredPassbookIds: MutableSet<String>,
        deferredOfferSourceSmsIds: MutableSet<String>,
        deferredPinnedMessageIds: MutableSet<String>,
        deferredReminderSmsIds: MutableSet<Long>,
        deferredVaultedThreadIds: MutableSet<Long>,
        deferredVaultedAddresses: MutableSet<String>,
    ): List<MessageMetaRecord> {
        require(!transition.requiresProviderSnapshotAndDelete && !transition.requiresProviderRematerialization)
        if (metas.isEmpty()) return emptyList()
        val now = clockMillis()
        val recycleBinRetentionMillis =
            if (targetState == MessageStorageState.TRASH_OWNED) {
                resolveRecycleBinRetentionMillis()
            } else {
                0L
            }
        val updatedMetas =
            metas.map { meta ->
                buildEncryptedTransitionMeta(meta, targetState, now, recycleBinRetentionMillis)
            }
        for (meta in metas) {
            databaseCommitInterceptor.beforeDatabaseCommit(transition, meta.messageMetaId)
        }
        dao.transitionEncryptedOwnershipBatchWithoutProviderIo(
            updatedMetas = updatedMetas,
            updatedTombstoneState = targetState,
        )
        if (targetState == MessageStorageState.TRASH_OWNED) {
            val movedFromVault = metas.filter { it.storageState == MessageStorageState.VAULT_OWNED }
            if (movedFromVault.isNotEmpty()) {
                cleanupVaultedThreadRulesIfEmpty(
                    threadIds = movedFromVault.map { it.threadId },
                    senderAddresses = movedFromVault.map { it.address },
                )
            }
        }
        if (targetState == MessageStorageState.VAULT_OWNED) {
            recordOrDispatchScheduledMessageCleanup(
                metas = metas,
                deferredVaultedThreadIds = deferredVaultedThreadIds,
                deferredVaultedAddresses = deferredVaultedAddresses,
            )
        }
        val passbookIds = resolvePassbookSmsIds(metas)
        recordOrDispatchPassbookCleanup(
            passbookIds = passbookIds,
            deferredPassbookIds = deferredPassbookIds,
            deferredOfferSourceSmsIds = deferredOfferSourceSmsIds,
            deferredPinnedMessageIds = deferredPinnedMessageIds,
            deferredReminderSmsIds = deferredReminderSmsIds,
        )
        return updatedMetas.map { it.toDomainModel() }
    }

    private suspend fun recordOrDispatchScheduledMessageCleanup(
        metas: List<MessageMetaEntity>,
        deferredVaultedThreadIds: MutableSet<Long>?,
        deferredVaultedAddresses: MutableSet<String>?,
    ) {
        val threadIds = metas.mapNotNull { it.threadId.takeIf { id -> id > 0L } }.distinct()
        val addresses =
            metas
                .map { SenderAddressNormalizer.DEFAULT.normalize(it.address) }
                .filter { it.isNotEmpty() }
                .distinct()
        if (threadIds.isEmpty() && addresses.isEmpty()) return
        if (deferredVaultedThreadIds != null && deferredVaultedAddresses != null) {
            deferredVaultedThreadIds.addAll(threadIds)
            deferredVaultedAddresses.addAll(addresses)
        } else {
            scheduledMessageCleanupHook.onConversationsVaulted(
                threadIds = threadIds,
                normalizedAddresses = addresses,
            )
        }
    }

    private suspend fun cleanupVaultedThreadRulesIfEmpty(
        threadIds: Collection<Long>,
        senderAddresses: Collection<String>,
    ) {
        val emptyThreadIds =
            threadIds
                .distinct()
                .filter { threadId -> !dao.existsMessageInThreadWithState(threadId, MessageStorageState.VAULT_OWNED) }
        if (emptyThreadIds.isNotEmpty() || senderAddresses.isNotEmpty()) {
            dao.cleanupVaultedThreadRulesIfEmpty(
                threadIds = emptyThreadIds,
                senderAddresses = senderAddresses,
            )
        }
    }

    @Suppress("LongParameterList")
    private suspend fun recordOrDispatchPassbookCleanup(
        passbookIds: List<String>,
        deferredPassbookIds: MutableSet<String>?,
        deferredOfferSourceSmsIds: MutableSet<String>?,
        deferredPinnedMessageIds: MutableSet<String>?,
        deferredReminderSmsIds: MutableSet<Long>?,
    ) {
        if (passbookIds.isEmpty()) return
        val smsIds = extractSmsRowIds(passbookIds)
        runCleanupHooksIndependently(
            {
                if (deferredPassbookIds == null && deletionCleanupCoordinator != null) {
                    deletionCleanupCoordinator.cleanupDeletedMessages(
                        canonicalMessageIds = passbookIds,
                        includePassbook = true,
                        includeOffers = true,
                    )
                }
            },
            {
                if (deferredPassbookIds != null) {
                    deferredPassbookIds.addAll(passbookIds)
                } else {
                    passbookCleanupHook.onMessagesHiddenOrPurged(passbookIds)
                }
            },
            {
                if (deferredOfferSourceSmsIds != null) {
                    deferredOfferSourceSmsIds.addAll(passbookIds)
                } else {
                    offerCleanupHook.onMessagesHiddenOrPurged(passbookIds)
                }
            },
            {
                if (deferredPinnedMessageIds != null) {
                    deferredPinnedMessageIds.addAll(passbookIds)
                } else {
                    pinnedMessageCleanupHook.onMessagesHiddenOrPurged(passbookIds)
                }
            },
            {
                if (smsIds.isNotEmpty()) {
                    if (deferredReminderSmsIds != null) {
                        deferredReminderSmsIds.addAll(smsIds)
                    } else {
                        reminderCleanupHook.onMessagesHiddenOrPurged(smsIds)
                    }
                }
            },
        )
    }

    private suspend fun purgeOwnedMessagesInternal(
        metas: List<MessageMetaEntity>,
        expectedTransition: VaultTrashTransition,
    ): Int {
        require(expectedTransition.isPermanentPurge)
        if (metas.isEmpty()) return 0
        val ids = metas.map { it.messageMetaId }
        val passbookIds = resolvePassbookSmsIds(metas)
        val attachmentPaths = dao.getEncryptedAttachmentPathsForMessages(ids)
        metas.forEach { databaseCommitInterceptor.beforeDatabaseCommit(expectedTransition, it.messageMetaId) }

        if (passbookIds.isNotEmpty()) {
            val smsIds = extractSmsRowIds(passbookIds)
            runCleanupHooksIndependently(
                {
                    deletionCleanupCoordinator?.cleanupDeletedMessages(
                        canonicalMessageIds = passbookIds,
                        includePassbook = true,
                        includeOffers = true,
                    )
                },
                { passbookCleanupHook.onMessagesHiddenOrPurged(passbookIds) },
                { offerCleanupHook.onMessagesHiddenOrPurged(passbookIds) },
                { pinnedMessageCleanupHook.onMessagesHiddenOrPurged(passbookIds) },
                {
                    if (smsIds.isNotEmpty()) {
                        reminderCleanupHook.onMessagesHiddenOrPurged(smsIds)
                    }
                },
            )
        }

        // Delete SQLCipher MessageMeta + FTS entries in chunked transaction
        // (cascades archived_sms, archived_mms_pdu/addr/part, and tombstones)
        dao.deleteMessageMetasAndFtsByIds(ids)

        // Unlink Tink StreamingAead ciphertext files from app-private storage (zero TelephonyProvider I/O)
        attachmentPaths.forEach { path ->
            runCatching {
                attachmentCrypto.deleteCiphertextAttachment(path)
            }
        }
        return ids.size
    }

    private fun extractSmsRowIds(passbookIds: List<String>): List<Long> =
        MessageDeletionCleanupCoordinator.extractNumericSmsRowIds(passbookIds)

    private suspend fun resolvePassbookSmsIds(metas: List<MessageMetaEntity>): List<String> {
        if (metas.isEmpty()) return emptyList()
        val result = LinkedHashSet<String>()
        val metaIds = ArrayList<Long>(metas.size)
        val smsIds = ArrayList<Long>()
        val mmsIds = ArrayList<Long>()
        val protocolByMetaId = HashMap<Long, MessageProtocol>(metas.size)
        for (meta in metas) {
            metaIds += meta.messageMetaId
            protocolByMetaId[meta.messageMetaId] = meta.protocol
            meta.providerMessageId?.let { result += formatPassbookSmsId(meta.protocol, it) }
            when (meta.protocol) {
                MessageProtocol.SMS -> smsIds += meta.messageMetaId
                MessageProtocol.MMS -> mmsIds += meta.messageMetaId
            }
        }
        for (tombstone in dao.getTombstonesByMessageMetaIds(metaIds)) {
            val protocol = protocolByMetaId[tombstone.messageMetaId] ?: tombstone.protocol
            result += formatPassbookSmsId(protocol, tombstone.suppressedProviderId)
        }
        if (smsIds.isNotEmpty()) {
            for (archivedSms in dao.getArchivedSmsByIds(smsIds)) {
                result += formatPassbookSmsId(MessageProtocol.SMS, archivedSms.originalProviderId)
            }
        }
        if (mmsIds.isNotEmpty()) {
            for (archivedMms in dao.getArchivedMmsPdusByIds(mmsIds)) {
                result += formatPassbookSmsId(MessageProtocol.MMS, archivedMms.originalPduId)
            }
        }
        return result.toList()
    }

    private fun formatPassbookSmsId(
        protocol: MessageProtocol,
        providerId: Long,
    ): String = MessageDeletionCleanupCoordinator.formatCanonicalMessageId(protocol, providerId)

    private suspend fun requireMeta(id: Long): MessageMetaEntity =
        dao.getMessageMetaById(id)
            ?: throw VaultTrashTransitionException("MessageMeta $id does not exist.")

    private fun buildInventoryFromProjections(
        hiddenProjections: List<HiddenMessageInventoryProjection>,
        isBiometricLocked: Boolean,
    ): VaultTrashInventory {
        val vaultMessages = ArrayList<HiddenMessageInventoryProjection>()
        val trashMessages = ArrayList<HiddenMessageInventoryProjection>()
        for (projection in hiddenProjections) {
            when (projection.storageState) {
                MessageStorageState.VAULT_OWNED -> vaultMessages += projection
                MessageStorageState.TRASH_OWNED -> trashMessages += projection
                MessageStorageState.PROVIDER_BACKED -> Unit
            }
        }
        return buildInventoryFromSplitProjections(vaultMessages, trashMessages, isBiometricLocked)
    }

    @Suppress("LongMethod")
    private fun buildInventoryFromSplitProjections(
        vaultMessages: List<HiddenMessageInventoryProjection>,
        rawTrashMessages: List<HiddenMessageInventoryProjection>,
        isBiometricLocked: Boolean,
    ): VaultTrashInventory {
        val visibleVaultMessages = if (isBiometricLocked) emptyList() else vaultMessages
        val visibleTrashMessages =
            (
                if (isBiometricLocked) {
                    rawTrashMessages.filter { it.originBeforeTrash != MessageStorageState.VAULT_OWNED }
                } else {
                    rawTrashMessages
                }
            ).sortedByDescending { it.trashedAtMillis ?: it.timestampMillis }

        val vaultThreads = visibleVaultMessages.groupBy { it.threadId }
        val hiddenThreadSummaries =
            buildList {
                vaultThreads.forEach { (threadId, msgs) ->
                    val latest = msgs.maxBy { it.timestampMillis }
                    add(
                        HiddenThreadSummary(
                            threadId = threadId,
                            displayTitle = latest.displayTitle,
                            addressSummary = latest.address,
                            storageState = MessageStorageState.VAULT_OWNED,
                            messageIds = msgs.map { it.messageMetaId },
                            messageCount = msgs.size,
                            mmsAttachmentCount = msgs.sumOf { it.attachmentCount },
                            latestTimestampMillis = latest.timestampMillis,
                            hasVaultOrigin = true,
                        ),
                    )
                }
                visibleTrashMessages.groupBy { it.threadId }.forEach { (threadId, msgs) ->
                    val latest = msgs.maxBy { it.timestampMillis }
                    add(
                        HiddenThreadSummary(
                            threadId = threadId,
                            displayTitle = latest.displayTitle,
                            addressSummary = latest.address,
                            storageState = MessageStorageState.TRASH_OWNED,
                            messageIds = msgs.map { it.messageMetaId },
                            messageCount = msgs.size,
                            mmsAttachmentCount = msgs.sumOf { it.attachmentCount },
                            latestTimestampMillis = latest.timestampMillis,
                            hasVaultOrigin = msgs.any { it.originBeforeTrash == MessageStorageState.VAULT_OWNED },
                        ),
                    )
                }
            }.sortedByDescending { it.latestTimestampMillis }

        val leadTrashTitle =
            visibleTrashMessages.firstOrNull()?.let { lead ->
                if (lead.protocol == MessageProtocol.MMS && !lead.displayTitle.contains("(MMS)")) {
                    "${lead.displayTitle} (MMS)"
                } else {
                    lead.displayTitle
                }
            }

        return VaultTrashInventory(
            vaultConversationCount = vaultThreads.size,
            vaultMessageCount = visibleVaultMessages.size,
            vaultMmsPhotoCount = visibleVaultMessages.sumOf { it.mmsPhotoCount },
            isVaultBiometricLocked = isBiometricLocked,
            recycleBinMessageCount = visibleTrashMessages.size,
            recycleBinMmsCount = visibleTrashMessages.count { it.protocol == MessageProtocol.MMS },
            recycleBinLeadItemTitle = leadTrashTitle,
            hiddenThreads = hiddenThreadSummaries,
        )
    }

    companion object {
        fun computeSmsFingerprint(sms: SmsEnvelope): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val payload = "SMS|${sms.address}|${sms.dateMillis}|${sms.smsType}|${sms.body}"
            return digest.digest(payload.encodeToByteArray()).toHexLower()
        }

        fun computeMmsFingerprint(mms: ProviderMmsRecord): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val addrs = mms.addresses.sortedBy { it.seqOrder }.joinToString(",") { "${it.addrType}:${it.address}" }
            val payload = "MMS|${mms.pdu.dateSeconds}|${mms.pdu.messageIdHeader.orEmpty()}|${mms.pdu.transactionId.orEmpty()}|$addrs"
            return digest.digest(payload.encodeToByteArray()).toHexLower()
        }
    }
}

data class HiddenThreadSelectionKey(
    val threadId: Long,
    val storageState: MessageStorageState,
)
