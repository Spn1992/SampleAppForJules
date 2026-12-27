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
}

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
