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

private val EMPTY_WARNING_THRESHOLDS_FLOW: StateFlow<Map<String, Int>> =
    MutableStateFlow<Map<String, Int>>(emptyMap()).asStateFlow()

internal const val PASSBOOK_BUDGET_MAX_LIMIT_PAISE: Long = 99_999_999_999_00L

enum class PassbookBudgetReallocationError {
    BLANK_YEAR_MONTH,
    INVALID_SCOPE,
    SAME_SOURCE_AND_TARGET,
    NON_POSITIVE_AMOUNT,
    MISSING_SOURCE_BUDGET,
    SOURCE_LIMIT_NOT_POSITIVE,
    TARGET_LIMIT_EXCEEDS_MAX,
}

sealed interface PassbookBudgetReallocationResult {
    val isSuccess: Boolean
        get() = this is Success

    data class Success(
        val sourceScopeKey: String,
        val targetScopeKey: String,
        val yearMonth: String,
        val amountPaise: Long,
        val newSourceLimitPaise: Long,
        val newTargetLimitPaise: Long,
    ) : PassbookBudgetReallocationResult

    data class InvalidInput(
        val reason: PassbookBudgetReallocationError,
    ) : PassbookBudgetReallocationResult
}

/**
 * Local-only persistence for monthly spend budgets (overall and per-category) stored inside
 * SQLCipher (`passbook_monthly_budgets`) and budget alert preferences stored inside `app_metadata`.
 */
interface PassbookBudgetStore {
    val budgets: StateFlow<List<PassbookBudgetConfig>>
    val budgetAlertNotificationsEnabled: StateFlow<Boolean>
    val warningThresholdsByScope: StateFlow<Map<String, Int>>
        get() = EMPTY_WARNING_THRESHOLDS_FLOW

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

    fun setWarningThresholdPercent(
        scopeKey: String,
        thresholdPercent: Int?,
    ) {}

    fun reallocateCategoryBudget(
        sourceScopeKey: String,
        targetScopeKey: String,
        yearMonth: String,
        amountPaise: Long,
    ): PassbookBudgetReallocationResult
}

