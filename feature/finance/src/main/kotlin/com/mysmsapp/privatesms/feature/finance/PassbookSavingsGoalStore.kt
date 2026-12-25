package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalContributionEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalDao
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalEntity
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
 * Local-only persistence for Passbook savings goals and contribution logs stored inside
 * SQLCipher (`passbook_savings_goals` and `passbook_savings_goal_contributions`).
 */
interface PassbookSavingsGoalStore {
    val goals: StateFlow<List<PassbookSavingsGoal>>
    val contributions: StateFlow<List<PassbookSavingsGoalContribution>>

    fun createGoal(
        name: String,
        targetAmountPaise: Long,
        currencyCode: String = "INR",
        targetDateEpochMillis: Long? = null,
        note: String? = null,
    ): PassbookSavingsGoal?

    @Suppress("LongParameterList")
    fun updateGoal(
        goalId: String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String = "INR",
        targetDateEpochMillis: Long? = null,
        note: String? = null,
    ): Boolean

    fun setGoalArchived(
        goalId: String,
        archived: Boolean,
    ): Boolean

    fun deleteGoal(goalId: String): Boolean

    fun logContribution(
        goalId: String,
        amountPaise: Long,
        note: String? = null,
        occurredAtEpochMillis: Long? = null,
    ): PassbookSavingsGoalContribution?

    fun deleteContribution(contributionId: String): Boolean
}

