package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.PassbookIouDao
import com.mysmsapp.privatesms.core.database.PassbookIouEntryEntity
import com.mysmsapp.privatesms.core.database.PassbookIouSettlementLinkEntity
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import javax.inject.Singleton

data class PassbookSplitBatchParticipant(
    val existingIouId: String? = null,
    val counterpartyName: String,
    val amountPaise: Long,
)

sealed interface PassbookSplitBatchSaveResult {
    data class Saved(
        val splitGroupId: String,
        val entries: List<PassbookIouEntry>,
    ) : PassbookSplitBatchSaveResult

    data object Cleared : PassbookSplitBatchSaveResult

    data class BlockedBySettlements(
        val entriesWithSettlements: List<PassbookIouEntry>,
    ) : PassbookSplitBatchSaveResult

    data object Invalid : PassbookSplitBatchSaveResult
}

/**
 * Local-only persistence for Passbook IOU entries and settlement links stored inside
 * SQLCipher (`passbook_iou_entries` and `passbook_iou_settlement_links`).
 */
interface PassbookIouStore {
    val entries: StateFlow<List<PassbookIouEntry>>
    val settlementLinks: StateFlow<List<PassbookIouSettlementLink>>

    @Suppress("LongParameterList")
    fun createEntry(
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String = "INR",
        sourceTransactionId: String? = null,
        dueDateEpochMillis: Long? = null,
        note: String? = null,
    ): PassbookIouEntry?

    @Suppress("LongParameterList")
    fun updateEntry(
        iouId: String,
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String? = null,
        dueDateEpochMillis: Long? = null,
        note: String? = null,
    ): Boolean

    fun deleteEntry(iouId: String): Boolean

    @Suppress("LongParameterList")
    fun recordSettlement(
        iouId: String,
        amountPaise: Long,
        repaymentTransactionId: String? = null,
        note: String? = null,
        settledAtEpochMillis: Long? = null,
        repaymentCurrencyCode: String? = null,
    ): PassbookIouSettlementLink?

    fun deleteSettlement(settlementId: String): Boolean

    @Suppress("LongParameterList")
    fun saveSplitBatch(
        sourceTransactionId: String,
        splitMode: PassbookSplitMode,
        currencyCode: String = "INR",
        participants: List<PassbookSplitBatchParticipant>,
        note: String? = null,
        dueDateEpochMillis: Long? = null,
        allowDeleteSettledIouIds: Set<String> = emptySet(),
    ): PassbookSplitBatchSaveResult = PassbookSplitBatchSaveResult.Invalid

    fun clearSplitBatch(
        sourceTransactionId: String,
        allowDeleteSettledIouIds: Set<String> = emptySet(),
    ): PassbookSplitBatchSaveResult = PassbookSplitBatchSaveResult.Invalid

    fun settleAllForCounterparty(
        normalizedCounterpartyKey: String,
        currencyCode: String = "INR",
        note: String? = null,
        settledAtEpochMillis: Long? = null,
    ): List<PassbookIouSettlementLink> = emptyList()
}

