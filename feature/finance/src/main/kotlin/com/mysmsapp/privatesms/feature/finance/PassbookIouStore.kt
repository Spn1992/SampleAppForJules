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
import kotlinx.coroutines.flow.update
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
        currencyCode: String = "INR",
        dueDateEpochMillis: Long? = null,
        note: String? = null,
    ): Boolean

    fun deleteEntry(iouId: String): Boolean

    fun recordSettlement(
        iouId: String,
        amountPaise: Long,
        repaymentTransactionId: String? = null,
        note: String? = null,
        settledAtEpochMillis: Long? = null,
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
        val sanitizedName = PassbookIouCalculator.sanitizeCounterpartyName(counterpartyName)
        val normalizedKey = PassbookIouCalculator.normalizeCounterpartyKey(sanitizedName)
        if (sanitizedName.isEmpty() || normalizedKey.isEmpty() || principalAmountPaise <= 0L) return null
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
        _entries.update { current -> (current + entry).sortedIouEntries() }
        return entry
    }

    override fun updateEntry(
        iouId: String,
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String,
        dueDateEpochMillis: Long?,
        note: String?,
    ): Boolean {
        val normalizedId = iouId.trim()
        val sanitizedName = PassbookIouCalculator.sanitizeCounterpartyName(counterpartyName)
        val normalizedKey = PassbookIouCalculator.normalizeCounterpartyKey(sanitizedName)
        if (normalizedId.isEmpty() || sanitizedName.isEmpty() || principalAmountPaise <= 0L) return false
        val existing = _entries.value.firstOrNull { it.iouId == normalizedId } ?: return false
        val totalSettledPaise = _settlementLinks.value.filter { it.iouId == normalizedId }.sumOf { it.amountPaise }
        val recomputedStatus =
            if (totalSettledPaise >= principalAmountPaise) {
                PassbookIouStatus.SETTLED
            } else {
                PassbookIouStatus.OPEN
            }
        val updated =
            existing.copy(
                counterpartyName = sanitizedName,
                normalizedCounterpartyKey = normalizedKey,
                direction = direction,
                principalAmountPaise = principalAmountPaise,
                currencyCode = PassbookIouCalculator.normalizeCurrencyCode(currencyCode),
                dueDateEpochMillis = dueDateEpochMillis,
                note = PassbookIouCalculator.sanitizeNote(note),
                settlementStatus = recomputedStatus,
                updatedAtEpochMillis = clockMillis(),
            )
        _entries.update { current ->
            (current.filterNot { it.iouId == normalizedId } + updated).sortedIouEntries()
        }
        return true
    }

    override fun deleteEntry(iouId: String): Boolean {
        val normalizedId = iouId.trim()
        if (normalizedId.isEmpty()) return false
        if (_entries.value.none { it.iouId == normalizedId }) return false
        _entries.update { current -> current.filterNot { it.iouId == normalizedId } }
        _settlementLinks.update { current -> current.filterNot { it.iouId == normalizedId } }
        return true
    }

    override fun recordSettlement(
        iouId: String,
        amountPaise: Long,
        repaymentTransactionId: String?,
        note: String?,
        settledAtEpochMillis: Long?,
    ): PassbookIouSettlementLink? {
        val normalizedIouId = iouId.trim()
        if (normalizedIouId.isEmpty() || amountPaise <= 0L) return null
        val entry = _entries.value.firstOrNull { it.iouId == normalizedIouId } ?: return null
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
        val updatedSettlements = (_settlementLinks.value + settlement).sortedSettlementLinks()
        val totalSettledPaise = updatedSettlements.filter { it.iouId == normalizedIouId }.sumOf { it.amountPaise }
        val newStatus =
            if (totalSettledPaise >= entry.principalAmountPaise) {
                PassbookIouStatus.SETTLED
            } else {
                PassbookIouStatus.OPEN
            }
        val updatedEntry =
            entry.copy(
                settlementStatus = newStatus,
                updatedAtEpochMillis = now,
            )
        _settlementLinks.value = updatedSettlements
        _entries.update { current ->
            (current.filterNot { it.iouId == normalizedIouId } + updatedEntry).sortedIouEntries()
        }
        return settlement
    }

    override fun deleteSettlement(settlementId: String): Boolean {
        val normalizedId = settlementId.trim()
        if (normalizedId.isEmpty()) return false
        val target = _settlementLinks.value.firstOrNull { it.settlementId == normalizedId } ?: return false
        val updatedSettlements = _settlementLinks.value.filterNot { it.settlementId == normalizedId }
        _settlementLinks.value = updatedSettlements
        val parent = _entries.value.firstOrNull { it.iouId == target.iouId }
        if (parent != null) {
            val remainingSettled = updatedSettlements.filter { it.iouId == parent.iouId }.sumOf { it.amountPaise }
            val newStatus =
                if (remainingSettled >= parent.principalAmountPaise) {
                    PassbookIouStatus.SETTLED
                } else {
                    PassbookIouStatus.OPEN
                }
            val updatedParent =
                parent.copy(
                    settlementStatus = newStatus,
                    updatedAtEpochMillis = clockMillis(),
                )
            _entries.update { current ->
                (current.filterNot { it.iouId == parent.iouId } + updatedParent).sortedIouEntries()
            }
        }
        return true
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
        val sanitizedName = PassbookIouCalculator.sanitizeCounterpartyName(counterpartyName)
        val normalizedKey = PassbookIouCalculator.normalizeCounterpartyKey(sanitizedName)
        if (sanitizedName.isEmpty() || normalizedKey.isEmpty() || principalAmountPaise <= 0L) return null
        val normalizedSourceTxId = sourceTransactionId?.trim()?.takeIf { it.isNotEmpty() }
        return coordinator.withLock {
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
            _entries.value = (_entries.value + entry).sortedIouEntries()
            val entity = entry.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertEntry(entity)
            }
            entry
        }
    }

    override fun updateEntry(
        iouId: String,
        counterpartyName: String,
        direction: PassbookIouDirection,
        principalAmountPaise: Long,
        currencyCode: String,
        dueDateEpochMillis: Long?,
        note: String?,
    ): Boolean {
        val normalizedId = iouId.trim()
        val sanitizedName = PassbookIouCalculator.sanitizeCounterpartyName(counterpartyName)
        val normalizedKey = PassbookIouCalculator.normalizeCounterpartyKey(sanitizedName)
        if (normalizedId.isEmpty() || sanitizedName.isEmpty() || principalAmountPaise <= 0L) return false
        return coordinator.withLock {
            val existing = _entries.value.firstOrNull { it.iouId == normalizedId } ?: return@withLock false
            val totalSettledPaise = _settlementLinks.value.filter { it.iouId == normalizedId }.sumOf { it.amountPaise }
            val recomputedStatus =
                if (totalSettledPaise >= principalAmountPaise) {
                    PassbookIouStatus.SETTLED
                } else {
                    PassbookIouStatus.OPEN
                }
            val updated =
                existing.copy(
                    counterpartyName = sanitizedName,
                    normalizedCounterpartyKey = normalizedKey,
                    direction = direction,
                    principalAmountPaise = principalAmountPaise,
                    currencyCode = PassbookIouCalculator.normalizeCurrencyCode(currencyCode),
                    dueDateEpochMillis = dueDateEpochMillis,
                    note = PassbookIouCalculator.sanitizeNote(note),
                    settlementStatus = recomputedStatus,
                    updatedAtEpochMillis = clockMillis(),
                )
            _entries.value = (_entries.value.filterNot { it.iouId == normalizedId } + updated).sortedIouEntries()
            val entity = updated.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertEntry(entity)
            }
            true
        }
    }

    override fun deleteEntry(iouId: String): Boolean {
        val normalizedId = iouId.trim()
        if (normalizedId.isEmpty()) return false
        return coordinator.withLock {
            if (_entries.value.none { it.iouId == normalizedId }) return@withLock false
            _entries.value = _entries.value.filterNot { it.iouId == normalizedId }
            _settlementLinks.value = _settlementLinks.value.filterNot { it.iouId == normalizedId }
            coordinator.enqueuePersistLocked {
                dao.deleteEntryById(normalizedId)
            }
            true
        }
    }

    override fun recordSettlement(
        iouId: String,
        amountPaise: Long,
        repaymentTransactionId: String?,
        note: String?,
        settledAtEpochMillis: Long?,
    ): PassbookIouSettlementLink? {
        val normalizedIouId = iouId.trim()
        if (normalizedIouId.isEmpty() || amountPaise <= 0L) return null
        return coordinator.withLock {
            val entry = _entries.value.firstOrNull { it.iouId == normalizedIouId } ?: return@withLock null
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
            val updatedSettlements = (_settlementLinks.value + settlement).sortedSettlementLinks()
            val totalSettledPaise = updatedSettlements.filter { it.iouId == normalizedIouId }.sumOf { it.amountPaise }
            val newStatus =
                if (totalSettledPaise >= entry.principalAmountPaise) {
                    PassbookIouStatus.SETTLED
                } else {
                    PassbookIouStatus.OPEN
                }
            val updatedEntry =
                entry.copy(
                    settlementStatus = newStatus,
                    updatedAtEpochMillis = now,
                )
            _settlementLinks.value = updatedSettlements
            _entries.value = (_entries.value.filterNot { it.iouId == normalizedIouId } + updatedEntry).sortedIouEntries()
            val entryEntity = updatedEntry.toEntity()
            val settlementEntity = settlement.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertEntry(entryEntity)
                dao.upsertSettlementLink(settlementEntity)
            }
            settlement
        }
    }

    override fun deleteSettlement(settlementId: String): Boolean {
        val normalizedId = settlementId.trim()
        if (normalizedId.isEmpty()) return false
        return coordinator.withLock {
            val target = _settlementLinks.value.firstOrNull { it.settlementId == normalizedId } ?: return@withLock false
            val updatedSettlements = _settlementLinks.value.filterNot { it.settlementId == normalizedId }
            _settlementLinks.value = updatedSettlements
            val parent = _entries.value.firstOrNull { it.iouId == target.iouId }
            val updatedParent =
                parent?.let {
                    val remainingSettled = updatedSettlements.filter { s -> s.iouId == it.iouId }.sumOf { s -> s.amountPaise }
                    val newStatus =
                        if (remainingSettled >= it.principalAmountPaise) {
                            PassbookIouStatus.SETTLED
                        } else {
                            PassbookIouStatus.OPEN
                        }
                    it.copy(
                        settlementStatus = newStatus,
                        updatedAtEpochMillis = clockMillis(),
                    )
                }
            if (updatedParent != null) {
                _entries.value = (_entries.value.filterNot { it.iouId == updatedParent.iouId } + updatedParent).sortedIouEntries()
            }
            val parentEntity = updatedParent?.toEntity()
            coordinator.enqueuePersistLocked {
                dao.deleteSettlementLinkById(normalizedId)
                if (parentEntity != null) {
                    dao.upsertEntry(parentEntity)
                }
            }
            true
        }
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
