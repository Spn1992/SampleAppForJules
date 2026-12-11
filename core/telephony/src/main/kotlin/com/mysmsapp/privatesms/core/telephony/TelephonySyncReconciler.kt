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
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
            val singleRowTarget = parseSingleRowUri(triggeredUri)
            if (singleRowTarget != null && triggeredUri != null) {
                reconcileSingleRowLocked(triggeredUri, singleRowTarget)
            } else {
                reconcileCollectionLocked(triggeredUri)
            }
        }

    private suspend fun reconcileSingleRowLocked(
        triggeredUri: String,
        target: ParsedSingleRowUri,
    ): SyncReconciliationReport {
        var preservedVault = dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size
        val preservedTrash = dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size

        val hasTombstone = dao.findTombstoneByUri(triggeredUri) != null ||
            dao.findTombstoneByProviderId(target.protocol, target.providerId) != null
        if (hasTombstone) {
            return SyncReconciliationReport(
                importedProviderMessages = 0,
                autoVaultedIncomingMessages = 0,
                prunedExternallyDeletedProviderMessages = 0,
                preservedVaultMessages = preservedVault,
                preservedTrashMessages = preservedTrash,
                suppressedTombstoneMatches = 1,
            )
        }

        val existingMeta = dao.findByProviderMessage(target.protocol, target.providerId)
        if (existingMeta != null && existingMeta.storageState != MessageStorageState.PROVIDER_BACKED) {
            return SyncReconciliationReport(
                importedProviderMessages = 0,
                autoVaultedIncomingMessages = 0,
                prunedExternallyDeletedProviderMessages = 0,
                preservedVaultMessages = preservedVault,
                preservedTrashMessages = preservedTrash,
                suppressedTombstoneMatches = 0,
            )
        }

        val vaultedThreads = dao.getAllVaultedThreads()
        val vaultedThreadsById = vaultedThreads.associateBy { it.threadId }
        val vaultedAddresses = vaultedThreads.map { it.normalizedAddressKey }.toSet()
        val now = clockMillis()

        var importedCount = 0
        var autoVaultedCount = 0
        var prunedCount = 0

        when (target.protocol) {
            MessageProtocol.SMS -> {
                val sms = providerGateway.readSmsEnvelope(target.providerId)
                if (sms == null) {
                    if (existingMeta != null) {
                        dao.deleteMessageMetaById(existingMeta.messageMetaId)
                        dao.deleteFtsEntry(existingMeta.messageMetaId)
                        prunedCount = 1
                    }
                } else if (existingMeta == null) {
                    val autoVaulted = importSmsEnvelope(sms, now, vaultedThreadsById, vaultedAddresses)
                    importedCount = 1
                    if (autoVaulted) {
                        autoVaultedCount = 1
                        preservedVault += 1
                    }
                } else {
                    val updatedMeta = existingMeta.copy(
                        threadId = sms.originalThreadId,
                        address = sms.address,
                        timestampMillis = sms.dateMillis,
                        isRead = sms.read,
                        displayTitle = sms.address.ifBlank { "Unknown sender" },
                        previewSummary = sms.body.take(120),
                        updatedAtMillis = now,
                    )
                    if (updatedMeta != existingMeta) {
                        dao.updateMessageMeta(updatedMeta)
                        dao.upsertFtsEntry(
                            MessageSearchFtsEntity(
                                rowId = existingMeta.messageMetaId,
                                senderAddress = sms.address,
                                displayTitle = updatedMeta.displayTitle,
                                searchableBody = sms.body,
                            )
                        )
                    }
                    if (sms.originalThreadId in vaultedThreadsById || sms.address in vaultedAddresses) {
                        stateMachine.lockToVault(listOf(existingMeta.messageMetaId))
                        autoVaultedCount = 1
                        preservedVault += 1
                    }
                }
            }

            MessageProtocol.MMS -> {
                val mms = providerGateway.readMmsRecord(target.providerId)
                if (mms == null) {
                    if (existingMeta != null) {
                        dao.deleteMessageMetaById(existingMeta.messageMetaId)
                        dao.deleteFtsEntry(existingMeta.messageMetaId)
                        prunedCount = 1
                    }
                } else if (existingMeta == null) {
                    val autoVaulted = importMmsRecord(mms, now, vaultedThreadsById, vaultedAddresses)
                    importedCount = 1
                    if (autoVaulted) {
                        autoVaultedCount = 1
                        preservedVault += 1
                    }
                } else {
                    val parsed = buildMmsMetaFields(mms)
                    val updatedMeta = existingMeta.copy(
                        threadId = mms.pdu.originalThreadId,
                        address = parsed.allParticipantDisplay,
                        timestampMillis = parsed.timestampMillis,
                        isRead = mms.pdu.read,
                        displayTitle = parsed.displayTitle,
                        previewSummary = parsed.previewSummary,
                        attachmentCount = parsed.binaryParts,
                        mmsPhotoCount = parsed.imageParts,
                        updatedAtMillis = now,
                    )
                    if (updatedMeta != existingMeta) {
                        dao.updateMessageMeta(updatedMeta)
                        dao.upsertFtsEntry(
                            MessageSearchFtsEntity(
                                rowId = existingMeta.messageMetaId,
                                senderAddress = parsed.allParticipantDisplay,
                                displayTitle = parsed.displayTitle,
                                searchableBody = parsed.searchableBody,
                            )
                        )
                    }
                    if (isMmsVaulted(mms, parsed, vaultedThreadsById, vaultedAddresses)) {
                        stateMachine.lockToVault(listOf(existingMeta.messageMetaId))
                        autoVaultedCount = 1
                        preservedVault += 1
                    }
                }
            }
        }

        return SyncReconciliationReport(
            importedProviderMessages = importedCount,
            autoVaultedIncomingMessages = autoVaultedCount,
            prunedExternallyDeletedProviderMessages = prunedCount,
            preservedVaultMessages = preservedVault,
            preservedTrashMessages = preservedTrash,
            suppressedTombstoneMatches = 0,
        )
    }

    private suspend fun reconcileCollectionLocked(triggeredUri: String?): SyncReconciliationReport {
        var suppressedMatches = 0
        if (triggeredUri != null && dao.findTombstoneByUri(triggeredUri) != null) {
            suppressedMatches += 1
        }

        val providerSmsMeta = providerGateway.listSmsMetadata()
        val providerMmsMeta = providerGateway.listMmsMetadata()
        val providerSmsById = providerSmsMeta.associateBy { it.providerId }
        val providerMmsById = providerMmsMeta.associateBy { it.providerId }

        val tombstones = dao.getAllSuppressionTombstones()
        val suppressedSmsIds = tombstones
            .filter { it.protocol == MessageProtocol.SMS }
            .map { it.suppressedProviderId }
            .toSet()
        val suppressedMmsIds = tombstones
            .filter { it.protocol == MessageProtocol.MMS }
            .map { it.suppressedProviderId }
            .toSet()

        val vaultedThreads = dao.getAllVaultedThreads()
        val vaultedThreadsById = vaultedThreads.associateBy { it.threadId }
        val vaultedAddresses = vaultedThreads.map { it.normalizedAddressKey }.toSet()

        val existingMetas = dao.getAllMessageMetas()
        val existingSmsProviderIds = mutableSetOf<Long>()
        val existingMmsProviderIds = mutableSetOf<Long>()
        val now = clockMillis()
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
                    val providerMeta = when (meta.protocol) {
                        MessageProtocol.SMS -> {
                            val found = providerSmsById[pid]
                            if (found != null) existingSmsProviderIds += pid
                            found
                        }

                        MessageProtocol.MMS -> {
                            val found = providerMmsById[pid]
                            if (found != null) existingMmsProviderIds += pid
                            found
                        }
                    }
                    if (providerMeta == null) {
                        val hasTombstone = when (meta.protocol) {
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
                    } else if (
                        meta.isRead != providerMeta.isRead ||
                        meta.timestampMillis != providerMeta.dateEpochMillis
                    ) {
                        dao.updateMessageMeta(
                            meta.copy(
                                isRead = providerMeta.isRead,
                                timestampMillis = providerMeta.dateEpochMillis,
                                updatedAtMillis = now,
                            )
                        )
                    }
                }
            }
        }

        val newSmsIds = ArrayList<Long>()
        for (smsMeta in providerSmsMeta) {
            if (smsMeta.providerId in existingSmsProviderIds) continue
            if (smsMeta.providerId in suppressedSmsIds) {
                suppressedMatches += 1
                continue
            }
            newSmsIds += smsMeta.providerId
        }

        val newMmsIds = ArrayList<Long>()
        for (mmsMeta in providerMmsMeta) {
            if (mmsMeta.providerId in existingMmsProviderIds) continue
            if (mmsMeta.providerId in suppressedMmsIds) {
                suppressedMatches += 1
                continue
            }
            newMmsIds += mmsMeta.providerId
        }

        var importedCount = 0
        var autoVaultedCount = 0

        if (newSmsIds.isNotEmpty()) {
            val newSmsEnvelopes = providerGateway.readSmsEnvelopesByIds(newSmsIds)
            for (sms in newSmsEnvelopes) {
                val autoVaulted = importSmsEnvelope(sms, now, vaultedThreadsById, vaultedAddresses)
                importedCount += 1
                if (autoVaulted) {
                    autoVaultedCount += 1
                    preservedVault += 1
                }
            }
        }

        if (newMmsIds.isNotEmpty()) {
            val newMmsRecords = providerGateway.readMmsRecordsByIds(newMmsIds)
            for (mms in newMmsRecords) {
                val autoVaulted = importMmsRecord(mms, now, vaultedThreadsById, vaultedAddresses)
                importedCount += 1
                if (autoVaulted) {
                    autoVaultedCount += 1
                    preservedVault += 1
                }
            }
        }

        return SyncReconciliationReport(
            importedProviderMessages = importedCount,
            autoVaultedIncomingMessages = autoVaultedCount,
            prunedExternallyDeletedProviderMessages = prunedCount,
            preservedVaultMessages = preservedVault,
            preservedTrashMessages = preservedTrash,
            suppressedTombstoneMatches = suppressedMatches,
        )
    }

    private suspend fun importSmsEnvelope(
        sms: com.mysmsapp.privatesms.core.model.SmsEnvelope,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Boolean {
        val meta = MessageMetaEntity(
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
            )
        )
        if (sms.originalThreadId in vaultedThreadsById || sms.address in vaultedAddresses) {
            stateMachine.lockToVault(listOf(insertedId))
            return true
        }
        return false
    }

    private suspend fun importMmsRecord(
        mms: ProviderMmsRecord,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Boolean {
        val parsed = buildMmsMetaFields(mms)
        val meta = MessageMetaEntity(
            threadId = mms.pdu.originalThreadId,
            address = parsed.allParticipantDisplay,
            protocol = MessageProtocol.MMS,
            providerMessageId = mms.pdu.originalPduId,
            storageState = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = parsed.timestampMillis,
            isRead = mms.pdu.read,
            displayTitle = parsed.displayTitle,
            previewSummary = parsed.previewSummary,
            attachmentCount = parsed.binaryParts,
            mmsPhotoCount = parsed.imageParts,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        val insertedId = dao.insertMessageMeta(meta)
        dao.upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = insertedId,
                senderAddress = parsed.allParticipantDisplay,
                displayTitle = parsed.displayTitle,
                searchableBody = parsed.searchableBody,
            )
        )
        if (isMmsVaulted(mms, parsed, vaultedThreadsById, vaultedAddresses)) {
            stateMachine.lockToVault(listOf(insertedId))
            return true
        }
        return false
    }

    private data class ParsedMmsMetaFields(
        val primarySender: String,
        val allParticipantDisplay: String,
        val displayTitle: String,
        val previewSummary: String,
        val searchableBody: String,
        val timestampMillis: Long,
        val binaryParts: Int,
        val imageParts: Int,
    )

    private fun buildMmsMetaFields(mms: ProviderMmsRecord): ParsedMmsMetaFields {
        val primarySender = mms.addresses
            .firstOrNull { it.addrType == MmsAddressEntry.PDU_HEADER_FROM }
            ?.address
            ?: mms.addresses.firstOrNull()?.address
            ?: "Group MMS"
        val allParticipantDisplay = mms.addresses
            .map { it.address }
            .filter { it.isNotBlank() && !it.equals("insert-address-token", ignoreCase = true) }
            .distinct()
            .joinToString(", ")
            .ifBlank { primarySender }
        val textBody = mms.parts
            .filter {
                !it.contentType.equals("application/smil", ignoreCase = true) &&
                    !it.textContent.isNullOrBlank()
            }
            .joinToString(" ") { it.textContent.orEmpty() }
        val binaryParts = mms.parts.count { it.hasBinaryDataStream }
        val imageParts = mms.parts.count {
            it.hasBinaryDataStream && it.contentType.startsWith("image/", ignoreCase = true)
        }
        val displayTitle = mms.pdu.subject?.takeIf { it.isNotBlank() } ?: allParticipantDisplay
        val timestampMillis = EpochMillis.fromMmsProvider(mms.pdu.dateSeconds).value
        return ParsedMmsMetaFields(
            primarySender = primarySender,
            allParticipantDisplay = allParticipantDisplay,
            displayTitle = displayTitle,
            previewSummary = textBody.ifBlank { mms.pdu.subject ?: "MMS attachment" }.take(120),
            searchableBody = "$displayTitle $textBody".trim(),
            timestampMillis = timestampMillis,
            binaryParts = binaryParts,
            imageParts = imageParts,
        )
    }

    private fun isMmsVaulted(
        mms: ProviderMmsRecord,
        parsed: ParsedMmsMetaFields,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Boolean = mms.pdu.originalThreadId in vaultedThreadsById ||
        parsed.allParticipantDisplay in vaultedAddresses ||
        parsed.primarySender in vaultedAddresses

    private data class ParsedSingleRowUri(
        val protocol: MessageProtocol,
        val providerId: Long,
    )

    private fun parseSingleRowUri(rawUri: String?): ParsedSingleRowUri? {
        if (rawUri.isNullOrBlank()) return null
        val uri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: return null
        if (uri.scheme != "content") return null
        val protocol = when (uri.authority) {
            "sms" -> MessageProtocol.SMS
            "mms" -> MessageProtocol.MMS
            else -> return null
        }
        val segments = uri.pathSegments ?: return null
        val idSegment = when (segments.size) {
            1 -> segments[0]
            2 -> if (segments[0] in SINGLE_ROW_BOX_SEGMENTS) segments[1] else return null
            else -> return null
        }
        val providerId = idSegment.toLongOrNull()?.takeIf { it > 0L } ?: return null
        return ParsedSingleRowUri(protocol = protocol, providerId = providerId)
    }

    companion object {
        private val SINGLE_ROW_BOX_SEGMENTS = setOf(
            "inbox",
            "sent",
            "outbox",
            "draft",
            "drafts",
            "failed",
            "queued",
        )
    }
}

