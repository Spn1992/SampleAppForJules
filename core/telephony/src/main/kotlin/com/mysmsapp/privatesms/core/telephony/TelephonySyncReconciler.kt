package com.mysmsapp.privatesms.core.telephony

import android.content.ContentResolver
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

data class SyncReconciliationReport(
    val importedProviderMessages: Int,
    val autoVaultedIncomingMessages: Int,
    val prunedExternallyDeletedProviderMessages: Int,
    val preservedVaultMessages: Int,
    val preservedTrashMessages: Int,
    val suppressedTombstoneMatches: Int,
)

/**
 * Reconciles SQLCipher `MessageMeta` records with `TelephonyProvider` (`SPEC.md` Section 4.1).
 *
 * Crucial privacy & durability invariants:
 * 1. `VAULT_OWNED` and `TRASH_OWNED` records are NEVER pruned when missing from `TelephonyProvider`.
 * 2. Active `SuppressionTombstoneEntity` rows prevent race-condition pruning or duplicate imports
 *    when `ContentObserver` fires for our own provider deletes.
 * 3. Genuinely externally deleted `PROVIDER_BACKED` rows (e.g. deleted in another SMS app) ARE
 *    cleanly pruned along with their FTS entries.
 * 4. Incoming messages arriving in a thread marked in `vaulted_thread_rule` are automatically
 *    transitioned into `VAULT_OWNED` so private threads never remain exposed in `TelephonyProvider`.
 */
