package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    ) {
        if (scopeKey.isBlank() || limitPaise <= 0L) return
        _budgets.update { current ->
            val filtered = current.filterNot { it.scopeKey == scopeKey && it.yearMonth == yearMonth }
            filtered +
                PassbookBudgetConfig(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    limitPaise = limitPaise,
                    dismissedAlertLevel = null,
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
    ) {
        _budgets.update { current ->
            current.map { cfg ->
                if (cfg.scopeKey == scopeKey && cfg.yearMonth == yearMonth) {
                    cfg.copy(dismissedAlertLevel = level)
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
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val _budgets = MutableStateFlow<List<PassbookBudgetConfig>>(emptyList())
    override val budgets: StateFlow<List<PassbookBudgetConfig>> = _budgets.asStateFlow()
    private val _budgetAlertNotificationsEnabled = MutableStateFlow(true)
    override val budgetAlertNotificationsEnabled: StateFlow<Boolean> = _budgetAlertNotificationsEnabled.asStateFlow()

    private val erasureListener: () -> Unit = {
        _budgets.value = emptyList()
        _budgetAlertNotificationsEnabled.value = true
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        scope.launch {
            dao.observeAll().collect { entities ->
                _budgets.value =
                    entities.map { entity ->
                        PassbookBudgetConfig(
                            scopeKey = entity.scopeKey,
                            yearMonth = entity.yearMonth,
                            limitPaise = entity.limitPaise,
                            dismissedAlertLevel = BudgetAlertLevel.fromPersistedNameOrNull(entity.dismissedAlertLevel),
                        )
                    }
            }
        }
        if (appMetadataDao != null) {
            scope.launch {
                appMetadataDao.observeByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED).collect { entity ->
                    _budgetAlertNotificationsEnabled.value =
                        PassbookBudgetAlertKeys.isNotificationsEnabled(entity?.metadataValue)
                }
            }
        }
    }

    override fun setBudget(
        scopeKey: String,
        yearMonth: String,
        limitPaise: Long,
    ) {
        if (scopeKey.isBlank() || limitPaise <= 0L) return
        _budgets.update { current ->
            val filtered = current.filterNot { it.scopeKey == scopeKey && it.yearMonth == yearMonth }
            filtered +
                PassbookBudgetConfig(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    limitPaise = limitPaise,
                    dismissedAlertLevel = null,
                )
        }
        scope.launch {
            dao.upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    limitPaise = limitPaise,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = clockMillis(),
                ),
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
        scope.launch {
            dao.deleteBudget(scopeKey = scopeKey, yearMonth = yearMonth)
        }
    }

    override fun clearBudgetsForScope(scopeKey: String) {
        if (scopeKey.isBlank()) return
        val yearMonthsToDelete =
            buildSet {
                add("")
                _budgets.value.forEach { cfg ->
                    if (cfg.scopeKey == scopeKey) add(cfg.yearMonth)
                }
            }
        _budgets.update { current ->
            current.filterNot { it.scopeKey == scopeKey }
        }
        scope.launch {
            yearMonthsToDelete.forEach { ym ->
                dao.deleteBudget(scopeKey = scopeKey, yearMonth = ym)
            }
        }
    }

    override fun dismissAlert(
        scopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
    ) {
        _budgets.update { current ->
            current.map { cfg ->
                if (cfg.scopeKey == scopeKey && cfg.yearMonth == yearMonth) {
                    cfg.copy(dismissedAlertLevel = level)
                } else {
                    cfg
                }
            }
        }
        scope.launch {
            dao.updateDismissedAlertLevel(
                scopeKey = scopeKey,
                yearMonth = yearMonth,
                dismissedAlertLevel = level.name,
                updatedAtEpochMillis = clockMillis(),
            )
        }
    }

    override fun setBudgetAlertNotificationsEnabled(enabled: Boolean) {
        _budgetAlertNotificationsEnabled.value = enabled
        val metadataDao = appMetadataDao ?: return
        scope.launch {
            metadataDao.upsertValue(
                key = PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED,
                value = enabled.toString(),
                nowMillis = clockMillis(),
            )
        }
    }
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