class InMemoryPassbookIouStore(
    initialEntries: List<PassbookIouEntry> = emptyList(),
    initialSettlementLinks: List<PassbookIouSettlementLink> = emptyList(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : PassbookIouStore {
    private val _entries = MutableStateFlow(initialEntries.sortedIouEntries())
    override val entries: StateFlow<List<PassbookIouEntry>> = _entries.asStateFlow()

    private val _settlementLinks = MutableStateFlow(initialSettlementLinks.sortedSettlementLinks())
    override val settlementLinks: StateFlow<List<PassbookIouSettlementLink>> = _settlementLinks.asStateFlow()

    override fun createEntry(
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String,
        sourceTransactionId: String?,
        dueDateEpochMillis: Long?,
        note: String?,
    ): PassbookIouEntry? {
        val transition =
            PassbookIouStateTransitions.createEntry(
                entries = _entries.value,
                settlementLinks = _settlementLinks.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                counterpartyName = counterpartyName,
                direction = direction,
                principalAmountPaise = principalAmountPaise,
                currencyCode = currencyCode,
                sourceTransactionId = sourceTransactionId,
                dueDateEpochMillis = dueDateEpochMillis,
                note = note,
            )
        if (transition.value != null) {
            _entries.value = transition.entries
        }
        return transition.value
    }

    override fun updateEntry(
        iouId: String,
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String?,
        dueDateEpochMillis: Long?,
        note: String?,
    ): Boolean {
        val transition =
            PassbookIouStateTransitions.updateEntry(
                entries = _entries.value,
                settlementLinks = _settlementLinks.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                iouId = iouId,
                counterpartyName = counterpartyName,
                direction = direction,
                principalAmountPaise = principalAmountPaise,
                currencyCode = currencyCode,
                dueDateEpochMillis = dueDateEpochMillis,
                note = note,
            )
        if (transition.value) {
            _entries.value = transition.entries
        }
        return transition.value
    }

    override fun deleteEntry(iouId: String): Boolean {
        val transition =
            PassbookIouStateTransitions.deleteEntry(
                entries = _entries.value,
                settlementLinks = _settlementLinks.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                iouId = iouId,
            )
        if (transition.value) {
            _entries.value = transition.entries
            _settlementLinks.value = transition.settlementLinks
        }
        return transition.value
    }

    override fun recordSettlement(
        iouId: String,
        amountPaise: Long,
        repaymentTransactionId: String?,
        note: String?,
        settledAtEpochMillis: Long?,
        repaymentCurrencyCode: String?,
    ): PassbookIouSettlementLink? {
        val transition =
            PassbookIouStateTransitions.recordSettlement(
                entries = _entries.value,
                settlementLinks = _settlementLinks.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                iouId = iouId,
                amountPaise = amountPaise,
                repaymentTransactionId = repaymentTransactionId,
                note = note,
                settledAtEpochMillis = settledAtEpochMillis,
                repaymentCurrencyCode = repaymentCurrencyCode,
            )
        if (transition.value != null) {
            _settlementLinks.value = transition.settlementLinks
            _entries.value = transition.entries
        }
        return transition.value
    }

    override fun deleteSettlement(settlementId: String): Boolean {
        val transition =
            PassbookIouStateTransitions.deleteSettlement(
                entries = _entries.value,
                settlementLinks = _settlementLinks.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                settlementId = settlementId,
            )
        if (transition.value) {
            _settlementLinks.value = transition.settlementLinks
            if (transition.affectedEntry != null) {
                _entries.value = transition.entries
            }
        }
        return transition.value
    }

    override fun saveSplitBatch(
        sourceTransactionId: String,
        splitMode: PassbookSplitMode,
        currencyCode: String,
        participants: List<PassbookSplitBatchParticipant>,
        note: String?,
        dueDateEpochMillis: Long?,
        allowDeleteSettledIouIds: Set<String>,
    ): PassbookSplitBatchSaveResult {
        val transition =
            PassbookIouStateTransitions.saveSplitBatch(
                entries = _entries.value,
                settlementLinks = _settlementLinks.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                sourceTransactionId = sourceTransactionId,
                splitMode = splitMode,
                currencyCode = currencyCode,
                participants = participants,
                note = note,
                dueDateEpochMillis = dueDateEpochMillis,
                allowDeleteSettledIouIds = allowDeleteSettledIouIds,
            )
        if (transition.result is PassbookSplitBatchSaveResult.Saved) {
            _entries.value = transition.entries
            _settlementLinks.value = transition.settlementLinks
        }
        return transition.result
    }

    override fun clearSplitBatch(
        sourceTransactionId: String,
        allowDeleteSettledIouIds: Set<String>,
    ): PassbookSplitBatchSaveResult {
        val transition =
            PassbookIouStateTransitions.clearSplitBatch(
                entries = _entries.value,
                settlementLinks = _settlementLinks.value,
                sourceTransactionId = sourceTransactionId,
                allowDeleteSettledIouIds = allowDeleteSettledIouIds,
            )
        if (transition.result is PassbookSplitBatchSaveResult.Cleared) {
            _entries.value = transition.entries
            _settlementLinks.value = transition.settlementLinks
        }
        return transition.result
    }

    override fun settleAllForCounterparty(
        normalizedCounterpartyKey: String,
        currencyCode: String,
        note: String?,
        settledAtEpochMillis: Long?,
    ): List<PassbookIouSettlementLink> {
        val transition =
            PassbookIouStateTransitions.settleAllForCounterparty(
                entries = _entries.value,
                settlementLinks = _settlementLinks.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                normalizedCounterpartyKey = normalizedCounterpartyKey,
                currencyCode = currencyCode,
                note = note,
                settledAtEpochMillis = settledAtEpochMillis,
            )
        if (transition.createdSettlementLinks.isNotEmpty()) {
            _settlementLinks.value = transition.settlementLinks
            _entries.value = transition.entries
        }
        return transition.createdSettlementLinks
    }

    fun clearAllInMemory() {
        _entries.value = emptyList()
        _settlementLinks.value = emptyList()
    }
}

class RoomPassbookIouStore(
    private val dao: PassbookIouDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : PassbookIouStore {
    private val _entries = MutableStateFlow<List<PassbookIouEntry>>(emptyList())
    override val entries: StateFlow<List<PassbookIouEntry>> = _entries.asStateFlow()

    private val _settlementLinks = MutableStateFlow<List<PassbookIouSettlementLink>>(emptyList())
    override val settlementLinks: StateFlow<List<PassbookIouSettlementLink>> = _settlementLinks.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                _entries.value = emptyList()
                _settlementLinks.value = emptyList()
            },
        )

    init {
        coordinator.observeStream(
            flow = dao.observeAllEntries(),
            fetchSnapshot = { dao.getAllEntriesSnapshot() },
            map = { entities -> entities.map { it.toDomain() }.sortedIouEntries() },
            applyLocked = { mapped -> _entries.value = mapped },
        )
        coordinator.observeStream(
            flow = dao.observeAllSettlementLinks(),
            fetchSnapshot = { dao.getAllSettlementLinksSnapshot() },
            map = { entities -> entities.map { it.toDomain() }.sortedSettlementLinks() },
            applyLocked = { mapped -> _settlementLinks.value = mapped },
        )
    }

    internal suspend fun awaitPendingWrites() {
        coordinator.awaitPendingWrites()
    }

    override fun createEntry(
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String,
        sourceTransactionId: String?,
        dueDateEpochMillis: Long?,
        note: String?,
    ): PassbookIouEntry? {
        if (PassbookIouStateTransitions.parseCreateCounterparty(counterpartyName, principalAmountPaise) == null) {
            return null
        }
        return coordinator.withLock {
            val transition =
                PassbookIouStateTransitions.createEntry(
                    entries = _entries.value,
                    settlementLinks = _settlementLinks.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    counterpartyName = counterpartyName,
                    direction = direction,
                    principalAmountPaise = principalAmountPaise,
                    currencyCode = currencyCode,
                    sourceTransactionId = sourceTransactionId,
                    dueDateEpochMillis = dueDateEpochMillis,
                    note = note,
                )
            val createdEntry = transition.affectedEntry ?: return@withLock null
            _entries.value = transition.entries
            val entity = createdEntry.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertEntry(entity)
            }
            transition.value
        }
    }

    override fun updateEntry(
        iouId: String,
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String?,
        dueDateEpochMillis: Long?,
        note: String?,
    ): Boolean {
        if (PassbookIouStateTransitions.parseUpdateInput(iouId, counterpartyName, principalAmountPaise) == null) {
            return false
        }
        return coordinator.withLock {
            val transition =
                PassbookIouStateTransitions.updateEntry(
                    entries = _entries.value,
                    settlementLinks = _settlementLinks.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    iouId = iouId,
                    counterpartyName = counterpartyName,
                    direction = direction,
                    principalAmountPaise = principalAmountPaise,
                    currencyCode = currencyCode,
                    dueDateEpochMillis = dueDateEpochMillis,
                    note = note,
                )
            val updatedEntry = transition.affectedEntry ?: return@withLock false
            _entries.value = transition.entries
            val entity = updatedEntry.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertEntry(entity)
            }
            transition.value
        }
    }

    override fun deleteEntry(iouId: String): Boolean {
        if (iouId.trim().isEmpty()) return false
        return coordinator.withLock {
            val transition =
                PassbookIouStateTransitions.deleteEntry(
                    entries = _entries.value,
                    settlementLinks = _settlementLinks.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    iouId = iouId,
                )
            val deletedEntry = transition.affectedEntry ?: return@withLock false
            _entries.value = transition.entries
            _settlementLinks.value = transition.settlementLinks
            val deletedId = deletedEntry.iouId
            coordinator.enqueuePersistLocked {
                dao.deleteEntryById(deletedId)
            }
            transition.value
        }
    }

    override fun recordSettlement(
        iouId: String,
        amountPaise: Long,
        repaymentTransactionId: String?,
        note: String?,
        settledAtEpochMillis: Long?,
        repaymentCurrencyCode: String?,
    ): PassbookIouSettlementLink? {
        if (iouId.trim().isEmpty() || amountPaise <= 0L) return null
        return coordinator.withLock {
            val transition =
                PassbookIouStateTransitions.recordSettlement(
                    entries = _entries.value,
                    settlementLinks = _settlementLinks.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    iouId = iouId,
                    amountPaise = amountPaise,
                    repaymentTransactionId = repaymentTransactionId,
                    note = note,
                    settledAtEpochMillis = settledAtEpochMillis,
                    repaymentCurrencyCode = repaymentCurrencyCode,
                )
            val updatedEntry = transition.affectedEntry ?: return@withLock null
            val settlement = transition.affectedSettlementLink ?: return@withLock null
            _settlementLinks.value = transition.settlementLinks
            _entries.value = transition.entries
            val entryEntity = updatedEntry.toEntity()
            val settlementEntity = settlement.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertEntry(entryEntity)
                dao.upsertSettlementLink(settlementEntity)
            }
            transition.value
        }
    }

    override fun deleteSettlement(settlementId: String): Boolean {
        if (settlementId.trim().isEmpty()) return false
        return coordinator.withLock {
            val transition =
                PassbookIouStateTransitions.deleteSettlement(
                    entries = _entries.value,
                    settlementLinks = _settlementLinks.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    settlementId = settlementId,
                )
            val deletedSettlement = transition.affectedSettlementLink ?: return@withLock false
            _settlementLinks.value = transition.settlementLinks
            if (transition.affectedEntry != null) {
                _entries.value = transition.entries
            }
            val deletedId = deletedSettlement.settlementId
            val parentEntity = transition.affectedEntry?.toEntity()
            coordinator.enqueuePersistLocked {
                dao.deleteSettlementLinkById(deletedId)
                if (parentEntity != null) {
                    dao.upsertEntry(parentEntity)
                }
            }
            transition.value
        }
    }

    override fun saveSplitBatch(
        sourceTransactionId: String,
        splitMode: PassbookSplitMode,
        currencyCode: String,
        participants: List<PassbookSplitBatchParticipant>,
        note: String?,
        dueDateEpochMillis: Long?,
        allowDeleteSettledIouIds: Set<String>,
    ): PassbookSplitBatchSaveResult {
        if (sourceTransactionId.trim().isEmpty() || participants.isEmpty()) {
            return PassbookSplitBatchSaveResult.Invalid
        }
        return coordinator.withLock {
            val transition =
                PassbookIouStateTransitions.saveSplitBatch(
                    entries = _entries.value,
                    settlementLinks = _settlementLinks.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    sourceTransactionId = sourceTransactionId,
                    splitMode = splitMode,
                    currencyCode = currencyCode,
                    participants = participants,
                    note = note,
                    dueDateEpochMillis = dueDateEpochMillis,
                    allowDeleteSettledIouIds = allowDeleteSettledIouIds,
                )
            if (transition.result is PassbookSplitBatchSaveResult.Saved) {
                _entries.value = transition.entries
                _settlementLinks.value = transition.settlementLinks
                val entitiesToUpsert = transition.entriesToUpsert.map { it.toEntity() }
                val idsToDelete = transition.entryIdsToDelete
                coordinator.enqueuePersistLocked {
                    dao.applySplitBatch(
                        entriesToUpsert = entitiesToUpsert,
                        entryIdsToDelete = idsToDelete,
                    )
                }
            }
            transition.result
        }
    }

    override fun clearSplitBatch(
        sourceTransactionId: String,
        allowDeleteSettledIouIds: Set<String>,
    ): PassbookSplitBatchSaveResult {
        if (sourceTransactionId.trim().isEmpty()) {
            return PassbookSplitBatchSaveResult.Invalid
        }
        return coordinator.withLock {
            val transition =
                PassbookIouStateTransitions.clearSplitBatch(
                    entries = _entries.value,
                    settlementLinks = _settlementLinks.value,
                    sourceTransactionId = sourceTransactionId,
                    allowDeleteSettledIouIds = allowDeleteSettledIouIds,
                )
            if (transition.result is PassbookSplitBatchSaveResult.Cleared) {
                _entries.value = transition.entries
                _settlementLinks.value = transition.settlementLinks
                val idsToDelete = transition.entryIdsToDelete
                if (idsToDelete.isNotEmpty()) {
                    coordinator.enqueuePersistLocked {
                        dao.applySplitBatch(
                            entriesToUpsert = emptyList(),
                            entryIdsToDelete = idsToDelete,
                        )
                    }
                }
            }
            transition.result
        }
    }

    override fun settleAllForCounterparty(
        normalizedCounterpartyKey: String,
        currencyCode: String,
        note: String?,
        settledAtEpochMillis: Long?,
    ): List<PassbookIouSettlementLink> {
        if (PassbookIouCalculator.normalizeCounterpartyKey(normalizedCounterpartyKey).isEmpty()) {
            return emptyList()
        }
        return coordinator.withLock {
            val transition =
                PassbookIouStateTransitions.settleAllForCounterparty(
                    entries = _entries.value,
                    settlementLinks = _settlementLinks.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    normalizedCounterpartyKey = normalizedCounterpartyKey,
                    currencyCode = currencyCode,
                    note = note,
                    settledAtEpochMillis = settledAtEpochMillis,
                )
            if (transition.createdSettlementLinks.isNotEmpty()) {
                _settlementLinks.value = transition.settlementLinks
                _entries.value = transition.entries
                val entryEntities = transition.entriesToUpsert.map { it.toEntity() }
                val settlementEntities = transition.createdSettlementLinks.map { it.toEntity() }
                coordinator.enqueuePersistLocked {
                    dao.applySettlementBatch(
                        entriesToUpsert = entryEntities,
                        settlementLinksToUpsert = settlementEntities,
                    )
                }
            }
            transition.createdSettlementLinks
        }
    }
}