class TelephonySyncReconciler(
    private val dao: VaultTrashDao,
    private val providerGateway: TelephonyProviderGateway,
    private val stateMachine: VaultTrashStateMachine,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher? = null,
) {
    private val syncMutex = Mutex()

    suspend fun reconcileWithProvider(triggeredUri: String? = null): SyncReconciliationReport {
        val dispatcher = ioDispatcher
        return if (dispatcher != null) {
            withContext(dispatcher) { reconcileLocked(triggeredUri) }
        } else {
            reconcileLocked(triggeredUri)
        }
    }

    private suspend fun reconcileLocked(triggeredUri: String?): SyncReconciliationReport =
        syncMutex.withLock {
            var suppressedMatches = 0
            if (triggeredUri != null && dao.findTombstoneByUri(triggeredUri) != null) {
                suppressedMatches += 1
            }

            val providerSms = providerGateway.listAllSmsEnvelopes()
            val providerMms = providerGateway.listAllMmsRecords()
            val providerSmsById = providerSms.associateBy { it.originalProviderId }
            val providerMmsById = providerMms.associateBy { it.pdu.originalPduId }

            val tombstones = dao.getAllSuppressionTombstones()
            val suppressedSmsIds =
                tombstones
                    .filter { it.protocol == MessageProtocol.SMS }
                    .map { it.suppressedProviderId }
                    .toSet()
            val suppressedMmsIds =
                tombstones
                    .filter { it.protocol == MessageProtocol.MMS }
                    .map { it.suppressedProviderId }
                    .toSet()

            val vaultedThreadsById = dao.getAllVaultedThreads().associateBy { it.threadId }
            val vaultedAddresses = dao.getAllVaultedThreads().map { it.normalizedAddressKey }.toSet()

            val existingMetas = dao.getAllMessageMetas()
            val existingSmsProviderIds = mutableSetOf<Long>()
            val existingMmsProviderIds = mutableSetOf<Long>()
            var prunedCount = 0
            var preservedVault = 0
            var preservedTrash = 0

            for (meta in existingMetas) {
                when (meta.storageState) {
                    MessageStorageState.VAULT_OWNED -> {
                        // Invariant: NEVER prune VAULT_OWNED items during provider sync!
                        preservedVault += 1
                    }

                    MessageStorageState.TRASH_OWNED -> {
                        // Invariant: NEVER prune TRASH_OWNED items during provider sync!
                        preservedTrash += 1
                    }

                    MessageStorageState.PROVIDER_BACKED -> {
                        val pid = meta.providerMessageId
                        if (pid == null) continue
                        val existsInProvider =
                            when (meta.protocol) {
                                MessageProtocol.SMS -> {
                                    val present = pid in providerSmsById
                                    if (present) existingSmsProviderIds += pid
                                    present
                                }
                                MessageProtocol.MMS -> {
                                    val present = pid in providerMmsById
                                    if (present) existingMmsProviderIds += pid
                                    present
                                }
                            }
                        if (!existsInProvider) {
                            val hasTombstone =
                                when (meta.protocol) {
                                    MessageProtocol.SMS -> pid in suppressedSmsIds
                                    MessageProtocol.MMS -> pid in suppressedMmsIds
                                }
                            if (hasTombstone) {
                                suppressedMatches += 1
                            } else {
                                dao.deleteMessageMetaById(meta.messageMetaId)
                                dao.deleteFtsEntry(meta.messageMetaId)
                                prunedCount += 1
                            }
                        }
                    }
                }
            }

            var importedCount = 0
            var autoVaultedCount = 0
            val now = clockMillis()

            // Import new SMS rows from TelephonyProvider
            for (sms in providerSms) {
                if (sms.originalProviderId in existingSmsProviderIds) continue
                if (sms.originalProviderId in suppressedSmsIds) {
                    suppressedMatches += 1
                    continue
                }
                val meta =
                    MessageMetaEntity(
                        threadId = sms.originalThreadId,
                        address = sms.address,
                        protocol = MessageProtocol.SMS,
                        providerMessageId = sms.originalProviderId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = sms.dateMillis,
                        isRead = sms.read,
                        displayTitle = sms.address.ifBlank { "Unknown sender" },
                        previewSummary = sms.body.take(120),
                        attachmentCount = 0,
                        mmsPhotoCount = 0,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    )
                val insertedId = dao.insertMessageMeta(meta)
                dao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = insertedId,
                        senderAddress = sms.address,
                        displayTitle = meta.displayTitle,
                        searchableBody = sms.body,
                    ),
                )
                importedCount += 1

                if (sms.originalThreadId in vaultedThreadsById || sms.address in vaultedAddresses) {
                    stateMachine.lockToVault(listOf(insertedId))
                    autoVaultedCount += 1
                    preservedVault += 1
                }
            }

            // Import new MMS rows from TelephonyProvider
            for (mms in providerMms) {
                val pduId = mms.pdu.originalPduId
                if (pduId in existingMmsProviderIds) continue
                if (pduId in suppressedMmsIds) {
                    suppressedMatches += 1
                    continue
                }
                val primarySender =
                    mms.addresses
                        .firstOrNull { it.addrType == MmsAddressEntry.PDU_HEADER_FROM }
                        ?.address
                        ?: mms.addresses.firstOrNull()?.address
                        ?: "Group MMS"
                val allParticipantDisplay =
                    mms.addresses
                        .map { it.address }
                        .filter { it.isNotBlank() && !it.equals("insert-address-token", ignoreCase = true) }
                        .distinct()
                        .joinToString(", ")
                        .ifBlank { primarySender }
                val textBody =
                    mms.parts
                        .filter {
                            !it.contentType.equals("application/smil", ignoreCase = true) &&
                                !it.textContent.isNullOrBlank()
                        }.joinToString(" ") { it.textContent.orEmpty() }
                val binaryParts = mms.parts.count { it.hasBinaryDataStream }
                val imageParts =
                    mms.parts.count {
                        it.hasBinaryDataStream && it.contentType.startsWith("image/", ignoreCase = true)
                    }
                val displayTitle = mms.pdu.subject?.takeIf { it.isNotBlank() } ?: allParticipantDisplay
                val meta =
                    MessageMetaEntity(
                        threadId = mms.pdu.originalThreadId,
                        address = allParticipantDisplay,
                        protocol = MessageProtocol.MMS,
                        providerMessageId = pduId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = mms.pdu.dateSeconds * 1000L,
                        isRead = mms.pdu.read,
                        displayTitle = displayTitle,
                        previewSummary = textBody.ifBlank { mms.pdu.subject ?: "MMS attachment" }.take(120),
                        attachmentCount = binaryParts,
                        mmsPhotoCount = imageParts,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    )
                val insertedId = dao.insertMessageMeta(meta)
                dao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = insertedId,
                        senderAddress = allParticipantDisplay,
                        displayTitle = displayTitle,
                        searchableBody = "$displayTitle $textBody".trim(),
                    ),
                )
                importedCount += 1

                if (mms.pdu.originalThreadId in vaultedThreadsById || allParticipantDisplay in vaultedAddresses) {
                    stateMachine.lockToVault(listOf(insertedId))
                    autoVaultedCount += 1
                    preservedVault += 1
                }
            }

            SyncReconciliationReport(
                importedProviderMessages = importedCount,
                autoVaultedIncomingMessages = autoVaultedCount,
                prunedExternallyDeletedProviderMessages = prunedCount,
                preservedVaultMessages = preservedVault,
                preservedTrashMessages = preservedTrash,
                suppressedTombstoneMatches = suppressedMatches,
            )
        }
}

/**
 * `ContentObserver` watching `content://mms-sms/` and forwarding change notifications
 * to [TelephonySyncReconciler].
 */
class TelephonyContentObserver(
    private val reconciler: TelephonySyncReconciler,
    private val scope: CoroutineScope,
    handler: Handler = Handler(Looper.getMainLooper()),
    private val ioDispatcher: CoroutineDispatcher? = null,
) : ContentObserver(handler) {
    val observedEventsCount = AtomicInteger(0)

    override fun onChange(
        selfChange: Boolean,
        uri: Uri?,
    ) {
        observedEventsCount.incrementAndGet()
        val dispatcher = ioDispatcher
        if (dispatcher != null) {
            scope.launch(dispatcher) {
                reconciler.reconcileWithProvider(triggeredUri = uri?.toString())
            }
        } else {
            scope.launch {
                reconciler.reconcileWithProvider(triggeredUri = uri?.toString())
            }
        }
    }

    fun registerOn(contentResolver: ContentResolver) {
        contentResolver.registerContentObserver(
            Telephony.MmsSms.CONTENT_URI,
            true,
            this,
        )
    }

    fun unregisterFrom(contentResolver: ContentResolver) {
        contentResolver.unregisterContentObserver(this)
    }
}
