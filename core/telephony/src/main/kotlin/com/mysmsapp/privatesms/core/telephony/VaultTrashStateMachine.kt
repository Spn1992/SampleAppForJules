package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.HiddenMessageInventoryProjection
import com.mysmsapp.privatesms.core.database.HiddenMessageSummaryCounts
import com.mysmsapp.privatesms.core.database.MessageIdTimestampProjection
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.MmsHideSnapshotBatchItem
import com.mysmsapp.privatesms.core.database.RematerializationBatchItem
import com.mysmsapp.privatesms.core.database.RollbackProviderBackedBatchItem
import com.mysmsapp.privatesms.core.database.SmsHideSnapshotBatchItem
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.TrashLeadItemProjection
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.database.buildMmsDomainEnvelope
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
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
import com.mysmsapp.privatesms.core.security.AttachmentCryptoException
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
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
import java.io.InputStream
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
 * Callback invoked after archived messages are re-materialized into `TelephonyProvider`
 * and committed back to `PROVIDER_BACKED` in SQLCipher so [TelephonySyncReconciler]
 * tracks the newly assigned provider IDs for external read-state and deletion sync.
 */
fun interface ProviderRestoreSyncHook {
    fun onMessagesRestoredToProvider(restoredRecords: List<MessageMetaRecord>)

    companion object {
        val NO_OP = ProviderRestoreSyncHook { _ -> }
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
    private val providerRestoreSyncHook: ProviderRestoreSyncHook = ProviderRestoreSyncHook.NO_OP,
    private val preRegisteredContactsStore: VaultPreRegisteredContactsStore? = null,
) {
    private class RefCountedMutex {
        val mutex = Mutex()
        var refCount = 0
    }

    private val perMessageMutexes = HashMap<Long, RefCountedMutex>()

    internal fun activePerMessageLockCount(): Int = synchronized(perMessageMutexes) { perMessageMutexes.size }

    /**
     * Opens a read-only Tink `StreamingAead` decrypting [InputStream] over a vaulted attachment
     * strictly for in-memory previewing without mutating rows or writing plaintext to disk.
     */
    @Throws(AttachmentCryptoException::class)
    fun openEncryptedAttachmentInputStream(metadata: EncryptedAttachmentMetadata): InputStream =
        attachmentCrypto.openDecryptingInputStream(metadata)

    @Volatile
    internal var onInventoryProjectionBuild: (() -> Unit)? = null

    private suspend fun <T> withPerMessageLock(
        messageMetaId: Long,
        block: suspend () -> T,
    ): T {
        val entry =
            synchronized(perMessageMutexes) {
                perMessageMutexes.getOrPut(messageMetaId) { RefCountedMutex() }.also { it.refCount++ }
            }
        return try {
            entry.mutex.withLock {
                block()
            }
        } finally {
            synchronized(perMessageMutexes) {
                entry.refCount--
                if (entry.refCount <= 0) {
                    perMessageMutexes.remove(messageMetaId, entry)
                }
            }
        }
    }

    private suspend fun <T> withPerMessageLocks(
        messageMetaIds: Collection<Long>,
        block: suspend () -> T,
    ): T {
        val sortedIds = messageMetaIds.distinct().sorted()
        if (sortedIds.isEmpty()) return block()
        if (sortedIds.size == 1) return withPerMessageLock(sortedIds[0], block)

        val entries =
            synchronized(perMessageMutexes) {
                sortedIds.map { id ->
                    id to perMessageMutexes.getOrPut(id) { RefCountedMutex() }.also { it.refCount++ }
                }
            }
        val acquired = ArrayList<Mutex>(entries.size)
        return try {
            for ((_, entry) in entries) {
                entry.mutex.lock()
                acquired += entry.mutex
            }
            block()
        } finally {
            for (i in acquired.lastIndex downTo 0) {
                acquired[i].unlock()
            }
            synchronized(perMessageMutexes) {
                for ((id, entry) in entries) {
                    entry.refCount--
                    if (entry.refCount <= 0) {
                        perMessageMutexes.remove(id, entry)
                    }
                }
            }
        }
    }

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
        executeBulkHideTransition(
            messageMetaIds = messageMetaIds,
            targetState = MessageStorageState.VAULT_OWNED,
            providerTransition = VaultTrashTransition.LOCK_INBOX_TO_VAULT,
            encryptedTransition = VaultTrashTransition.RESTORE_TRASH_TO_VAULT,
        )

    /**
     * Transition 2: `VAULT_OWNED -> PROVIDER_BACKED`
     * Re-materializes archived SMS/MMS `pdu`, `addr`, SMIL `part`, and decrypted `_data` media
     * into `TelephonyProvider`, then updates SQLCipher back to `PROVIDER_BACKED`.
     */
    suspend fun unvaultToInbox(messageMetaIds: List<Long>): List<MessageMetaRecord> {
        if (messageMetaIds.isEmpty()) return emptyList()
        if (messageMetaIds.distinct().size != messageMetaIds.size) {
            return messageMetaIds.map { id -> unvaultSingleToInbox(id) }
        }
        val results = ArrayList<MessageMetaRecord>(messageMetaIds.size)
        for (chunk in messageMetaIds.chunked(LOCK_BATCH_SIZE)) {
            results.addAll(unvaultChunkToInbox(chunk))
        }
        return results
    }

    private suspend fun unvaultSingleToInbox(id: Long): MessageMetaRecord {
        val ciphertextPathsToDelete = mutableListOf<String>()
        val restored =
            withPerMessageLock(id) {
                val current = requireMeta(id)
                val transition =
                    VaultTrashTransition.resolve(
                        currentState = current.storageState,
                        targetState = MessageStorageState.PROVIDER_BACKED,
                    )
                rematerializeBatchToProvider(
                    items = listOf(current to transition),
                    deferredCiphertextPathsToDelete = ciphertextPathsToDelete,
                ).single()
            }
        unlinkCiphertextAttachments(ciphertextPathsToDelete, swallowErrors = false)
        return restored
    }

    private suspend fun unvaultChunkToInbox(chunk: List<Long>): List<MessageMetaRecord> {
        val ciphertextPathsToDelete = mutableListOf<String>()
        return try {
            withPerMessageLocks(chunk) {
                val freshById = dao.getMessageMetasByIds(chunk).associateBy { it.messageMetaId }
                val items =
                    chunk.map { id ->
                        val current = freshById[id] ?: throw VaultTrashTransitionException("MessageMeta $id does not exist.")
                        val transition =
                            VaultTrashTransition.resolve(
                                currentState = current.storageState,
                                targetState = MessageStorageState.PROVIDER_BACKED,
                            )
                        current to transition
                    }
                rematerializeBatchToProvider(
                    items = items,
                    deferredCiphertextPathsToDelete = ciphertextPathsToDelete,
                )
            }
        } finally {
            unlinkCiphertextAttachments(ciphertextPathsToDelete, swallowErrors = false)
        }
    }

    /**
     * Transitions 3 & 5:
     * - `PROVIDER_BACKED -> TRASH_OWNED` (`TRASH_FROM_INBOX`)
     * - `VAULT_OWNED -> TRASH_OWNED` (`TRASH_FROM_VAULT`)
     */
    suspend fun moveToTrash(messageMetaIds: List<Long>): List<MessageMetaRecord> =
        executeBulkHideTransition(
            messageMetaIds = messageMetaIds,
            targetState = MessageStorageState.TRASH_OWNED,
            providerTransition = VaultTrashTransition.TRASH_FROM_INBOX,
            encryptedTransition = VaultTrashTransition.TRASH_FROM_VAULT,
        )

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
    ): List<MessageMetaRecord> {
        if (messageMetaIds.isEmpty()) return emptyList()
        val deferred = DeferredCleanupBuffers()
        val hasDuplicates = messageMetaIds.distinct().size != messageMetaIds.size

        try {
            if (hasDuplicates) {
                return messageMetaIds.map { id ->
                    val ciphertextPathsToDelete = mutableListOf<String>()
                    val restored =
                        withPerMessageLock(id) {
                            restoreSingleFromTrashLocked(
                                id = id,
                                destinationOverride = destinationOverride,
                                allowVaultToCleartext = allowVaultToCleartext,
                                ciphertextPathsToDelete = ciphertextPathsToDelete,
                                deferred = deferred,
                            )
                        }
                    unlinkCiphertextAttachments(ciphertextPathsToDelete, swallowErrors = false)
                    restored
                }
            }
            val results = ArrayList<MessageMetaRecord>(messageMetaIds.size)
            for (chunk in messageMetaIds.chunked(LOCK_BATCH_SIZE)) {
                results.addAll(
                    restoreTrashChunk(
                        chunk = chunk,
                        destinationOverride = destinationOverride,
                        allowVaultToCleartext = allowVaultToCleartext,
                        deferred = deferred,
                    ),
                )
            }
            return results
        } finally {
            flushDeferredCleanupHooks(deferred)
        }
    }

    private suspend fun restoreTrashChunk(
        chunk: List<Long>,
        destinationOverride: MessageStorageState?,
        allowVaultToCleartext: Boolean,
        deferred: DeferredCleanupBuffers,
    ): List<MessageMetaRecord> {
        val ciphertextPathsToDelete = mutableListOf<String>()
        return try {
            withPerMessageLocks(chunk) {
                val freshById = dao.getMessageMetasByIds(chunk).associateBy { it.messageMetaId }
                val toVault = ArrayList<MessageMetaEntity>()
                val toProvider = ArrayList<Pair<MessageMetaEntity, VaultTrashTransition>>()
                val chunkResultsById = HashMap<Long, MessageMetaRecord>(chunk.size)

                for (id in chunk) {
                    val current = freshById[id] ?: throw VaultTrashTransitionException("MessageMeta $id does not exist.")
                    val target = resolveValidatedTrashRestoreTarget(current, destinationOverride, allowVaultToCleartext)
                    when (target) {
                        MessageStorageState.VAULT_OWNED -> toVault += current
                        MessageStorageState.PROVIDER_BACKED ->
                            toProvider += current to VaultTrashTransition.RESTORE_TRASH_TO_INBOX
                        MessageStorageState.TRASH_OWNED -> chunkResultsById[id] = current.toDomainModel()
                    }
                }

                if (toVault.isNotEmpty()) {
                    moveEncryptedBatchInternal(
                        metas = toVault,
                        transition = VaultTrashTransition.RESTORE_TRASH_TO_VAULT,
                        targetState = MessageStorageState.VAULT_OWNED,
                        deferredPassbookIds = deferred.passbookIds,
                        deferredOfferSourceSmsIds = deferred.offerSourceSmsIds,
                        deferredPinnedMessageIds = deferred.pinnedMessageIds,
                        deferredReminderSmsIds = deferred.reminderSmsIds,
                        deferredVaultedThreadIds = deferred.vaultedThreadIds,
                        deferredVaultedAddresses = deferred.vaultedAddresses,
                    ).forEach { record -> chunkResultsById[record.messageMetaId] = record }
                }

                if (toProvider.isNotEmpty()) {
                    rematerializeBatchToProvider(
                        items = toProvider,
                        deferredCiphertextPathsToDelete = ciphertextPathsToDelete,
                    ).forEach { record -> chunkResultsById[record.messageMetaId] = record }
                }

                chunk.map { id -> chunkResultsById.getValue(id) }
            }
        } finally {
            unlinkCiphertextAttachments(ciphertextPathsToDelete, swallowErrors = false)
        }
    }

    private fun resolveValidatedTrashRestoreTarget(
        current: MessageMetaEntity,
        destinationOverride: MessageStorageState?,
        allowVaultToCleartext: Boolean,
    ): MessageStorageState {
        if (current.storageState != MessageStorageState.TRASH_OWNED) {
            throw VaultTrashTransitionException(
                "Cannot restore message ${current.messageMetaId} from Recycle Bin because its state is ${current.storageState}.",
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
                "Refusing to restore Vault-originated trashed message ${current.messageMetaId} " +
                    "to cleartext Inbox without explicit Vault authorization.",
            )
        }
        return target
    }

    private suspend fun restoreSingleFromTrashLocked(
        id: Long,
        destinationOverride: MessageStorageState?,
        allowVaultToCleartext: Boolean,
        ciphertextPathsToDelete: MutableList<String>,
        deferred: DeferredCleanupBuffers,
    ): MessageMetaRecord {
        val current = requireMeta(id)
        val target = resolveValidatedTrashRestoreTarget(current, destinationOverride, allowVaultToCleartext)
        return when (target) {
            MessageStorageState.PROVIDER_BACKED ->
                rematerializeBatchToProvider(
                    items = listOf(current to VaultTrashTransition.RESTORE_TRASH_TO_INBOX),
                    deferredCiphertextPathsToDelete = ciphertextPathsToDelete,
                ).single()
            MessageStorageState.VAULT_OWNED ->
                moveEncryptedInternal(
                    meta = current,
                    transition = VaultTrashTransition.RESTORE_TRASH_TO_VAULT,
                    targetState = MessageStorageState.VAULT_OWNED,
                    deferredPassbookIds = deferred.passbookIds,
                    deferredOfferSourceSmsIds = deferred.offerSourceSmsIds,
                    deferredPinnedMessageIds = deferred.pinnedMessageIds,
                    deferredReminderSmsIds = deferred.reminderSmsIds,
                    deferredVaultedThreadIds = deferred.vaultedThreadIds,
                    deferredVaultedAddresses = deferred.vaultedAddresses,
                )
            MessageStorageState.TRASH_OWNED -> current.toDomainModel()
        }
    }

    /**
     * Transition 7: `TRASH_OWNED -> PURGED` for items past their 30-day retention window.
     * Never touches `TelephonyProvider`.
     */
    suspend fun purgeExpiredTrash(nowMillis: Long = clockMillis()): Int {
        val expiredIds = dao.getExpiredTrashMessages(nowMillis).map { it.messageMetaId }
        return purgeByIdsInBatches(
            candidateIds = expiredIds,
            expectedTransition = VaultTrashTransition.PURGE_TRASH_PERMANENTLY,
            validateAndFilter = { metas ->
                metas.filter {
                    it.storageState == MessageStorageState.TRASH_OWNED &&
                        (it.purgeEligibleAtMillis ?: Long.MAX_VALUE) <= nowMillis
                }
            },
            cleanupVaultRules = false,
        )
    }

    /**
     * Transition 7 (manual Empty Bin / permanent delete of selected `TRASH_OWNED` items).
     * Never touches `TelephonyProvider`.
     */
    suspend fun emptyRecycleBin(specificMessageIds: List<Long>? = null): Int {
        val candidateIds =
            if (specificMessageIds == null) {
                dao.getMessageIdsByState(MessageStorageState.TRASH_OWNED)
            } else {
                specificMessageIds
            }
        return purgeByIdsInBatches(
            candidateIds = candidateIds,
            expectedTransition = VaultTrashTransition.PURGE_TRASH_PERMANENTLY,
            validateAndFilter = { metas ->
                if (specificMessageIds == null) {
                    metas.filter { it.storageState == MessageStorageState.TRASH_OWNED }
                } else {
                    metas.onEach {
                        if (it.storageState != MessageStorageState.TRASH_OWNED) {
                            throw VaultTrashTransitionException(
                                "Message ${it.messageMetaId} is not in TRASH_OWNED state.",
                            )
                        }
                    }
                }
            },
            cleanupVaultRules = false,
        )
    }

    /**
     * Transition 8: `VAULT_OWNED -> PURGED` without touching `TelephonyProvider`.
     */
    suspend fun purgeVaultMessagesPermanently(messageMetaIds: List<Long>): Int =
        purgeByIdsInBatches(
            candidateIds = messageMetaIds,
            expectedTransition = VaultTrashTransition.PURGE_VAULT_PERMANENTLY,
            validateAndFilter = { metas ->
                metas.onEach {
                    if (it.storageState != MessageStorageState.VAULT_OWNED) {
                        throw VaultTrashTransitionException(
                            "Message ${it.messageMetaId} is not in VAULT_OWNED state.",
                        )
                    }
                }
            },
            cleanupVaultRules = true,
        )

    /**
     * Guided Default-SMS Offboarding action (Requirement 8 & Acceptance Criterion 5):
     * Re-materializes all messages in the user-chosen hidden threads (`VAULT_OWNED` and/or
     * `TRASH_OWNED`) into `TelephonyProvider` (`PROVIDER_BACKED`) before launching the system
     * default-SMS role picker.
     */
    suspend fun restoreHiddenThreadsForOffboarding(selectedHiddenKeys: Set<HiddenThreadSelectionKey>): OffboardingRestoreOutcome {
        if (selectedHiddenKeys.isEmpty()) {
            return OffboardingRestoreOutcome(
                restoredMessageCount = 0,
                restoredMmsAttachmentCount = 0,
            )
        }

        val matchingProjections =
            selectedHiddenKeys
                .asSequence()
                .filter {
                    it.storageState == MessageStorageState.VAULT_OWNED ||
                        it.storageState == MessageStorageState.TRASH_OWNED
                }.groupBy(keySelector = { it.storageState }, valueTransform = { it.threadId })
                .flatMap { (storageState, threadIds) ->
                    dao.getMessageIdTimestampsByStateAndThreadIds(
                        state = storageState,
                        threadIds = threadIds,
                    )
                }

        var restoredMessages = 0
        var restoredAttachments = 0
        val orderedIds =
            matchingProjections
                .sortedWith(compareBy<MessageIdTimestampProjection>({ it.timestampMillis }, { it.messageMetaId }))
                .map { it.messageMetaId }
                .distinct()
        for (chunk in orderedIds.chunked(LOCK_BATCH_SIZE)) {
            val restoredMetas = restoreOffboardingChunk(chunk)
            for (restoredMeta in restoredMetas) {
                restoredMessages += 1
                restoredAttachments += restoredMeta.attachmentCount
            }
        }

        return OffboardingRestoreOutcome(
            restoredMessageCount = restoredMessages,
            restoredMmsAttachmentCount = restoredAttachments,
        )
    }

    private suspend fun restoreOffboardingChunk(chunk: List<Long>): List<MessageMetaEntity> {
        val ciphertextPathsToDelete = mutableListOf<String>()
        return try {
            withPerMessageLocks(chunk) {
                val freshById = dao.getMessageMetasByIds(chunk).associateBy { it.messageMetaId }
                val eligible =
                    chunk.mapNotNull { id ->
                        val fresh = freshById[id]
                        if (
                            fresh == null ||
                            (
                                fresh.storageState != MessageStorageState.VAULT_OWNED &&
                                    fresh.storageState != MessageStorageState.TRASH_OWNED
                            )
                        ) {
                            null
                        } else {
                            val transition =
                                VaultTrashTransition.resolve(
                                    currentState = fresh.storageState,
                                    targetState = MessageStorageState.PROVIDER_BACKED,
                                )
                            fresh to transition
                        }
                    }
                if (eligible.isNotEmpty()) {
                    rematerializeBatchToProvider(
                        items = eligible,
                        deferredCiphertextPathsToDelete = ciphertextPathsToDelete,
                    )
                }
                eligible.map { it.first }
            }
        } finally {
            unlinkCiphertextAttachments(ciphertextPathsToDelete, swallowErrors = false)
        }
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
            dao.observeAllHiddenMessageInventoryProjections().distinctUntilChanged(),
            vaultSessionModeFlow.distinctUntilChanged(),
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

    /**
     * Deduplicated flow emitting the most recent trashed item lead off the main thread
     * when [ioDispatcher] is configured.
     */
    fun observeLatestTrashLead(): Flow<TrashLeadItemProjection?> =
        dao.observeLatestTrashLead().distinctUntilChanged().flowOnIoIfConfigured()

    /**
     * Deduplicated flow emitting the most recent non-vault trashed item lead off the main thread
     * when [ioDispatcher] is configured.
     */
    fun observeLatestNonVaultTrashLead(): Flow<TrashLeadItemProjection?> =
        dao.observeLatestNonVaultTrashLead().distinctUntilChanged().flowOnIoIfConfigured()

    /**
     * Deduplicated flow emitting messages matching [state] off the main thread
     * when [ioDispatcher] is configured.
     */
    fun observeMessagesByState(state: MessageStorageState): Flow<List<MessageMetaEntity>> =
        dao.observeMessagesByState(state).distinctUntilChanged().flowOnIoIfConfigured()

    /**
     * Deduplicated flow emitting non-vault trashed messages off the main thread
     * when [ioDispatcher] is configured.
     */
    fun observeNonVaultTrashedMessages(): Flow<List<MessageMetaEntity>> =
        dao.observeNonVaultTrashedMessages().distinctUntilChanged().flowOnIoIfConfigured()

    private fun <T> Flow<T>.flowOnIoIfConfigured(): Flow<T> = ioDispatcher?.let { dispatcher -> flowOn(dispatcher) } ?: this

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

    private class DeferredCleanupBuffers {
        val passbookIds = LinkedHashSet<String>()
        val offerSourceSmsIds = LinkedHashSet<String>()
        val pinnedMessageIds = LinkedHashSet<String>()
        val reminderSmsIds = LinkedHashSet<Long>()
        val vaultedThreadIds = LinkedHashSet<Long>()
        val vaultedAddresses = LinkedHashSet<String>()
    }

    private suspend fun flushDeferredCleanupHooks(buffers: DeferredCleanupBuffers) {
        flushDeferredCleanupHooks(
            passbookIds = buffers.passbookIds,
            offerSourceSmsIds = buffers.offerSourceSmsIds,
            pinnedMessageIds = buffers.pinnedMessageIds,
            reminderSmsIds = buffers.reminderSmsIds,
            vaultedThreadIds = buffers.vaultedThreadIds,
            vaultedAddresses = buffers.vaultedAddresses,
        )
    }

    private fun unlinkCiphertextAttachments(
        paths: List<String>,
        swallowErrors: Boolean,
    ) {
        paths.forEach { path ->
            if (swallowErrors) {
                runCatching { attachmentCrypto.deleteCiphertextAttachment(path) }
            } else {
                attachmentCrypto.deleteCiphertextAttachment(path)
            }
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private suspend fun executeBulkHideTransition(
        messageMetaIds: List<Long>,
        targetState: MessageStorageState,
        providerTransition: VaultTrashTransition,
        encryptedTransition: VaultTrashTransition,
    ): List<MessageMetaRecord> {
        if (messageMetaIds.isEmpty()) return emptyList()
        val initialPrefetchedById = dao.getMessageMetasByIds(messageMetaIds).associateBy { it.messageMetaId }
        val distinctIds = messageMetaIds.distinct()
        val hasDuplicates = distinctIds.size != messageMetaIds.size
        val providerPrefetch = prefetchProviderRecords(initialPrefetchedById.values)
        val deferred = DeferredCleanupBuffers()

        val expectedEncryptedSource =
            when (targetState) {
                MessageStorageState.VAULT_OWNED -> MessageStorageState.TRASH_OWNED
                MessageStorageState.TRASH_OWNED -> MessageStorageState.VAULT_OWNED
                MessageStorageState.PROVIDER_BACKED -> error("Unreachable state")
            }

        try {
            if (!hasDuplicates) {
                return processBulkHideChunks(
                    messageMetaIds = messageMetaIds,
                    targetState = targetState,
                    expectedEncryptedSource = expectedEncryptedSource,
                    providerTransition = providerTransition,
                    encryptedTransition = encryptedTransition,
                    providerPrefetch = providerPrefetch,
                    deferred = deferred,
                )
            }

            val seen = HashSet<Long>(messageMetaIds.size)
            return messageMetaIds.map { id ->
                val isFirstSeen = seen.add(id)
                withPerMessageLock(id) {
                    val current = requireMeta(id)
                    transitionSingleHideLocked(
                        current = current,
                        targetState = targetState,
                        expectedEncryptedSource = expectedEncryptedSource,
                        providerTransition = providerTransition,
                        encryptedTransition = encryptedTransition,
                        providerPrefetch = providerPrefetch,
                        useProviderPrefetch = isFirstSeen,
                        deferred = deferred,
                    )
                }
            }
        } finally {
            flushDeferredCleanupHooks(deferred)
        }
    }

    @Suppress("LongParameterList")
    private suspend fun processBulkHideChunks(
        messageMetaIds: List<Long>,
        targetState: MessageStorageState,
        expectedEncryptedSource: MessageStorageState,
        providerTransition: VaultTrashTransition,
        encryptedTransition: VaultTrashTransition,
        providerPrefetch: PrefetchedProviderRecords,
        deferred: DeferredCleanupBuffers,
    ): List<MessageMetaRecord> {
        val results = ArrayList<MessageMetaRecord>(messageMetaIds.size)
        for (chunk in messageMetaIds.chunked(LOCK_BATCH_SIZE)) {
            val chunkResults =
                withPerMessageLocks(chunk) {
                    val freshById = dao.getMessageMetasByIds(chunk).associateBy { it.messageMetaId }
                    val orderedFresh =
                        chunk.map { id ->
                            freshById[id] ?: throw VaultTrashTransitionException("MessageMeta $id does not exist.")
                        }
                    val providerBacked = ArrayList<MessageMetaEntity>()
                    val encryptedSource = ArrayList<MessageMetaEntity>()
                    val chunkResultsById = HashMap<Long, MessageMetaRecord>(orderedFresh.size)

                    for (meta in orderedFresh) {
                        when (meta.storageState) {
                            MessageStorageState.PROVIDER_BACKED -> providerBacked += meta
                            expectedEncryptedSource -> encryptedSource += meta
                            else -> chunkResultsById[meta.messageMetaId] = meta.toDomainModel()
                        }
                    }

                    if (encryptedSource.isNotEmpty()) {
                        moveEncryptedBatchInternal(
                            metas = encryptedSource,
                            transition = encryptedTransition,
                            targetState = targetState,
                            deferredPassbookIds = deferred.passbookIds,
                            deferredOfferSourceSmsIds = deferred.offerSourceSmsIds,
                            deferredPinnedMessageIds = deferred.pinnedMessageIds,
                            deferredReminderSmsIds = deferred.reminderSmsIds,
                            deferredVaultedThreadIds = deferred.vaultedThreadIds,
                            deferredVaultedAddresses = deferred.vaultedAddresses,
                        ).forEach { record -> chunkResultsById[record.messageMetaId] = record }
                    }

                    if (providerBacked.isNotEmpty()) {
                        snapshotAndHideBatchFromProvider(
                            metas = providerBacked,
                            transition = providerTransition,
                            targetState = targetState,
                            providerPrefetch = providerPrefetch,
                            deferred = deferred,
                        ).forEach { record -> chunkResultsById[record.messageMetaId] = record }
                    }

                    chunk.map { id -> chunkResultsById.getValue(id) }
                }
            results.addAll(chunkResults)
        }
        return results
    }

    private data class PreparedHideSnapshot(
        val originalMeta: MessageMetaEntity,
        val savedFts: MessageSearchFtsEntity,
        val providerId: Long,
        val committedMeta: MessageMetaEntity,
        val smsItem: SmsHideSnapshotBatchItem? = null,
        val mmsItem: MmsHideSnapshotBatchItem? = null,
        val encryptedPaths: List<String> = emptyList(),
    )

    private suspend fun snapshotAndHideBatchFromProvider(
        metas: List<MessageMetaEntity>,
        transition: VaultTrashTransition,
        targetState: MessageStorageState,
        providerPrefetch: PrefetchedProviderRecords,
        deferred: DeferredCleanupBuffers,
    ): List<MessageMetaRecord> {
        require(transition.requiresProviderSnapshotAndDelete)
        if (metas.isEmpty()) return emptyList()

        val now = clockMillis()
        val recycleBinRetentionMillis =
            if (targetState == MessageStorageState.TRASH_OWNED) {
                resolveRecycleBinRetentionMillis()
            } else {
                0L
            }
        val allNewlyEncryptedPaths = mutableListOf<String>()

        // Phase 1 & 2: Prepare envelopes, encrypt MMS attachments, and commit ONE SQLCipher batch
        // transaction BEFORE deleting any cleartext row from TelephonyProvider.
        val prepared =
            try {
                val items =
                    metas.map { meta ->
                        prepareHideSnapshotItem(
                            meta = meta,
                            targetState = targetState,
                            now = now,
                            recycleBinRetentionMillis = recycleBinRetentionMillis,
                            providerPrefetch = providerPrefetch,
                            allNewlyEncryptedPaths = allNewlyEncryptedPaths,
                        )
                    }
                for (item in items) {
                    databaseCommitInterceptor.beforeDatabaseCommit(transition, item.originalMeta.messageMetaId)
                }
                dao.commitHideSnapshotsBatchBeforeProviderDelete(
                    smsItems = items.mapNotNull { it.smsItem },
                    mmsItems = items.mapNotNull { it.mmsItem },
                )
                items
            } catch (e: VaultTrashTransitionException) {
                unlinkCiphertextAttachments(allNewlyEncryptedPaths, swallowErrors = false)
                throw e
            } catch (t: Throwable) {
                unlinkCiphertextAttachments(allNewlyEncryptedPaths, swallowErrors = false)
                throw VaultTrashTransitionException(
                    "Aborted provider delete because local SQLCipher or Tink encryption failed.",
                    t,
                )
            }

        // Phase 3 & 4: Delete cleartext rows from TelephonyProvider and record deferred cleanup hooks.
        // If any provider delete fails, roll back only the failed and unattempted items in SQLCipher.
        deleteProviderRowsAfterBatchCommit(
            prepared = prepared,
            targetState = targetState,
            deferred = deferred,
        )

        return prepared.map { it.committedMeta.toDomainModel() }
    }

    @Suppress("LongMethod", "LongParameterList")
    private fun prepareHideSnapshotItem(
        meta: MessageMetaEntity,
        targetState: MessageStorageState,
        now: Long,
        recycleBinRetentionMillis: Long,
        providerPrefetch: PrefetchedProviderRecords,
        allNewlyEncryptedPaths: MutableList<String>,
    ): PreparedHideSnapshot {
        val providerId =
            meta.providerMessageId
                ?: throw VaultTrashTransitionException(
                    "Message ${meta.messageMetaId} is PROVIDER_BACKED but missing providerMessageId.",
                )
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

        return when (meta.protocol) {
            MessageProtocol.SMS -> {
                val smsEnvelope =
                    providerPrefetch.smsByProviderId[providerId]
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
                PreparedHideSnapshot(
                    originalMeta = meta,
                    savedFts = savedFts,
                    providerId = providerId,
                    committedMeta = updatedMeta,
                    smsItem =
                        SmsHideSnapshotBatchItem(
                            updatedMeta = updatedMeta,
                            smsEnvelope = ArchivedSmsEnvelopeEntity.fromDomain(meta.messageMetaId, smsEnvelope),
                            tombstone = tombstone,
                            vaultThreadRule = vaultRule,
                        ),
                )
            }

            MessageProtocol.MMS -> {
                val mmsRecord =
                    providerPrefetch.mmsByProviderId[providerId]
                        ?: providerGateway.readMmsRecord(providerId)
                        ?: throw VaultTrashTransitionException(
                            "MMS PDU $providerId not found in TelephonyProvider; aborting transition.",
                        )
                validateMmsRecordForHideSnapshot(
                    providerId = providerId,
                    targetState = targetState,
                    mmsRecord = mmsRecord,
                    nowMillis = now,
                )
                val itemEncryptedPaths = mutableListOf<String>()
                val archivedParts =
                    encryptAndBuildArchivedMmsParts(
                        meta = meta,
                        providerId = providerId,
                        mmsRecord = mmsRecord,
                        itemEncryptedPaths = itemEncryptedPaths,
                        allNewlyEncryptedPaths = allNewlyEncryptedPaths,
                    )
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
                PreparedHideSnapshot(
                    originalMeta = meta,
                    savedFts = savedFts,
                    providerId = providerId,
                    committedMeta = enrichedMeta,
                    mmsItem =
                        MmsHideSnapshotBatchItem(
                            updatedMeta = enrichedMeta,
                            pdu = ArchivedMmsPduEntity.fromDomain(meta.messageMetaId, mmsRecord.pdu),
                            addrs = archivedAddrs,
                            parts = archivedParts,
                            tombstone = tombstone,
                            vaultThreadRule = vaultRule,
                        ),
                    encryptedPaths = itemEncryptedPaths,
                )
            }
        }
    }

    private fun validateMmsRecordForHideSnapshot(
        providerId: Long,
        targetState: MessageStorageState,
        mmsRecord: ProviderMmsRecord,
        nowMillis: Long,
    ) {
        if (targetState == MessageStorageState.VAULT_OWNED &&
            MmsNotificationIndVaultPolicy.isActiveUndownloadedNotificationInd(
                pduMessageType = mmsRecord.pdu.pduMessageType,
                status = mmsRecord.pdu.status,
                expirySeconds = mmsRecord.pdu.expiry,
                nowMillis = nowMillis,
            )
        ) {
            throw VaultTrashTransitionException(
                "MMS PDU $providerId is an undownloaded NotificationInd; refusing premature vault snapshot.",
            )
        }
        if (mmsRecord.addresses.isEmpty()) {
            throw VaultTrashTransitionException(
                "MMS PDU $providerId has zero addr rows; refusing unsafe snapshot.",
            )
        }
    }

    private fun encryptAndBuildArchivedMmsParts(
        meta: MessageMetaEntity,
        providerId: Long,
        mmsRecord: ProviderMmsRecord,
        itemEncryptedPaths: MutableList<String>,
        allNewlyEncryptedPaths: MutableList<String>,
    ): List<ArchivedMmsPartEntity> =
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
                            itemEncryptedPaths += receipt.relativeFilePath
                            allNewlyEncryptedPaths += receipt.relativeFilePath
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

    private suspend fun deleteProviderRowsAfterBatchCommit(
        prepared: List<PreparedHideSnapshot>,
        targetState: MessageStorageState,
        deferred: DeferredCleanupBuffers,
    ) {
        val protocolGroups = prepared.groupBy { it.originalMeta.protocol }.entries.toList()
        for (groupIndex in protocolGroups.indices) {
            val (protocol, group) = protocolGroups[groupIndex]
            val unattempted = protocolGroups.subList(groupIndex + 1, protocolGroups.size).flatMap { it.value }
            if (group.size == 1) {
                deleteSingleProviderRow(
                    protocol = protocol,
                    item = group[0],
                    unattempted = unattempted,
                    targetState = targetState,
                    deferred = deferred,
                )
            } else {
                deleteBatchProviderRows(
                    protocol = protocol,
                    group = group,
                    unattempted = unattempted,
                    targetState = targetState,
                    deferred = deferred,
                )
            }
        }
    }

    private suspend fun deleteSingleProviderRow(
        protocol: MessageProtocol,
        item: PreparedHideSnapshot,
        unattempted: List<PreparedHideSnapshot>,
        targetState: MessageStorageState,
        deferred: DeferredCleanupBuffers,
    ) {
        val deletedOk =
            try {
                when (protocol) {
                    MessageProtocol.SMS -> providerGateway.deleteSms(item.providerId)
                    MessageProtocol.MMS -> providerGateway.deleteMms(item.providerId)
                }
            } catch (t: Throwable) {
                rollbackUnappliedHideItems(listOf(item) + unattempted, targetState)
                throw VaultTrashTransitionException(
                    "TelephonyProvider delete threw an error; rolled back SQLCipher state.",
                    t,
                )
            }

        if (!deletedOk) {
            rollbackUnappliedHideItems(listOf(item) + unattempted, targetState)
            throw VaultTrashTransitionException(
                "TelephonyProvider refused to delete $protocol ${item.providerId}; rolled back SQLCipher state.",
            )
        }

        recordDeferredHideCleanupHooks(listOf(item), targetState, deferred)
    }

    private suspend fun deleteBatchProviderRows(
        protocol: MessageProtocol,
        group: List<PreparedHideSnapshot>,
        unattempted: List<PreparedHideSnapshot>,
        targetState: MessageStorageState,
        deferred: DeferredCleanupBuffers,
    ) {
        val providerIds = group.map { it.providerId }
        var batchFailure: Throwable? = null
        val deletedCount =
            try {
                when (protocol) {
                    MessageProtocol.SMS -> providerGateway.deleteSmsBatch(providerIds)
                    MessageProtocol.MMS -> providerGateway.deleteMmsBatch(providerIds)
                }
            } catch (t: Throwable) {
                batchFailure = t
                -1
            }

        if (batchFailure == null && deletedCount == group.size) {
            recordDeferredHideCleanupHooks(group, targetState, deferred)
            return
        }

        val survivingIds =
            runCatching {
                when (protocol) {
                    MessageProtocol.SMS -> providerGateway.listSmsMetadataByIds(providerIds)
                    MessageProtocol.MMS -> providerGateway.listMmsMetadataByIds(providerIds)
                }.mapTo(HashSet()) { it.providerId }
            }.getOrElse { queryError ->
                rollbackUnappliedHideItems(group + unattempted, targetState)
                throw VaultTrashTransitionException(
                    "TelephonyProvider batch delete failed and surviving-row lookup threw an error; rolled back SQLCipher state.",
                    batchFailure ?: queryError,
                )
            }

        val (survivingItems, deletedItems) = group.partition { it.providerId in survivingIds }
        recordDeferredHideCleanupHooks(deletedItems, targetState, deferred)
        rollbackUnappliedHideItems(survivingItems + unattempted, targetState)
        if (batchFailure != null) {
            throw VaultTrashTransitionException(
                "TelephonyProvider batch delete threw an error; rolled back unapplied SQLCipher state.",
                batchFailure,
            )
        }
        val survivingProviderIds = survivingItems.map { it.providerId }
        throw VaultTrashTransitionException(
            "TelephonyProvider batch delete removed $deletedCount/${group.size} $protocol rows " +
                "(surviving=$survivingProviderIds); rolled back unapplied SQLCipher state.",
        )
    }

    private suspend fun recordDeferredHideCleanupHooks(
        items: List<PreparedHideSnapshot>,
        targetState: MessageStorageState,
        deferred: DeferredCleanupBuffers,
    ) {
        if (items.isEmpty()) return
        for (item in items) {
            val passbookId = formatPassbookSmsId(item.originalMeta.protocol, item.providerId)
            deferred.passbookIds += passbookId
            deferred.offerSourceSmsIds += passbookId
            deferred.pinnedMessageIds += passbookId
            if (item.originalMeta.protocol == MessageProtocol.SMS && item.providerId > 0L) {
                deferred.reminderSmsIds += item.providerId
            }
        }
        if (targetState == MessageStorageState.VAULT_OWNED) {
            recordOrDispatchScheduledMessageCleanup(
                metas = items.map { it.originalMeta },
                deferredVaultedThreadIds = deferred.vaultedThreadIds,
                deferredVaultedAddresses = deferred.vaultedAddresses,
            )
        }
    }

    private suspend fun rollbackUnappliedHideItems(
        unapplied: List<PreparedHideSnapshot>,
        targetState: MessageStorageState,
    ) {
        if (unapplied.isEmpty()) return
        dao.rollbackBatchToProviderBackedAfterProviderDeleteFailure(
            items =
                unapplied.map { item ->
                    RollbackProviderBackedBatchItem(
                        restoredMeta = item.originalMeta,
                        restoredFts = item.savedFts,
                    )
                },
            clearVaultedThreadIds =
                if (targetState == MessageStorageState.VAULT_OWNED) {
                    unapplied.map { it.originalMeta.threadId }
                } else {
                    emptyList()
                },
            clearVaultedSenderAddresses =
                if (targetState == MessageStorageState.VAULT_OWNED) {
                    unapplied.map { it.originalMeta.address }
                } else {
                    emptyList()
                },
        )
        for (item in unapplied) {
            unlinkCiphertextAttachments(item.encryptedPaths, swallowErrors = false)
        }
    }

    @Suppress("LongParameterList")
    private suspend fun transitionSingleHideLocked(
        current: MessageMetaEntity,
        targetState: MessageStorageState,
        expectedEncryptedSource: MessageStorageState,
        providerTransition: VaultTrashTransition,
        encryptedTransition: VaultTrashTransition,
        providerPrefetch: PrefetchedProviderRecords,
        useProviderPrefetch: Boolean,
        deferred: DeferredCleanupBuffers,
    ): MessageMetaRecord =
        when (current.storageState) {
            MessageStorageState.PROVIDER_BACKED -> {
                val scopedPrefetch =
                    if (useProviderPrefetch) {
                        val providerId = current.providerMessageId
                        when {
                            providerId == null -> PrefetchedProviderRecords()
                            current.protocol == MessageProtocol.SMS ->
                                PrefetchedProviderRecords(
                                    smsByProviderId =
                                        providerPrefetch.smsByProviderId[providerId]
                                            ?.let { mapOf(providerId to it) }
                                            ?: emptyMap(),
                                )
                            else ->
                                PrefetchedProviderRecords(
                                    mmsByProviderId =
                                        providerPrefetch.mmsByProviderId[providerId]
                                            ?.let { mapOf(providerId to it) }
                                            ?: emptyMap(),
                                )
                        }
                    } else {
                        PrefetchedProviderRecords()
                    }
                snapshotAndHideBatchFromProvider(
                    metas = listOf(current),
                    transition = providerTransition,
                    targetState = targetState,
                    providerPrefetch = scopedPrefetch,
                    deferred = deferred,
                ).single()
            }
            expectedEncryptedSource ->
                moveEncryptedInternal(
                    meta = current,
                    transition = encryptedTransition,
                    targetState = targetState,
                    deferredPassbookIds = deferred.passbookIds,
                    deferredOfferSourceSmsIds = deferred.offerSourceSmsIds,
                    deferredPinnedMessageIds = deferred.pinnedMessageIds,
                    deferredReminderSmsIds = deferred.reminderSmsIds,
                    deferredVaultedThreadIds = deferred.vaultedThreadIds,
                    deferredVaultedAddresses = deferred.vaultedAddresses,
                )
            else -> current.toDomainModel()
        }

    private data class PreparedRematerialization(
        val batchItem: RematerializationBatchItem,
        val transition: VaultTrashTransition,
        val ciphertextPaths: List<String>,
    )

    private data class PrefetchedArchivedRows(
        val smsById: Map<Long, ArchivedSmsEnvelopeEntity>,
        val mmsPdusById: Map<Long, ArchivedMmsPduEntity>,
        val mmsAddrsById: Map<Long, List<ArchivedMmsAddrEntity>>,
        val mmsPartsById: Map<Long, List<ArchivedMmsPartEntity>>,
    )

    private suspend fun prefetchArchivedRowsForChunk(items: List<Pair<MessageMetaEntity, VaultTrashTransition>>): PrefetchedArchivedRows {
        val smsIds = ArrayList<Long>()
        val mmsIds = ArrayList<Long>()
        for ((meta, _) in items) {
            when (meta.protocol) {
                MessageProtocol.SMS -> smsIds += meta.messageMetaId
                MessageProtocol.MMS -> mmsIds += meta.messageMetaId
            }
        }
        val smsById =
            if (smsIds.isEmpty()) {
                emptyMap()
            } else {
                dao.getArchivedSmsByIds(smsIds).associateBy { it.messageMetaId }
            }
        val mmsPdusById =
            if (mmsIds.isEmpty()) {
                emptyMap()
            } else {
                dao.getArchivedMmsPdusByIds(mmsIds).associateBy { it.messageMetaId }
            }
        val mmsAddrsById =
            if (mmsIds.isEmpty()) {
                emptyMap()
            } else {
                dao.getArchivedMmsAddrsByIds(mmsIds).groupBy { it.messageMetaId }
            }
        val mmsPartsById =
            if (mmsIds.isEmpty()) {
                emptyMap()
            } else {
                dao.getArchivedMmsPartsByIds(mmsIds).groupBy { it.messageMetaId }
            }
        return PrefetchedArchivedRows(
            smsById = smsById,
            mmsPdusById = mmsPdusById,
            mmsAddrsById = mmsAddrsById,
            mmsPartsById = mmsPartsById,
        )
    }

    private data class SmsRematerializationCandidate(
        val originalIndex: Int,
        val meta: MessageMetaEntity,
        val transition: VaultTrashTransition,
        val envelope: SmsEnvelope,
    )

    private data class MmsRematerializationCandidate(
        val originalIndex: Int,
        val meta: MessageMetaEntity,
        val transition: VaultTrashTransition,
        val envelope: MmsEnvelope,
        val ciphertextPaths: List<String>,
    )

    private data class ChunkRematerializationCandidates(
        val sms: List<SmsRematerializationCandidate>,
        val mms: List<MmsRematerializationCandidate>,
    )

    @Suppress("TooGenericExceptionCaught")
    private suspend fun rematerializeBatchToProvider(
        items: List<Pair<MessageMetaEntity, VaultTrashTransition>>,
        deferredCiphertextPathsToDelete: MutableList<String>,
    ): List<MessageMetaRecord> {
        if (items.isEmpty()) return emptyList()
        for ((_, transition) in items) {
            require(transition.requiresProviderRematerialization)
        }

        val now = clockMillis()
        val archived = prefetchArchivedRowsForChunk(items)

        if (items.size == 1) {
            val (meta, transition) = items[0]
            val prepared = listOf(insertAndVerifySingleProviderRow(meta, transition, now, archived))
            return commitPreparedRematerializations(prepared, deferredCiphertextPathsToDelete)
        }

        val preparedByIndex = HashMap<Int, PreparedRematerialization>(items.size)
        try {
            val candidates = validateAndCollectRematerializationCandidates(items, archived)
            rematerializeSmsCandidates(candidates.sms, now, preparedByIndex)
            rematerializeMmsCandidates(candidates.mms, now, preparedByIndex)
        } catch (t: Throwable) {
            // Finalize any rows already inserted & verified in TelephonyProvider so they are not duplicated
            // or left out of sync with SQLCipher; failed/unattempted rows remain safely archived.
            val orderedPrepared = preparedByIndex.entries.sortedBy { it.key }.map { it.value }
            if (orderedPrepared.isNotEmpty()) {
                try {
                    commitPreparedRematerializations(orderedPrepared, deferredCiphertextPathsToDelete)
                } catch (commitFailure: Throwable) {
                    t.addSuppressed(commitFailure)
                }
            }
            throw t
        }

        val orderedPrepared = preparedByIndex.entries.sortedBy { it.key }.map { it.value }
        return commitPreparedRematerializations(orderedPrepared, deferredCiphertextPathsToDelete)
    }

    private fun validateAndCollectRematerializationCandidates(
        items: List<Pair<MessageMetaEntity, VaultTrashTransition>>,
        archived: PrefetchedArchivedRows,
    ): ChunkRematerializationCandidates {
        val smsCandidates = ArrayList<SmsRematerializationCandidate>(items.size)
        val mmsCandidates = ArrayList<MmsRematerializationCandidate>()
        for (index in items.indices) {
            val (meta, transition) = items[index]
            when (meta.protocol) {
                MessageProtocol.SMS -> {
                    val archivedSms =
                        archived.smsById[meta.messageMetaId]?.toDomainEnvelope()
                            ?: throw VaultTrashTransitionException(
                                "Missing archived SMS envelope for message ${meta.messageMetaId}.",
                            )
                    smsCandidates +=
                        SmsRematerializationCandidate(
                            originalIndex = index,
                            meta = meta,
                            transition = transition,
                            envelope = archivedSms,
                        )
                }
                MessageProtocol.MMS -> {
                    val pduEntity =
                        archived.mmsPdusById[meta.messageMetaId]
                            ?: throw VaultTrashTransitionException(
                                "Missing archived MMS PDU for message ${meta.messageMetaId}.",
                            )
                    val addrEntities = archived.mmsAddrsById[meta.messageMetaId].orEmpty()
                    val partEntities = archived.mmsPartsById[meta.messageMetaId].orEmpty()
                    mmsCandidates +=
                        MmsRematerializationCandidate(
                            originalIndex = index,
                            meta = meta,
                            transition = transition,
                            envelope = buildMmsDomainEnvelope(pduEntity, addrEntities, partEntities),
                            ciphertextPaths = partEntities.mapNotNull { it.encryptedFileRelativePath },
                        )
                }
            }
        }
        return ChunkRematerializationCandidates(sms = smsCandidates, mms = mmsCandidates)
    }

    private data class SmsBatchInsertOutcome(
        val insertedByCandidateIndex: Map<Int, InsertedProviderMessage>,
        val insertFailure: VaultTrashTransitionException?,
    )

    private fun rematerializeSmsCandidates(
        candidates: List<SmsRematerializationCandidate>,
        now: Long,
        preparedByIndex: MutableMap<Int, PreparedRematerialization>,
    ) {
        if (candidates.isEmpty()) return
        if (candidates.size == 1) {
            rematerializeSingleSmsCandidate(candidates[0], now, preparedByIndex)
            return
        }

        val outcome = insertSmsCandidatesBatch(candidates)
        val verificationFailure =
            verifyInsertedSmsBatch(
                candidates = candidates,
                insertedByCandidateIndex = outcome.insertedByCandidateIndex,
                now = now,
                preparedByIndex = preparedByIndex,
            )
        if (verificationFailure != null) throw verificationFailure
        if (outcome.insertFailure != null) throw outcome.insertFailure
    }

    private fun rematerializeSingleSmsCandidate(
        candidate: SmsRematerializationCandidate,
        now: Long,
        preparedByIndex: MutableMap<Int, PreparedRematerialization>,
    ) {
        val inserted = insertSingleSmsOrThrow(candidate)
        if (providerGateway.readSmsEnvelope(inserted.providerId) == null) {
            throw VaultTrashTransitionException(
                "Post-restore verification failed: SMS ${inserted.providerId} unreadable from provider.",
            )
        }
        preparedByIndex[candidate.originalIndex] =
            buildPreparedRematerialization(
                meta = candidate.meta,
                inserted = inserted,
                searchableBody = candidate.envelope.body,
                now = now,
                transition = candidate.transition,
                ciphertextPaths = emptyList(),
            )
    }

    @Suppress("TooGenericExceptionCaught")
    private fun insertSmsCandidatesBatch(candidates: List<SmsRematerializationCandidate>): SmsBatchInsertOutcome =
        try {
            val insertedList = providerGateway.insertSmsBatch(candidates.map { it.envelope })
            val count = minOf(insertedList.size, candidates.size)
            val insertedByCandidateIndex = LinkedHashMap<Int, InsertedProviderMessage>(count)
            for (index in 0 until count) {
                insertedByCandidateIndex[index] = insertedList[index]
            }
            val missingFailure =
                if (insertedList.size < candidates.size) {
                    val missingCandidate = candidates[insertedList.size]
                    VaultTrashTransitionException(
                        "Failed to re-materialize SMS ${missingCandidate.meta.messageMetaId} into TelephonyProvider.",
                    )
                } else {
                    null
                }
            SmsBatchInsertOutcome(insertedByCandidateIndex, missingFailure)
        } catch (e: PartialSmsBatchInsertException) {
            val failedMetaId = candidates.getOrNull(e.failedIndex)?.meta?.messageMetaId
            SmsBatchInsertOutcome(
                insertedByCandidateIndex = e.insertedByIndex,
                insertFailure =
                    VaultTrashTransitionException(
                        "Failed to re-materialize SMS $failedMetaId into TelephonyProvider.",
                        e.cause ?: e,
                    ),
            )
        } catch (t: Throwable) {
            throw VaultTrashTransitionException(
                "Failed to re-materialize ${candidates.size} SMS rows into TelephonyProvider.",
                t,
            )
        }

    @Suppress("TooGenericExceptionCaught")
    private fun insertSingleSmsOrThrow(candidate: SmsRematerializationCandidate): InsertedProviderMessage =
        try {
            providerGateway.insertSms(candidate.envelope)
        } catch (t: Throwable) {
            throw VaultTrashTransitionException(
                "Failed to re-materialize SMS ${candidate.meta.messageMetaId} into TelephonyProvider.",
                t,
            )
        }

    private fun verifyInsertedSmsBatch(
        candidates: List<SmsRematerializationCandidate>,
        insertedByCandidateIndex: Map<Int, InsertedProviderMessage>,
        now: Long,
        preparedByIndex: MutableMap<Int, PreparedRematerialization>,
    ): VaultTrashTransitionException? {
        if (insertedByCandidateIndex.isEmpty()) return null
        val verifiedProviderIds: Set<Long> =
            if (insertedByCandidateIndex.size == 1) {
                val onlyInserted = insertedByCandidateIndex.values.first()
                if (providerGateway.readSmsEnvelope(onlyInserted.providerId) != null) {
                    setOf(onlyInserted.providerId)
                } else {
                    emptySet()
                }
            } else {
                providerGateway
                    .readSmsEnvelopesByIds(insertedByCandidateIndex.values.map { it.providerId })
                    .mapTo(HashSet(insertedByCandidateIndex.size)) { it.originalProviderId }
            }

        var firstVerificationFailure: VaultTrashTransitionException? = null
        for ((candidateIndex, inserted) in insertedByCandidateIndex) {
            val candidate = candidates.getOrNull(candidateIndex) ?: continue
            if (inserted.providerId !in verifiedProviderIds) {
                if (firstVerificationFailure == null) {
                    firstVerificationFailure =
                        VaultTrashTransitionException(
                            "Post-restore verification failed: SMS ${inserted.providerId} unreadable from provider.",
                        )
                }
                continue
            }
            preparedByIndex[candidate.originalIndex] =
                buildPreparedRematerialization(
                    meta = candidate.meta,
                    inserted = inserted,
                    searchableBody = candidate.envelope.body,
                    now = now,
                    transition = candidate.transition,
                    ciphertextPaths = emptyList(),
                )
        }
        return firstVerificationFailure
    }

    private data class MmsBatchInsertOutcome(
        val insertedMms: List<Pair<MmsRematerializationCandidate, InsertedProviderMessage>>,
        val insertFailure: Throwable?,
    )

    @Suppress("TooGenericExceptionCaught")
    private fun rematerializeMmsCandidates(
        candidates: List<MmsRematerializationCandidate>,
        now: Long,
        preparedByIndex: MutableMap<Int, PreparedRematerialization>,
    ) {
        if (candidates.isEmpty()) return
        val outcome =
            if (candidates.size == 1) {
                insertSingleMmsCandidate(candidates[0])
            } else {
                insertMmsCandidatesBatch(candidates)
            }

        val verificationFailure = verifyInsertedMmsBatch(outcome.insertedMms, now, preparedByIndex)
        if (verificationFailure != null) throw verificationFailure
        if (outcome.insertFailure != null) throw outcome.insertFailure
    }

    @Suppress("TooGenericExceptionCaught")
    private fun insertSingleMmsCandidate(candidate: MmsRematerializationCandidate): MmsBatchInsertOutcome =
        try {
            val inserted = providerGateway.insertMms(candidate.envelope, ::writeDecryptedMmsBinaryPart)
            MmsBatchInsertOutcome(insertedMms = listOf(candidate to inserted), insertFailure = null)
        } catch (e: VaultTrashTransitionException) {
            MmsBatchInsertOutcome(insertedMms = emptyList(), insertFailure = e)
        } catch (t: Throwable) {
            MmsBatchInsertOutcome(
                insertedMms = emptyList(),
                insertFailure =
                    VaultTrashTransitionException(
                        "Failed to re-materialize MMS ${candidate.meta.messageMetaId} into TelephonyProvider.",
                        t,
                    ),
            )
        }

    @Suppress("TooGenericExceptionCaught")
    private fun insertMmsCandidatesBatch(candidates: List<MmsRematerializationCandidate>): MmsBatchInsertOutcome =
        try {
            val batchItems =
                candidates.map { candidate ->
                    MmsBatchInsertItem(
                        envelope = candidate.envelope,
                        writeBinaryPart = ::writeDecryptedMmsBinaryPart,
                    )
                }
            val insertedList = providerGateway.insertMmsBatch(batchItems)
            val count = minOf(insertedList.size, candidates.size)
            val insertedMms = ArrayList<Pair<MmsRematerializationCandidate, InsertedProviderMessage>>(count)
            for (index in 0 until count) {
                insertedMms += candidates[index] to insertedList[index]
            }
            val missingFailure =
                if (insertedList.size < candidates.size) {
                    val missingCandidate = candidates[insertedList.size]
                    VaultTrashTransitionException(
                        "Failed to re-materialize MMS ${missingCandidate.meta.messageMetaId} into TelephonyProvider.",
                    )
                } else {
                    null
                }
            MmsBatchInsertOutcome(insertedMms = insertedMms, insertFailure = missingFailure)
        } catch (e: PartialMmsBatchInsertException) {
            val insertedMms =
                e.insertedByIndex.entries
                    .sortedBy { it.key }
                    .mapNotNull { (index, inserted) ->
                        candidates.getOrNull(index)?.let { candidate -> candidate to inserted }
                    }
            val failedMetaId = candidates.getOrNull(e.failedIndex)?.meta?.messageMetaId
            val failure =
                (e.cause as? VaultTrashTransitionException)
                    ?: VaultTrashTransitionException(
                        "Failed to re-materialize MMS $failedMetaId into TelephonyProvider.",
                        e.cause ?: e,
                    )
            MmsBatchInsertOutcome(insertedMms = insertedMms, insertFailure = failure)
        } catch (e: VaultTrashTransitionException) {
            MmsBatchInsertOutcome(insertedMms = emptyList(), insertFailure = e)
        } catch (t: Throwable) {
            MmsBatchInsertOutcome(
                insertedMms = emptyList(),
                insertFailure =
                    VaultTrashTransitionException(
                        "Failed to re-materialize ${candidates.size} MMS rows into TelephonyProvider.",
                        t,
                    ),
            )
        }

    private fun writeDecryptedMmsBinaryPart(
        partEntry: com.mysmsapp.privatesms.core.model.MmsPartEntry,
        outputStream: java.io.OutputStream,
    ) {
        val encryptedMeta =
            partEntry.encryptedAttachment
                ?: throw VaultTrashTransitionException(
                    "Missing encrypted attachment metadata for binary MMS part.",
                )
        attachmentCrypto.decryptAndVerifyAttachment(encryptedMeta, outputStream)
    }

    private fun verifyInsertedMmsBatch(
        insertedMms: List<Pair<MmsRematerializationCandidate, InsertedProviderMessage>>,
        now: Long,
        preparedByIndex: MutableMap<Int, PreparedRematerialization>,
    ): VaultTrashTransitionException? {
        if (insertedMms.isEmpty()) return null
        val verifiedByPduId: Map<Long, ProviderMmsRecord> =
            if (insertedMms.size == 1) {
                val onlyId = insertedMms[0].second.providerId
                providerGateway.readMmsRecord(onlyId)?.let { mapOf(onlyId to it) }.orEmpty()
            } else {
                providerGateway
                    .readMmsRecordsByIds(insertedMms.map { it.second.providerId })
                    .associateBy { it.pdu.originalPduId }
            }

        var firstVerificationFailure: VaultTrashTransitionException? = null
        for ((candidate, inserted) in insertedMms) {
            val verifiedRecord = verifiedByPduId[inserted.providerId]
            if (verifiedRecord == null || verifiedRecord.addresses.size != candidate.envelope.addresses.size) {
                runCatching { providerGateway.deleteMms(inserted.providerId) }
                if (firstVerificationFailure == null) {
                    firstVerificationFailure =
                        VaultTrashTransitionException(
                            "Post-restore verification failed for MMS ${inserted.providerId}.",
                        )
                }
                continue
            }
            val searchableText = buildMmsSearchableText(candidate.envelope, candidate.meta.previewSummary)
            preparedByIndex[candidate.originalIndex] =
                buildPreparedRematerialization(
                    meta = candidate.meta,
                    inserted = inserted,
                    searchableBody = searchableText,
                    now = now,
                    transition = candidate.transition,
                    ciphertextPaths = candidate.ciphertextPaths,
                )
        }
        return firstVerificationFailure
    }

    private fun buildMmsSearchableText(
        mmsEnvelope: MmsEnvelope,
        fallbackPreviewSummary: String,
    ): String =
        buildString {
            mmsEnvelope.pdu.subject?.let { append(it).append(' ') }
            mmsEnvelope.parts
                .filter { !it.isSmilPart && !it.textContent.isNullOrBlank() }
                .forEach { append(it.textContent).append(' ') }
        }.trim().ifEmpty { fallbackPreviewSummary }

    private suspend fun commitPreparedRematerializations(
        prepared: List<PreparedRematerialization>,
        deferredCiphertextPathsToDelete: MutableList<String>,
    ): List<MessageMetaRecord> {
        for (item in prepared) {
            databaseCommitInterceptor.beforeDatabaseCommit(item.transition, item.batchItem.restoredMeta.messageMetaId)
        }
        dao.finalizeRematerializationBatchToProviderBacked(
            items = prepared.map { it.batchItem },
            clearVaultThreadIfEmpty = true,
        )
        cleanupPreRegisteredContactsIfVaultEmpty(prepared)
        for (item in prepared) {
            deferredCiphertextPathsToDelete.addAll(item.ciphertextPaths)
        }
        val restoredRecords = prepared.map { it.batchItem.restoredMeta.toDomainModel() }
        providerRestoreSyncHook.onMessagesRestoredToProvider(restoredRecords)
        return restoredRecords
    }

    private suspend fun cleanupPreRegisteredContactsIfVaultEmpty(prepared: List<PreparedRematerialization>) {
        val store = preRegisteredContactsStore ?: return
        val unvaultedNormalizedAddresses =
            prepared
                .asSequence()
                .filter { it.transition == VaultTrashTransition.UNVAULT_TO_INBOX }
                .map {
                    SenderAddressNormalizer.DEFAULT.normalize(
                        it.batchItem.restoredMeta.address
                            .trim(),
                    )
                }.filter { it.isNotEmpty() }
                .toSet()
        if (unvaultedNormalizedAddresses.isEmpty()) return

        val remainingVaultedNormalized =
            dao
                .getDistinctVaultedAddresses()
                .asSequence()
                .map { SenderAddressNormalizer.DEFAULT.normalize(it) }
                .filter { it.isNotEmpty() }
                .toSet()
        val addressesToClear = unvaultedNormalizedAddresses - remainingVaultedNormalized
        if (addressesToClear.isEmpty()) return

        val now = clockMillis()
        for (normalizedAddress in addressesToClear) {
            store.removeContact(normalizedAddress, nowMillis = now)
        }
    }

    private fun insertAndVerifySingleProviderRow(
        meta: MessageMetaEntity,
        transition: VaultTrashTransition,
        now: Long,
        archived: PrefetchedArchivedRows,
    ): PreparedRematerialization =
        when (meta.protocol) {
            MessageProtocol.SMS -> insertAndVerifySmsProviderRow(meta, transition, now, archived)
            MessageProtocol.MMS -> insertAndVerifyMmsProviderRow(meta, transition, now, archived)
        }

    private fun insertAndVerifySmsProviderRow(
        meta: MessageMetaEntity,
        transition: VaultTrashTransition,
        now: Long,
        archived: PrefetchedArchivedRows,
    ): PreparedRematerialization {
        val archivedSms =
            archived.smsById[meta.messageMetaId]?.toDomainEnvelope()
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
        if (providerGateway.readSmsEnvelope(inserted.providerId) == null) {
            throw VaultTrashTransitionException(
                "Post-restore verification failed: SMS ${inserted.providerId} unreadable from provider.",
            )
        }
        return buildPreparedRematerialization(
            meta = meta,
            inserted = inserted,
            searchableBody = archivedSms.body,
            now = now,
            transition = transition,
            ciphertextPaths = emptyList(),
        )
    }

    private fun insertAndVerifyMmsProviderRow(
        meta: MessageMetaEntity,
        transition: VaultTrashTransition,
        now: Long,
        archived: PrefetchedArchivedRows,
    ): PreparedRematerialization {
        val pduEntity =
            archived.mmsPdusById[meta.messageMetaId]
                ?: throw VaultTrashTransitionException(
                    "Missing archived MMS PDU for message ${meta.messageMetaId}.",
                )
        val addrEntities = archived.mmsAddrsById[meta.messageMetaId].orEmpty()
        val partEntities = archived.mmsPartsById[meta.messageMetaId].orEmpty()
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

        return buildPreparedRematerialization(
            meta = meta,
            inserted = inserted,
            searchableBody = searchableText,
            now = now,
            transition = transition,
            ciphertextPaths = partEntities.mapNotNull { it.encryptedFileRelativePath },
        )
    }

    @Suppress("LongParameterList")
    private fun buildPreparedRematerialization(
        meta: MessageMetaEntity,
        inserted: InsertedProviderMessage,
        searchableBody: String,
        now: Long,
        transition: VaultTrashTransition,
        ciphertextPaths: List<String>,
    ): PreparedRematerialization {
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
                searchableBody = searchableBody,
            )
        return PreparedRematerialization(
            batchItem =
                RematerializationBatchItem(
                    restoredMeta = restoredMeta,
                    ftsEntry = ftsEntry,
                    originalThreadId = meta.threadId,
                ),
            transition = transition,
            ciphertextPaths = ciphertextPaths,
        )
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
        val distinctThreadIds = threadIds.distinct()
        val nonEmptyThreadIds =
            if (distinctThreadIds.isEmpty()) {
                emptySet()
            } else {
                dao.findThreadIdsWithMessageState(distinctThreadIds, MessageStorageState.VAULT_OWNED)
            }
        val emptyThreadIds = distinctThreadIds.filter { it !in nonEmptyThreadIds }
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

    private data class PreparedPurgeBatch(
        val eligibleIds: List<Long>,
        val passbookIds: List<String>,
    )

    private data class CommittedPurgeBatch(
        val purgedCount: Int,
        val attachmentPaths: List<String>,
    )

    private suspend fun purgeByIdsInBatches(
        candidateIds: List<Long>,
        expectedTransition: VaultTrashTransition,
        validateAndFilter: (List<MessageMetaEntity>) -> List<MessageMetaEntity>,
        cleanupVaultRules: Boolean,
    ): Int {
        require(expectedTransition.isPermanentPurge)
        val distinctIds = candidateIds.distinct()
        if (distinctIds.isEmpty()) return 0

        var totalPurged = 0
        for (chunk in distinctIds.chunked(LOCK_BATCH_SIZE)) {
            totalPurged +=
                purgeSingleChunk(
                    chunk = chunk,
                    expectedTransition = expectedTransition,
                    validateAndFilter = validateAndFilter,
                    cleanupVaultRules = cleanupVaultRules,
                )
        }
        return totalPurged
    }

    private suspend fun purgeSingleChunk(
        chunk: List<Long>,
        expectedTransition: VaultTrashTransition,
        validateAndFilter: (List<MessageMetaEntity>) -> List<MessageMetaEntity>,
        cleanupVaultRules: Boolean,
    ): Int {
        val prepared =
            withPerMessageLocks(chunk) {
                val freshMetas = dao.getMessageMetasByIds(chunk)
                val eligible = validateAndFilter(freshMetas)
                if (eligible.isEmpty()) {
                    null
                } else {
                    eligible.forEach {
                        databaseCommitInterceptor.beforeDatabaseCommit(expectedTransition, it.messageMetaId)
                    }
                    PreparedPurgeBatch(
                        eligibleIds = eligible.map { it.messageMetaId },
                        passbookIds = resolvePassbookSmsIds(eligible),
                    )
                }
            } ?: return 0

        // Run downstream cleanup hooks outside per-message locks and BEFORE deleting message_meta
        // so failed hooks can retry safely without blocking unrelated concurrent transitions.
        runPurgeCleanupHooksOutsideLocks(prepared.passbookIds)

        // Re-acquire per-message locks in deterministic ascending order, re-verify rows are still
        // in the expected purgeable state (e.g. not restored while cleanup hooks ran), and delete.
        val committed =
            withPerMessageLocks(prepared.eligibleIds) {
                val freshMetas = dao.getMessageMetasByIds(prepared.eligibleIds)
                val stillEligible = validateAndFilter(freshMetas)
                if (stillEligible.isEmpty()) {
                    CommittedPurgeBatch(purgedCount = 0, attachmentPaths = emptyList())
                } else {
                    val finalIds = stillEligible.map { it.messageMetaId }
                    val attachmentPaths = dao.getEncryptedAttachmentPathsForMessages(finalIds)
                    dao.deleteMessageMetasAndFtsByIds(finalIds)
                    if (cleanupVaultRules) {
                        cleanupVaultedThreadRulesIfEmpty(
                            threadIds = stillEligible.map { it.threadId },
                            senderAddresses = stillEligible.map { it.address },
                        )
                    }
                    CommittedPurgeBatch(
                        purgedCount = finalIds.size,
                        attachmentPaths = attachmentPaths,
                    )
                }
            }

        // Unlink Tink StreamingAead ciphertext files outside per-message locks (zero TelephonyProvider I/O).
        unlinkCiphertextAttachments(committed.attachmentPaths, swallowErrors = true)
        return committed.purgedCount
    }

    private suspend fun runPurgeCleanupHooksOutsideLocks(passbookIds: List<String>) {
        if (passbookIds.isEmpty()) return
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
                if (archivedSms.originalProviderId > 0L) {
                    result += formatPassbookSmsId(MessageProtocol.SMS, archivedSms.originalProviderId)
                }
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
        dao.getMessageMetasByIds(listOf(id)).firstOrNull()
            ?: throw VaultTrashTransitionException("MessageMeta $id does not exist.")

    private fun buildInventoryFromProjections(
        hiddenProjections: List<HiddenMessageInventoryProjection>,
        isBiometricLocked: Boolean,
    ): VaultTrashInventory {
        onInventoryProjectionBuild?.invoke()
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
        private const val LOCK_BATCH_SIZE = 16

        fun computeSmsFingerprint(sms: SmsEnvelope): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val payload = "SMS|${sms.address}|${sms.dateMillis}|${sms.smsType}|${sms.body}"
            return digest.digest(payload.encodeToByteArray()).toHexString()
        }

        fun computeMmsFingerprint(mms: ProviderMmsRecord): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val addrs = mms.addresses.sortedBy { it.seqOrder }.joinToString(",") { "${it.addrType}:${it.address}" }
            val payload = "MMS|${mms.pdu.dateSeconds}|${mms.pdu.messageIdHeader.orEmpty()}|${mms.pdu.transactionId.orEmpty()}|$addrs"
            return digest.digest(payload.encodeToByteArray()).toHexString()
        }
    }
}

data class HiddenThreadSelectionKey(
    val threadId: Long,
    val storageState: MessageStorageState,
)

internal object MmsNotificationIndVaultPolicy {
    private const val MILLIS_PER_SECOND = 1_000L

    fun isNotificationInd(pduMessageType: Int?): Boolean = pduMessageType == TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND

    fun isTerminalNotificationInd(
        pduMessageType: Int?,
        status: Int?,
        expirySeconds: Long?,
        nowMillis: Long,
    ): Boolean {
        if (!isNotificationInd(pduMessageType)) return false
        if (status == TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE) return true
        if (expirySeconds != null && expirySeconds > 0L) {
            val nowSeconds = nowMillis / MILLIS_PER_SECOND
            if (expirySeconds <= nowSeconds) return true
        }
        return false
    }

    fun isActiveUndownloadedNotificationInd(
        pduMessageType: Int?,
        status: Int?,
        expirySeconds: Long?,
        nowMillis: Long,
    ): Boolean =
        isNotificationInd(pduMessageType) &&
            !isTerminalNotificationInd(
                pduMessageType = pduMessageType,
                status = status,
                expirySeconds = expirySeconds,
                nowMillis = nowMillis,
            )
}
