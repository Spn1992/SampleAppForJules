package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.PassbookManualAccountEntity
import com.mysmsapp.privatesms.core.database.PassbookNetWorthDao
import com.mysmsapp.privatesms.core.database.PassbookNetWorthSnapshotEntity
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
 * Local-only persistence for Passbook manual asset/liability accounts and monthly net worth
 * snapshots stored inside SQLCipher (`passbook_manual_accounts` and
 * `passbook_net_worth_snapshots`).
 */
interface PassbookNetWorthStore {
    val manualAccounts: StateFlow<List<PassbookManualAccount>>
    val snapshots: StateFlow<List<PassbookNetWorthSnapshot>>
    val isHydrated: StateFlow<Boolean>

    @Suppress("LongParameterList")
    fun createManualAccount(
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String = "INR",
        note: String? = null,
        aprBps: Int? = null,
        minimumMonthlyPaymentPaise: Long? = null,
    ): PassbookManualAccount?

    @Suppress("LongParameterList")
    fun updateManualAccount(
        accountId: String,
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String = "INR",
        note: String? = null,
        aprBps: Int? = null,
        minimumMonthlyPaymentPaise: Long? = null,
    ): Boolean

    fun setManualAccountHidden(
        accountId: String,
        hidden: Boolean,
    ): Boolean

    fun restoreAllHiddenManualAccounts(): Boolean

    fun deleteManualAccount(accountId: String): Boolean

    @Suppress("LongParameterList")
    fun recordMonthlySnapshot(
        monthKey: String,
        liquidAssetsPaise: Long,
        manualAssetsPaise: Long,
        cardDuesPaise: Long,
        manualLiabilitiesPaise: Long,
        capturedAtEpochMillis: Long? = null,
    ): PassbookNetWorthSnapshot?

    fun deleteMonthlySnapshot(monthKey: String): Boolean
}