class InMemoryPassbookBudgetStore(
    initialBudgets: List<PassbookBudgetConfig> = emptyList(),
    initialBudgetAlertNotificationsEnabled: Boolean = true,
    initialWarningThresholdsByScope: Map<String, Int> = emptyMap(),
) : PassbookBudgetStore {
    private val lock = Any()
    private val _budgets = MutableStateFlow(initialBudgets.canonicalizeBudgetConfigs())
    override val budgets: StateFlow<List<PassbookBudgetConfig>> = _budgets.asStateFlow()

    private val _budgetAlertNotificationsEnabled = MutableStateFlow(initialBudgetAlertNotificationsEnabled)
    override val budgetAlertNotificationsEnabled: StateFlow<Boolean> = _budgetAlertNotificationsEnabled.asStateFlow()

    private val _warningThresholdsByScope =
        MutableStateFlow(initialWarningThresholdsByScope.canonicalizeWarningThresholds())
    override val warningThresholdsByScope: StateFlow<Map<String, Int>> = _warningThresholdsByScope.asStateFlow()

    override fun setBudget(
        scopeKey: String,
        yearMonth: String,
        limitPaise: Long,
        rolloverPolicy: BudgetRolloverPolicy,
        rolloverStartYearMonth: String?,
    ) {
        val config =
            PassbookBudgetStoreMutations.buildCanonicalConfigOrNull(
                scopeKey = scopeKey,
                yearMonth = yearMonth,
                limitPaise = limitPaise,
                rolloverPolicy = rolloverPolicy,
                rolloverStartYearMonth = rolloverStartYearMonth,
            ) ?: return
        synchronized(lock) {
            _budgets.update { current -> PassbookBudgetStoreMutations.upsertBudgetConfig(current, config) }
        }
    }

    override fun clearBudget(
        scopeKey: String,
        yearMonth: String,
    ) {
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(scopeKey)
        synchronized(lock) {
            _budgets.update { current ->
                PassbookBudgetStoreMutations.removeBudgetConfig(current, canonicalScopeKey, yearMonth)
            }
        }
    }

    override fun clearBudgetsForScope(scopeKey: String) {
        val canonicalScopeKey = PassbookBudgetStoreMutations.canonicalScopeKeyIfNotBlankOrNull(scopeKey) ?: return
        synchronized(lock) {
            _budgets.update { current ->
                PassbookBudgetStoreMutations.removeBudgetConfigsForScope(current, canonicalScopeKey)
            }
            _warningThresholdsByScope.update { current -> current - canonicalScopeKey }
        }
    }

    override fun dismissAlert(
        scopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
        dismissedYearMonth: String?,
    ) {
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(scopeKey)
        val normalizedDismissedYearMonth =
            PassbookBudgetStoreMutations.normalizeDismissedYearMonth(yearMonth, dismissedYearMonth)
        synchronized(lock) {
            _budgets.update { current ->
                PassbookBudgetStoreMutations.applyDismissedAlert(
                    current = current,
                    canonicalScopeKey = canonicalScopeKey,
                    yearMonth = yearMonth,
                    level = level,
                    dismissedYearMonth = normalizedDismissedYearMonth,
                )
            }
        }
    }

    override fun setBudgetAlertNotificationsEnabled(enabled: Boolean) {
        _budgetAlertNotificationsEnabled.value = enabled
    }

    override fun setWarningThresholdPercent(
        scopeKey: String,
        thresholdPercent: Int?,
    ) {
        if (!isValidBudgetScopeKey(scopeKey)) return
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(scopeKey)
        synchronized(lock) {
            _warningThresholdsByScope.update { current ->
                updateWarningThresholdsMap(current, canonicalScopeKey, thresholdPercent)
            }
        }
    }

    override fun reallocateCategoryBudget(
        sourceScopeKey: String,
        targetScopeKey: String,
        yearMonth: String,
        amountPaise: Long,
    ): PassbookBudgetReallocationResult =
        synchronized(lock) {
            when (
                val plan =
                    PassbookBudgetReallocationPlanner.plan(
                        currentBudgets = _budgets.value,
                        sourceScopeKey = sourceScopeKey,
                        targetScopeKey = targetScopeKey,
                        yearMonth = yearMonth,
                        amountPaise = amountPaise,
                    )
            ) {
                is CategoryBudgetReallocationPlan.Invalid -> PassbookBudgetReallocationResult.InvalidInput(plan.reason)
                is CategoryBudgetReallocationPlan.Ready -> {
                    _budgets.value = plan.updatedBudgets
                    plan.result
                }
            }
        }

    fun clearAllInMemory() {
        synchronized(lock) {
            _budgets.value = emptyList()
            _budgetAlertNotificationsEnabled.value = true
            _warningThresholdsByScope.value = emptyMap()
        }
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
    private val _warningThresholdsByScope = MutableStateFlow<Map<String, Int>>(emptyMap())
    override val warningThresholdsByScope: StateFlow<Map<String, Int>> = _warningThresholdsByScope.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                _budgets.value = emptyList()
                _budgetAlertNotificationsEnabled.value = true
                _warningThresholdsByScope.value = emptyMap()
            },
        )

    init {
        coordinator.observeStream(
            flow = dao.observeAll(),
            fetchSnapshot = { dao.getAllSnapshot() },
            map = { entities -> entities.toCanonicalBudgetConfigs() },
            applyLocked = { mapped -> _budgets.value = mapped },
        )
        if (appMetadataDao != null) {
            coordinator.observeStream(
                flow = appMetadataDao.observeByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED),
                fetchSnapshot = { appMetadataDao.getByKey(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED) },
                map = { entity -> PassbookBudgetAlertKeys.isNotificationsEnabled(entity?.metadataValue) },
                applyLocked = { enabled -> _budgetAlertNotificationsEnabled.value = enabled },
            )
            coordinator.observeStream(
                flow = appMetadataDao.observeByKey(PassbookBudgetAlertKeys.WARNING_THRESHOLDS_BY_SCOPE),
                fetchSnapshot = { appMetadataDao.getByKey(PassbookBudgetAlertKeys.WARNING_THRESHOLDS_BY_SCOPE) },
                map = { entity -> PassbookBudgetAlertKeys.decodeWarningThresholds(entity?.metadataValue) },
                applyLocked = { thresholds -> _warningThresholdsByScope.value = thresholds },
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
        val config =
            PassbookBudgetStoreMutations.buildCanonicalConfigOrNull(
                scopeKey = scopeKey,
                yearMonth = yearMonth,
                limitPaise = limitPaise,
                rolloverPolicy = rolloverPolicy,
                rolloverStartYearMonth = rolloverStartYearMonth,
            ) ?: return
        coordinator.withLock {
            _budgets.value = PassbookBudgetStoreMutations.upsertBudgetConfig(_budgets.value, config)
            val entity = PassbookBudgetStoreMutations.toMonthlyBudgetEntity(config, updatedAtEpochMillis = clockMillis())
            coordinator.enqueuePersistLocked {
                dao.upsert(entity)
                deleteSupersededLegacyMerchantRows(
                    dao = dao,
                    canonicalScopeKey = config.scopeKey,
                    yearMonth = config.yearMonth,
                )
            }
        }
    }

    override fun clearBudget(
        scopeKey: String,
        yearMonth: String,
    ) {
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(scopeKey)
        coordinator.withLock {
            _budgets.value = PassbookBudgetStoreMutations.removeBudgetConfig(_budgets.value, canonicalScopeKey, yearMonth)
            coordinator.enqueuePersistLocked {
                dao.deleteBudget(scopeKey = canonicalScopeKey, yearMonth = yearMonth)
                deleteSupersededLegacyMerchantRows(
                    dao = dao,
                    canonicalScopeKey = canonicalScopeKey,
                    yearMonth = yearMonth,
                )
            }
        }
    }

    override fun clearBudgetsForScope(scopeKey: String) {
        val canonicalScopeKey = PassbookBudgetStoreMutations.canonicalScopeKeyIfNotBlankOrNull(scopeKey) ?: return
        coordinator.withLock {
            _budgets.value = PassbookBudgetStoreMutations.removeBudgetConfigsForScope(_budgets.value, canonicalScopeKey)
            val updatedThresholds = _warningThresholdsByScope.value - canonicalScopeKey
            val thresholdsChanged = updatedThresholds != _warningThresholdsByScope.value
            if (thresholdsChanged) {
                _warningThresholdsByScope.value = updatedThresholds
            }
            val now = clockMillis()
            coordinator.enqueuePersistLocked {
                dao.deleteBudgetsForScope(scopeKey = canonicalScopeKey)
                deleteSupersededLegacyMerchantRows(
                    dao = dao,
                    canonicalScopeKey = canonicalScopeKey,
                    yearMonth = null,
                )
                if (thresholdsChanged && appMetadataDao != null) {
                    appMetadataDao.upsertValue(
                        key = PassbookBudgetAlertKeys.WARNING_THRESHOLDS_BY_SCOPE,
                        value = PassbookBudgetAlertKeys.encodeWarningThresholds(updatedThresholds),
                        nowMillis = now,
                    )
                }
            }
        }
    }

    override fun dismissAlert(
        scopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
        dismissedYearMonth: String?,
    ) {
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(scopeKey)
        val normalizedDismissedYearMonth =
            PassbookBudgetStoreMutations.normalizeDismissedYearMonth(yearMonth, dismissedYearMonth)
        coordinator.withLock {
            _budgets.value =
                PassbookBudgetStoreMutations.applyDismissedAlert(
                    current = _budgets.value,
                    canonicalScopeKey = canonicalScopeKey,
                    yearMonth = yearMonth,
                    level = level,
                    dismissedYearMonth = normalizedDismissedYearMonth,
                )
            val now = clockMillis()
            coordinator.enqueuePersistLocked {
                persistDismissedAlert(
                    dao = dao,
                    canonicalScopeKey = canonicalScopeKey,
                    yearMonth = yearMonth,
                    level = level,
                    dismissedYearMonth = normalizedDismissedYearMonth,
                    updatedAtEpochMillis = now,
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

    override fun setWarningThresholdPercent(
        scopeKey: String,
        thresholdPercent: Int?,
    ) {
        if (!isValidBudgetScopeKey(scopeKey)) return
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(scopeKey)
        coordinator.withLock {
            val updated = updateWarningThresholdsMap(_warningThresholdsByScope.value, canonicalScopeKey, thresholdPercent)
            _warningThresholdsByScope.value = updated
            val metadataDao = appMetadataDao ?: return@withLock
            val now = clockMillis()
            coordinator.enqueuePersistLocked {
                metadataDao.upsertValue(
                    key = PassbookBudgetAlertKeys.WARNING_THRESHOLDS_BY_SCOPE,
                    value = PassbookBudgetAlertKeys.encodeWarningThresholds(updated),
                    nowMillis = now,
                )
            }
        }
    }

    override fun reallocateCategoryBudget(
        sourceScopeKey: String,
        targetScopeKey: String,
        yearMonth: String,
        amountPaise: Long,
    ): PassbookBudgetReallocationResult =
        coordinator.withLock {
            when (
                val plan =
                    PassbookBudgetReallocationPlanner.plan(
                        currentBudgets = _budgets.value,
                        sourceScopeKey = sourceScopeKey,
                        targetScopeKey = targetScopeKey,
                        yearMonth = yearMonth,
                        amountPaise = amountPaise,
                    )
            ) {
                is CategoryBudgetReallocationPlan.Invalid -> PassbookBudgetReallocationResult.InvalidInput(plan.reason)
                is CategoryBudgetReallocationPlan.Ready -> {
                    _budgets.value = plan.updatedBudgets
                    val now = clockMillis()
                    val entities =
                        listOf(
                            PassbookBudgetStoreMutations.toMonthlyBudgetEntity(plan.sourceConfig, updatedAtEpochMillis = now),
                            PassbookBudgetStoreMutations.toMonthlyBudgetEntity(plan.targetConfig, updatedAtEpochMillis = now),
                        )
                    coordinator.enqueuePersistLocked {
                        dao.upsertAll(entities)
                    }
                    plan.result
                }
            }
        }
}

private sealed interface CategoryBudgetReallocationPlan {
    data class Invalid(
        val reason: PassbookBudgetReallocationError,
    ) : CategoryBudgetReallocationPlan

    data class Ready(
        val sourceConfig: PassbookBudgetConfig,
        val targetConfig: PassbookBudgetConfig,
        val updatedBudgets: List<PassbookBudgetConfig>,
        val result: PassbookBudgetReallocationResult.Success,
    ) : CategoryBudgetReallocationPlan
}

private object PassbookBudgetReallocationPlanner {
    private data class ValidatedRequest(
        val canonicalSource: String,
        val canonicalTarget: String,
        val normalizedYearMonth: String,
        val amountPaise: Long,
    )

    @Suppress("ReturnCount")
    fun plan(
        currentBudgets: List<PassbookBudgetConfig>,
        sourceScopeKey: String,
        targetScopeKey: String,
        yearMonth: String,
        amountPaise: Long,
    ): CategoryBudgetReallocationPlan {
        val request =
            validateRequest(sourceScopeKey, targetScopeKey, yearMonth, amountPaise)
                ?: return CategoryBudgetReallocationPlan.Invalid(
                    classifyRequestError(sourceScopeKey, targetScopeKey, yearMonth),
                )
        val sourceEffective =
            resolveEffectiveScopeConfig(currentBudgets, request.canonicalSource, request.normalizedYearMonth)
                ?: return CategoryBudgetReallocationPlan.Invalid(PassbookBudgetReallocationError.MISSING_SOURCE_BUDGET)
        val newSourceLimitPaise = sourceEffective.limitPaise - request.amountPaise
        if (newSourceLimitPaise <= 0L) {
            return CategoryBudgetReallocationPlan.Invalid(PassbookBudgetReallocationError.SOURCE_LIMIT_NOT_POSITIVE)
        }
        val targetEffective =
            resolveEffectiveScopeConfig(currentBudgets, request.canonicalTarget, request.normalizedYearMonth)
        val targetBaseLimitPaise = targetEffective?.limitPaise ?: 0L
        if (request.amountPaise > PASSBOOK_BUDGET_MAX_LIMIT_PAISE - targetBaseLimitPaise) {
            return CategoryBudgetReallocationPlan.Invalid(PassbookBudgetReallocationError.TARGET_LIMIT_EXCEEDS_MAX)
        }
        return buildReadyPlan(
            currentBudgets = currentBudgets,
            request = request,
            sourceEffective = sourceEffective,
            targetEffective = targetEffective,
            newSourceLimitPaise = newSourceLimitPaise,
            newTargetLimitPaise = targetBaseLimitPaise + request.amountPaise,
        )
    }

    private fun validateRequest(
        sourceScopeKey: String,
        targetScopeKey: String,
        yearMonth: String,
        amountPaise: Long,
    ): ValidatedRequest? {
        val normalizedYearMonth = yearMonth.trim()
        val trimmedSource = sourceScopeKey.trim()
        val trimmedTarget = targetScopeKey.trim()
        if (normalizedYearMonth.isEmpty() || amountPaise <= 0L) return null
        if (!isValidCategoryBudgetScopeKey(trimmedSource) || !isValidCategoryBudgetScopeKey(trimmedTarget)) {
            return null
        }
        val canonicalSource = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(trimmedSource)
        val canonicalTarget = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(trimmedTarget)
        if (canonicalSource == canonicalTarget) return null
        return ValidatedRequest(canonicalSource, canonicalTarget, normalizedYearMonth, amountPaise)
    }

    private fun classifyRequestError(
        sourceScopeKey: String,
        targetScopeKey: String,
        yearMonth: String,
    ): PassbookBudgetReallocationError {
        val trimmedSource = sourceScopeKey.trim()
        val trimmedTarget = targetScopeKey.trim()
        return when {
            yearMonth.trim().isEmpty() -> PassbookBudgetReallocationError.BLANK_YEAR_MONTH
            !isValidCategoryBudgetScopeKey(trimmedSource) || !isValidCategoryBudgetScopeKey(trimmedTarget) ->
                PassbookBudgetReallocationError.INVALID_SCOPE
            PassbookMonthlyBudgetEntity.canonicalizeScopeKey(trimmedSource) ==
                PassbookMonthlyBudgetEntity.canonicalizeScopeKey(trimmedTarget) ->
                PassbookBudgetReallocationError.SAME_SOURCE_AND_TARGET
            else -> PassbookBudgetReallocationError.NON_POSITIVE_AMOUNT
        }
    }

    @Suppress("LongParameterList")
    private fun buildReadyPlan(
        currentBudgets: List<PassbookBudgetConfig>,
        request: ValidatedRequest,
        sourceEffective: PassbookBudgetConfig,
        targetEffective: PassbookBudgetConfig?,
        newSourceLimitPaise: Long,
        newTargetLimitPaise: Long,
    ): CategoryBudgetReallocationPlan.Ready {
        val updatedSource =
            buildMonthOverrideConfig(
                canonicalScopeKey = request.canonicalSource,
                yearMonth = request.normalizedYearMonth,
                newLimitPaise = newSourceLimitPaise,
                existing = sourceEffective,
            )
        val updatedTarget =
            buildMonthOverrideConfig(
                canonicalScopeKey = request.canonicalTarget,
                yearMonth = request.normalizedYearMonth,
                newLimitPaise = newTargetLimitPaise,
                existing = targetEffective,
            )
        val filtered =
            currentBudgets.filterNot { cfg ->
                val cfgScope = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(cfg.scopeKey)
                cfg.yearMonth == request.normalizedYearMonth &&
                    (cfgScope == request.canonicalSource || cfgScope == request.canonicalTarget)
            }
        return CategoryBudgetReallocationPlan.Ready(
            sourceConfig = updatedSource,
            targetConfig = updatedTarget,
            updatedBudgets = filtered + updatedSource + updatedTarget,
            result =
                PassbookBudgetReallocationResult.Success(
                    sourceScopeKey = request.canonicalSource,
                    targetScopeKey = request.canonicalTarget,
                    yearMonth = request.normalizedYearMonth,
                    amountPaise = request.amountPaise,
                    newSourceLimitPaise = newSourceLimitPaise,
                    newTargetLimitPaise = newTargetLimitPaise,
                ),
        )
    }

    private fun isValidCategoryBudgetScopeKey(scopeKey: String): Boolean {
        if (!scopeKey.startsWith(PassbookMonthlyBudgetEntity.CATEGORY_SCOPE_PREFIX)) return false
        val rawCategory = scopeKey.removePrefix(PassbookMonthlyBudgetEntity.CATEGORY_SCOPE_PREFIX)
        return PassbookCategoryKey.fromPersistedOrNull(rawCategory) != null
    }

    private fun resolveEffectiveScopeConfig(
        budgets: List<PassbookBudgetConfig>,
        canonicalScopeKey: String,
        yearMonth: String,
    ): PassbookBudgetConfig? {
        var recurring: PassbookBudgetConfig? = null
        var monthOverride: PassbookBudgetConfig? = null
        for (budget in budgets) {
            if (budget.limitPaise <= 0L) continue
            if (PassbookMonthlyBudgetEntity.canonicalizeScopeKey(budget.scopeKey) != canonicalScopeKey) continue
            when (budget.yearMonth) {
                yearMonth -> monthOverride = budget
                PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH -> recurring = budget
            }
        }
        return monthOverride ?: recurring
    }

    private fun buildMonthOverrideConfig(
        canonicalScopeKey: String,
        yearMonth: String,
        newLimitPaise: Long,
        existing: PassbookBudgetConfig?,
    ): PassbookBudgetConfig {
        val policy = existing?.rolloverPolicy ?: BudgetRolloverPolicy.NONE
        val normalizedRolloverStart =
            if (policy.isEnabled) {
                existing?.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return PassbookBudgetConfig(
            scopeKey = canonicalScopeKey,
            yearMonth = yearMonth,
            limitPaise = newLimitPaise,
            dismissedAlertLevel = null,
            dismissedYearMonth = null,
            rolloverPolicy = policy,
            rolloverStartYearMonth = normalizedRolloverStart,
        )
    }
}

private object PassbookBudgetStoreMutations {
    fun buildCanonicalConfigOrNull(
        scopeKey: String,
        yearMonth: String,
        limitPaise: Long,
        rolloverPolicy: BudgetRolloverPolicy,
        rolloverStartYearMonth: String?,
    ): PassbookBudgetConfig? {
        if (!isValidBudgetScopeKey(scopeKey) || limitPaise <= 0L) return null
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(scopeKey)
        val normalizedRolloverStart =
            if (rolloverPolicy.isEnabled) {
                rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return PassbookBudgetConfig(
            scopeKey = canonicalScopeKey,
            yearMonth = yearMonth,
            limitPaise = limitPaise,
            dismissedAlertLevel = null,
            dismissedYearMonth = null,
            rolloverPolicy = rolloverPolicy,
            rolloverStartYearMonth = normalizedRolloverStart,
        )
    }

    fun upsertBudgetConfig(
        current: List<PassbookBudgetConfig>,
        config: PassbookBudgetConfig,
    ): List<PassbookBudgetConfig> = removeBudgetConfig(current, config.scopeKey, config.yearMonth) + config

    fun removeBudgetConfig(
        current: List<PassbookBudgetConfig>,
        canonicalScopeKey: String,
        yearMonth: String,
    ): List<PassbookBudgetConfig> =
        current.filterNot {
            PassbookMonthlyBudgetEntity.canonicalizeScopeKey(it.scopeKey) == canonicalScopeKey &&
                it.yearMonth == yearMonth
        }

    fun canonicalScopeKeyIfNotBlankOrNull(scopeKey: String): String? =
        if (scopeKey.isBlank()) null else PassbookMonthlyBudgetEntity.canonicalizeScopeKey(scopeKey)

    fun removeBudgetConfigsForScope(
        current: List<PassbookBudgetConfig>,
        canonicalScopeKey: String,
    ): List<PassbookBudgetConfig> =
        current.filterNot {
            PassbookMonthlyBudgetEntity.canonicalizeScopeKey(it.scopeKey) == canonicalScopeKey
        }

    fun normalizeDismissedYearMonth(
        yearMonth: String,
        dismissedYearMonth: String?,
    ): String? =
        dismissedYearMonth?.trim()?.takeIf { it.isNotEmpty() }
            ?: yearMonth.trim().takeIf { it.isNotEmpty() }

    fun applyDismissedAlert(
        current: List<PassbookBudgetConfig>,
        canonicalScopeKey: String,
        yearMonth: String,
        level: BudgetAlertLevel,
        dismissedYearMonth: String?,
    ): List<PassbookBudgetConfig> =
        current.map { cfg ->
            if (PassbookMonthlyBudgetEntity.canonicalizeScopeKey(cfg.scopeKey) == canonicalScopeKey &&
                cfg.yearMonth == yearMonth
            ) {
                cfg.copy(
                    scopeKey = canonicalScopeKey,
                    dismissedAlertLevel = level,
                    dismissedYearMonth = dismissedYearMonth,
                )
            } else {
                cfg
            }
        }

    fun toMonthlyBudgetEntity(
        config: PassbookBudgetConfig,
        updatedAtEpochMillis: Long,
    ): PassbookMonthlyBudgetEntity =
        PassbookMonthlyBudgetEntity(
            scopeKey = config.scopeKey,
            yearMonth = config.yearMonth,
            limitPaise = config.limitPaise,
            dismissedAlertLevel = config.dismissedAlertLevel?.name,
            updatedAtEpochMillis = updatedAtEpochMillis,
            dismissedYearMonth = config.dismissedYearMonth,
            rolloverPolicy = config.rolloverPolicy.name,
            rolloverStartYearMonth = config.rolloverStartYearMonth,
        )
}

private fun updateWarningThresholdsMap(
    current: Map<String, Int>,
    canonicalScopeKey: String,
    thresholdPercent: Int?,
): Map<String, Int> {
    val normalized =
        thresholdPercent?.takeIf {
            it in
                PassbookBudgetCalculator.MIN_WARNING_THRESHOLD_PERCENT..PassbookBudgetCalculator.MAX_WARNING_THRESHOLD_PERCENT
        }
    return if (normalized == null || normalized == PassbookBudgetCalculator.DEFAULT_WARNING_THRESHOLD_PERCENT) {
        current - canonicalScopeKey
    } else {
        current + (canonicalScopeKey to normalized)
    }
}

private fun Map<String, Int>.canonicalizeWarningThresholds(): Map<String, Int> {
    val result = LinkedHashMap<String, Int>(size)
    for ((scopeKey, percent) in this) {
        if (!isValidBudgetScopeKey(scopeKey)) continue
        if (percent in
            PassbookBudgetCalculator.MIN_WARNING_THRESHOLD_PERCENT..PassbookBudgetCalculator.MAX_WARNING_THRESHOLD_PERCENT &&
            percent != PassbookBudgetCalculator.DEFAULT_WARNING_THRESHOLD_PERCENT
        ) {
            result[PassbookMonthlyBudgetEntity.canonicalizeScopeKey(scopeKey)] = percent
        }
    }
    return result
}

private fun isValidBudgetScopeKey(scopeKey: String): Boolean {
    if (scopeKey.isBlank()) return false
    if (scopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX)) {
        return PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull(scopeKey) != null
    }
    return true
}

internal fun List<PassbookMonthlyBudgetEntity>.toCanonicalBudgetConfigs(): List<PassbookBudgetConfig> {
    val winnersByKey = LinkedHashMap<Pair<String, String>, PassbookMonthlyBudgetEntity>()
    for (entity in this) {
        if (entity.scopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX) &&
            PassbookMonthlyBudgetEntity.merchantKeyFromScopeOrNull(entity.scopeKey) == null
        ) {
            continue
        }
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(entity.scopeKey)
        val key = canonicalScopeKey to entity.yearMonth
        val existing = winnersByKey[key]
        if (existing == null || isNewerBudgetEntity(candidate = entity, current = existing, canonicalScopeKey = canonicalScopeKey)) {
            winnersByKey[key] = entity
        }
    }
    return winnersByKey.entries.map { (key, entity) ->
        val (canonicalScopeKey, _) = key
        val policy = BudgetRolloverPolicy.fromPersistedNameOrDefault(entity.rolloverPolicy)
        PassbookBudgetConfig(
            scopeKey = canonicalScopeKey,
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
}

private fun List<PassbookBudgetConfig>.canonicalizeBudgetConfigs(): List<PassbookBudgetConfig> {
    val deduped = LinkedHashMap<Pair<String, String>, PassbookBudgetConfig>()
    for (config in this) {
        if (!isValidBudgetScopeKey(config.scopeKey)) continue
        val canonicalScopeKey = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(config.scopeKey)
        val canonicalConfig =
            if (canonicalScopeKey == config.scopeKey) config else config.copy(scopeKey = canonicalScopeKey)
        deduped[canonicalScopeKey to config.yearMonth] = canonicalConfig
    }
    return deduped.values.toList()
}

private fun isNewerBudgetEntity(
    candidate: PassbookMonthlyBudgetEntity,
    current: PassbookMonthlyBudgetEntity,
    canonicalScopeKey: String,
): Boolean =
    when {
        candidate.updatedAtEpochMillis != current.updatedAtEpochMillis ->
            candidate.updatedAtEpochMillis > current.updatedAtEpochMillis
        candidate.scopeKey == canonicalScopeKey && current.scopeKey != canonicalScopeKey -> true
        else -> false
    }

private suspend fun deleteSupersededLegacyMerchantRows(
    dao: PassbookMonthlyBudgetDao,
    canonicalScopeKey: String,
    yearMonth: String?,
) {
    if (!canonicalScopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX)) return
    val matchingLegacyRows =
        dao.getAllSnapshot().filter { row ->
            row.scopeKey != canonicalScopeKey &&
                PassbookMonthlyBudgetEntity.canonicalizeScopeKey(row.scopeKey) == canonicalScopeKey &&
                (yearMonth == null || row.yearMonth == yearMonth)
        }
    if (yearMonth == null) {
        matchingLegacyRows.map { it.scopeKey }.distinct().forEach { legacyScopeKey ->
            dao.deleteBudgetsForScope(scopeKey = legacyScopeKey)
        }
    } else {
        matchingLegacyRows.forEach { legacyRow ->
            dao.deleteBudget(scopeKey = legacyRow.scopeKey, yearMonth = yearMonth)
        }
    }
}

@Suppress("LongParameterList")
private suspend fun persistDismissedAlert(
    dao: PassbookMonthlyBudgetDao,
    canonicalScopeKey: String,
    yearMonth: String,
    level: BudgetAlertLevel,
    dismissedYearMonth: String?,
    updatedAtEpochMillis: Long,
) {
    if (!canonicalScopeKey.startsWith(PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX)) {
        dao.updateDismissedAlertLevel(
            scopeKey = canonicalScopeKey,
            yearMonth = yearMonth,
            dismissedAlertLevel = level.name,
            updatedAtEpochMillis = updatedAtEpochMillis,
            dismissedYearMonth = dismissedYearMonth,
        )
        return
    }
    val matchingRows =
        dao.getAllSnapshot().filter { row ->
            row.yearMonth == yearMonth &&
                PassbookMonthlyBudgetEntity.canonicalizeScopeKey(row.scopeKey) == canonicalScopeKey
        }
    var winner: PassbookMonthlyBudgetEntity? = null
    for (row in matchingRows) {
        val currentWinner = winner
        if (currentWinner == null || isNewerBudgetEntity(row, currentWinner, canonicalScopeKey)) {
            winner = row
        }
    }
    if (winner == null) {
        dao.updateDismissedAlertLevel(
            scopeKey = canonicalScopeKey,
            yearMonth = yearMonth,
            dismissedAlertLevel = level.name,
            updatedAtEpochMillis = updatedAtEpochMillis,
            dismissedYearMonth = dismissedYearMonth,
        )
        return
    }
    dao.upsert(
        winner.copy(
            scopeKey = canonicalScopeKey,
            dismissedAlertLevel = level.name,
            dismissedYearMonth = dismissedYearMonth,
            updatedAtEpochMillis = updatedAtEpochMillis,
        ),
    )
    matchingRows
        .filter { it.scopeKey != canonicalScopeKey }
        .forEach { legacyRow ->
            dao.deleteBudget(scopeKey = legacyRow.scopeKey, yearMonth = yearMonth)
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
