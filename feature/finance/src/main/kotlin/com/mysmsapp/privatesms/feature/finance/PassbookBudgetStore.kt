package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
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
import javax.inject.Singleton

/**
 * Local-only persistence for monthly spend budgets (overall and per-category) stored inside
 * SQLCipher (`passbook_monthly_budgets`).
 */
interface PassbookBudgetStore {
    val budgets: StateFlow<List<PassbookBudgetConfig>>
    val budgetAlertNotificationsEnabled: StateFlow<Boolean>

    fun setBudget(
        scopeKey: String,
        yearMonth: String,
        limitPaise: Long,
        rolloverPolicy: BudgetRolloverPolicy = BudgetRolloverPolicy.NONE,
        rolloverStartYearMonth: String? = null,
    )

    fun clearBudget(
        scopeKey: String,
        yearMonth: String,
    )

    fun clearBudgetsForScope(scopeKey: String)

    fun dismissAlert(
        scopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
        dismissedYearMonth: String? = yearMonth.takeIf { it.isNotBlank() },
    )

    fun setBudgetAlertNotificationsEnabled(enabled: Boolean)
}

class InMemoryPassbookBudgetStore(
    initialBudgets: List<PassbookBudgetConfig> = emptyList(),
    initialBudgetAlertNotificationsEnabled: Boolean = true,
) : PassbookBudgetStore {
    private val _budgets = MutableStateFlow(initialBudgets)
    override val budgets: StateFlow<List<PassbookBudgetConfig>> = _budgets.asStateFlow()

    private val _budgetAlertNotificationsEnabled = MutableStateFlow(initialBudgetAlertNotificationsEnabled)
    override val budgetAlertNotificationsEnabled: StateFlow<Boolean> = _budgetAlertNotificationsEnabled.asStateFlow()

    override fun setBudget(
        scopeKey: String,
        yearMonth: String,
        limitPaise: Long,
        rolloverPolicy: BudgetRolloverPolicy,
        rolloverStartYearMonth: String?,
    ) {
        if (!isValidBudgetScopeKey(scopeKey) || limitPaise <= 0L) return
        val normalizedRolloverStart =
            if (rolloverPolicy.isEnabled) {
                rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        _budgets.update { current ->
            val filtered = current.filterNot { it.scopeKey == scopeKey && it.yearMonth == yearMonth }
            filtered +
                PassbookBudgetConfig(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    limitPaise = limitPaise,
                    dismissedAlertLevel = null,
                    dismissedYearMonth = null,
                    rolloverPolicy = rolloverPolicy,
                    rolloverStartYearMonth = normalizedRolloverStart,
                )
        }
    }

    override fun clearBudget(
        scopeKey: String,
        yearMonth: String,
    ) {
        _budgets.update { current ->
            current.filterNot { it.scopeKey == scopeKey && it.yearMonth == yearMonth }
        }
    }

    override fun clearBudgetsForScope(scopeKey: String) {
        if (scopeKey.isBlank()) return
        _budgets.update { current ->
            current.filterNot { it.scopeKey == scopeKey }
        }
    }

    override fun dismissAlert(
        scopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
        dismissedYearMonth: String?,
    ) {
        val normalizedDismissedYearMonth =
            dismissedYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                ?: yearMonth.trim().takeIf { it.isNotEmpty() }
        _budgets.update { current ->
            current.map { cfg ->
                if (cfg.scopeKey == scopeKey && cfg.yearMonth == yearMonth) {
                    cfg.copy(
                        dismissedAlertLevel = level,
                        dismissedYearMonth = normalizedDismissedYearMonth,
                    )
                } else {
                    cfg
                }
            }
        }
    }

    override fun setBudgetAlertNotificationsEnabled(enabled: Boolean) {
        _budgetAlertNotificationsEnabled.value = enabled
    }

    fun clearAllInMemory() {
        _budgets.value = emptyList()
        _budgetAlertNotificationsEnabled.value = true
    }
}

class RoomPassbookBudgetStore(
    private val dao: PassbookMonthlyBudgetDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val appMetadataDao: AppMetadataDao? = null,
) : PassbookBudgetStore {
    private val _budgets = MutableStateFlow<List<PassbookBudgetConfig>>(emptyList())
    override val budgets: StateFlow<List<PassbookBudgetConfig>> = _budgets.asStateFlow()
    private val _budgetAlertNotificationsEnabled = MutableStateFlow(true)
    override val budgetAlertNotificationsEnabled: StateFlow<Boolean> = _budgetAlertNotificationsEnabled.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                _budgets.value = emptyList()
                _budgetAlertNotificationsEnabled.value = true
            },
        )

    init {
        coordinator.observeStream(
            flow = dao.observeAll(),
            fetchSnapshot = { dao.getAllSnapshot() },
            map = { entities -> entities.toBudgetConfigs() },
            applyLocked = { mapped -> _budgets.value = mapped },
        )
        if (appMetadataDao != null) {
            coordinator.observeStream(
                flow = appMetadataDao.observeByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED),
                fetchSnapshot = { appMetadataDao.getByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED) },
                map = { entity -> PassbookBudgetAlertKeys.isNotificationsEnabled(entity?.metadataValue) },
                applyLocked = { enabled -> _budgetAlertNotificationsEnabled.value = enabled },
            )
        }
    }

    internal suspend fun awaitPendingWrites() {
        coordinator.awaitPendingWrites()
    }

    override fun setBudget(
        scopeKey: String,
        yearMonth: String,
        limitPaise: Long,
        rolloverPolicy: BudgetRolloverPolicy,
        rolloverStartYearMonth: String?,
    ) {
        if (!isValidBudgetScopeKey(scopeKey) || limitPaise <= 0L) return
        val normalizedRolloverStart =
            if (rolloverPolicy.isEnabled) {
                rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        coordinator.withLock {
            val filtered = _budgets.value.filterNot { it.scopeKey == scopeKey && it.yearMonth == yearMonth }
            _budgets.value =
                filtered +
                PassbookBudgetConfig(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    limitPaise = limitPaise,
                    dismissedAlertLevel = null,
                    dismissedYearMonth = null,
                    rolloverPolicy = rolloverPolicy,
                    rolloverStartYearMonth = normalizedRolloverStart,
                )
            val now = clockMillis()
            val entity =
                PassbookMonthlyBudgetEntity(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    limitPaise = limitPaise,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = now,
                    dismissedYearMonth = null,
                    rolloverPolicy = rolloverPolicy.name,
                    rolloverStartYearMonth = normalizedRolloverStart,
                )
            coordinator.enqueuePersistLocked {
                dao.upsert(entity)
            }
        }
    }

    override fun clearBudget(
        scopeKey: String,
        yearMonth: String,
    ) {
        coordinator.withLock {
            _budgets.value = _budgets.value.filterNot { it.scopeKey == scopeKey && it.yearMonth == yearMonth }
            coordinator.enqueuePersistLocked {
                dao.deleteBudget(scopeKey = scopeKey, yearMonth = yearMonth)
            }
        }
    }

    override fun clearBudgetsForScope(scopeKey: String) {
        if (scopeKey.isBlank()) return
        coordinator.withLock {
            _budgets.value = _budgets.value.filterNot { it.scopeKey == scopeKey }
            coordinator.enqueuePersistLocked {
                dao.deleteBudgetsForScope(scopeKey = scopeKey)
            }
        }
    }

    override fun dismissAlert(
        scopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
        dismissedYearMonth: String?,
    ) {
        val normalizedDismissedYearMonth =
            dismissedYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                ?: yearMonth.trim().takeIf { it.isNotEmpty() }
        coordinator.withLock {
            _budgets.value =
                _budgets.value.map { cfg ->
                    if (cfg.scopeKey == scopeKey && cfg.yearMonth == yearMonth) {
                        cfg.copy(
                            dismissedAlertLevel = level,
                            dismissedYearMonth = normalizedDismissedYearMonth,
                        )
                    } else {
                        cfg
                    }
                }
            val now = clockMillis()
            coordinator.enqueuePersistLocked {
                dao.updateDismissedAlertLevel(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    dismissedAlertLevel = level.name,
                    updatedAtEpochMillis = now,
                    dismissedYearMonth = normalizedDismissedYearMonth,
                )
            }
        }
    }

    override fun setBudgetAlertNotificationsEnabled(enabled: Boolean) {
        coordinator.withLock {
            _budgetAlertNotificationsEnabled.value = enabled
            val metadataDao = appMetadataDao ?: return@withLock
            val now = clockMillis()
            coordinator.enqueuePersistLocked {
                metadataDao.upsertValue(
                    key = PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED,
                    value = enabled.toString(),
                    nowMillis = now,
                )
            }
        }
    }
}