private data class IouSettlementBatchTransitionResult(
    val entries: List<PassbookIouEntry>,
    val settlementLinks: List<PassbookIouSettlementLink>,
    val createdSettlementLinks: List<PassbookIouSettlementLink> = emptyList(),
    val entriesToUpsert: List<PassbookIouEntry> = emptyList(),
)

private data class IouBatchTransitionResult(
    val entries: List<PassbookIouEntry>,
    val settlementLinks: List<PassbookIouSettlementLink>,
    val result: PassbookSplitBatchSaveResult,
    val entriesToUpsert: List<PassbookIouEntry> = emptyList(),
    val entryIdsToDelete: List<String> = emptyList(),
)

private data class IouTransitionResult<T>(
    val entries: List<PassbookIouEntry>,
    val settlementLinks: List<PassbookIouSettlementLink>,
    val value: T,
    val affectedEntry: PassbookIouEntry? = null,
    val affectedSettlementLink: PassbookIouSettlementLink? = null,
)

private object PassbookIouStateTransitions {
    fun parseCreateCounterparty(
        counterpartyName: String,
        principalAmountPaise: Long,
    ): Pair<String, String>? {
        val sanitizedName = PassbookIouCalculator.sanitizeCounterpartyName(counterpartyName)
        val normalizedKey = PassbookIouCalculator.normalizeCounterpartyKey(sanitizedName)
        if (sanitizedName.isEmpty() || normalizedKey.isEmpty() || principalAmountPaise <= 0L) return null
        return sanitizedName to normalizedKey
    }

