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
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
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
@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
class TelephonySyncReconciler(
    private val dao: VaultTrashDao,
    private val providerGateway: TelephonyProviderGateway,
    private val stateMachine: VaultTrashStateMachine,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher? = null,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val isUserUnlocked: () -> Boolean = { true },
) {
    private val syncMutex = Mutex()
    private var lastRefreshedContactsPermission: Boolean? = null
    private var lastRefreshedContactsGeneration: Long = -1L
    private val simMetadataHelper =
        SimMetadataBackfillHelper(
            dao = dao,
            providerGateway = providerGateway,
            activeSimProvider = activeSimProvider,
            clockMillis = clockMillis,
        )

    suspend fun refreshContactDisplayTitlesIfNeeded(force: Boolean = false): Int {
        val dispatcher = ioDispatcher
        return if (dispatcher != null) {
            withContext(dispatcher) { syncMutex.withLock { refreshContactDisplayTitlesLocked(force) } }
        } else {
            syncMutex.withLock { refreshContactDisplayTitlesLocked(force) }
        }
    }

    private suspend fun refreshContactDisplayTitlesLocked(force: Boolean): Int {
        if (!isUserUnlocked()) return 0
        val hasPermission = runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
        val generation = (contactsResolver as? AndroidContactsResolver)?.cacheGeneration ?: 0L
        if (
            !force &&
            lastRefreshedContactsPermission == hasPermission &&
            lastRefreshedContactsGeneration == generation
        ) {
            return 0
        }

        val providerBackedRows = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED)
        val now = clockMillis()
        val perPassCache = HashMap<String, String?>()
        var updatedCount = 0

        for (meta in providerBackedRows) {
            val nextDisplayTitle =
                resolveDisplayTitleForMeta(
                    meta = meta,
                    hasPermission = hasPermission,
                    perPassCache = perPassCache,
                )
            if (nextDisplayTitle != meta.displayTitle) {
                dao.updateProviderBackedDisplayTitleAndFts(
                    messageMetaId = meta.messageMetaId,
                    displayTitle = nextDisplayTitle,
                    updatedAtMillis = now,
                )
                updatedCount += 1
            }
        }

        lastRefreshedContactsPermission = hasPermission
        lastRefreshedContactsGeneration = generation
        return updatedCount
    }

    private fun resolveDisplayTitleForMeta(
        meta: MessageMetaEntity,
        hasPermission: Boolean,
        perPassCache: MutableMap<String, String?>,
    ): String =
        when (meta.protocol) {
            MessageProtocol.SMS -> {
                val raw = meta.address.trim()
                if (raw.isEmpty()) {
                    "Unknown sender"
                } else if (!hasPermission) {
                    raw
                } else {
                    lookupContactNameCached(raw, perPassCache) ?: raw
                }
            }
            MessageProtocol.MMS -> {
                val participants =
                    meta.address
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                if (participants.isEmpty()) {
                    meta.displayTitle
                } else if (!hasPermission) {
                    val rawJoined = participants.joinToString(", ")
                    if (meta.displayTitle == rawJoined || participants.size == 1) rawJoined else meta.displayTitle
                } else {
                    val resolvedParticipants =
                        participants.map { address ->
                            lookupContactNameCached(address, perPassCache) ?: address
                        }
                    val resolvedJoined = resolvedParticipants.joinToString(", ")
                    val rawJoined = participants.joinToString(", ")
                    if (meta.displayTitle == rawJoined || resolvedJoined != rawJoined) {
                        resolvedJoined
                    } else {
                        meta.displayTitle
                    }
                }
            }
        }

    private fun resolveSmsDisplayTitle(address: String): String {
        val raw = address.trim()
        if (raw.isEmpty()) return "Unknown sender"
        if (!isUserUnlocked()) return raw
        val hasPermission = runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
        if (!hasPermission) return raw
        return runCatching {
            contactsResolver
                .lookupByPhoneNumber(raw)
                ?.displayName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: raw
    }

    private fun lookupContactNameCached(
        address: String,
        perPassCache: MutableMap<String, String?>,
    ): String? {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return null
        if (perPassCache.containsKey(trimmed)) {
            return perPassCache[trimmed]
        }
        val resolved =
            runCatching {
                contactsResolver
                    .lookupByPhoneNumber(trimmed)
                    ?.displayName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }.getOrNull()
        perPassCache[trimmed] = resolved
        return resolved
    }

    suspend fun backfillSimMetadataIfNeeded(): Int {
        val dispatcher = ioDispatcher
        return if (dispatcher != null) {
            withContext(dispatcher) { syncMutex.withLock { simMetadataHelper.backfillMissingMetadata() } }
        } else {
            syncMutex.withLock { simMetadataHelper.backfillMissingMetadata() }
        }
    }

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

    private data class SingleRowOutcome(
        val imported: Int = 0,
        val autoVaulted: Int = 0,
        val pruned: Int = 0,
    )

    private data class CollectionDiffState(
        val existingSmsProviderIds: MutableSet<Long> = mutableSetOf(),
        val existingMmsProviderIds: MutableSet<Long> = mutableSetOf(),
        var prunedCount: Int = 0,
        var preservedVault: Int = 0,
        var preservedTrash: Int = 0,
        var suppressedMatches: Int = 0,
    )

    private suspend fun reconcileSingleRowLocked(
        triggeredUri: String,
        target: ParsedSingleRowUri,
    ): SyncReconciliationReport {
        val preservedVault = dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size
        val preservedTrash = dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size

        val hasTombstone =
            dao.findTombstoneByUri(triggeredUri) != null ||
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
        val vaultedAddresses = normalizeVaultedAddresses(vaultedThreads)
        val now = clockMillis()

        val outcome =
            when (target.protocol) {
                MessageProtocol.SMS ->
                    reconcileSingleSmsLocked(
                        providerId = target.providerId,
                        existingMeta = existingMeta,
                        now = now,
                        vaultedThreadsById = vaultedThreadsById,
                        vaultedAddresses = vaultedAddresses,
                    )

                MessageProtocol.MMS ->
                    reconcileSingleMmsLocked(
                        providerId = target.providerId,
                        existingMeta = existingMeta,
                        now = now,
                        vaultedThreadsById = vaultedThreadsById,
                        vaultedAddresses = vaultedAddresses,
                    )
            }

        return SyncReconciliationReport(
            importedProviderMessages = outcome.imported,
            autoVaultedIncomingMessages = outcome.autoVaulted,
            prunedExternallyDeletedProviderMessages = outcome.pruned,
            preservedVaultMessages = preservedVault + outcome.autoVaulted,
            preservedTrashMessages = preservedTrash,
            suppressedTombstoneMatches = 0,
        )
    }

    private suspend fun reconcileSingleSmsLocked(
        providerId: Long,
        existingMeta: MessageMetaEntity?,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): SingleRowOutcome {
        val sms = providerGateway.readSmsEnvelope(providerId)
        if (sms == null) {
            return pruneExistingMetaIfPresent(existingMeta)
        }
        if (existingMeta == null) {
            val autoVaulted = importSmsEnvelope(sms, now, vaultedThreadsById, vaultedAddresses)
            return SingleRowOutcome(imported = 1, autoVaulted = if (autoVaulted) 1 else 0)
        }
        val updatedMeta =
            existingMeta.copy(
                threadId = sms.originalThreadId,
                address = sms.address,
                timestampMillis = sms.dateMillis,
                isRead = sms.read,
                displayTitle = resolveSmsDisplayTitle(sms.address),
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
                ),
            )
        }
        val autoVaulted =
            if (isSmsVaulted(sms, vaultedThreadsById, vaultedAddresses)) {
                stateMachine.lockToVault(listOf(existingMeta.messageMetaId))
                1
            } else {
                0
            }
        return SingleRowOutcome(autoVaulted = autoVaulted)
    }

    private suspend fun reconcileSingleMmsLocked(
        providerId: Long,
        existingMeta: MessageMetaEntity?,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): SingleRowOutcome {
        val mms = providerGateway.readMmsRecord(providerId)
        if (mms == null) {
            return pruneExistingMetaIfPresent(existingMeta)
        }
        if (existingMeta == null) {
            val autoVaulted = importMmsRecord(mms, now, vaultedThreadsById, vaultedAddresses)
            return SingleRowOutcome(imported = 1, autoVaulted = if (autoVaulted) 1 else 0)
        }
        val parsed = buildMmsMetaFields(mms)
        val updatedMeta =
            existingMeta.copy(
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
                ),
            )
        }
        val autoVaulted =
            if (isMmsVaulted(mms, parsed, vaultedThreadsById, vaultedAddresses)) {
                stateMachine.lockToVault(listOf(existingMeta.messageMetaId))
                1
            } else {
                0
            }
        return SingleRowOutcome(autoVaulted = autoVaulted)
    }

    private suspend fun pruneExistingMetaIfPresent(existingMeta: MessageMetaEntity?): SingleRowOutcome {
        if (existingMeta == null) return SingleRowOutcome()
        dao.deleteMessageMetaById(existingMeta.messageMetaId)
        dao.deleteFtsEntry(existingMeta.messageMetaId)
        return SingleRowOutcome(pruned = 1)
    }

    private suspend fun reconcileCollectionLocked(triggeredUri: String?): SyncReconciliationReport {
        val diffState = CollectionDiffState()
        if (triggeredUri != null && dao.findTombstoneByUri(triggeredUri) != null) {
            diffState.suppressedMatches += 1
        }

        val providerSmsMeta = providerGateway.listSmsMetadata()
        val providerMmsMeta = providerGateway.listMmsMetadata()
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

        val vaultedThreads = dao.getAllVaultedThreads()
        val vaultedThreadsById = vaultedThreads.associateBy { it.threadId }
        val vaultedAddresses = normalizeVaultedAddresses(vaultedThreads)
        val now = clockMillis()
        val slotBySubId = simMetadataHelper.activeSimSlotMap()

        reconcileExistingMetas(
            existingMetas = dao.getAllMessageMetas(),
            providerSmsById = providerSmsMeta.associateBy { it.providerId },
            providerMmsById = providerMmsMeta.associateBy { it.providerId },
            suppressedSmsIds = suppressedSmsIds,
            suppressedMmsIds = suppressedMmsIds,
            now = now,
            diffState = diffState,
            slotBySubId = slotBySubId,
        )

        val (newSmsIds, smsSuppressed) =
            collectNewProviderIds(
                providerMeta = providerSmsMeta,
                existingIds = diffState.existingSmsProviderIds,
                suppressedIds = suppressedSmsIds,
            )
        val (newMmsIds, mmsSuppressed) =
            collectNewProviderIds(
                providerMeta = providerMmsMeta,
                existingIds = diffState.existingMmsProviderIds,
                suppressedIds = suppressedMmsIds,
            )
        diffState.suppressedMatches += smsSuppressed + mmsSuppressed

        val (importedCount, autoVaultedCount) =
            importNewProviderMessages(
                newSmsIds = newSmsIds,
                newMmsIds = newMmsIds,
                now = now,
                vaultedThreadsById = vaultedThreadsById,
                vaultedAddresses = vaultedAddresses,
            )

        return SyncReconciliationReport(
            importedProviderMessages = importedCount,
            autoVaultedIncomingMessages = autoVaultedCount,
            prunedExternallyDeletedProviderMessages = diffState.prunedCount,
            preservedVaultMessages = diffState.preservedVault + autoVaultedCount,
            preservedTrashMessages = diffState.preservedTrash,
            suppressedTombstoneMatches = diffState.suppressedMatches,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun reconcileExistingMetas(
        existingMetas: List<MessageMetaEntity>,
        providerSmsById: Map<Long, ProviderMessageMetadata>,
        providerMmsById: Map<Long, ProviderMessageMetadata>,
        suppressedSmsIds: Set<Long>,
        suppressedMmsIds: Set<Long>,
        now: Long,
        diffState: CollectionDiffState,
        slotBySubId: Map<Int, Int>,
    ) {
        for (meta in existingMetas) {
            when (meta.storageState) {
                MessageStorageState.VAULT_OWNED -> diffState.preservedVault += 1
                MessageStorageState.TRASH_OWNED -> diffState.preservedTrash += 1
                MessageStorageState.PROVIDER_BACKED ->
                    reconcileProviderBackedMeta(
                        meta = meta,
                        providerSmsById = providerSmsById,
                        providerMmsById = providerMmsById,
                        suppressedSmsIds = suppressedSmsIds,
                        suppressedMmsIds = suppressedMmsIds,
                        now = now,
                        diffState = diffState,
                        slotBySubId = slotBySubId,
                    )
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun reconcileProviderBackedMeta(
        meta: MessageMetaEntity,
        providerSmsById: Map<Long, ProviderMessageMetadata>,
        providerMmsById: Map<Long, ProviderMessageMetadata>,
        suppressedSmsIds: Set<Long>,
        suppressedMmsIds: Set<Long>,
        now: Long,
        diffState: CollectionDiffState,
        slotBySubId: Map<Int, Int>,
    ) {
        val pid = meta.providerMessageId ?: return
        val providerMeta =
            when (meta.protocol) {
                MessageProtocol.SMS -> providerSmsById[pid]?.also { diffState.existingSmsProviderIds += pid }
                MessageProtocol.MMS -> providerMmsById[pid]?.also { diffState.existingMmsProviderIds += pid }
            }
        if (providerMeta == null) {
            pruneMissingProviderMeta(meta, pid, suppressedSmsIds, suppressedMmsIds, diffState)
            return
        }
        val (nextSubId, nextSimSlot) = simMetadataHelper.mergeSimMetadata(meta, providerMeta.subId, slotBySubId)
        val updated =
            meta.copy(
                isRead = providerMeta.isRead,
                timestampMillis = providerMeta.dateEpochMillis,
                subscriptionId = nextSubId,
                simSlot = nextSimSlot,
            )
        if (updated != meta) {
            dao.updateMessageMeta(updated.copy(updatedAtMillis = now))
        }
    }

    private suspend fun pruneMissingProviderMeta(
        meta: MessageMetaEntity,
        pid: Long,
        suppressedSmsIds: Set<Long>,
        suppressedMmsIds: Set<Long>,
        diffState: CollectionDiffState,
    ) {
        val hasTombstone =
            when (meta.protocol) {
                MessageProtocol.SMS -> pid in suppressedSmsIds
                MessageProtocol.MMS -> pid in suppressedMmsIds
            }
        if (hasTombstone) {
            diffState.suppressedMatches += 1
        } else {
            dao.deleteMessageMetaById(meta.messageMetaId)
            dao.deleteFtsEntry(meta.messageMetaId)
            diffState.prunedCount += 1
        }
    }

    private fun collectNewProviderIds(
        providerMeta: List<ProviderMessageMetadata>,
        existingIds: Set<Long>,
        suppressedIds: Set<Long>,
    ): Pair<List<Long>, Int> {
        val newIds = ArrayList<Long>()
        var suppressed = 0
        for (item in providerMeta) {
            if (item.providerId in existingIds) continue
            if (item.providerId in suppressedIds) {
                suppressed += 1
                continue
            }
            newIds += item.providerId
        }
        return newIds to suppressed
    }

    private suspend fun importNewProviderMessages(
        newSmsIds: List<Long>,
        newMmsIds: List<Long>,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Pair<Int, Int> {
        var importedCount = 0
        var autoVaultedCount = 0

        if (newSmsIds.isNotEmpty()) {
            for (sms in providerGateway.readSmsEnvelopesByIds(newSmsIds)) {
                val autoVaulted = importSmsEnvelope(sms, now, vaultedThreadsById, vaultedAddresses)
                importedCount += 1
                if (autoVaulted) autoVaultedCount += 1
            }
        }

        if (newMmsIds.isNotEmpty()) {
            for (mms in providerGateway.readMmsRecordsByIds(newMmsIds)) {
                val autoVaulted = importMmsRecord(mms, now, vaultedThreadsById, vaultedAddresses)
                importedCount += 1
                if (autoVaulted) autoVaultedCount += 1
            }
        }

        return importedCount to autoVaultedCount
    }

    private suspend fun importSmsEnvelope(
        sms: com.mysmsapp.privatesms.core.model.SmsEnvelope,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Boolean {
        val (subscriptionId, simSlot) = simMetadataHelper.resolveSimMetadata(sms.subId)
        val meta =
            MessageMetaEntity(
                threadId = sms.originalThreadId,
                address = sms.address,
                protocol = MessageProtocol.SMS,
                providerMessageId = sms.originalProviderId,
                storageState = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = sms.dateMillis,
                isRead = sms.read,
                displayTitle = resolveSmsDisplayTitle(sms.address),
                previewSummary = sms.body.take(120),
                attachmentCount = 0,
                mmsPhotoCount = 0,
                createdAtMillis = now,
                updatedAtMillis = now,
                subscriptionId = subscriptionId,
                simSlot = simSlot,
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
        if (isSmsVaulted(sms, vaultedThreadsById, vaultedAddresses)) {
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
        val (subscriptionId, simSlot) = simMetadataHelper.resolveSimMetadata(mms.pdu.subId)
        val meta =
            MessageMetaEntity(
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
                subscriptionId = subscriptionId,
                simSlot = simSlot,
            )
        val insertedId = dao.insertMessageMeta(meta)
        dao.upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = insertedId,
                senderAddress = parsed.allParticipantDisplay,
                displayTitle = parsed.displayTitle,
                searchableBody = parsed.searchableBody,
            ),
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
        val primarySender =
            mms.addresses
                .firstOrNull { it.addrType == MmsAddressEntry.PDU_HEADER_FROM }
                ?.address
                ?: mms.addresses.firstOrNull()?.address
                ?: "Group MMS"
        val rawParticipants =
            mms.addresses
                .map { it.address }
                .filter { it.isNotBlank() && !it.equals("insert-address-token", ignoreCase = true) }
                .distinct()
        val allParticipantDisplay =
            rawParticipants
                .joinToString(", ")
                .ifBlank { primarySender }
        val resolvedParticipantDisplay =
            if (isUserUnlocked() && runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)) {
                rawParticipants
                    .map { participant ->
                        runCatching {
                            contactsResolver
                                .lookupByPhoneNumber(participant)
                                ?.displayName
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                        }.getOrNull() ?: participant
                    }.joinToString(", ")
                    .ifBlank { resolveSmsDisplayTitle(primarySender) }
            } else {
                allParticipantDisplay
            }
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
        val displayTitle = mms.pdu.subject?.takeIf { it.isNotBlank() } ?: resolvedParticipantDisplay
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

    private fun normalizeVaultedAddresses(vaultedThreads: List<com.mysmsapp.privatesms.core.database.VaultedThreadEntity>): Set<String> =
        vaultedThreads
            .map { SenderAddressNormalizer.DEFAULT.normalize(it.normalizedAddressKey) }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun isSmsVaulted(
        sms: com.mysmsapp.privatesms.core.model.SmsEnvelope,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Boolean {
        if (sms.originalThreadId in vaultedThreadsById) return true
        val normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(sms.address)
        return normalizedAddress.isNotEmpty() && normalizedAddress in vaultedAddresses
    }

    private fun isMmsVaulted(
        mms: ProviderMmsRecord,
        parsed: ParsedMmsMetaFields,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Boolean {
        if (mms.pdu.originalThreadId in vaultedThreadsById) return true
        if (vaultedAddresses.isEmpty()) return false
        val participantMatch =
            mms.addresses.any { entry ->
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(entry.address)
                normalized.isNotEmpty() && normalized in vaultedAddresses
            }
        if (participantMatch) return true
        val normalizedPrimary = SenderAddressNormalizer.DEFAULT.normalize(parsed.primarySender)
        if (normalizedPrimary.isNotEmpty() && normalizedPrimary in vaultedAddresses) return true
        val normalizedAll = SenderAddressNormalizer.DEFAULT.normalize(parsed.allParticipantDisplay)
        return normalizedAll.isNotEmpty() && normalizedAll in vaultedAddresses
    }

    private data class ParsedSingleRowUri(
        val protocol: MessageProtocol,
        val providerId: Long,
    )

    private fun parseSingleRowUri(rawUri: String?): ParsedSingleRowUri? {
        if (rawUri.isNullOrBlank()) return null
        val uri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: return null
        if (uri.scheme != "content") return null
        val protocol =
            when (uri.authority) {
                "sms" -> MessageProtocol.SMS
                "mms" -> MessageProtocol.MMS
                else -> return null
            }
        val segments = uri.pathSegments ?: return null
        val idSegment =
            when (segments.size) {
                1 -> segments[0]
                2 -> if (segments[0] in SINGLE_ROW_BOX_SEGMENTS) segments[1] else return null
                else -> return null
            }
        val providerId = idSegment.toLongOrNull()?.takeIf { it > 0L } ?: return null
        return ParsedSingleRowUri(protocol = protocol, providerId = providerId)
    }

    companion object {
        private val SINGLE_ROW_BOX_SEGMENTS =
            setOf(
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

    override fun onChange(
        selfChange: Boolean,
        uri: Uri?,
    ) {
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
                val triggeredUriToRun =
                    synchronized(coalesceLock) {
                        val effective = if (escalateToCollectionDiff) null else pendingUri
                        hasPendingEvent = false
                        pendingUri = null
                        escalateToCollectionDiff = false
                        effective
                    }
                reconciler.reconcileWithProvider(triggeredUri = triggeredUriToRun)
            }
            pendingJob =
                if (ioDispatcher != null) {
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