private fun isValidBudgetScopeKey(scopeKey: String): Boolean {
    if (scopeKey.isBlank()) return false
    if (scopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX)) {
        return PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull(scopeKey) != null
    }
    return true
}

private fun List<PassbookMonthlyBudgetEntity>.toBudgetConfigs(): List<PassbookBudgetConfig> =
    map { entity ->
        val policy = BudgetRolloverPolicy.fromPersistedNameOrDefault(entity.rolloverPolicy)
        PassbookBudgetConfig(
            scopeKey = entity.scopeKey,
            yearMonth = entity.yearMonth,
            limitPaise = entity.limitPaise,
            dismissedAlertLevel = BudgetAlertLevel.fromPersistedNameOrNull(entity.dismissedAlertLevel),
            dismissedYearMonth = entity.dismissedYearMonth?.trim()?.takeIf { it.isNotEmpty() },
            rolloverPolicy = policy,
            rolloverStartYearMonth =
                if (policy.isEnabled) {
                    entity.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                },
        )
    }

internal object PassbookBudgetStoreRegistry :
    PassbookStoreRegistry<PassbookBudgetStore>(
        createFallback = { InMemoryPassbookBudgetStore() },
        onEraseFallback = { store -> (store as? InMemoryPassbookBudgetStore)?.clearAllInMemory() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookBudgetModule {
    @Provides
    @Singleton
    fun providePassbookBudgetStore(
        @ApplicationContext context: Context,
        dao: PassbookMonthlyBudgetDao,
        appMetadataDao: AppMetadataDao,
    ): PassbookBudgetStore =
        RoomPassbookBudgetStore(
            dao = dao,
            appMetadataDao = appMetadataDao,
        ).also { store ->
            PassbookBudgetStoreRegistry.register(context, store)
        }
}