class InMemoryPassbookNetWorthStore(
    initialManualAccounts: List<PassbookManualAccount> = emptyList(),
    initialSnapshots: List<PassbookNetWorthSnapshot> = emptyList(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : PassbookNetWorthStore {
    private val _manualAccounts = MutableStateFlow(initialManualAccounts.sortedManualAccounts())
    override val manualAccounts: StateFlow<List<PassbookManualAccount>> = _manualAccounts.asStateFlow()

    private val _snapshots = MutableStateFlow(initialSnapshots.sortedSnapshots())
    override val snapshots: StateFlow<List<PassbookNetWorthSnapshot>> = _snapshots.asStateFlow()

    private val _isHydrated = MutableStateFlow(true)
    override val isHydrated: StateFlow<Boolean> = _isHydrated.asStateFlow()

    override fun createManualAccount(
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String,
        note: String?,
        aprBps: Int?,
        minimumMonthlyPaymentPaise: Long?,
    ): PassbookManualAccount? {
        val transition =
            PassbookNetWorthStateTransitions.createManualAccount(
                accounts = _manualAccounts.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                name = name,
                side = side,
                category = category,
                currentBalancePaise = currentBalancePaise,
                currencyCode = currencyCode,
                note = note,
                aprBps = aprBps,
                minimumMonthlyPaymentPaise = minimumMonthlyPaymentPaise,
            )
        if (transition.value != null) {
            _manualAccounts.value = transition.accounts
        }
        return transition.value
    }

    override fun updateManualAccount(
        accountId: String,
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String,
        note: String?,
        aprBps: Int?,
        minimumMonthlyPaymentPaise: Long?,
    ): Boolean {
        val transition =
            PassbookNetWorthStateTransitions.updateManualAccount(
                accounts = _manualAccounts.value,
                clockMillis = clockMillis,
                accountId = accountId,
                name = name,
                side = side,
                category = category,
                currentBalancePaise = currentBalancePaise,
                currencyCode = currencyCode,
                note = note,
                aprBps = aprBps,
                minimumMonthlyPaymentPaise = minimumMonthlyPaymentPaise,
            )
        if (transition.value) {
            _manualAccounts.value = transition.accounts
        }
        return transition.value
    }

    override fun setManualAccountHidden(
        accountId: String,
        hidden: Boolean,
    ): Boolean {
        val transition =
            PassbookNetWorthStateTransitions.setManualAccountHidden(
                accounts = _manualAccounts.value,
                clockMillis = clockMillis,
                accountId = accountId,
                hidden = hidden,
            )
        if (transition.value) {
            _manualAccounts.value = transition.accounts
        }
        return transition.value
    }

    override fun restoreAllHiddenManualAccounts(): Boolean {
        val transition =
            PassbookNetWorthStateTransitions.restoreAllHiddenManualAccounts(
                accounts = _manualAccounts.value,
                clockMillis = clockMillis,
            )
        if (transition.value) {
            _manualAccounts.value = transition.accounts
        }
        return transition.value
    }

    override fun deleteManualAccount(accountId: String): Boolean {
        val transition =
            PassbookNetWorthStateTransitions.deleteManualAccount(
                accounts = _manualAccounts.value,
                accountId = accountId,
            )
        if (transition.value) {
            _manualAccounts.value = transition.accounts
        }
        return transition.value
    }

    override fun recordMonthlySnapshot(
        monthKey: String,
        liquidAssetsPaise: Long,
        manualAssetsPaise: Long,
        cardDuesPaise: Long,
        manualLiabilitiesPaise: Long,
        capturedAtEpochMillis: Long?,
    ): PassbookNetWorthSnapshot? {
        val transition =
            PassbookNetWorthStateTransitions.recordMonthlySnapshot(
                snapshots = _snapshots.value,
                clockMillis = clockMillis,
                monthKey = monthKey,
                liquidAssetsPaise = liquidAssetsPaise,
                manualAssetsPaise = manualAssetsPaise,
                cardDuesPaise = cardDuesPaise,
                manualLiabilitiesPaise = manualLiabilitiesPaise,
                capturedAtEpochMillis = capturedAtEpochMillis,
            )
        if (transition.changed) {
            _snapshots.value = transition.snapshots
        }
        return transition.value
    }

    override fun deleteMonthlySnapshot(monthKey: String): Boolean {
        val transition =
            PassbookNetWorthStateTransitions.deleteMonthlySnapshot(
                snapshots = _snapshots.value,
                monthKey = monthKey,
            )
        if (transition.deleted) {
            _snapshots.value = transition.snapshots
        }
        return transition.deleted
    }

    fun clearAllInMemory() {
        _manualAccounts.value = emptyList()
        _snapshots.value = emptyList()
    }
}

class RoomPassbookNetWorthStore(
    private val dao: PassbookNetWorthDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : PassbookNetWorthStore {
    private val _manualAccounts = MutableStateFlow<List<PassbookManualAccount>>(emptyList())
    override val manualAccounts: StateFlow<List<PassbookManualAccount>> = _manualAccounts.asStateFlow()

    private val _snapshots = MutableStateFlow<List<PassbookNetWorthSnapshot>>(emptyList())
    override val snapshots: StateFlow<List<PassbookNetWorthSnapshot>> = _snapshots.asStateFlow()

    private val _isHydrated = MutableStateFlow(false)
    override val isHydrated: StateFlow<Boolean> = _isHydrated.asStateFlow()

    private var manualAccountsHydrated: Boolean = false
    private var snapshotsHydrated: Boolean = false

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                _manualAccounts.value = emptyList()
                _snapshots.value = emptyList()
            },
        )

    init {
        coordinator.observeStream(
            flow = dao.observeAllManualAccounts(),
            fetchSnapshot = { dao.getAllManualAccountsSnapshot() },
            map = { entities -> entities.map { it.toDomain() }.sortedManualAccounts() },
            applyLocked = { mapped ->
                _manualAccounts.value = mapped
                manualAccountsHydrated = true
                updateHydratedLocked()
            },
        )
        coordinator.observeStream(
            flow = dao.observeAllSnapshots(),
            fetchSnapshot = { dao.getAllSnapshotsSnapshot() },
            map = { entities -> entities.map { it.toDomain() }.sortedSnapshots() },
            applyLocked = { mapped ->
                _snapshots.value = mapped
                snapshotsHydrated = true
                updateHydratedLocked()
            },
        )
    }

    private fun updateHydratedLocked() {
        if (manualAccountsHydrated && snapshotsHydrated && !_isHydrated.value) {
            _isHydrated.value = true
        }
    }

    internal suspend fun awaitPendingWrites() {
        coordinator.awaitPendingWrites()
    }

    override fun createManualAccount(
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String,
        note: String?,
        aprBps: Int?,
        minimumMonthlyPaymentPaise: Long?,
    ): PassbookManualAccount? =
        coordinator.withLock {
            val transition =
                PassbookNetWorthStateTransitions.createManualAccount(
                    accounts = _manualAccounts.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    name = name,
                    side = side,
                    category = category,
                    currentBalancePaise = currentBalancePaise,
                    currencyCode = currencyCode,
                    note = note,
                    aprBps = aprBps,
                    minimumMonthlyPaymentPaise = minimumMonthlyPaymentPaise,
                )
            val created = transition.value ?: return@withLock null
            _manualAccounts.value = transition.accounts
            coordinator.enqueuePersistLocked { dao.upsertManualAccount(created.toEntity()) }
            created
        }

    override fun updateManualAccount(
        accountId: String,
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String,
        note: String?,
        aprBps: Int?,
        minimumMonthlyPaymentPaise: Long?,
    ): Boolean =
        coordinator.withLock {
            val transition =
                PassbookNetWorthStateTransitions.updateManualAccount(
                    accounts = _manualAccounts.value,
                    clockMillis = clockMillis,
                    accountId = accountId,
                    name = name,
                    side = side,
                    category = category,
                    currentBalancePaise = currentBalancePaise,
                    currencyCode = currencyCode,
                    note = note,
                    aprBps = aprBps,
                    minimumMonthlyPaymentPaise = minimumMonthlyPaymentPaise,
                )
            if (!transition.value) return@withLock false
            val updated = transition.accounts.first { it.accountId == accountId }
            _manualAccounts.value = transition.accounts
            coordinator.enqueuePersistLocked { dao.upsertManualAccount(updated.toEntity()) }
            true
        }

    override fun setManualAccountHidden(
        accountId: String,
        hidden: Boolean,
    ): Boolean =
        coordinator.withLock {
            val transition =
                PassbookNetWorthStateTransitions.setManualAccountHidden(
                    accounts = _manualAccounts.value,
                    clockMillis = clockMillis,
                    accountId = accountId,
                    hidden = hidden,
                )
            if (!transition.value) return@withLock false
            val updated = transition.accounts.first { it.accountId == accountId }
            _manualAccounts.value = transition.accounts
            coordinator.enqueuePersistLocked { dao.upsertManualAccount(updated.toEntity()) }
            true
        }

    override fun restoreAllHiddenManualAccounts(): Boolean =
        coordinator.withLock {
            val transition =
                PassbookNetWorthStateTransitions.restoreAllHiddenManualAccounts(
                    accounts = _manualAccounts.value,
                    clockMillis = clockMillis,
                )
            if (!transition.value) return@withLock false
            val updatedEntities = transition.accounts.map { it.toEntity() }
            _manualAccounts.value = transition.accounts
            coordinator.enqueuePersistLocked { dao.upsertManualAccounts(updatedEntities) }
            true
        }

    override fun deleteManualAccount(accountId: String): Boolean =
        coordinator.withLock {
            val transition =
                PassbookNetWorthStateTransitions.deleteManualAccount(
                    accounts = _manualAccounts.value,
                    accountId = accountId,
                )
            if (!transition.value) return@withLock false
            _manualAccounts.value = transition.accounts
            coordinator.enqueuePersistLocked { dao.deleteManualAccountById(accountId) }
            true
        }

    override fun recordMonthlySnapshot(
        monthKey: String,
        liquidAssetsPaise: Long,
        manualAssetsPaise: Long,
        cardDuesPaise: Long,
        manualLiabilitiesPaise: Long,
        capturedAtEpochMillis: Long?,
    ): PassbookNetWorthSnapshot? =
        coordinator.withLock {
            val transition =
                PassbookNetWorthStateTransitions.recordMonthlySnapshot(
                    snapshots = _snapshots.value,
                    clockMillis = clockMillis,
                    monthKey = monthKey,
                    liquidAssetsPaise = liquidAssetsPaise,
                    manualAssetsPaise = manualAssetsPaise,
                    cardDuesPaise = cardDuesPaise,
                    manualLiabilitiesPaise = manualLiabilitiesPaise,
                    capturedAtEpochMillis = capturedAtEpochMillis,
                )
            val snapshot = transition.value ?: return@withLock null
            if (transition.changed) {
                _snapshots.value = transition.snapshots
                coordinator.enqueuePersistLocked { dao.upsertSnapshot(snapshot.toEntity()) }
            }
            snapshot
        }

    override fun deleteMonthlySnapshot(monthKey: String): Boolean =
        coordinator.withLock {
            val transition =
                PassbookNetWorthStateTransitions.deleteMonthlySnapshot(
                    snapshots = _snapshots.value,
                    monthKey = monthKey,
                )
            if (!transition.deleted) return@withLock false
            _snapshots.value = transition.snapshots
            coordinator.enqueuePersistLocked { dao.deleteSnapshotsByIds(transition.deletedSnapshotIds) }
            true
        }
}

internal data class ManualAccountTransition<T>(
    val accounts: List<PassbookManualAccount>,
    val value: T,
)

internal data class NetWorthSnapshotTransition(
    val snapshots: List<PassbookNetWorthSnapshot>,
    val value: PassbookNetWorthSnapshot?,
    val changed: Boolean,
)

internal data class DeleteNetWorthSnapshotTransition(
    val snapshots: List<PassbookNetWorthSnapshot>,
    val deletedSnapshotIds: List<String>,
) {
    val deleted: Boolean
        get() = deletedSnapshotIds.isNotEmpty()
}

internal object PassbookNetWorthStateTransitions {
    @Suppress("LongParameterList")
    fun createManualAccount(
        accounts: List<PassbookManualAccount>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String = "INR",
        note: String? = null,
        aprBps: Int? = null,
        minimumMonthlyPaymentPaise: Long? = null,
    ): ManualAccountTransition<PassbookManualAccount?> {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty() || currentBalancePaise < 0L) {
            return ManualAccountTransition(accounts = accounts, value = null)
        }
        val resolvedTerms =
            resolveLiabilityTerms(side, aprBps, minimumMonthlyPaymentPaise)
                ?: return ManualAccountTransition(accounts = accounts, value = null)
        val now = clockMillis()
        val normalizedCategory =
            if (category.side == side) category else PassbookManualAccountCategory.defaultFor(side)
        val created =
            PassbookManualAccount(
                accountId = idGenerator(),
                name = trimmedName,
                side = side,
                category = normalizedCategory,
                currentBalancePaise = currentBalancePaise,
                currencyCode = normalizeCurrencyCode(currencyCode),
                note = note?.trim()?.takeIf { it.isNotEmpty() },
                isHidden = false,
                aprBps = resolvedTerms.first,
                minimumMonthlyPaymentPaise = resolvedTerms.second,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        return ManualAccountTransition(
            accounts = (accounts + created).sortedManualAccounts(),
            value = created,
        )
    }

    @Suppress("LongParameterList")
    fun updateManualAccount(
        accounts: List<PassbookManualAccount>,
        clockMillis: () -> Long,
        accountId: String,
        name: String,
        side: PassbookManualAccountSide,
        category: PassbookManualAccountCategory,
        currentBalancePaise: Long,
        currencyCode: String = "INR",
        note: String? = null,
        aprBps: Int? = null,
        minimumMonthlyPaymentPaise: Long? = null,
    ): ManualAccountTransition<Boolean> {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty() || currentBalancePaise < 0L) {
            return ManualAccountTransition(accounts = accounts, value = false)
        }
        val resolvedTerms =
            resolveLiabilityTerms(side, aprBps, minimumMonthlyPaymentPaise)
                ?: return ManualAccountTransition(accounts = accounts, value = false)
        val existing =
            accounts.firstOrNull { it.accountId == accountId }
                ?: return ManualAccountTransition(accounts = accounts, value = false)
        val normalizedCategory =
            if (category.side == side) category else PassbookManualAccountCategory.defaultFor(side)
        val updated =
            existing.copy(
                name = trimmedName,
                side = side,
                category = normalizedCategory,
                currentBalancePaise = currentBalancePaise,
                currencyCode = normalizeCurrencyCode(currencyCode),
                note = note?.trim()?.takeIf { it.isNotEmpty() },
                aprBps = resolvedTerms.first,
                minimumMonthlyPaymentPaise = resolvedTerms.second,
                updatedAtEpochMillis = clockMillis(),
            )
        val next = accounts.map { if (it.accountId == accountId) updated else it }.sortedManualAccounts()
        return ManualAccountTransition(accounts = next, value = true)
    }

    private fun resolveLiabilityTerms(
        side: PassbookManualAccountSide,
        aprBps: Int?,
        minimumMonthlyPaymentPaise: Long?,
    ): Pair<Int?, Long?>? {
        if (side == PassbookManualAccountSide.ASSET) {
            return null to null
        }
        if (aprBps != null && aprBps !in MIN_LIABILITY_APR_BPS..MAX_LIABILITY_APR_BPS) {
            return null
        }
        if (minimumMonthlyPaymentPaise != null && minimumMonthlyPaymentPaise < 0L) {
            return null
        }
        return aprBps to minimumMonthlyPaymentPaise
    }

    fun setManualAccountHidden(
        accounts: List<PassbookManualAccount>,
        clockMillis: () -> Long,
        accountId: String,
        hidden: Boolean,
    ): ManualAccountTransition<Boolean> {
        val existing =
            accounts.firstOrNull { it.accountId == accountId }
                ?: return ManualAccountTransition(accounts = accounts, value = false)
        if (existing.isHidden == hidden) {
            return ManualAccountTransition(accounts = accounts, value = false)
        }
        val updated = existing.copy(isHidden = hidden, updatedAtEpochMillis = clockMillis())
        val next = accounts.map { if (it.accountId == accountId) updated else it }.sortedManualAccounts()
        return ManualAccountTransition(accounts = next, value = true)
    }

    fun restoreAllHiddenManualAccounts(
        accounts: List<PassbookManualAccount>,
        clockMillis: () -> Long,
    ): ManualAccountTransition<Boolean> {
        if (accounts.none { it.isHidden }) {
            return ManualAccountTransition(accounts = accounts, value = false)
        }
        val now = clockMillis()
        val next =
            accounts
                .map { account ->
                    if (account.isHidden) account.copy(isHidden = false, updatedAtEpochMillis = now) else account
                }.sortedManualAccounts()
        return ManualAccountTransition(accounts = next, value = true)
    }

    fun deleteManualAccount(
        accounts: List<PassbookManualAccount>,
        accountId: String,
    ): ManualAccountTransition<Boolean> {
        val next = accounts.filterNot { it.accountId == accountId }
        if (next.size == accounts.size) {
            return ManualAccountTransition(accounts = accounts, value = false)
        }
        return ManualAccountTransition(accounts = next.sortedManualAccounts(), value = true)
    }

    @Suppress("LongParameterList")
    fun recordMonthlySnapshot(
        snapshots: List<PassbookNetWorthSnapshot>,
        clockMillis: () -> Long,
        monthKey: String,
        liquidAssetsPaise: Long,
        manualAssetsPaise: Long,
        cardDuesPaise: Long,
        manualLiabilitiesPaise: Long,
        capturedAtEpochMillis: Long? = null,
    ): NetWorthSnapshotTransition {
        val normalizedMonthKey = monthKey.trim()
        if (normalizedMonthKey.isEmpty()) {
            return NetWorthSnapshotTransition(snapshots = snapshots, value = null, changed = false)
        }
        val netWorthPaise = (liquidAssetsPaise + manualAssetsPaise) - (cardDuesPaise + manualLiabilitiesPaise)
        val existing = snapshots.firstOrNull { it.monthKey == normalizedMonthKey }
        val isUnchanged =
            existing != null &&
                existing.copy(capturedAtEpochMillis = 0L) ==
                PassbookNetWorthSnapshot(
                    snapshotId = existing.snapshotId,
                    monthKey = normalizedMonthKey,
                    liquidAssetsPaise = liquidAssetsPaise,
                    manualAssetsPaise = manualAssetsPaise,
                    cardDuesPaise = cardDuesPaise,
                    manualLiabilitiesPaise = manualLiabilitiesPaise,
                    netWorthPaise = netWorthPaise,
                    capturedAtEpochMillis = 0L,
                )
        if (isUnchanged) {
            return NetWorthSnapshotTransition(snapshots = snapshots, value = existing, changed = false)
        }
        val upserted =
            PassbookNetWorthSnapshot(
                snapshotId = existing?.snapshotId ?: netWorthSnapshotIdForMonth(normalizedMonthKey),
                monthKey = normalizedMonthKey,
                liquidAssetsPaise = liquidAssetsPaise,
                manualAssetsPaise = manualAssetsPaise,
                cardDuesPaise = cardDuesPaise,
                manualLiabilitiesPaise = manualLiabilitiesPaise,
                netWorthPaise = netWorthPaise,
                capturedAtEpochMillis = capturedAtEpochMillis ?: clockMillis(),
            )
        val next =
            (snapshots.filterNot { it.monthKey == normalizedMonthKey } + upserted)
                .sortedSnapshots()
        return NetWorthSnapshotTransition(snapshots = next, value = upserted, changed = true)
    }

    fun deleteMonthlySnapshot(
        snapshots: List<PassbookNetWorthSnapshot>,
        monthKey: String,
    ): DeleteNetWorthSnapshotTransition {
        val normalizedMonthKey = monthKey.trim()
        if (normalizedMonthKey.isEmpty()) {
            return DeleteNetWorthSnapshotTransition(
                snapshots = snapshots,
                deletedSnapshotIds = emptyList(),
            )
        }
        val matching = snapshots.filter { it.monthKey == normalizedMonthKey }
        if (matching.isEmpty()) {
            return DeleteNetWorthSnapshotTransition(
                snapshots = snapshots,
                deletedSnapshotIds = emptyList(),
            )
        }
        val remaining = snapshots.filterNot { it.monthKey == normalizedMonthKey }.sortedSnapshots()
        return DeleteNetWorthSnapshotTransition(
            snapshots = remaining,
            deletedSnapshotIds = matching.map { it.snapshotId },
        )
    }

    private fun normalizeCurrencyCode(raw: String): String = raw.trim().uppercase().takeIf { it.isNotEmpty() } ?: "INR"
}

