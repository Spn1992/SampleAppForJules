package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.core.content.edit
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.ProviderBackedDisplayTitleProjection
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
    private val collectionWatermarkStore: TelephonySyncWatermarkStore = InMemoryTelephonySyncWatermarkStore(),
    private val deletionCleanupCoordinator: MessageDeletionCleanupCoordinator? = null,
    private val preRegisteredVaultContactsStore: VaultPreRegisteredContactsStore? = null,
) {
    private class RefCountedMutex {
        val mutex = Mutex()
        var refCount = 0
    }

    private val collectionSyncMutex = Mutex()
    private val contactRefreshMutex = Mutex()
    private val perRowMutexes = HashMap<String, RefCountedMutex>()
    private var lastRefreshedContactsPermission: Boolean? = null
    private var lastRefreshedContactsGeneration: Long = -1L
    private var hasHydratedBaseline: Boolean = false
    private var lastSyncedSmsProviderId: Long = 0L
    private var lastSyncedMmsProviderId: Long = 0L
    private val trackedIndex = TrackedProviderMessageIndex()
    private val deferredVaultMmsMetaByProviderId = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private var smsDeletionVerifyOffset: Int = 0
    private var mmsDeletionVerifyOffset: Int = 0
    private var lastDeletionVerificationAtMillis: Long = Long.MIN_VALUE
    private val simMetadataHelper = SimMetadataBackfillHelper(activeSimProvider = activeSimProvider)

    internal fun activePerRowLockCount(): Int = synchronized(perRowMutexes) { perRowMutexes.size }

    fun registerRestoredProviderMessages(records: Collection<MessageMetaRecord>) {
        if (records.isEmpty()) return
        val mappings = ArrayList<TrackedProviderMessageMapping>(records.size)
        for (record in records) {
            if (record.storageState != MessageStorageState.PROVIDER_BACKED) continue
            val providerId = record.providerMessageId ?: continue
            mappings +=
                TrackedProviderMessageMapping(
                    protocol = record.protocol,
                    providerMessageId = providerId,
                    messageMetaId = record.messageMetaId,
                )
        }
        trackedIndex.registerAll(mappings)
    }

    private fun registerTrackedProviderMessage(
        protocol: MessageProtocol,
        providerMessageId: Long,
        messageMetaId: Long,
    ) {
        trackedIndex.register(
            protocol = protocol,
            providerMessageId = providerMessageId,
            messageMetaId = messageMetaId,
        )
    }

    private suspend fun <T> withPerRowLock(
        protocol: MessageProtocol,
        providerId: Long,
        block: suspend () -> T,
    ): T {
        val key = "${protocol.name}:$providerId"
        val entry =
            synchronized(perRowMutexes) {
                perRowMutexes.getOrPut(key) { RefCountedMutex() }.also { it.refCount++ }
            }
        return try {
            entry.mutex.withLock {
                block()
            }
        } finally {
            synchronized(perRowMutexes) {
                entry.refCount--
                if (entry.refCount <= 0) {
                    perRowMutexes.remove(key, entry)
                }
            }
        }
    }

    suspend fun refreshContactDisplayTitlesIfNeeded(force: Boolean = false): Int {
        val dispatcher = ioDispatcher
        return if (dispatcher != null) {
            withContext(dispatcher) { contactRefreshMutex.withLock { refreshContactDisplayTitlesLocked(force) } }
        } else {
            contactRefreshMutex.withLock { refreshContactDisplayTitlesLocked(force) }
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

        val now = clockMillis()
        val perPassCache = HashMap<String, String?>()
        val pendingTitleUpdates = ArrayList<Pair<Long, String>>(WRITE_BATCH_CHUNK_SIZE)
        var updatedCount = 0
        var afterId = 0L

        while (true) {
            val page =
                dao.getProviderBackedDisplayTitlesPage(
                    afterMessageMetaId = afterId,
                    limit = PROJECTION_PAGE_SIZE,
                )
            if (page.isEmpty()) break

            if (hasPermission) {
                preWarmContactCache(
                    candidateAddresses = collectDisplayTitlePageAddresses(page),
                    perPassCache = perPassCache,
                )
            }

            updatedCount +=
                processDisplayTitlesPage(
                    page = page,
                    hasPermission = hasPermission,
                    perPassCache = perPassCache,
                    pendingTitleUpdates = pendingTitleUpdates,
                    now = now,
                )

            val lastId = page.last().messageMetaId
            if (page.size < PROJECTION_PAGE_SIZE || lastId <= afterId) break
            afterId = lastId
        }

        if (pendingTitleUpdates.isNotEmpty()) {
            updatedCount += flushDisplayTitleUpdates(pendingTitleUpdates, now)
            pendingTitleUpdates.clear()
        }

        lastRefreshedContactsPermission = hasPermission
        lastRefreshedContactsGeneration = generation
        return updatedCount
    }

    private suspend fun processDisplayTitlesPage(
        page: List<ProviderBackedDisplayTitleProjection>,
        hasPermission: Boolean,
        perPassCache: MutableMap<String, String?>,
        pendingTitleUpdates: MutableList<Pair<Long, String>>,
        now: Long,
    ): Int {
        var updatedCount = 0
        for (row in page) {
            val nextDisplayTitle =
                resolveDisplayTitleForProjection(
                    meta = row,
                    hasPermission = hasPermission,
                    perPassCache = perPassCache,
                )
            if (nextDisplayTitle != row.displayTitle) {
                pendingTitleUpdates += row.messageMetaId to nextDisplayTitle
                if (pendingTitleUpdates.size >= WRITE_BATCH_CHUNK_SIZE) {
                    updatedCount += flushDisplayTitleUpdates(pendingTitleUpdates, now)
                    pendingTitleUpdates.clear()
                }
            }
        }
        return updatedCount
    }

    private suspend fun flushDisplayTitleUpdates(
        chunk: List<Pair<Long, String>>,
        now: Long,
    ): Int {
        if (chunk.isEmpty()) return 0
        var updatedCount = 0
        runInTransaction {
            val providerBackedIds = dao.getProviderBackedIdsByIds(chunk.map { it.first }).toHashSet()
            if (providerBackedIds.isEmpty()) return@runInTransaction
            val idsByTitle = LinkedHashMap<String, MutableList<Long>>()
            for ((messageMetaId, nextDisplayTitle) in chunk) {
                if (messageMetaId in providerBackedIds) {
                    idsByTitle.getOrPut(nextDisplayTitle) { ArrayList() }.add(messageMetaId)
                }
            }
            for ((nextDisplayTitle, ids) in idsByTitle) {
                val updated =
                    dao.updateProviderBackedDisplayTitles(
                        messageMetaIds = ids,
                        displayTitle = nextDisplayTitle,
                        updatedAtMillis = now,
                    )
                if (updated > 0) {
                    dao.updateFtsDisplayTitles(
                        messageMetaIds = ids,
                        displayTitle = nextDisplayTitle,
                    )
                    updatedCount += updated
                }
            }
        }
        return updatedCount
    }

    private fun resolveDisplayTitleForProjection(
        meta: ProviderBackedDisplayTitleProjection,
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

    private fun resolveSmsDisplayTitle(
        address: String,
        hasContactsPermission: Boolean =
            isUserUnlocked() &&
                runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false),
        perPassCache: MutableMap<String, String?>? = null,
    ): String {
        val raw = address.trim()
        if (raw.isEmpty()) return "Unknown sender"
        if (!hasContactsPermission) return raw
        if (perPassCache != null) {
            return lookupContactNameCached(raw, perPassCache) ?: raw
        }
        return runCatching {
            contactsResolver
                .lookupByPhoneNumber(raw)
                ?.displayName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: raw
    }

    private fun collectDisplayTitlePageAddresses(page: List<ProviderBackedDisplayTitleProjection>): List<String> =
        page.flatMap { row ->
            when (row.protocol) {
                MessageProtocol.SMS -> listOf(row.address.trim()).filter { it.isNotEmpty() }
                MessageProtocol.MMS ->
                    row.address
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private fun preWarmContactCache(
        candidateAddresses: Collection<String>,
        perPassCache: MutableMap<String, String?>,
    ) {
        if (candidateAddresses.isEmpty()) return
        val uncached = LinkedHashSet<String>()
        for (address in candidateAddresses) {
            val trimmed = address.trim()
            if (trimmed.isNotEmpty() && !perPassCache.containsKey(trimmed)) {
                uncached += trimmed
            }
        }
        if (uncached.isEmpty()) return
        val resolvedByAddress =
            try {
                contactsResolver.lookupBatchByPhoneNumbers(uncached)
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                emptyMap()
            }
        for (trimmed in uncached) {
            perPassCache[trimmed] =
                resolvedByAddress[trimmed]
                    ?.displayName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
        }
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

    suspend fun reconcileWithProvider(
        triggeredUri: String? = null,
        includeHiddenCounts: Boolean = true,
    ): SyncReconciliationReport {
        val dispatcher = ioDispatcher
        return if (dispatcher != null) {
            withContext(dispatcher) { reconcileDispatched(triggeredUri, includeHiddenCounts) }
        } else {
            reconcileDispatched(triggeredUri, includeHiddenCounts)
        }
    }

    private suspend fun reconcileDispatched(
        triggeredUri: String?,
        includeHiddenCounts: Boolean,
    ): SyncReconciliationReport {
        val singleRowTarget = parseSingleRowUri(triggeredUri)
        if (singleRowTarget != null && triggeredUri != null) {
            return reconcileSingleRow(triggeredUri, singleRowTarget, includeHiddenCounts)
        }
        val (report, pendingAutoVaultIds) =
            collectionSyncMutex.withLock {
                reconcileCollectionLocked(triggeredUri, includeHiddenCounts)
            }
        if (pendingAutoVaultIds.isNotEmpty()) {
            stateMachine.lockToVault(pendingAutoVaultIds)
        }
        return report
    }

    private data class SingleRowOutcome(
        val imported: Int = 0,
        val autoVaulted: Int = 0,
        val pruned: Int = 0,
        val pendingAutoVaultId: Long? = null,
    )

    private data class HiddenStateCounts(
        val vaultOwned: Int,
        val trashOwned: Int,
    )

    private data class CollectionDiffState(
        val pendingUpdates: MutableList<MessageMetaEntity> = mutableListOf(),
        val prunedMetaIds: MutableList<Long> = mutableListOf(),
        val prunedCanonicalMessageIds: MutableList<String> = mutableListOf(),
        var prunedCount: Int = 0,
        var suppressedMatches: Int = 0,
    )

    private data class PulledProtocolDelta(
        val newProviderIds: List<Long>,
        val untrackedNewRowCount: Int,
        val totalProviderRowCount: Int?,
        val suppressedCount: Int,
        val nextWatermark: Long,
        val unreadProviderIds: Set<Long>? = null,
    )

    private suspend fun countHiddenMessagesBounded(includeHiddenCounts: Boolean = true): HiddenStateCounts {
        if (!includeHiddenCounts) {
            return HiddenStateCounts(vaultOwned = 0, trashOwned = 0)
        }
        val counts = dao.getHiddenMessageSummaryCounts()
        return HiddenStateCounts(
            vaultOwned = counts.vaultCount,
            trashOwned = counts.trashCount,
        )
    }

    private suspend fun reconcileSingleRow(
        triggeredUri: String,
        target: ParsedSingleRowUri,
        includeHiddenCounts: Boolean = true,
    ): SyncReconciliationReport {
        val hiddenCounts = countHiddenMessagesBounded(includeHiddenCounts)
        val hasTombstone =
            dao.findTombstoneByUri(triggeredUri) != null ||
                dao.findTombstoneByProviderId(target.protocol, target.providerId) != null
        if (hasTombstone) {
            return noOpSingleRowReport(hiddenCounts, suppressedTombstones = 1)
        }

        val vaultedThreads = dao.getAllVaultedThreads()
        val vaultedThreadsById = vaultedThreads.associateBy { it.threadId }
        val vaultedAddresses = loadAllVaultedAddresses(vaultedThreads)
        val now = clockMillis()

        val outcome =
            when (target.protocol) {
                MessageProtocol.SMS ->
                    reconcileSingleSms(
                        providerId = target.providerId,
                        now = now,
                        vaultedThreadsById = vaultedThreadsById,
                        vaultedAddresses = vaultedAddresses,
                    )

                MessageProtocol.MMS ->
                    reconcileSingleMms(
                        providerId = target.providerId,
                        now = now,
                        vaultedThreadsById = vaultedThreadsById,
                        vaultedAddresses = vaultedAddresses,
                    )
            }

        outcome.pendingAutoVaultId?.let { metaId ->
            stateMachine.lockToVault(listOf(metaId))
        }

        return SyncReconciliationReport(
            importedProviderMessages = outcome.imported,
            autoVaultedIncomingMessages = outcome.autoVaulted,
            prunedExternallyDeletedProviderMessages = outcome.pruned,
            preservedVaultMessages = hiddenCounts.vaultOwned + outcome.autoVaulted,
            preservedTrashMessages = hiddenCounts.trashOwned,
            suppressedTombstoneMatches = 0,
        )
    }

    private fun noOpSingleRowReport(
        hiddenCounts: HiddenStateCounts,
        suppressedTombstones: Int,
    ): SyncReconciliationReport =
        SyncReconciliationReport(
            importedProviderMessages = 0,
            autoVaultedIncomingMessages = 0,
            prunedExternallyDeletedProviderMessages = 0,
            preservedVaultMessages = hiddenCounts.vaultOwned,
            preservedTrashMessages = hiddenCounts.trashOwned,
            suppressedTombstoneMatches = suppressedTombstones,
        )

    private suspend fun reconcileSingleSms(
        providerId: Long,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): SingleRowOutcome {
        val sms = providerGateway.readSmsEnvelope(providerId)
        val displayTitle = sms?.let { resolveSmsDisplayTitle(it.address) }
        return withPerRowLock(MessageProtocol.SMS, providerId) {
            val existingMeta = dao.findByProviderMessage(MessageProtocol.SMS, providerId)
            if (existingMeta != null && existingMeta.storageState != MessageStorageState.PROVIDER_BACKED) {
                return@withPerRowLock SingleRowOutcome()
            }
            if (sms == null) {
                return@withPerRowLock pruneExistingMetaIfPresent(existingMeta)
            }
            if (existingMeta == null) {
                val resolvedTitle = displayTitle ?: sms.address.trim().ifEmpty { "Unknown sender" }
                val (insertedId, shouldAutoVault) =
                    insertSingleSmsEnvelope(sms, resolvedTitle, now, vaultedThreadsById, vaultedAddresses)
                if (!shouldAutoVault) {
                    trackedIndex.register(MessageProtocol.SMS, sms.originalProviderId, insertedId)
                }
                return@withPerRowLock SingleRowOutcome(
                    imported = 1,
                    autoVaulted = if (shouldAutoVault) 1 else 0,
                    pendingAutoVaultId = if (shouldAutoVault) insertedId else null,
                )
            }
            val updatedMeta =
                existingMeta.copy(
                    threadId = sms.originalThreadId,
                    address = sms.address,
                    normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(sms.address),
                    timestampMillis = sms.dateMillis,
                    isRead = sms.read,
                    displayTitle = displayTitle ?: existingMeta.displayTitle,
                    previewSummary = sms.body.take(120),
                    isOutbound = ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(sms.smsType),
                    updatedAtMillis = now,
                )
            if (updatedMeta != existingMeta) {
                runInTransaction {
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
            }
            return@withPerRowLock completeExistingSingleRowReconcile(
                protocol = MessageProtocol.SMS,
                providerId = providerId,
                messageMetaId = existingMeta.messageMetaId,
                shouldAutoVault = isSmsVaulted(sms, vaultedThreadsById, vaultedAddresses),
            )
        }
    }

    private suspend fun reconcileSingleMms(
        providerId: Long,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): SingleRowOutcome {
        val mms = providerGateway.readMmsRecord(providerId)
        val parsed = mms?.let { buildMmsMetaFields(it) }
        return withPerRowLock(MessageProtocol.MMS, providerId) {
            val existingMeta = dao.findByProviderMessage(MessageProtocol.MMS, providerId)
            if (existingMeta != null && existingMeta.storageState != MessageStorageState.PROVIDER_BACKED) {
                return@withPerRowLock SingleRowOutcome()
            }
            if (mms == null || parsed == null) {
                return@withPerRowLock pruneExistingMetaIfPresent(existingMeta)
            }
            if (existingMeta == null) {
                val (insertedId, shouldAutoVault) =
                    insertSingleMmsRecord(mms, parsed, now, vaultedThreadsById, vaultedAddresses)
                if (!shouldAutoVault) {
                    trackedIndex.register(MessageProtocol.MMS, mms.pdu.originalPduId, insertedId)
                }
                return@withPerRowLock SingleRowOutcome(
                    imported = 1,
                    autoVaulted = if (shouldAutoVault) 1 else 0,
                    pendingAutoVaultId = if (shouldAutoVault) insertedId else null,
                )
            }
            val shouldAutoVault =
                updateExistingSingleMmsMeta(
                    existingMeta = existingMeta,
                    mms = mms,
                    parsed = parsed,
                    now = now,
                    vaultedThreadsById = vaultedThreadsById,
                    vaultedAddresses = vaultedAddresses,
                )
            return@withPerRowLock completeExistingSingleRowReconcile(
                protocol = MessageProtocol.MMS,
                providerId = providerId,
                messageMetaId = existingMeta.messageMetaId,
                shouldAutoVault = shouldAutoVault,
            )
        }
    }

    @Suppress("LongParameterList")
    private suspend fun updateExistingSingleMmsMeta(
        existingMeta: MessageMetaEntity,
        mms: ProviderMmsRecord,
        parsed: ParsedMmsMetaFields,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Boolean {
        val updatedMeta =
            existingMeta.copy(
                threadId = mms.pdu.originalThreadId,
                address = parsed.allParticipantDisplay,
                normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(parsed.allParticipantDisplay),
                timestampMillis = parsed.timestampMillis,
                isRead = mms.pdu.read,
                displayTitle = parsed.displayTitle,
                previewSummary = parsed.previewSummary,
                attachmentCount = parsed.binaryParts,
                mmsPhotoCount = parsed.imageParts,
                isOutbound = ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(mms.pdu.msgBox),
                updatedAtMillis = now,
            )
        val matchesVault = matchesVaultedMms(mms, parsed, vaultedThreadsById, vaultedAddresses)
        val shouldAutoVault = isMmsVaulted(mms, parsed, vaultedThreadsById, vaultedAddresses, now)
        if (matchesVault) {
            runInTransaction {
                if (updatedMeta != existingMeta) dao.updateMessageMeta(updatedMeta)
                dao.deleteFtsEntry(existingMeta.messageMetaId)
            }
            if (shouldAutoVault) {
                deferredVaultMmsMetaByProviderId.remove(mms.pdu.originalPduId)
            } else {
                deferredVaultMmsMetaByProviderId[mms.pdu.originalPduId] = existingMeta.messageMetaId
            }
        } else if (updatedMeta != existingMeta) {
            runInTransaction {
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
        }
        return shouldAutoVault
    }

    private fun completeExistingSingleRowReconcile(
        protocol: MessageProtocol,
        providerId: Long,
        messageMetaId: Long,
        shouldAutoVault: Boolean,
    ): SingleRowOutcome {
        if (!shouldAutoVault) {
            registerTrackedProviderMessage(
                protocol = protocol,
                providerMessageId = providerId,
                messageMetaId = messageMetaId,
            )
        }
        return SingleRowOutcome(
            autoVaulted = if (shouldAutoVault) 1 else 0,
            pendingAutoVaultId = if (shouldAutoVault) messageMetaId else null,
        )
    }

    private suspend fun pruneExistingMetaIfPresent(existingMeta: MessageMetaEntity?): SingleRowOutcome {
        if (existingMeta == null) return SingleRowOutcome()
        val canonicalMessageId =
            existingMeta.providerMessageId?.let { pid ->
                MessageDeletionCleanupCoordinator.formatCanonicalMessageId(existingMeta.protocol, pid)
            }
        runInTransaction {
            dao.deleteMessageMetaById(existingMeta.messageMetaId)
            dao.deleteFtsEntry(existingMeta.messageMetaId)
        }
        existingMeta.providerMessageId?.let { pid ->
            trackedIndex.removeByProviderId(existingMeta.protocol, pid)
        }
        if (canonicalMessageId != null) {
            runExternalDeletionCleanupSafely(listOf(canonicalMessageId))
        }
        return SingleRowOutcome(pruned = 1)
    }

    private suspend fun ensureBaselineHydrated() {
        if (hasHydratedBaseline) return
        var afterId = 0L
        while (true) {
            val page =
                dao.getProviderBackedSyncKeysPage(
                    afterMessageMetaId = afterId,
                    limit = PROJECTION_PAGE_SIZE,
                )
            if (page.isEmpty()) break
            trackedIndex.registerAll(
                page.map { row ->
                    TrackedProviderMessageMapping(
                        protocol = row.protocol,
                        providerMessageId = row.providerMessageId,
                        messageMetaId = row.messageMetaId,
                    )
                },
            )
            val lastId = page.last().messageMetaId
            if (page.size < PROJECTION_PAGE_SIZE || lastId <= afterId) break
            afterId = lastId
        }
        lastSyncedSmsProviderId = collectionWatermarkStore.getLastSmsId()
        lastSyncedMmsProviderId = collectionWatermarkStore.getLastMmsId()
        hasHydratedBaseline = true
    }

    @Suppress("LongMethod")
    private suspend fun reconcileCollectionLocked(
        triggeredUri: String?,
        includeHiddenCounts: Boolean = true,
    ): Pair<SyncReconciliationReport, List<Long>> {
        ensureBaselineHydrated()
        val diffState = CollectionDiffState()
        if (triggeredUri != null && dao.findTombstoneByUri(triggeredUri) != null) {
            diffState.suppressedMatches += 1
        }

        val hiddenCounts = countHiddenMessagesBounded(includeHiddenCounts)

        val vaultedThreads = dao.getAllVaultedThreads()
        val vaultedThreadsById = vaultedThreads.associateBy { it.threadId }
        val vaultedAddresses = loadAllVaultedAddresses(vaultedThreads)
        val now = clockMillis()
        val slotBySubId = simMetadataHelper.activeSimSlotMap()

        val smsDelta = pullProtocolDelta(protocol = MessageProtocol.SMS)
        val mmsDelta = pullProtocolDelta(protocol = MessageProtocol.MMS)
        diffState.suppressedMatches += smsDelta.suppressedCount + mmsDelta.suppressedCount

        val ranDeletionCheckWindow =
            lastDeletionVerificationAtMillis == Long.MIN_VALUE ||
                now - lastDeletionVerificationAtMillis >= DELETION_VERIFY_MIN_INTERVAL_MS
        verifyTrackedProtocolForDeletions(
            protocol = MessageProtocol.SMS,
            delta = smsDelta,
            now = now,
            slotBySubId = slotBySubId,
            diffState = diffState,
            allowRotatingSlice = ranDeletionCheckWindow,
        )
        verifyTrackedProtocolForDeletions(
            protocol = MessageProtocol.MMS,
            delta = mmsDelta,
            now = now,
            slotBySubId = slotBySubId,
            diffState = diffState,
            allowRotatingSlice = ranDeletionCheckWindow,
        )
        if (
            ranDeletionCheckWindow &&
            (smsDelta.totalProviderRowCount == null || mmsDelta.totalProviderRowCount == null)
        ) {
            lastDeletionVerificationAtMillis = now
        }
        flushPendingReconciliationWrites(diffState)
        reconcileUnreadReadStatesForProtocol(
            protocol = MessageProtocol.SMS,
            delta = smsDelta,
            now = now,
        )
        reconcileUnreadReadStatesForProtocol(
            protocol = MessageProtocol.MMS,
            delta = mmsDelta,
            now = now,
        )
        backfillMissingDirectionMetadata(MessageProtocol.SMS, now)
        backfillMissingDirectionMetadata(MessageProtocol.MMS, now)

        val pendingAutoVaultIds = ArrayList<Long>()
        val (importedCount, newlyAutoVaultedCount) =
            importNewProviderMessages(
                newSmsIds = smsDelta.newProviderIds,
                newMmsIds = mmsDelta.newProviderIds,
                now = now,
                vaultedThreadsById = vaultedThreadsById,
                vaultedAddresses = vaultedAddresses,
                slotBySubId = slotBySubId,
                pendingAutoVaultIds = pendingAutoVaultIds,
            )
        val deferredTerminalAutoVaulted =
            reconcileDeferredVaultMmsIfTerminal(
                now = now,
                vaultedThreadsById = vaultedThreadsById,
                vaultedAddresses = vaultedAddresses,
                pendingAutoVaultIds = pendingAutoVaultIds,
            )
        val autoVaultedCount = newlyAutoVaultedCount + deferredTerminalAutoVaulted
        setWatermark(MessageProtocol.SMS, smsDelta.nextWatermark)
        setWatermark(MessageProtocol.MMS, mmsDelta.nextWatermark)
        collectionWatermarkStore.markBaselineHydrationCompleted()

        val report =
            SyncReconciliationReport(
                importedProviderMessages = importedCount,
                autoVaultedIncomingMessages = autoVaultedCount,
                prunedExternallyDeletedProviderMessages = diffState.prunedCount,
                preservedVaultMessages = hiddenCounts.vaultOwned + autoVaultedCount,
                preservedTrashMessages = hiddenCounts.trashOwned,
                suppressedTombstoneMatches = diffState.suppressedMatches,
            )
        return report to pendingAutoVaultIds
    }

    private suspend fun pullProtocolDelta(protocol: MessageProtocol): PulledProtocolDelta {
        val newIds = ArrayList<Long>()
        var suppressedCount = 0
        var totalProviderRowCount: Int? = null
        var unreadProviderIds: Set<Long>? = null
        var watermark = getWatermark(protocol)

        while (true) {
            val delta = queryDeltaPage(protocol, watermark)
            if (delta.totalProviderRowCount != null) {
                totalProviderRowCount = delta.totalProviderRowCount
            }
            if (delta.unreadProviderIds != null) {
                unreadProviderIds = delta.unreadProviderIds
            }
            if (delta.newRows.isEmpty()) break

            val (maxSeenInPage, pageSuppressed) =
                collectDeltaPage(protocol, delta.newRows, watermark, newIds)
            suppressedCount += pageSuppressed
            if (maxSeenInPage <= watermark) break
            watermark = maxSeenInPage
            if (!delta.hasMore) break
        }

        return PulledProtocolDelta(
            newProviderIds = newIds,
            untrackedNewRowCount = newIds.size + suppressedCount,
            totalProviderRowCount = totalProviderRowCount,
            suppressedCount = suppressedCount,
            nextWatermark = watermark,
            unreadProviderIds = unreadProviderIds,
        )
    }

    private fun getWatermark(protocol: MessageProtocol): Long =
        when (protocol) {
            MessageProtocol.SMS -> lastSyncedSmsProviderId
            MessageProtocol.MMS -> lastSyncedMmsProviderId
        }

    private fun setWatermark(
        protocol: MessageProtocol,
        watermark: Long,
    ) {
        when (protocol) {
            MessageProtocol.SMS -> {
                if (watermark > lastSyncedSmsProviderId) {
                    lastSyncedSmsProviderId = watermark
                    collectionWatermarkStore.setLastSmsId(watermark)
                }
            }
            MessageProtocol.MMS -> {
                if (watermark > lastSyncedMmsProviderId) {
                    lastSyncedMmsProviderId = watermark
                    collectionWatermarkStore.setLastMmsId(watermark)
                }
            }
        }
    }

    private fun queryDeltaPage(
        protocol: MessageProtocol,
        watermark: Long,
    ): ProviderSyncDelta =
        when (protocol) {
            MessageProtocol.SMS -> providerGateway.querySmsSyncDelta(watermark, IMPORT_BATCH_SIZE)
            MessageProtocol.MMS -> providerGateway.queryMmsSyncDelta(watermark, IMPORT_BATCH_SIZE)
        }

    private suspend fun collectDeltaPage(
        protocol: MessageProtocol,
        rows: List<ProviderMessageMetadata>,
        currentWatermark: Long,
        newIds: MutableList<Long>,
    ): Pair<Long, Int> {
        var maxSeen = currentWatermark
        val untrackedCandidateIds = ArrayList<Long>()
        for (row in rows) {
            if (row.providerId > maxSeen) maxSeen = row.providerId
            if (!trackedIndex.containsProviderId(protocol, row.providerId)) {
                untrackedCandidateIds += row.providerId
            }
        }
        if (untrackedCandidateIds.isEmpty()) {
            return maxSeen to 0
        }
        val suppressedIds = findSuppressedProviderIds(protocol, untrackedCandidateIds)
        var suppressed = 0
        for (candidateId in untrackedCandidateIds) {
            if (candidateId in suppressedIds) {
                suppressed += 1
            } else {
                newIds += candidateId
            }
        }
        return maxSeen to suppressed
    }

    private suspend fun findSuppressedProviderIds(
        protocol: MessageProtocol,
        candidateIds: List<Long>,
    ): Set<Long> {
        if (candidateIds.isEmpty()) return emptySet()
        return dao
            .findTombstonesByProviderIds(protocol, candidateIds)
            .mapTo(HashSet()) { it.suppressedProviderId }
    }

    private data class DeletionVerifyPlan(
        val idsToVerify: List<Long>,
        val expectedMissingCount: Int?,
        val totalTrackedCount: Int,
        val startOffset: Int,
    )

    private suspend fun verifyTrackedProtocolForDeletions(
        protocol: MessageProtocol,
        delta: PulledProtocolDelta,
        now: Long,
        slotBySubId: Map<Int, Int>,
        diffState: CollectionDiffState,
        allowRotatingSlice: Boolean,
    ) {
        val plan = selectIdsToVerify(protocol, delta, allowRotatingSlice)
        if (plan.idsToVerify.isEmpty()) return

        var verifiedCount = 0
        var protocolMissingCount = 0
        for (chunk in plan.idsToVerify.chunked(DELETION_VERIFY_SLICE_SIZE)) {
            val presentById =
                when (protocol) {
                    MessageProtocol.SMS -> providerGateway.listSmsMetadataByIds(chunk)
                    MessageProtocol.MMS -> providerGateway.listMmsMetadataByIds(chunk)
                }.associateBy { it.providerId }
            val chunkMetaIds = chunk.mapNotNull { trackedIndex.getMessageMetaId(protocol, it) }
            val existingMetaById = dao.getMessageMetasByIds(chunkMetaIds).associateBy { it.messageMetaId }
            val missingProviderIds = findMissingProviderBackedIds(protocol, chunk, existingMetaById, presentById)
            val suppressedIds = findSuppressedProviderIds(protocol, missingProviderIds)

            for (pid in chunk) {
                val metaId = trackedIndex.getMessageMetaId(protocol, pid) ?: continue
                val wasMissingInProvider =
                    reconcileVerifiedTrackedRow(
                        protocol = protocol,
                        pid = pid,
                        metaId = metaId,
                        existingMeta = existingMetaById[metaId],
                        providerMeta = presentById[pid],
                        suppressedIds = suppressedIds,
                        now = now,
                        slotBySubId = slotBySubId,
                        diffState = diffState,
                    )
                if (wasMissingInProvider) {
                    protocolMissingCount += 1
                }
            }
            verifiedCount += chunk.size
            val expectedMissing = plan.expectedMissingCount
            if (expectedMissing != null && protocolMissingCount >= expectedMissing) {
                break
            }
        }
        advanceDeletionVerifyOffset(
            protocol = protocol,
            startOffset = plan.startOffset,
            verifiedCount = verifiedCount,
            totalTrackedCount = plan.totalTrackedCount,
        )
    }

    private fun findMissingProviderBackedIds(
        protocol: MessageProtocol,
        chunk: List<Long>,
        existingMetaById: Map<Long, MessageMetaEntity>,
        presentById: Map<Long, ProviderMessageMetadata>,
    ): List<Long> =
        chunk.filter { pid ->
            val metaId = trackedIndex.getMessageMetaId(protocol, pid) ?: return@filter false
            val existingMeta = existingMetaById[metaId]
            existingMeta != null &&
                existingMeta.storageState == MessageStorageState.PROVIDER_BACKED &&
                existingMeta.providerMessageId == pid &&
                pid !in presentById
        }

    private fun selectIdsToVerify(
        protocol: MessageProtocol,
        delta: PulledProtocolDelta,
        allowRotatingSlice: Boolean,
    ): DeletionVerifyPlan {
        val trackedCount = trackedIndex.size(protocol)
        if (trackedCount == 0) {
            return DeletionVerifyPlan(emptyList(), expectedMissingCount = null, totalTrackedCount = 0, startOffset = 0)
        }
        val totalCount = delta.totalProviderRowCount
        if (totalCount != null) {
            val expectedMissing = (trackedCount + delta.untrackedNewRowCount) - totalCount
            if (expectedMissing <= 0) {
                return DeletionVerifyPlan(emptyList(), expectedMissingCount = 0, totalTrackedCount = trackedCount, startOffset = 0)
            }
            val maxIdsPerPass = MAX_DELETION_VERIFY_CHUNKS_PER_PASS * DELETION_VERIFY_SLICE_SIZE
            return selectBoundedVerificationSlice(
                protocol = protocol,
                allTrackedIds = trackedIndex.snapshotProviderIds(protocol).sorted(),
                maxIds = maxIdsPerPass,
                expectedMissingCount = expectedMissing,
            )
        }
        if (!allowRotatingSlice) {
            return DeletionVerifyPlan(emptyList(), expectedMissingCount = null, totalTrackedCount = trackedCount, startOffset = 0)
        }
        return selectBoundedVerificationSlice(
            protocol = protocol,
            allTrackedIds = trackedIndex.snapshotProviderIds(protocol).sorted(),
            maxIds = DELETION_VERIFY_SLICE_SIZE,
            expectedMissingCount = null,
        )
    }

    @Suppress("LongParameterList")
    private fun reconcileVerifiedTrackedRow(
        protocol: MessageProtocol,
        pid: Long,
        metaId: Long,
        existingMeta: MessageMetaEntity?,
        providerMeta: ProviderMessageMetadata?,
        suppressedIds: Set<Long>,
        now: Long,
        slotBySubId: Map<Int, Int>,
        diffState: CollectionDiffState,
    ): Boolean {
        if (
            existingMeta == null ||
            existingMeta.storageState != MessageStorageState.PROVIDER_BACKED ||
            existingMeta.providerMessageId != pid
        ) {
            trackedIndex.removeByProviderId(protocol, pid)
            return providerMeta == null
        }
        if (providerMeta == null) {
            if (pid in suppressedIds) {
                diffState.suppressedMatches += 1
            } else {
                diffState.prunedMetaIds += metaId
                diffState.prunedCanonicalMessageIds +=
                    MessageDeletionCleanupCoordinator.formatCanonicalMessageId(existingMeta.protocol, pid)
                diffState.prunedCount += 1
                trackedIndex.removeByProviderId(protocol, pid)
            }
            return true
        }
        val (nextSubId, nextSimSlot) =
            simMetadataHelper.mergeSimMetadata(existingMeta, providerMeta.subId, slotBySubId)
        val updated =
            existingMeta.copy(
                isRead = providerMeta.isRead,
                timestampMillis = providerMeta.dateEpochMillis,
                subscriptionId = nextSubId,
                simSlot = nextSimSlot,
                isOutbound = providerMeta.isOutbound ?: existingMeta.isOutbound,
            )
        if (updated != existingMeta) {
            diffState.pendingUpdates += updated.copy(updatedAtMillis = now)
        }
        return false
    }

    private suspend fun backfillMissingDirectionMetadata(
        protocol: MessageProtocol,
        now: Long,
    ) {
        val missingRows =
            dao.getProviderBackedMissingDirection(
                protocol = protocol,
                limit = DELETION_VERIFY_SLICE_SIZE,
            )
        if (missingRows.isEmpty()) return
        val providerIds = missingRows.mapNotNull { it.providerMessageId }.distinct()
        if (providerIds.isEmpty()) return
        val metadataByProviderId =
            providerIds
                .chunked(IMPORT_BATCH_SIZE)
                .flatMap { chunk ->
                    when (protocol) {
                        MessageProtocol.SMS -> providerGateway.listSmsMetadataByIds(chunk)
                        MessageProtocol.MMS -> providerGateway.listMmsMetadataByIds(chunk)
                    }
                }.associateBy { it.providerId }
        val updates =
            missingRows.mapNotNull { row ->
                val providerId = row.providerMessageId ?: return@mapNotNull null
                val resolvedIsOutbound = metadataByProviderId[providerId]?.isOutbound ?: return@mapNotNull null
                row.copy(isOutbound = resolvedIsOutbound, updatedAtMillis = now)
            }
        if (updates.isNotEmpty()) {
            dao.updateMessageMetas(updates)
        }
    }

    private fun selectBoundedVerificationSlice(
        protocol: MessageProtocol,
        allTrackedIds: List<Long>,
        maxIds: Int,
        expectedMissingCount: Int?,
    ): DeletionVerifyPlan {
        if (allTrackedIds.isEmpty()) {
            return DeletionVerifyPlan(emptyList(), expectedMissingCount, totalTrackedCount = 0, startOffset = 0)
        }
        val currentOffset =
            when (protocol) {
                MessageProtocol.SMS -> smsDeletionVerifyOffset
                MessageProtocol.MMS -> mmsDeletionVerifyOffset
            } % allTrackedIds.size
        if (allTrackedIds.size <= maxIds) {
            val ordered =
                if (currentOffset == 0) {
                    allTrackedIds
                } else {
                    ArrayList<Long>(allTrackedIds.size).apply {
                        addAll(allTrackedIds.subList(currentOffset, allTrackedIds.size))
                        addAll(allTrackedIds.subList(0, currentOffset))
                    }
                }
            return DeletionVerifyPlan(
                idsToVerify = ordered,
                expectedMissingCount = expectedMissingCount,
                totalTrackedCount = allTrackedIds.size,
                startOffset = currentOffset,
            )
        }
        val end = (currentOffset + maxIds).coerceAtMost(allTrackedIds.size)
        val slice = allTrackedIds.subList(currentOffset, end)
        return DeletionVerifyPlan(
            idsToVerify = slice,
            expectedMissingCount = expectedMissingCount,
            totalTrackedCount = allTrackedIds.size,
            startOffset = currentOffset,
        )
    }

    private fun advanceDeletionVerifyOffset(
        protocol: MessageProtocol,
        startOffset: Int,
        verifiedCount: Int,
        totalTrackedCount: Int,
    ) {
        if (totalTrackedCount <= 0 || verifiedCount <= 0) return
        val nextOffset =
            if (startOffset + verifiedCount >= totalTrackedCount) {
                0
            } else {
                startOffset + verifiedCount
            }
        when (protocol) {
            MessageProtocol.SMS -> smsDeletionVerifyOffset = nextOffset
            MessageProtocol.MMS -> mmsDeletionVerifyOffset = nextOffset
        }
    }

    private suspend fun flushPendingReconciliationWrites(diffState: CollectionDiffState) {
        if (diffState.pendingUpdates.isNotEmpty()) {
            for (chunk in diffState.pendingUpdates.chunked(WRITE_BATCH_CHUNK_SIZE)) {
                runInTransaction {
                    dao.updateMessageMetas(chunk)
                }
            }
            diffState.pendingUpdates.clear()
        }
        if (diffState.prunedMetaIds.isNotEmpty()) {
            for (chunk in diffState.prunedMetaIds.chunked(BATCH_DELETE_CHUNK_SIZE)) {
                runInTransaction {
                    dao.deleteMessageMetasByIds(chunk)
                    dao.deleteFtsEntriesByIds(chunk)
                }
            }
            diffState.prunedMetaIds.clear()
        }
        if (diffState.prunedCanonicalMessageIds.isNotEmpty()) {
            val canonicalIds = diffState.prunedCanonicalMessageIds.toList()
            diffState.prunedCanonicalMessageIds.clear()
            runExternalDeletionCleanupSafely(canonicalIds)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runExternalDeletionCleanupSafely(canonicalIds: List<String>) {
        val coordinator = deletionCleanupCoordinator ?: return
        if (canonicalIds.isEmpty()) return
        try {
            coordinator.cleanupDeletedMessages(
                canonicalMessageIds = canonicalIds,
                includePassbook = false,
                includeOffers = false,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Each store inside the coordinator already ran independently; do not abort the rest
            // of the external sync pass after message_meta rows were pruned.
        }
    }

    private suspend fun reconcileUnreadReadStatesForProtocol(
        protocol: MessageProtocol,
        delta: PulledProtocolDelta,
        now: Long,
    ) {
        if (trackedIndex.size(protocol) == 0) return
        val providerUnreadIds = delta.unreadProviderIds ?: queryUnreadProviderIds(protocol) ?: return
        val localUnreadIds = dao.getProviderBackedUnreadProviderIds(protocol).toHashSet()
        val idsToMarkUnread = providerUnreadIds.filter { trackedIndex.containsProviderId(protocol, it) && it !in localUnreadIds }
        val idsToMarkRead = localUnreadIds.filter { trackedIndex.containsProviderId(protocol, it) && it !in providerUnreadIds }
        if (idsToMarkUnread.isNotEmpty()) {
            for (chunk in idsToMarkUnread.chunked(WRITE_BATCH_CHUNK_SIZE)) {
                runInTransaction {
                    dao.updateProviderBackedReadStateByProviderIds(
                        protocol = protocol,
                        providerMessageIds = chunk,
                        isRead = false,
                        updatedAtMillis = now,
                    )
                }
            }
        }
        if (idsToMarkRead.isNotEmpty()) {
            for (chunk in idsToMarkRead.chunked(WRITE_BATCH_CHUNK_SIZE)) {
                runInTransaction {
                    dao.updateProviderBackedReadStateByProviderIds(
                        protocol = protocol,
                        providerMessageIds = chunk,
                        isRead = true,
                        updatedAtMillis = now,
                    )
                }
            }
        }
    }

    private fun queryUnreadProviderIds(protocol: MessageProtocol): Set<Long>? =
        when (protocol) {
            MessageProtocol.SMS -> providerGateway.listUnreadSmsProviderIds()
            MessageProtocol.MMS -> providerGateway.listUnreadMmsProviderIds()
        }

    @Suppress("LongParameterList")
    private suspend fun importNewProviderMessages(
        newSmsIds: List<Long>,
        newMmsIds: List<Long>,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
        slotBySubId: Map<Int, Int>,
        pendingAutoVaultIds: MutableList<Long>,
    ): Pair<Int, Int> {
        val hasContactsPermission =
            isUserUnlocked() && runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
        val perPassContactCache = HashMap<String, String?>()

        val (smsImported, smsAutoVaulted) =
            importNewSmsBatches(
                newSmsIds = newSmsIds,
                now = now,
                vaultedThreadsById = vaultedThreadsById,
                vaultedAddresses = vaultedAddresses,
                slotBySubId = slotBySubId,
                hasContactsPermission = hasContactsPermission,
                perPassContactCache = perPassContactCache,
                pendingAutoVaultIds = pendingAutoVaultIds,
            )
        val (mmsImported, mmsAutoVaulted) =
            importNewMmsBatches(
                newMmsIds = newMmsIds,
                now = now,
                vaultedThreadsById = vaultedThreadsById,
                vaultedAddresses = vaultedAddresses,
                slotBySubId = slotBySubId,
                hasContactsPermission = hasContactsPermission,
                perPassContactCache = perPassContactCache,
                pendingAutoVaultIds = pendingAutoVaultIds,
            )
        return (smsImported + mmsImported) to (smsAutoVaulted + mmsAutoVaulted)
    }

    @Suppress("LongParameterList")
    private suspend fun importNewSmsBatches(
        newSmsIds: List<Long>,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
        slotBySubId: Map<Int, Int>,
        hasContactsPermission: Boolean,
        perPassContactCache: MutableMap<String, String?>,
        pendingAutoVaultIds: MutableList<Long>,
    ): Pair<Int, Int> {
        var importedCount = 0
        var autoVaultedCount = 0
        for (smsIdChunk in newSmsIds.chunked(IMPORT_BATCH_SIZE)) {
            val envelopes = providerGateway.readSmsEnvelopesByIds(smsIdChunk)
            for (writeChunk in envelopes.chunked(WRITE_BATCH_CHUNK_SIZE)) {
                val untrackedEnvelopes =
                    writeChunk.filterNot { trackedIndex.containsProviderId(MessageProtocol.SMS, it.originalProviderId) }
                if (untrackedEnvelopes.isEmpty()) continue
                if (hasContactsPermission) {
                    preWarmContactCache(untrackedEnvelopes.map { it.address }, perPassContactCache)
                }
                val (chunkImported, chunkAutoVaulted) =
                    importSmsWriteChunk(
                        untrackedEnvelopes = untrackedEnvelopes,
                        now = now,
                        vaultedThreadsById = vaultedThreadsById,
                        vaultedAddresses = vaultedAddresses,
                        slotBySubId = slotBySubId,
                        hasContactsPermission = hasContactsPermission,
                        perPassContactCache = perPassContactCache,
                        pendingAutoVaultIds = pendingAutoVaultIds,
                    )
                importedCount += chunkImported
                autoVaultedCount += chunkAutoVaulted
            }
        }
        return importedCount to autoVaultedCount
    }

    @Suppress("LongParameterList")
    private suspend fun importSmsWriteChunk(
        untrackedEnvelopes: List<com.mysmsapp.privatesms.core.model.SmsEnvelope>,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
        slotBySubId: Map<Int, Int>,
        hasContactsPermission: Boolean,
        perPassContactCache: MutableMap<String, String?>,
        pendingAutoVaultIds: MutableList<Long>,
    ): Pair<Int, Int> {
        var importedCount = 0
        var autoVaultedCount = 0
        runInTransaction {
            val untrackedProviderIds =
                untrackedEnvelopes
                    .map { it.originalProviderId }
                    .filterNot { trackedIndex.containsProviderId(MessageProtocol.SMS, it) }
            if (untrackedProviderIds.isEmpty()) {
                return@runInTransaction
            }
            val existingProviderIds =
                dao
                    .findExistingProviderMessageIds(
                        protocol = MessageProtocol.SMS,
                        providerMessageIds = untrackedProviderIds,
                    ).toHashSet()
            if (existingProviderIds.isNotEmpty()) {
                registerExistingProviderBackedRows(
                    protocol = MessageProtocol.SMS,
                    providerMessageIds = existingProviderIds.toList(),
                )
            }
            val toInsertEnvelopes = ArrayList<com.mysmsapp.privatesms.core.model.SmsEnvelope>(untrackedEnvelopes.size)
            val metasToInsert = ArrayList<MessageMetaEntity>(untrackedEnvelopes.size)
            for (sms in untrackedEnvelopes) {
                if (
                    trackedIndex.containsProviderId(MessageProtocol.SMS, sms.originalProviderId) ||
                    existingProviderIds.contains(sms.originalProviderId)
                ) {
                    continue
                }
                existingProviderIds += sms.originalProviderId
                toInsertEnvelopes += sms
                metasToInsert +=
                    buildSmsMetaEntity(
                        sms = sms,
                        now = now,
                        slotBySubId = slotBySubId,
                        hasContactsPermission = hasContactsPermission,
                        perPassContactCache = perPassContactCache,
                    )
            }
            if (metasToInsert.isEmpty()) {
                return@runInTransaction
            }
            val (chunkImported, chunkAutoVaulted) =
                persistSmsWriteBatch(
                    toInsertEnvelopes = toInsertEnvelopes,
                    metasToInsert = metasToInsert,
                    vaultedThreadsById = vaultedThreadsById,
                    vaultedAddresses = vaultedAddresses,
                    pendingAutoVaultIds = pendingAutoVaultIds,
                )
            importedCount += chunkImported
            autoVaultedCount += chunkAutoVaulted
        }
        return importedCount to autoVaultedCount
    }

    private suspend fun persistSmsWriteBatch(
        toInsertEnvelopes: List<com.mysmsapp.privatesms.core.model.SmsEnvelope>,
        metasToInsert: List<MessageMetaEntity>,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
        pendingAutoVaultIds: MutableList<Long>,
    ): Pair<Int, Int> {
        val insertedIds = dao.insertMessageMetas(metasToInsert)
        val ftsEntries =
            insertedIds.mapIndexed { index, insertedId ->
                val sms = toInsertEnvelopes[index]
                val meta = metasToInsert[index]
                MessageSearchFtsEntity(
                    rowId = insertedId,
                    senderAddress = sms.address,
                    displayTitle = meta.displayTitle,
                    searchableBody = sms.body,
                )
            }
        dao.upsertFtsEntries(ftsEntries)
        var importedCount = 0
        var autoVaultedCount = 0
        val trackedMappings = ArrayList<TrackedProviderMessageMapping>(toInsertEnvelopes.size)
        for (index in toInsertEnvelopes.indices) {
            val sms = toInsertEnvelopes[index]
            val insertedId = insertedIds[index]
            importedCount += 1
            if (isSmsVaulted(sms, vaultedThreadsById, vaultedAddresses)) {
                pendingAutoVaultIds += insertedId
                autoVaultedCount += 1
            } else {
                trackedMappings +=
                    TrackedProviderMessageMapping(
                        protocol = MessageProtocol.SMS,
                        providerMessageId = sms.originalProviderId,
                        messageMetaId = insertedId,
                    )
            }
        }
        trackedIndex.registerAll(trackedMappings)
        return importedCount to autoVaultedCount
    }

    @Suppress("LongParameterList")
    private suspend fun importNewMmsBatches(
        newMmsIds: List<Long>,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
        slotBySubId: Map<Int, Int>,
        hasContactsPermission: Boolean,
        perPassContactCache: MutableMap<String, String?>,
        pendingAutoVaultIds: MutableList<Long>,
    ): Pair<Int, Int> {
        var importedCount = 0
        var autoVaultedCount = 0
        for (mmsIdChunk in newMmsIds.chunked(IMPORT_BATCH_SIZE)) {
            val records = providerGateway.readMmsRecordsByIds(mmsIdChunk)
            for (writeChunk in records.chunked(WRITE_BATCH_CHUNK_SIZE)) {
                val untrackedRecords =
                    writeChunk.filterNot { trackedIndex.containsProviderId(MessageProtocol.MMS, it.pdu.originalPduId) }
                if (untrackedRecords.isEmpty()) continue
                if (hasContactsPermission) {
                    preWarmContactCache(
                        untrackedRecords.flatMap(::collectMmsCandidateAddresses),
                        perPassContactCache,
                    )
                }
                val (chunkImported, chunkAutoVaulted) =
                    importMmsWriteChunk(
                        untrackedRecords = untrackedRecords,
                        now = now,
                        vaultedThreadsById = vaultedThreadsById,
                        vaultedAddresses = vaultedAddresses,
                        slotBySubId = slotBySubId,
                        hasContactsPermission = hasContactsPermission,
                        perPassContactCache = perPassContactCache,
                        pendingAutoVaultIds = pendingAutoVaultIds,
                    )
                importedCount += chunkImported
                autoVaultedCount += chunkAutoVaulted
            }
        }
        return importedCount to autoVaultedCount
    }

    @Suppress("LongParameterList")
    private suspend fun importMmsWriteChunk(
        untrackedRecords: List<ProviderMmsRecord>,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
        slotBySubId: Map<Int, Int>,
        hasContactsPermission: Boolean,
        perPassContactCache: MutableMap<String, String?>,
        pendingAutoVaultIds: MutableList<Long>,
    ): Pair<Int, Int> {
        var importedCount = 0
        var autoVaultedCount = 0
        runInTransaction {
            val untrackedProviderIds =
                untrackedRecords
                    .map { it.pdu.originalPduId }
                    .filterNot { trackedIndex.containsProviderId(MessageProtocol.MMS, it) }
            if (untrackedProviderIds.isEmpty()) {
                return@runInTransaction
            }
            val existingProviderIds =
                dao
                    .findExistingProviderMessageIds(
                        protocol = MessageProtocol.MMS,
                        providerMessageIds = untrackedProviderIds,
                    ).toHashSet()
            if (existingProviderIds.isNotEmpty()) {
                registerExistingProviderBackedRows(
                    protocol = MessageProtocol.MMS,
                    providerMessageIds = existingProviderIds.toList(),
                )
            }
            val toInsertItems = ArrayList<Pair<ProviderMmsRecord, ParsedMmsMetaFields>>(untrackedRecords.size)
            val metasToInsert = ArrayList<MessageMetaEntity>(untrackedRecords.size)
            for (mms in untrackedRecords) {
                if (
                    trackedIndex.containsProviderId(MessageProtocol.MMS, mms.pdu.originalPduId) ||
                    existingProviderIds.contains(mms.pdu.originalPduId)
                ) {
                    continue
                }
                existingProviderIds += mms.pdu.originalPduId
                val parsed = buildMmsMetaFields(mms, hasContactsPermission, perPassContactCache)
                toInsertItems += mms to parsed
                metasToInsert +=
                    buildMmsMetaEntity(
                        mms = mms,
                        parsed = parsed,
                        now = now,
                        slotBySubId = slotBySubId,
                    )
            }
            if (metasToInsert.isEmpty()) return@runInTransaction
            val (chunkImported, chunkAutoVaulted) =
                persistMmsWriteBatch(
                    toInsertItems,
                    metasToInsert,
                    now,
                    vaultedThreadsById,
                    vaultedAddresses,
                    pendingAutoVaultIds,
                )
            importedCount += chunkImported
            autoVaultedCount += chunkAutoVaulted
        }
        return importedCount to autoVaultedCount
    }

    @Suppress("LongParameterList")
    private suspend fun persistMmsWriteBatch(
        toInsertItems: List<Pair<ProviderMmsRecord, ParsedMmsMetaFields>>,
        metasToInsert: List<MessageMetaEntity>,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
        pendingAutoVaultIds: MutableList<Long>,
    ): Pair<Int, Int> {
        val insertedIds = dao.insertMessageMetas(metasToInsert)
        val ftsEntries = ArrayList<MessageSearchFtsEntity>(insertedIds.size)
        var importedCount = 0
        var autoVaultedCount = 0
        val trackedMappings = ArrayList<TrackedProviderMessageMapping>(toInsertItems.size)
        for (index in toInsertItems.indices) {
            val (mms, parsed) = toInsertItems[index]
            val insertedId = insertedIds[index]
            importedCount += 1
            val matchesVault = matchesVaultedMms(mms, parsed, vaultedThreadsById, vaultedAddresses)
            if (!matchesVault) {
                ftsEntries +=
                    MessageSearchFtsEntity(
                        rowId = insertedId,
                        senderAddress = parsed.allParticipantDisplay,
                        displayTitle = parsed.displayTitle,
                        searchableBody = parsed.searchableBody,
                    )
            }
            if (isMmsVaulted(mms, parsed, vaultedThreadsById, vaultedAddresses, now)) {
                pendingAutoVaultIds += insertedId
                deferredVaultMmsMetaByProviderId.remove(mms.pdu.originalPduId)
                autoVaultedCount += 1
            } else {
                if (matchesVault) {
                    deferredVaultMmsMetaByProviderId[mms.pdu.originalPduId] = insertedId
                }
                trackedMappings +=
                    TrackedProviderMessageMapping(
                        protocol = MessageProtocol.MMS,
                        providerMessageId = mms.pdu.originalPduId,
                        messageMetaId = insertedId,
                    )
            }
        }
        if (ftsEntries.isNotEmpty()) {
            dao.upsertFtsEntries(ftsEntries)
        }
        trackedIndex.registerAll(trackedMappings)
        return importedCount to autoVaultedCount
    }

    private suspend fun reconcileDeferredVaultMmsIfTerminal(
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
        pendingAutoVaultIds: MutableList<Long>,
    ): Int {
        if (deferredVaultMmsMetaByProviderId.isEmpty()) return 0
        val deferredSnapshot = deferredVaultMmsMetaByProviderId.entries.toList()
        val providerIds = deferredSnapshot.map { it.key }
        val liveRecordsById =
            providerGateway
                .readMmsRecordsByIds(providerIds)
                .associateBy { it.pdu.originalPduId }
        var promotedCount = 0
        for ((providerId, messageMetaId) in deferredSnapshot) {
            val mms = liveRecordsById[providerId]
            if (mms == null) {
                deferredVaultMmsMetaByProviderId.remove(providerId)
                continue
            }
            val parsed = buildMmsMetaFields(mms, hasContactsPermission = false, perPassContactCache = null)
            if (isMmsVaulted(mms, parsed, vaultedThreadsById, vaultedAddresses, now)) {
                deferredVaultMmsMetaByProviderId.remove(providerId)
                trackedIndex.removeByProviderId(MessageProtocol.MMS, providerId)
                pendingAutoVaultIds += messageMetaId
                promotedCount += 1
            }
        }
        return promotedCount
    }

    private suspend fun registerExistingProviderBackedRows(
        protocol: MessageProtocol,
        providerMessageIds: List<Long>,
    ) {
        if (providerMessageIds.isEmpty()) return
        val existingRows =
            dao.findByProviderMessages(
                protocol = protocol,
                providerMessageIds = providerMessageIds,
            )
        val mappings = ArrayList<TrackedProviderMessageMapping>(existingRows.size)
        for (row in existingRows) {
            if (row.storageState != MessageStorageState.PROVIDER_BACKED) continue
            val providerId = row.providerMessageId ?: continue
            mappings +=
                TrackedProviderMessageMapping(
                    protocol = row.protocol,
                    providerMessageId = providerId,
                    messageMetaId = row.messageMetaId,
                )
        }
        trackedIndex.registerAll(mappings)
    }

    private fun collectMmsCandidateAddresses(mms: ProviderMmsRecord): List<String> {
        val rawParticipants =
            mms.addresses
                .map { it.address }
                .filter { it.isNotBlank() && !it.equals("insert-address-token", ignoreCase = true) }
                .distinct()
        if (rawParticipants.isNotEmpty()) {
            return rawParticipants
        }
        val primarySender =
            mms.addresses
                .firstOrNull { it.addrType == MmsAddressEntry.PDU_HEADER_FROM }
                ?.address
                ?: mms.addresses.firstOrNull()?.address
                ?: "Group MMS"
        return listOf(primarySender)
    }

    @Suppress("LongParameterList")
    private fun buildSmsMetaEntity(
        sms: com.mysmsapp.privatesms.core.model.SmsEnvelope,
        now: Long,
        slotBySubId: Map<Int, Int>,
        hasContactsPermission: Boolean,
        perPassContactCache: MutableMap<String, String?>?,
        displayTitleOverride: String? = null,
    ): MessageMetaEntity {
        val (subscriptionId, simSlot) = simMetadataHelper.resolveSimMetadata(sms.subId, slotBySubId)
        val resolvedDisplayTitle =
            displayTitleOverride ?: resolveSmsDisplayTitle(sms.address, hasContactsPermission, perPassContactCache)
        return MessageMetaEntity(
            threadId = sms.originalThreadId,
            address = sms.address,
            protocol = MessageProtocol.SMS,
            providerMessageId = sms.originalProviderId,
            storageState = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = sms.dateMillis,
            isRead = sms.read,
            displayTitle = resolvedDisplayTitle,
            previewSummary = sms.body.take(120),
            attachmentCount = 0,
            mmsPhotoCount = 0,
            createdAtMillis = now,
            updatedAtMillis = now,
            subscriptionId = subscriptionId,
            simSlot = simSlot,
            normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(sms.address),
            isOutbound = ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(sms.smsType),
        )
    }

    @Suppress("LongParameterList")
    private suspend fun insertSmsMetaAndFts(
        sms: com.mysmsapp.privatesms.core.model.SmsEnvelope,
        now: Long,
        slotBySubId: Map<Int, Int>,
        hasContactsPermission: Boolean,
        perPassContactCache: MutableMap<String, String?>?,
        displayTitleOverride: String? = null,
    ): Long {
        val meta =
            buildSmsMetaEntity(
                sms = sms,
                now = now,
                slotBySubId = slotBySubId,
                hasContactsPermission = hasContactsPermission,
                perPassContactCache = perPassContactCache,
                displayTitleOverride = displayTitleOverride,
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
        return insertedId
    }

    private fun buildMmsMetaEntity(
        mms: ProviderMmsRecord,
        parsed: ParsedMmsMetaFields,
        now: Long,
        slotBySubId: Map<Int, Int>,
    ): MessageMetaEntity {
        val (subscriptionId, simSlot) = simMetadataHelper.resolveSimMetadata(mms.pdu.subId, slotBySubId)
        return MessageMetaEntity(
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
            normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(parsed.allParticipantDisplay),
            isOutbound = ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(mms.pdu.msgBox),
        )
    }

    private suspend fun insertMmsMetaAndFts(
        mms: ProviderMmsRecord,
        parsed: ParsedMmsMetaFields,
        now: Long,
        slotBySubId: Map<Int, Int>,
        skipFts: Boolean = false,
    ): Long {
        val meta = buildMmsMetaEntity(mms, parsed, now, slotBySubId)
        val insertedId = dao.insertMessageMeta(meta)
        if (!skipFts) {
            dao.upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = insertedId,
                    senderAddress = parsed.allParticipantDisplay,
                    displayTitle = parsed.displayTitle,
                    searchableBody = parsed.searchableBody,
                ),
            )
        }
        return insertedId
    }

    private suspend fun insertSingleSmsEnvelope(
        sms: com.mysmsapp.privatesms.core.model.SmsEnvelope,
        displayTitle: String,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Pair<Long, Boolean> {
        val slotBySubId = simMetadataHelper.activeSimSlotMap()
        var insertedId = 0L
        runInTransaction {
            insertedId =
                insertSmsMetaAndFts(
                    sms = sms,
                    now = now,
                    slotBySubId = slotBySubId,
                    hasContactsPermission = false,
                    perPassContactCache = null,
                    displayTitleOverride = displayTitle,
                )
        }
        return insertedId to isSmsVaulted(sms, vaultedThreadsById, vaultedAddresses)
    }

    private suspend fun insertSingleMmsRecord(
        mms: ProviderMmsRecord,
        parsed: ParsedMmsMetaFields,
        now: Long,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
    ): Pair<Long, Boolean> {
        val slotBySubId = simMetadataHelper.activeSimSlotMap()
        val matchesVault = matchesVaultedMms(mms, parsed, vaultedThreadsById, vaultedAddresses)
        val shouldAutoVault = isMmsVaulted(mms, parsed, vaultedThreadsById, vaultedAddresses, now)
        var insertedId = 0L
        runInTransaction {
            insertedId =
                insertMmsMetaAndFts(
                    mms = mms,
                    parsed = parsed,
                    now = now,
                    slotBySubId = slotBySubId,
                    skipFts = matchesVault,
                )
        }
        if (matchesVault && !shouldAutoVault) {
            deferredVaultMmsMetaByProviderId[mms.pdu.originalPduId] = insertedId
        } else {
            deferredVaultMmsMetaByProviderId.remove(mms.pdu.originalPduId)
        }
        return insertedId to shouldAutoVault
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

    private fun buildMmsMetaFields(
        mms: ProviderMmsRecord,
        hasContactsPermission: Boolean =
            isUserUnlocked() &&
                runCatching { contactsResolver.hasReadContactsPermission() }.getOrDefault(false),
        perPassContactCache: MutableMap<String, String?>? = null,
    ): ParsedMmsMetaFields {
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
        val allParticipantDisplay = rawParticipants.joinToString(", ").ifBlank { primarySender }
        val resolvedParticipantDisplay =
            resolveMmsParticipantDisplay(
                rawParticipants = rawParticipants,
                primarySender = primarySender,
                fallbackDisplay = allParticipantDisplay,
                hasContactsPermission = hasContactsPermission,
                perPassContactCache = perPassContactCache,
            )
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

    private fun resolveMmsParticipantDisplay(
        rawParticipants: List<String>,
        primarySender: String,
        fallbackDisplay: String,
        hasContactsPermission: Boolean,
        perPassContactCache: MutableMap<String, String?>?,
    ): String {
        if (!hasContactsPermission) return fallbackDisplay
        val effectiveCache =
            perPassContactCache
                ?: if (rawParticipants.size > 1) {
                    HashMap<String, String?>(rawParticipants.size).also { localCache ->
                        preWarmContactCache(rawParticipants, localCache)
                    }
                } else {
                    null
                }
        return rawParticipants
            .map { participant ->
                if (effectiveCache != null) {
                    lookupContactNameCached(participant, effectiveCache) ?: participant
                } else {
                    runCatching {
                        contactsResolver
                            .lookupByPhoneNumber(participant)
                            ?.displayName
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    }.getOrNull() ?: participant
                }
            }.joinToString(", ")
            .ifBlank { resolveSmsDisplayTitle(primarySender, hasContactsPermission, effectiveCache) }
    }

    private suspend fun loadAllVaultedAddresses(
        vaultedThreads: List<com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
    ): Set<String> {
        val fromThreads = normalizeVaultedAddresses(vaultedThreads)
        val preRegistered =
            runCatching { preRegisteredVaultContactsStore?.getNormalizedAddresses().orEmpty() }
                .getOrDefault(emptySet())
        if (preRegistered.isEmpty()) return fromThreads
        return buildSet(fromThreads.size + preRegistered.size) {
            addAll(fromThreads)
            for (raw in preRegistered) {
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(raw)
                if (normalized.isNotEmpty()) {
                    add(normalized)
                }
            }
        }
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

    private fun matchesVaultedMms(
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

    private fun isMmsVaulted(
        mms: ProviderMmsRecord,
        parsed: ParsedMmsMetaFields,
        vaultedThreadsById: Map<Long, com.mysmsapp.privatesms.core.database.VaultedThreadEntity>,
        vaultedAddresses: Set<String>,
        nowMillis: Long,
    ): Boolean {
        if (MmsNotificationIndVaultPolicy.isActiveUndownloadedNotificationInd(
                pduMessageType = mms.pdu.pduMessageType,
                status = mms.pdu.status,
                expirySeconds = mms.pdu.expiry,
                nowMillis = nowMillis,
            )
        ) {
            return false
        }
        return matchesVaultedMms(mms, parsed, vaultedThreadsById, vaultedAddresses)
    }

    private data class ParsedSingleRowUri(
        val protocol: MessageProtocol,
        val providerId: Long,
    )

    private fun parseSingleRowUri(rawUri: String?): ParsedSingleRowUri? {
        if (rawUri.isNullOrBlank()) return null
        val uri = runCatching { rawUri.toUri() }.getOrNull() ?: return null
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
        internal const val PROJECTION_PAGE_SIZE = VaultTrashDao.DEFAULT_PROJECTION_PAGE_SIZE
        internal const val IMPORT_BATCH_SIZE = AndroidTelephonyProviderGateway.MAX_IN_CLAUSE_CHUNK_SIZE
        internal const val WRITE_BATCH_CHUNK_SIZE = 100
        internal const val BATCH_DELETE_CHUNK_SIZE = 500
        internal const val DELETION_VERIFY_SLICE_SIZE = 200
        internal const val MAX_DELETION_VERIFY_CHUNKS_PER_PASS = 10
        internal const val DELETION_VERIFY_MIN_INTERVAL_MS = 60_000L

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
 * Persists contiguous collection sync watermarks for [TelephonySyncReconciler] independently of
 * opportunistic single-row imports and [SharedPreferencesTelephonySyncWatermarkStore].
 */
class SharedPreferencesReconcilerWatermarkStore(
    context: Context,
) : TelephonySyncWatermarkStore {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    init {
        val weakSelf = java.lang.ref.WeakReference(this)
        com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier.registerListener {
            weakSelf.get()?.reset()
        }
    }

    override fun getLastSmsId(): Long = runCatching { prefs.getLong(KEY_LAST_SMS_ID, 0L).coerceAtLeast(0L) }.getOrDefault(0L)

    override fun getLastMmsId(): Long = runCatching { prefs.getLong(KEY_LAST_MMS_ID, 0L).coerceAtLeast(0L) }.getOrDefault(0L)

    override fun setLastSmsId(id: Long) {
        runCatching {
            if (id > getLastSmsId()) {
                prefs.edit { putLong(KEY_LAST_SMS_ID, id) }
            }
        }
    }

    override fun setLastMmsId(id: Long) {
        runCatching {
            if (id > getLastMmsId()) {
                prefs.edit { putLong(KEY_LAST_MMS_ID, id) }
            }
        }
    }

    override fun hasCompletedBaselineHydration(): Boolean =
        runCatching { prefs.getBoolean(KEY_BASELINE_HYDRATION_COMPLETED, false) }.getOrDefault(false)

    override fun markBaselineHydrationCompleted() {
        runCatching {
            prefs.edit { putBoolean(KEY_BASELINE_HYDRATION_COMPLETED, true) }
        }
    }

    override fun reset() {
        runCatching {
            prefs.edit(commit = true) { clear() }
        }
    }

    companion object {
        internal const val PREFS_NAME = "mysms_reconciler_collection_watermarks"
        private const val KEY_LAST_SMS_ID = "last_contiguous_sms_id"
        private const val KEY_LAST_MMS_ID = "last_contiguous_mms_id"
        private const val KEY_BASELINE_HYDRATION_COMPLETED = "baseline_hydration_completed"
    }
}