class InMemoryPassbookSavingsGoalStore(
    initialGoals: List<PassbookSavingsGoal> = emptyList(),
    initialContributions: List<PassbookSavingsGoalContribution> = emptyList(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : PassbookSavingsGoalStore {
    private val _goals = MutableStateFlow(initialGoals.sortedGoals())
    override val goals: StateFlow<List<PassbookSavingsGoal>> = _goals.asStateFlow()

    private val _contributions = MutableStateFlow(initialContributions.sortedContributions())
    override val contributions: StateFlow<List<PassbookSavingsGoalContribution>> = _contributions.asStateFlow()

    override fun createGoal(
        name: String,
        targetAmountPaise: Long,
        currencyCode: String,
        targetDateEpochMillis: Long?,
        note: String?,
    ): PassbookSavingsGoal? {
        val sanitizedName = PassbookSavingsGoalCalculator.sanitizeName(name)
        if (sanitizedName.isEmpty() || targetAmountPaise <= 0L) return null
        val now = clockMillis()
        val goal =
            PassbookSavingsGoal(
                goalId = "goal_${idGenerator()}",
                name = sanitizedName,
                targetAmountPaise = targetAmountPaise,
                currencyCode = PassbookSavingsGoalCalculator.normalizeCurrencyCode(currencyCode),
                targetDateEpochMillis = targetDateEpochMillis,
                note = PassbookSavingsGoalCalculator.sanitizeNote(note),
                isArchived = false,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        _goals.update { current -> (current + goal).sortedGoals() }
        return goal
    }

    override fun updateGoal(
        goalId: String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String,
        targetDateEpochMillis: Long?,
        note: String?,
    ): Boolean {
        val normalizedId = goalId.trim()
        val sanitizedName = PassbookSavingsGoalCalculator.sanitizeName(name)
        if (normalizedId.isEmpty() || sanitizedName.isEmpty() || targetAmountPaise <= 0L) return false
        val existing = _goals.value.firstOrNull { it.goalId == normalizedId } ?: return false
        val updated =
            existing.copy(
                name = sanitizedName,
                targetAmountPaise = targetAmountPaise,
                currencyCode = PassbookSavingsGoalCalculator.normalizeCurrencyCode(currencyCode),
                targetDateEpochMillis = targetDateEpochMillis,
                note = PassbookSavingsGoalCalculator.sanitizeNote(note),
                updatedAtEpochMillis = clockMillis(),
            )
        _goals.update { current ->
            (current.filterNot { it.goalId == normalizedId } + updated).sortedGoals()
        }
        return true
    }

    override fun setGoalArchived(
        goalId: String,
        archived: Boolean,
    ): Boolean {
        val normalizedId = goalId.trim()
        if (normalizedId.isEmpty()) return false
        val existing = _goals.value.firstOrNull { it.goalId == normalizedId } ?: return false
        val updated =
            existing.copy(
                isArchived = archived,
                updatedAtEpochMillis = clockMillis(),
            )
        _goals.update { current ->
            (current.filterNot { it.goalId == normalizedId } + updated).sortedGoals()
        }
        return true
    }

    override fun deleteGoal(goalId: String): Boolean {
        val normalizedId = goalId.trim()
        if (normalizedId.isEmpty()) return false
        if (_goals.value.none { it.goalId == normalizedId }) return false
        _goals.update { current -> current.filterNot { it.goalId == normalizedId } }
        _contributions.update { current -> current.filterNot { it.goalId == normalizedId } }
        return true
    }

    override fun logContribution(
        goalId: String,
        amountPaise: Long,
        note: String?,
        occurredAtEpochMillis: Long?,
    ): PassbookSavingsGoalContribution? {
        val normalizedGoalId = goalId.trim()
        if (normalizedGoalId.isEmpty() || amountPaise == 0L) return null
        val goal = _goals.value.firstOrNull { it.goalId == normalizedGoalId } ?: return null
        val now = clockMillis()
        val contribution =
            PassbookSavingsGoalContribution(
                contributionId = "contrib_${idGenerator()}",
                goalId = normalizedGoalId,
                amountPaise = amountPaise,
                note = PassbookSavingsGoalCalculator.sanitizeNote(note),
                occurredAtEpochMillis = occurredAtEpochMillis ?: now,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        _contributions.update { current -> (current + contribution).sortedContributions() }
        _goals.update { current ->
            (current.filterNot { it.goalId == normalizedGoalId } + goal.copy(updatedAtEpochMillis = now)).sortedGoals()
        }
        return contribution
    }

    override fun deleteContribution(contributionId: String): Boolean {
        val normalizedId = contributionId.trim()
        if (normalizedId.isEmpty()) return false
        if (_contributions.value.none { it.contributionId == normalizedId }) return false
        _contributions.update { current -> current.filterNot { it.contributionId == normalizedId } }
        return true
    }

    fun clearAllInMemory() {
        _goals.value = emptyList()
        _contributions.value = emptyList()
    }
}

class RoomPassbookSavingsGoalStore(
    private val dao: PassbookSavingsGoalDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : PassbookSavingsGoalStore {
    private val _goals = MutableStateFlow<List<PassbookSavingsGoal>>(emptyList())
    override val goals: StateFlow<List<PassbookSavingsGoal>> = _goals.asStateFlow()

    private val _contributions = MutableStateFlow<List<PassbookSavingsGoalContribution>>(emptyList())
    override val contributions: StateFlow<List<PassbookSavingsGoalContribution>> = _contributions.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                _goals.value = emptyList()
                _contributions.value = emptyList()
            },
        )

    init {
        coordinator.observeStream(
            flow = dao.observeAllGoals(),
            fetchSnapshot = { dao.getAllGoalsSnapshot() },
            map = { entities -> entities.map { it.toDomain() }.sortedGoals() },
            applyLocked = { mapped -> _goals.value = mapped },
        )
        coordinator.observeStream(
            flow = dao.observeAllContributions(),
            fetchSnapshot = { dao.getAllContributionsSnapshot() },
            map = { entities -> entities.map { it.toDomain() }.sortedContributions() },
            applyLocked = { mapped -> _contributions.value = mapped },
        )
    }

    internal suspend fun awaitPendingWrites() {
        coordinator.awaitPendingWrites()
    }

    override fun createGoal(
        name: String,
        targetAmountPaise: Long,
        currencyCode: String,
        targetDateEpochMillis: Long?,
        note: String?,
    ): PassbookSavingsGoal? {
        val sanitizedName = PassbookSavingsGoalCalculator.sanitizeName(name)
        if (sanitizedName.isEmpty() || targetAmountPaise <= 0L) return null
        return coordinator.withLock {
            val now = clockMillis()
            val goal =
                PassbookSavingsGoal(
                    goalId = "goal_${idGenerator()}",
                    name = sanitizedName,
                    targetAmountPaise = targetAmountPaise,
                    currencyCode = PassbookSavingsGoalCalculator.normalizeCurrencyCode(currencyCode),
                    targetDateEpochMillis = targetDateEpochMillis,
                    note = PassbookSavingsGoalCalculator.sanitizeNote(note),
                    isArchived = false,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            _goals.value = (_goals.value + goal).sortedGoals()
            val entity = goal.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertGoal(entity)
            }
            goal
        }
    }

    override fun updateGoal(
        goalId: String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String,
        targetDateEpochMillis: Long?,
        note: String?,
    ): Boolean {
        val normalizedId = goalId.trim()
        val sanitizedName = PassbookSavingsGoalCalculator.sanitizeName(name)
        if (normalizedId.isEmpty() || sanitizedName.isEmpty() || targetAmountPaise <= 0L) return false
        return coordinator.withLock {
            val existing = _goals.value.firstOrNull { it.goalId == normalizedId } ?: return@withLock false
            val updated =
                existing.copy(
                    name = sanitizedName,
                    targetAmountPaise = targetAmountPaise,
                    currencyCode = PassbookSavingsGoalCalculator.normalizeCurrencyCode(currencyCode),
                    targetDateEpochMillis = targetDateEpochMillis,
                    note = PassbookSavingsGoalCalculator.sanitizeNote(note),
                    updatedAtEpochMillis = clockMillis(),
                )
            _goals.value = (_goals.value.filterNot { it.goalId == normalizedId } + updated).sortedGoals()
            val entity = updated.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertGoal(entity)
            }
            true
        }
    }

    override fun setGoalArchived(
        goalId: String,
        archived: Boolean,
    ): Boolean {
        val normalizedId = goalId.trim()
        if (normalizedId.isEmpty()) return false
        return coordinator.withLock {
            val existing = _goals.value.firstOrNull { it.goalId == normalizedId } ?: return@withLock false
            val updated =
                existing.copy(
                    isArchived = archived,
                    updatedAtEpochMillis = clockMillis(),
                )
            _goals.value = (_goals.value.filterNot { it.goalId == normalizedId } + updated).sortedGoals()
            val entity = updated.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertGoal(entity)
            }
            true
        }
    }

    override fun deleteGoal(goalId: String): Boolean {
        val normalizedId = goalId.trim()
        if (normalizedId.isEmpty()) return false
        return coordinator.withLock {
            if (_goals.value.none { it.goalId == normalizedId }) return@withLock false
            _goals.value = _goals.value.filterNot { it.goalId == normalizedId }
            _contributions.value = _contributions.value.filterNot { it.goalId == normalizedId }
            coordinator.enqueuePersistLocked {
                dao.deleteGoalById(normalizedId)
            }
            true
        }
    }

    override fun logContribution(
        goalId: String,
        amountPaise: Long,
        note: String?,
        occurredAtEpochMillis: Long?,
    ): PassbookSavingsGoalContribution? {
        val normalizedGoalId = goalId.trim()
        if (normalizedGoalId.isEmpty() || amountPaise == 0L) return null
        return coordinator.withLock {
            val goal = _goals.value.firstOrNull { it.goalId == normalizedGoalId } ?: return@withLock null
            val now = clockMillis()
            val contribution =
                PassbookSavingsGoalContribution(
                    contributionId = "contrib_${idGenerator()}",
                    goalId = normalizedGoalId,
                    amountPaise = amountPaise,
                    note = PassbookSavingsGoalCalculator.sanitizeNote(note),
                    occurredAtEpochMillis = occurredAtEpochMillis ?: now,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            val updatedGoal = goal.copy(updatedAtEpochMillis = now)
            _contributions.value = (_contributions.value + contribution).sortedContributions()
            _goals.value = (_goals.value.filterNot { it.goalId == normalizedGoalId } + updatedGoal).sortedGoals()
            val goalEntity = updatedGoal.toEntity()
            val contributionEntity = contribution.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertGoal(goalEntity)
                dao.upsertContribution(contributionEntity)
            }
            contribution
        }
    }

    override fun deleteContribution(contributionId: String): Boolean {
        val normalizedId = contributionId.trim()
        if (normalizedId.isEmpty()) return false
        return coordinator.withLock {
            if (_contributions.value.none { it.contributionId == normalizedId }) return@withLock false
            _contributions.value = _contributions.value.filterNot { it.contributionId == normalizedId }
            coordinator.enqueuePersistLocked {
                dao.deleteContributionById(normalizedId)
            }
            true
        }
    }
}

private fun List<PassbookSavingsGoal>.sortedGoals(): List<PassbookSavingsGoal> =
    sortedWith(
        compareBy<PassbookSavingsGoal> { it.isArchived }
            .thenByDescending { it.updatedAtEpochMillis }
            .thenBy { it.goalId },
    )

private fun List<PassbookSavingsGoalContribution>.sortedContributions(): List<PassbookSavingsGoalContribution> =
    sortedWith(
        compareByDescending<PassbookSavingsGoalContribution> { it.occurredAtEpochMillis }
            .thenByDescending { it.updatedAtEpochMillis }
            .thenBy { it.contributionId },
    )

private fun PassbookSavingsGoalEntity.toDomain(): PassbookSavingsGoal =
    PassbookSavingsGoal(
        goalId = goalId,
        name = PassbookSavingsGoalCalculator.sanitizeName(name),
        targetAmountPaise = targetAmountPaise.coerceAtLeast(1L),
        currencyCode = PassbookSavingsGoalCalculator.normalizeCurrencyCode(currencyCode),
        targetDateEpochMillis = targetDateEpochMillis,
        note = PassbookSavingsGoalCalculator.sanitizeNote(note),
        isArchived = isArchived,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

private fun PassbookSavingsGoal.toEntity(): PassbookSavingsGoalEntity =
    PassbookSavingsGoalEntity(
        goalId = goalId,
        name = name,
        targetAmountPaise = targetAmountPaise,
        currencyCode = currencyCode,
        targetDateEpochMillis = targetDateEpochMillis,
        note = note,
        isArchived = isArchived,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

private fun PassbookSavingsGoalContributionEntity.toDomain(): PassbookSavingsGoalContribution =
    PassbookSavingsGoalContribution(
        contributionId = contributionId,
        goalId = goalId,
        amountPaise = amountPaise,
        note = PassbookSavingsGoalCalculator.sanitizeNote(note),
        occurredAtEpochMillis = occurredAtEpochMillis,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

private fun PassbookSavingsGoalContribution.toEntity(): PassbookSavingsGoalContributionEntity =
    PassbookSavingsGoalContributionEntity(
        contributionId = contributionId,
        goalId = goalId,
        amountPaise = amountPaise,
        note = note,
        occurredAtEpochMillis = occurredAtEpochMillis,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

internal object PassbookSavingsGoalStoreRegistry :
    PassbookStoreRegistry<PassbookSavingsGoalStore>(
        createFallback = { InMemoryPassbookSavingsGoalStore() },
        onEraseFallback = { store -> (store as? InMemoryPassbookSavingsGoalStore)?.clearAllInMemory() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookSavingsGoalModule {
    @Provides
    @Singleton
    fun providePassbookSavingsGoalStore(
        @ApplicationContext context: Context,
        dao: PassbookSavingsGoalDao,
    ): PassbookSavingsGoalStore =
        RoomPassbookSavingsGoalStore(dao = dao).also { store ->
            PassbookSavingsGoalStoreRegistry.register(context, store)
        }
}