/**
 * `ContentObserver` watching `content://mms-sms/` and forwarding coalesced change notifications
 * to [TelephonySyncReconciler] after a short debounce window.
 */
class TelephonyContentObserver(
    private val reconciler: TelephonySyncReconciler,
    private val scope: CoroutineScope,
    handler: Handler = Handler(Looper.getMainLooper()),
    private val ioDispatcher: CoroutineDispatcher? = null,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MS,
) : ContentObserver(handler) {
    val observedEventsCount = AtomicInteger(0)

    private val coalesceLock = Any()
    private var pendingJob: Job? = null
    private var hasPendingEvent: Boolean = false
    private var pendingUri: String? = null
    private var escalateToCollectionDiff: Boolean = false

    override fun onChange(selfChange: Boolean, uri: Uri?) {
        observedEventsCount.incrementAndGet()
        val uriString = uri?.toString()
        synchronized(coalesceLock) {
            if (!hasPendingEvent) {
                hasPendingEvent = true
                pendingUri = uriString
                escalateToCollectionDiff = uriString == null
            } else if (uriString == null || pendingUri == null || uriString != pendingUri) {
                escalateToCollectionDiff = true
                pendingUri = null
            }

            pendingJob?.cancel()
            val launchBlock: suspend CoroutineScope.() -> Unit = {
                if (debounceMillis > 0L) {
                    delay(debounceMillis)
                }
                val triggeredUriToRun = synchronized(coalesceLock) {
                    val effective = if (escalateToCollectionDiff) null else pendingUri
                    hasPendingEvent = false
                    pendingUri = null
                    escalateToCollectionDiff = false
                    effective
                }
                reconciler.reconcileWithProvider(triggeredUri = triggeredUriToRun)
            }
            pendingJob = if (ioDispatcher != null) {
                scope.launch(ioDispatcher, block = launchBlock)
            } else {
                scope.launch(block = launchBlock)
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
        synchronized(coalesceLock) {
            pendingJob?.cancel()
            pendingJob = null
            hasPendingEvent = false
            pendingUri = null
            escalateToCollectionDiff = false
        }
        contentResolver.unregisterContentObserver(this)
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 200L
    }
}