private fun List<PassbookManualAccount>.sortedManualAccounts(): List<PassbookManualAccount> =
    sortedWith(
        compareBy<PassbookManualAccount> { it.isHidden }
            .thenBy { it.side.storageValue }
            .thenByDescending { it.updatedAtEpochMillis }
            .thenBy { it.accountId },
    )

private fun List<PassbookNetWorthSnapshot>.sortedSnapshots(): List<PassbookNetWorthSnapshot> = sortedBy { it.monthKey }

private fun PassbookManualAccountEntity.toDomain(): PassbookManualAccount {
    val parsedSide = PassbookManualAccountSide.fromStorageValue(side)
    return PassbookManualAccount(
        accountId = accountId,
        name = name,
        side = parsedSide,
        category = PassbookManualAccountCategory.fromStorageValue(category, parsedSide),
        currentBalancePaise = currentBalancePaise,
        currencyCode = currencyCode,
        note = note,
        isHidden = isHidden,
        aprBps = if (parsedSide == PassbookManualAccountSide.LIABILITY) aprBps else null,
        minimumMonthlyPaymentPaise =
            if (parsedSide == PassbookManualAccountSide.LIABILITY) minimumMonthlyPaymentPaise else null,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )
}

private fun PassbookManualAccount.toEntity(): PassbookManualAccountEntity =
    PassbookManualAccountEntity(
        accountId = accountId,
        name = name,
        side = side.storageValue,
        category = category.storageValue,
        currentBalancePaise = currentBalancePaise,
        currencyCode = currencyCode,
        note = note,
        isHidden = isHidden,
        aprBps = if (side == PassbookManualAccountSide.LIABILITY) aprBps else null,
        minimumMonthlyPaymentPaise =
            if (side == PassbookManualAccountSide.LIABILITY) minimumMonthlyPaymentPaise else null,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

private fun PassbookNetWorthSnapshotEntity.toDomain(): PassbookNetWorthSnapshot =
    PassbookNetWorthSnapshot(
        snapshotId = snapshotId,
        monthKey = monthKey,
        liquidAssetsPaise = liquidAssetsPaise,
        manualAssetsPaise = manualAssetsPaise,
        cardDuesPaise = cardDuesPaise,
        manualLiabilitiesPaise = manualLiabilitiesPaise,
        netWorthPaise = netWorthPaise,
        capturedAtEpochMillis = capturedAtEpochMillis,
    )

private fun PassbookNetWorthSnapshot.toEntity(): PassbookNetWorthSnapshotEntity =
    PassbookNetWorthSnapshotEntity(
        snapshotId = snapshotId,
        monthKey = monthKey,
        liquidAssetsPaise = liquidAssetsPaise,
        manualAssetsPaise = manualAssetsPaise,
        cardDuesPaise = cardDuesPaise,
        manualLiabilitiesPaise = manualLiabilitiesPaise,
        netWorthPaise = netWorthPaise,
        capturedAtEpochMillis = capturedAtEpochMillis,
    )

internal object PassbookNetWorthStoreRegistry :
    PassbookStoreRegistry<PassbookNetWorthStore>(
        createFallback = { InMemoryPassbookNetWorthStore() },
        onEraseFallback = { store -> (store as? InMemoryPassbookNetWorthStore)?.clearAllInMemory() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookNetWorthStoreModule {
    @Provides
    @Singleton
    fun providePassbookNetWorthStore(
        @ApplicationContext context: Context,
        dao: PassbookNetWorthDao,
    ): PassbookNetWorthStore =
        RoomPassbookNetWorthStore(dao = dao).also { store ->
            PassbookNetWorthStoreRegistry.register(context, store)
        }
}
