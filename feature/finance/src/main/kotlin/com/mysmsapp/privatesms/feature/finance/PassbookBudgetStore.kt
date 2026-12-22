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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val persistMutex = Mutex()
    private var lastPersistJob: Job? = null
    private var pendingWriteCount: Int = 0
    private var writeGeneration: Long = 0L
    private var erasureGeneration: Long = 0L
    private var hasDeferredSnapshot: Boolean = false
    private var hasDeferredNotificationsSnapshot: Boolean = false

    private val _budgets = MutableStateFlow<List<PassbookBudgetConfig>>(emptyList())
    override val budgets: StateFlow<List<PassbookBudgetConfig>> = _budgets.asStateFlow()
    private val _budgetAlertNotificationsEnabled = MutableStateFlow(true)
    override val budgetAlertNotificationsEnabled: StateFlow<Boolean> = _budgetAlertNotificationsEnabled.asStateFlow()

    private val erasureListener: () -> Unit = {
        synchronized(lock) {
            erasureGeneration++
            writeGeneration++
            hasDeferredSnapshot = false
            hasDeferredNotificationsSnapshot = false
            _budgets.value = emptyList()
            _budgetAlertNotificationsEnabled.value = true
        }
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        scope.launch {
            dao.observeAll().collect { entities ->
                val observedGeneration =
                    synchronized(lock) {
                        if (pendingWriteCount > 0) {
                            hasDeferredSnapshot = true
                            return@collect
                        }
                        writeGeneration
                    }
                if (observedGeneration == 0L) {
                    val mapped = entities.toBudgetConfigs()
                    synchronized(lock) {
                        if (pendingWriteCount == 0 && writeGeneration == 0L) {
                            _budgets.value = mapped
                        }
                    }
                } else {
                    val freshEntities =
                        try {
                            persistMutex.withLock { dao.getAllSnapshot() }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            return@collect
                        }
                    val mapped = freshEntities.toBudgetConfigs()
                    synchronized(lock) {
                        if (pendingWriteCount == 0 && writeGeneration == observedGeneration) {
                            _budgets.value = mapped
                        }
                    }
                }
            }
        }
        if (appMetadataDao != null) {
            scope.launch {
                appMetadataDao.observeByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED).collect { entity ->
                    val observedGeneration =
                        synchronized(lock) {
                            if (pendingWriteCount > 0) {
                                hasDeferredNotificationsSnapshot = true
                                return@collect
                            }
                            writeGeneration
                        }
                    if (observedGeneration == 0L) {
                        val enabled = PassbookBudgetAlertKeys.isNotificationsEnabled(entity?.metadataValue)
                        synchronized(lock) {
                            if (pendingWriteCount == 0 && writeGeneration == 0L) {
                                _budgetAlertNotificationsEnabled.value = enabled
                            }
                        }
                    } else {
                        val freshEntity =
                            try {
                                persistMutex.withLock {
                                    appMetadataDao.getByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                return@collect
                            }
                        val enabled = PassbookBudgetAlertKeys.isNotificationsEnabled(freshEntity?.metadataValue)
                        synchronized(lock) {
                            if (pendingWriteCount == 0 && writeGeneration == observedGeneration) {
                                _budgetAlertNotificationsEnabled.value = enabled
                            }
                        }
                    }
                }
            }
        }
    }

    internal suspend fun awaitPendingWrites() {
        while (true) {
            val job = synchronized(lock) { lastPersistJob } ?: return
            job.join()
            val currentJob = synchronized(lock) { lastPersistJob }
            if (currentJob === job) return
        }
    }

    override fun setBudget(
        scopeKey: String,
        yearMonth: String,
        limitPaise: Long,
    ) {
        if (scopeKey.isBlank() || limitPaise <= 0L) return
        synchronized(lock) {
            val filtered = _budgets.value.filterNot { it.scopeKey == scopeKey && it.yearMonth == yearMonth }
            _budgets.value =
                filtered +
                PassbookBudgetConfig(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    limitPaise = limitPaise,
                    dismissedAlertLevel = null,
                )
            writeGeneration++
            val now = clockMillis()
            val entity =
                PassbookMonthlyBudgetEntity(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    limitPaise = limitPaise,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = now,
                )
            enqueuePersistLocked {
                dao.upsert(entity)
            }
        }
    }

    override fun clearBudget(
        scopeKey: String,
        yearMonth: String,
    ) {
        synchronized(lock) {
            _budgets.value = _budgets.value.filterNot { it.scopeKey == scopeKey && it.yearMonth == yearMonth }
            writeGeneration++
            enqueuePersistLocked {
                dao.deleteBudget(scopeKey = scopeKey, yearMonth = yearMonth)
            }
        }
    }

    override fun clearBudgetsForScope(scopeKey: String) {
        if (scopeKey.isBlank()) return
        synchronized(lock) {
            _budgets.value = _budgets.value.filterNot { it.scopeKey == scopeKey }
            writeGeneration++
            enqueuePersistLocked {
                dao.deleteBudgetsForScope(scopeKey = scopeKey)
            }
        }
    }

    override fun dismissAlert(
        scopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
    ) {
        synchronized(lock) {
            _budgets.value =
                _budgets.value.map { cfg ->
                    if (cfg.scopeKey == scopeKey && cfg.yearMonth == yearMonth) {
                        cfg.copy(dismissedAlertLevel = level)
                    } else {
                        cfg
                    }
                }
            writeGeneration++
            val now = clockMillis()
            enqueuePersistLocked {
                dao.updateDismissedAlertLevel(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    dismissedAlertLevel = level.name,
                    updatedAtEpochMillis = now,
                )
            }
        }
    }

    override fun setBudgetAlertNotificationsEnabled(enabled: Boolean) {
        synchronized(lock) {
            _budgetAlertNotificationsEnabled.value = enabled
            val metadataDao = appMetadataDao ?: return
            writeGeneration++
            val now = clockMillis()
            enqueuePersistLocked {
                metadataDao.upsertValue(
                    key = PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED,
                    value = enabled.toString(),
                    nowMillis = now,
                )
            }
        }
    }

    private fun enqueuePersistLocked(operation: suspend () -> Unit) {
        pendingWriteCount++
        val enqueuedErasureGeneration = erasureGeneration
        val previousJob = lastPersistJob
        lastPersistJob =
            scope.launch {
                previousJob?.join()
                persistMutex.withLock {
                    try {
                        val isStaleAfterErasure =
                            synchronized(lock) { erasureGeneration != enqueuedErasureGeneration }
                        if (!isStaleAfterErasure) {
                            operation()
                        }
                    } finally {
                        refreshDeferredSnapshotsLocked()
                    }
                }
            }
    }

    private suspend fun refreshDeferredSnapshotsLocked() {
        val refreshPlan =
            synchronized(lock) {
                pendingWriteCount = (pendingWriteCount - 1).coerceAtLeast(0)
                if (pendingWriteCount == 0 && (hasDeferredSnapshot || hasDeferredNotificationsSnapshot)) {
                    val budgetsDeferred = hasDeferredSnapshot
                    val notificationsDeferred = hasDeferredNotificationsSnapshot
                    hasDeferredSnapshot = false
                    hasDeferredNotificationsSnapshot = false
                    DeferredBudgetRefreshPlan(
                        generation = writeGeneration,
                        refreshBudgets = budgetsDeferred,
                        refreshNotifications = notificationsDeferred,
                    )
                } else {
                    null
                }
            } ?: return

        if (refreshPlan.refreshBudgets) {
            refreshDeferredBudgets(refreshPlan.generation)
        }
        if (refreshPlan.refreshNotifications) {
            refreshDeferredNotifications(refreshPlan.generation)
        }
    }

    private suspend fun refreshDeferredBudgets(generation: Long) {
        val freshEntities =
            try {
                dao.getAllSnapshot()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return
            }
        val mapped = freshEntities.toBudgetConfigs()
        synchronized(lock) {
            if (pendingWriteCount == 0 && writeGeneration == generation) {
                _budgets.value = mapped
            }
        }
    }

    private suspend fun refreshDeferredNotifications(generation: Long) {
        val metadataDao = appMetadataDao ?: return
        val freshEntity =
            try {
                metadataDao.getByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return
            }
        val enabled = PassbookBudgetAlertKeys.isNotificationsEnabled(freshEntity?.metadataValue)
        synchronized(lock) {
            if (pendingWriteCount == 0 && writeGeneration == generation) {
                _budgetAlertNotificationsEnabled.value = enabled
            }
        }
    }

    private data class DeferredBudgetRefreshPlan(
        val generation: Long,
        val refreshBudgets: Boolean,
        val refreshNotifications: Boolean,
    )
}

private fun List<PassbookMonthlyBudgetEntity>.toBudgetConfigs(): List<PassbookBudgetConfig> =
    map { entity ->
        PassbookBudgetConfig(
            scopeKey = entity.scopeKey,
            yearMonth = entity.yearMonth,
            limitPaise = entity.limitPaise,
            dismissedAlertLevel = BudgetAlertLevel.fromPersistedNameOrNull(entity.dismissedAlertLevel),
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