    fun parseUpdateInput(
        iouId: String,
        counterpartyName: String,
        principalAmountPaise: Long,
    ): Triple<String, String, String>? {
        val normalizedId = iouId.trim()
        val sanitizedName = PassbookIouCalculator.sanitizeCounterpartyName(counterpartyName)
        val normalizedKey = PassbookIouCalculator.normalizeCounterpartyKey(sanitizedName)
        if (normalizedId.isEmpty() || sanitizedName.isEmpty() || principalAmountPaise <= 0L) return null
        return Triple(normalizedId, sanitizedName, normalizedKey)
    }

    @Suppress("LongParameterList")
    fun createEntry(
        entries: List<PassbookIouEntry>,
        settlementLinks: List<PassbookIouSettlementLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String,
        sourceTransactionId: String?,
        dueDateEpochMillis: Long?,
        note: String?,
    ): IouTransitionResult<PassbookIouEntry?> {
        val (sanitizedName, normalizedKey) =
            parseCreateCounterparty(counterpartyName, principalAmountPaise)
                ?: return IouTransitionResult(entries, settlementLinks, null)
        val normalizedSourceTxId = sourceTransactionId?.trim()?.takeIf { it.isNotEmpty() }
        val now = clockMillis()
        val entry =
            PassbookIouEntry(
                iouId = "iou_${idGenerator()}",
                counterpartyName = sanitizedName,
                normalizedCounterpartyKey = normalizedKey,
                direction = direction,
                principalAmountPaise = principalAmountPaise,
                currencyCode = PassbookIouCalculator.normalizeCurrencyCode(currencyCode),
                sourceTransactionId = normalizedSourceTxId,
                dueDateEpochMillis = dueDateEpochMillis,
                note = PassbookIouCalculator.sanitizeNote(note),
                settlementStatus = PassbookIouStatus.OPEN,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        return IouTransitionResult(
            entries = (entries + entry).sortedIouEntries(),
            settlementLinks = settlementLinks,
            value = entry,
            affectedEntry = entry,
        )
    }

    @Suppress("LongParameterList", "UnusedParameter")
    fun updateEntry(
        entries: List<PassbookIouEntry>,
        settlementLinks: List<PassbookIouSettlementLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        iouId: String,
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String?,
        dueDateEpochMillis: Long?,
        note: String?,
    ): IouTransitionResult<Boolean> {
        val (normalizedId, sanitizedName, normalizedKey) =
            parseUpdateInput(iouId, counterpartyName, principalAmountPaise)
                ?: return IouTransitionResult(entries, settlementLinks, false)
        val existing =
            entries.firstOrNull { it.iouId == normalizedId }
                ?: return IouTransitionResult(entries, settlementLinks, false)
        val recomputedStatus = recomputeSettlementStatus(settlementLinks, normalizedId, principalAmountPaise)
        val resolvedCurrencyCode =
            currencyCode?.let(PassbookIouCalculator::normalizeCurrencyCode)
                ?: PassbookIouCalculator.normalizeCurrencyCode(existing.currencyCode)
        val updated =
            existing.copy(
                counterpartyName = sanitizedName,
                normalizedCounterpartyKey = normalizedKey,
                direction = direction,
                principalAmountPaise = principalAmountPaise,
                currencyCode = resolvedCurrencyCode,
                dueDateEpochMillis = dueDateEpochMillis,
                note = PassbookIouCalculator.sanitizeNote(note),
                settlementStatus = recomputedStatus,
                updatedAtEpochMillis = clockMillis(),
            )
        return IouTransitionResult(
            entries = (entries.filterNot { it.iouId == normalizedId } + updated).sortedIouEntries(),
            settlementLinks = settlementLinks,
            value = true,
            affectedEntry = updated,
        )
    }

    @Suppress("UnusedParameter")
    fun deleteEntry(
        entries: List<PassbookIouEntry>,
        settlementLinks: List<PassbookIouSettlementLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        iouId: String,
    ): IouTransitionResult<Boolean> {
        val normalizedId = iouId.trim()
        if (normalizedId.isEmpty()) return IouTransitionResult(entries, settlementLinks, false)
        val existing =
            entries.firstOrNull { it.iouId == normalizedId }
                ?: return IouTransitionResult(entries, settlementLinks, false)
        return IouTransitionResult(
            entries = entries.filterNot { it.iouId == normalizedId },
            settlementLinks = settlementLinks.filterNot { it.iouId == normalizedId },
            value = true,
            affectedEntry = existing,
        )
    }

    @Suppress("LongParameterList")
    fun recordSettlement(
        entries: List<PassbookIouEntry>,
        settlementLinks: List<PassbookIouSettlementLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        iouId: String,
        amountPaise: Long,
        repaymentTransactionId: String?,
        note: String?,
        settledAtEpochMillis: Long?,
        repaymentCurrencyCode: String? = null,
    ): IouTransitionResult<PassbookIouSettlementLink?> {
        val normalizedIouId = iouId.trim()
        if (normalizedIouId.isEmpty() || amountPaise <= 0L) {
            return IouTransitionResult(entries, settlementLinks, null)
        }
        val entry =
            entries.firstOrNull { it.iouId == normalizedIouId }
                ?: return IouTransitionResult(entries, settlementLinks, null)
        if (repaymentCurrencyCode != null &&
            PassbookIouCalculator.normalizeCurrencyCode(repaymentCurrencyCode) !=
            PassbookIouCalculator.normalizeCurrencyCode(entry.currencyCode)
        ) {
            return IouTransitionResult(entries, settlementLinks, null)
        }
        val now = clockMillis()
        val settlement =
            PassbookIouSettlementLink(
                settlementId = "iou_settle_${idGenerator()}",
                iouId = normalizedIouId,
                repaymentTransactionId = repaymentTransactionId?.trim()?.takeIf { it.isNotEmpty() },
                amountPaise = amountPaise,
                note = PassbookIouCalculator.sanitizeNote(note),
                settledAtEpochMillis = settledAtEpochMillis ?: now,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val updatedSettlements = (settlementLinks + settlement).sortedSettlementLinks()
        val newStatus = recomputeSettlementStatus(updatedSettlements, normalizedIouId, entry.principalAmountPaise)
        val updatedEntry =
            entry.copy(
                settlementStatus = newStatus,
                updatedAtEpochMillis = now,
            )
        return IouTransitionResult(
            entries = (entries.filterNot { it.iouId == normalizedIouId } + updatedEntry).sortedIouEntries(),
            settlementLinks = updatedSettlements,
            value = settlement,
            affectedEntry = updatedEntry,
            affectedSettlementLink = settlement,
        )
    }

    @Suppress("UnusedParameter")
    fun deleteSettlement(
        entries: List<PassbookIouEntry>,
        settlementLinks: List<PassbookIouSettlementLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        settlementId: String,
    ): IouTransitionResult<Boolean> {
        val normalizedId = settlementId.trim()
        if (normalizedId.isEmpty()) return IouTransitionResult(entries, settlementLinks, false)
        val target =
            settlementLinks.firstOrNull { it.settlementId == normalizedId }
                ?: return IouTransitionResult(entries, settlementLinks, false)
        val updatedSettlements = settlementLinks.filterNot { it.settlementId == normalizedId }
        val parent = entries.firstOrNull { it.iouId == target.iouId }
        val updatedParent =
            parent?.let {
                val newStatus = recomputeSettlementStatus(updatedSettlements, it.iouId, it.principalAmountPaise)
                it.copy(
                    settlementStatus = newStatus,
                    updatedAtEpochMillis = clockMillis(),
                )
            }
        val updatedEntries =
            if (updatedParent != null) {
                (entries.filterNot { it.iouId == updatedParent.iouId } + updatedParent).sortedIouEntries()
            } else {
                entries
            }
        return IouTransitionResult(
            entries = updatedEntries,
            settlementLinks = updatedSettlements,
            value = true,
            affectedEntry = updatedParent,
            affectedSettlementLink = target,
        )
    }

    @Suppress("LongParameterList", "LongMethod", "ReturnCount")
    fun saveSplitBatch(
        entries: List<PassbookIouEntry>,
        settlementLinks: List<PassbookIouSettlementLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        sourceTransactionId: String,
        splitMode: PassbookSplitMode,
        currencyCode: String,
        participants: List<PassbookSplitBatchParticipant>,
        note: String?,
        dueDateEpochMillis: Long?,
        allowDeleteSettledIouIds: Set<String>,
    ): IouBatchTransitionResult {
        val normalizedSourceTxId = sourceTransactionId.trim()
        if (normalizedSourceTxId.isEmpty() || participants.isEmpty()) {
            return IouBatchTransitionResult(entries, settlementLinks, PassbookSplitBatchSaveResult.Invalid)
        }
        val parsedParticipants =
            participants.map { participant ->
                val parsed =
                    parseCreateCounterparty(participant.counterpartyName, participant.amountPaise)
                        ?: return IouBatchTransitionResult(entries, settlementLinks, PassbookSplitBatchSaveResult.Invalid)
                Triple(participant, parsed.first, parsed.second)
            }
        val distinctKeys = parsedParticipants.map { it.third }.toSet()
        if (distinctKeys.size != parsedParticipants.size) {
            return IouBatchTransitionResult(entries, settlementLinks, PassbookSplitBatchSaveResult.Invalid)
        }

        if (referencesBorrowedIou(entries, parsedParticipants)) {
            return IouBatchTransitionResult(entries, settlementLinks, PassbookSplitBatchSaveResult.Invalid)
        }

        val existingLentForTx =
            entries.filter {
                it.sourceTransactionId == normalizedSourceTxId &&
                    it.direction == PassbookIouDirection.LENT
            }
        val existingById = existingLentForTx.associateBy { it.iouId }
        val splitGroupId =
            existingLentForTx.firstNotNullOfOrNull { it.splitGroupId?.trim()?.takeIf(String::isNotEmpty) }
                ?: "split_${idGenerator()}"
        val normalizedCurrency = PassbookIouCalculator.normalizeCurrencyCode(currencyCode)
        val sanitizedNote = PassbookIouCalculator.sanitizeNote(note)
        val now = clockMillis()

        val retainedIds = HashSet<String>(parsedParticipants.size)
        val upsertedEntries =
            parsedParticipants.map { (participant, sanitizedName, normalizedKey) ->
                val matchedExisting =
                    participant.existingIouId?.trim()?.let(existingById::get)
                if (matchedExisting != null) {
                    retainedIds += matchedExisting.iouId
                    val newStatus =
                        recomputeSettlementStatus(
                            settlementLinks = settlementLinks,
                            iouId = matchedExisting.iouId,
                            principalAmountPaise = participant.amountPaise,
                        )
                    matchedExisting.copy(
                        counterpartyName = sanitizedName,
                        normalizedCounterpartyKey = normalizedKey,
                        direction = PassbookIouDirection.LENT,
                        principalAmountPaise = participant.amountPaise,
                        currencyCode = normalizedCurrency,
                        dueDateEpochMillis = dueDateEpochMillis ?: matchedExisting.dueDateEpochMillis,
                        note = sanitizedNote,
                        settlementStatus = newStatus,
                        updatedAtEpochMillis = now,
                        splitGroupId = splitGroupId,
                        splitMode = splitMode,
                    )
                } else {
                    val newId = "iou_${idGenerator()}"
                    retainedIds += newId
                    PassbookIouEntry(
                        iouId = newId,
                        counterpartyName = sanitizedName,
                        normalizedCounterpartyKey = normalizedKey,
                        direction = PassbookIouDirection.LENT,
                        principalAmountPaise = participant.amountPaise,
                        currencyCode = normalizedCurrency,
                        sourceTransactionId = normalizedSourceTxId,
                        dueDateEpochMillis = dueDateEpochMillis,
                        note = sanitizedNote,
                        settlementStatus = PassbookIouStatus.OPEN,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        splitGroupId = splitGroupId,
                        splitMode = splitMode,
                    )
                }
            }

        val entriesToDelete = existingLentForTx.filterNot { it.iouId in retainedIds }
        val blockedBySettlements =
            entriesToDelete.filter { candidate ->
                candidate.iouId !in allowDeleteSettledIouIds &&
                    settlementLinks.any { it.iouId == candidate.iouId }
            }
        if (blockedBySettlements.isNotEmpty()) {
            return IouBatchTransitionResult(
                entries = entries,
                settlementLinks = settlementLinks,
                result = PassbookSplitBatchSaveResult.BlockedBySettlements(blockedBySettlements),
            )
        }

        val deleteIds = entriesToDelete.map { it.iouId }
        val deleteIdSet = deleteIds.toSet()
        val untouchedEntries =
            entries.filterNot {
                it.sourceTransactionId == normalizedSourceTxId &&
                    it.direction == PassbookIouDirection.LENT
            }
        val nextEntries = (untouchedEntries + upsertedEntries).sortedIouEntries()
        val nextLinks =
            if (deleteIdSet.isEmpty()) {
                settlementLinks
            } else {
                settlementLinks.filterNot { it.iouId in deleteIdSet }
            }
        return IouBatchTransitionResult(
            entries = nextEntries,
            settlementLinks = nextLinks,
            result = PassbookSplitBatchSaveResult.Saved(splitGroupId = splitGroupId, entries = upsertedEntries),
            entriesToUpsert = upsertedEntries,
            entryIdsToDelete = deleteIds,
        )
    }

    fun clearSplitBatch(
        entries: List<PassbookIouEntry>,
        settlementLinks: List<PassbookIouSettlementLink>,
        sourceTransactionId: String,
        allowDeleteSettledIouIds: Set<String>,
    ): IouBatchTransitionResult {
        val normalizedSourceTxId = sourceTransactionId.trim()
        if (normalizedSourceTxId.isEmpty()) {
            return IouBatchTransitionResult(entries, settlementLinks, PassbookSplitBatchSaveResult.Invalid)
        }
        val existingLentForTx =
            entries.filter {
                it.sourceTransactionId == normalizedSourceTxId &&
                    it.direction == PassbookIouDirection.LENT
            }
        if (existingLentForTx.isEmpty()) {
            return IouBatchTransitionResult(entries, settlementLinks, PassbookSplitBatchSaveResult.Cleared)
        }
        val blockedBySettlements =
            existingLentForTx.filter { candidate ->
                candidate.iouId !in allowDeleteSettledIouIds &&
                    settlementLinks.any { it.iouId == candidate.iouId }
            }
        if (blockedBySettlements.isNotEmpty()) {
            return IouBatchTransitionResult(
                entries = entries,
                settlementLinks = settlementLinks,
                result = PassbookSplitBatchSaveResult.BlockedBySettlements(blockedBySettlements),
            )
        }
        val deleteIds = existingLentForTx.map { it.iouId }
        val deleteIdSet = deleteIds.toSet()
        return IouBatchTransitionResult(
            entries = entries.filterNot { it.iouId in deleteIdSet },
            settlementLinks = settlementLinks.filterNot { it.iouId in deleteIdSet },
            result = PassbookSplitBatchSaveResult.Cleared,
            entryIdsToDelete = deleteIds,
        )
    }

    @Suppress("LongParameterList")
    fun settleAllForCounterparty(
        entries: List<PassbookIouEntry>,
        settlementLinks: List<PassbookIouSettlementLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        normalizedCounterpartyKey: String,
        currencyCode: String,
        note: String?,
        settledAtEpochMillis: Long?,
    ): IouSettlementBatchTransitionResult {
        val targetKey = PassbookIouCalculator.normalizeCounterpartyKey(normalizedCounterpartyKey)
        if (targetKey.isEmpty()) {
            return IouSettlementBatchTransitionResult(entries, settlementLinks)
        }
        val targetCurrency = PassbookIouCalculator.normalizeCurrencyCode(currencyCode)
        val settlementsByIouId = settlementLinks.groupBy { it.iouId }
        val openTargetSummaries =
            entries
                .asSequence()
                .filter { entry ->
                    entry.normalizedCounterpartyKey == targetKey &&
                        PassbookIouCalculator.normalizeCurrencyCode(entry.currencyCode) == targetCurrency
                }.map { entry ->
                    PassbookIouCalculator.evaluateEntry(entry, settlementsByIouId[entry.iouId].orEmpty())
                }.filter { summary ->
                    summary.effectiveStatus == PassbookIouStatus.OPEN && summary.remainingPaise > 0L
                }.toList()
        if (openTargetSummaries.isEmpty()) {
            return IouSettlementBatchTransitionResult(entries, settlementLinks)
        }
        val now = clockMillis()
        val effectiveSettledAt = settledAtEpochMillis ?: now
        val sanitizedNote = PassbookIouCalculator.sanitizeNote(note)
        val createdLinks =
            openTargetSummaries.map { summary ->
                PassbookIouSettlementLink(
                    settlementId = "iou_settle_${idGenerator()}",
                    iouId = summary.entry.iouId,
                    repaymentTransactionId = null,
                    amountPaise = summary.remainingPaise,
                    note = sanitizedNote,
                    settledAtEpochMillis = effectiveSettledAt,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            }
        val updatedEntries =
            openTargetSummaries.map { summary ->
                summary.entry.copy(
                    settlementStatus = PassbookIouStatus.SETTLED,
                    updatedAtEpochMillis = now,
                )
            }
        val updatedIds = updatedEntries.mapTo(HashSet()) { it.iouId }
        val nextEntries = (entries.filterNot { it.iouId in updatedIds } + updatedEntries).sortedIouEntries()
        val nextLinks = (settlementLinks + createdLinks).sortedSettlementLinks()
        return IouSettlementBatchTransitionResult(
            entries = nextEntries,
            settlementLinks = nextLinks,
            createdSettlementLinks = createdLinks,
            entriesToUpsert = updatedEntries,
        )
    }
}

private fun recomputeSettlementStatus(
    settlementLinks: List<PassbookIouSettlementLink>,
    iouId: String,
    principalAmountPaise: Long,
): PassbookIouStatus {
    val totalSettledPaise = settlementLinks.filter { it.iouId == iouId }.sumOf { it.amountPaise }
    return if (totalSettledPaise >= principalAmountPaise) {
        PassbookIouStatus.SETTLED
    } else {
        PassbookIouStatus.OPEN
    }
}

private fun referencesBorrowedIou(
    entries: List<PassbookIouEntry>,
    parsedParticipants: List<Triple<PassbookSplitBatchParticipant, String, String>>,
): Boolean {
    val allEntriesById = entries.associateBy { it.iouId }
    return parsedParticipants.any { (participant, _, _) ->
        val targetId = participant.existingIouId?.trim()?.takeIf { it.isNotEmpty() }
        targetId != null && allEntriesById[targetId]?.direction == PassbookIouDirection.BORROWED
    }
}

private fun List<PassbookIouEntry>.sortedIouEntries(): List<PassbookIouEntry> =
    sortedWith(
        compareBy<PassbookIouEntry> { it.settlementStatus == PassbookIouStatus.SETTLED }
            .thenByDescending { it.updatedAtEpochMillis }
            .thenBy { it.iouId },
    )

private fun List<PassbookIouSettlementLink>.sortedSettlementLinks(): List<PassbookIouSettlementLink> =
    sortedWith(
        compareByDescending<PassbookIouSettlementLink> { it.settledAtEpochMillis }
            .thenByDescending { it.updatedAtEpochMillis }
            .thenBy { it.settlementId },
    )

private fun PassbookIouEntryEntity.toDomain(): PassbookIouEntry {
    val sanitizedName = PassbookIouCalculator.sanitizeCounterpartyName(counterpartyName)
    val normalizedKey =
        normalizedCounterpartyKey
            .trim()
            .takeIf { it.isNotEmpty() }
            ?: PassbookIouCalculator.normalizeCounterpartyKey(sanitizedName)
    return PassbookIouEntry(
        iouId = iouId,
        counterpartyName = sanitizedName.ifEmpty { normalizedKey },
        normalizedCounterpartyKey = normalizedKey,
        direction = PassbookIouDirection.fromStoredValue(direction),
        principalAmountPaise = principalAmountPaise.coerceAtLeast(1L),
        currencyCode = PassbookIouCalculator.normalizeCurrencyCode(currencyCode),
        sourceTransactionId = sourceTransactionId?.trim()?.takeIf { it.isNotEmpty() },
        dueDateEpochMillis = dueDateEpochMillis,
        note = PassbookIouCalculator.sanitizeNote(note),
        settlementStatus = PassbookIouStatus.fromStoredValue(settlementStatus),
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        splitGroupId = splitGroupId?.trim()?.takeIf { it.isNotEmpty() },
        splitMode = PassbookSplitMode.fromStoredValue(splitMode),
    )
}

private fun PassbookIouEntry.toEntity(): PassbookIouEntryEntity =
    PassbookIouEntryEntity(
        iouId = iouId,
        counterpartyName = counterpartyName,
        normalizedCounterpartyKey = normalizedCounterpartyKey,
        direction = direction.name,
        principalAmountPaise = principalAmountPaise,
        currencyCode = currencyCode,
        sourceTransactionId = sourceTransactionId,
        dueDateEpochMillis = dueDateEpochMillis,
        note = note,
        settlementStatus = settlementStatus.name,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        splitGroupId = splitGroupId?.trim()?.takeIf { it.isNotEmpty() },
        splitMode = splitMode?.name,
    )

private fun PassbookIouSettlementLinkEntity.toDomain(): PassbookIouSettlementLink =
    PassbookIouSettlementLink(
        settlementId = settlementId,
        iouId = iouId,
        repaymentTransactionId = repaymentTransactionId?.trim()?.takeIf { it.isNotEmpty() },
        amountPaise = amountPaise.coerceAtLeast(1L),
        note = PassbookIouCalculator.sanitizeNote(note),
        settledAtEpochMillis = settledAtEpochMillis,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

private fun PassbookIouSettlementLink.toEntity(): PassbookIouSettlementLinkEntity =
    PassbookIouSettlementLinkEntity(
        settlementId = settlementId,
        iouId = iouId,
        repaymentTransactionId = repaymentTransactionId,
        amountPaise = amountPaise,
        note = note,
        settledAtEpochMillis = settledAtEpochMillis,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

internal object PassbookIouStoreRegistry :
    PassbookStoreRegistry<PassbookIouStore>(
        createFallback = { InMemoryPassbookIouStore() },
        onEraseFallback = { store -> (store as? InMemoryPassbookIouStore)?.clearAllInMemory() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookIouModule {
    @Provides
    @Singleton
    fun providePassbookIouStore(
        @ApplicationContext context: Context,
        dao: PassbookIouDao,
    ): PassbookIouStore =
        RoomPassbookIouStore(dao = dao).also { store ->
            PassbookIouStoreRegistry.register(context, store)
        }
}
