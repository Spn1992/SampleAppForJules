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
        currencyCode: String? = null,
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
        val transition =
            PassbookSavingsGoalStateTransitions.createGoal(
                goals = _goals.value,
                contributions = _contributions.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                name = name,
                targetAmountPaise = targetAmountPaise,
                currencyCode = currencyCode,
                targetDateEpochMillis = targetDateEpochMillis,
                note = note,
            )
        if (transition.value != null) {
            _goals.value = transition.goals
        }
        return transition.value
    }

    override fun updateGoal(
        goalId: String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String?,
        targetDateEpochMillis: Long?,
        note: String?,
    ): Boolean {
        val transition =
            PassbookSavingsGoalStateTransitions.updateGoal(
                goals = _goals.value,
                contributions = _contributions.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                goalId = goalId,
                name = name,
                targetAmountPaise = targetAmountPaise,
                currencyCode = currencyCode,
                targetDateEpochMillis = targetDateEpochMillis,
                note = note,
            )
        if (transition.value) {
            _goals.value = transition.goals
        }
        return transition.value
    }

    override fun setGoalArchived(
        goalId: String,
        archived: Boolean,
    ): Boolean {
        val transition =
            PassbookSavingsGoalStateTransitions.setGoalArchived(
                goals = _goals.value,
                contributions = _contributions.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                goalId = goalId,
                archived = archived,
            )
        if (transition.value) {
            _goals.value = transition.goals
        }
        return transition.value
    }

    override fun deleteGoal(goalId: String): Boolean {
        val transition =
            PassbookSavingsGoalStateTransitions.deleteGoal(
                goals = _goals.value,
                contributions = _contributions.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                goalId = goalId,
            )
        if (transition.value) {
            _goals.value = transition.goals
            _contributions.value = transition.contributions
        }
        return transition.value
    }

    override fun logContribution(
        goalId: String,
        amountPaise: Long,
        note: String?,
        occurredAtEpochMillis: Long?,
    ): PassbookSavingsGoalContribution? {
        val transition =
            PassbookSavingsGoalStateTransitions.logContribution(
                goals = _goals.value,
                contributions = _contributions.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                goalId = goalId,
                amountPaise = amountPaise,
                note = note,
                occurredAtEpochMillis = occurredAtEpochMillis,
            )
        if (transition.value != null) {
            _contributions.value = transition.contributions
            _goals.value = transition.goals
        }
        return transition.value
    }

    override fun deleteContribution(contributionId: String): Boolean {
        val transition =
            PassbookSavingsGoalStateTransitions.deleteContribution(
                goals = _goals.value,
                contributions = _contributions.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                contributionId = contributionId,
            )
        if (transition.value) {
            _contributions.value = transition.contributions
        }
        return transition.value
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
        if (PassbookSavingsGoalStateTransitions.parseCreateGoalName(name, targetAmountPaise) == null) {
            return null
        }
        return coordinator.withLock {
            val transition =
                PassbookSavingsGoalStateTransitions.createGoal(
                    goals = _goals.value,
                    contributions = _contributions.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    name = name,
                    targetAmountPaise = targetAmountPaise,
                    currencyCode = currencyCode,
                    targetDateEpochMillis = targetDateEpochMillis,
                    note = note,
                )
            val createdGoal = transition.affectedGoal ?: return@withLock null
            _goals.value = transition.goals
            val entity = createdGoal.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertGoal(entity)
            }
            transition.value
        }
    }

    override fun updateGoal(
        goalId: String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String?,
        targetDateEpochMillis: Long?,
        note: String?,
    ): Boolean {
        if (PassbookSavingsGoalStateTransitions.parseUpdateGoalInput(goalId, name, targetAmountPaise) == null) {
            return false
        }
        return coordinator.withLock {
            val transition =
                PassbookSavingsGoalStateTransitions.updateGoal(
                    goals = _goals.value,
                    contributions = _contributions.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    goalId = goalId,
                    name = name,
                    targetAmountPaise = targetAmountPaise,
                    currencyCode = currencyCode,
                    targetDateEpochMillis = targetDateEpochMillis,
                    note = note,
                )
            val updatedGoal = transition.affectedGoal ?: return@withLock false
            _goals.value = transition.goals
            val entity = updatedGoal.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertGoal(entity)
            }
            transition.value
        }
    }

    override fun setGoalArchived(
        goalId: String,
        archived: Boolean,
    ): Boolean {
        if (goalId.trim().isEmpty()) return false
        return coordinator.withLock {
            val transition =
                PassbookSavingsGoalStateTransitions.setGoalArchived(
                    goals = _goals.value,
                    contributions = _contributions.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    goalId = goalId,
                    archived = archived,
                )
            val updatedGoal = transition.affectedGoal ?: return@withLock false
            _goals.value = transition.goals
            val entity = updatedGoal.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertGoal(entity)
            }
            transition.value
        }
    }

    override fun deleteGoal(goalId: String): Boolean {
        if (goalId.trim().isEmpty()) return false
        return coordinator.withLock {
            val transition =
                PassbookSavingsGoalStateTransitions.deleteGoal(
                    goals = _goals.value,
                    contributions = _contributions.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    goalId = goalId,
                )
            val deletedGoal = transition.affectedGoal ?: return@withLock false
            _goals.value = transition.goals
            _contributions.value = transition.contributions
            val deletedId = deletedGoal.goalId
            coordinator.enqueuePersistLocked {
                dao.deleteGoalById(deletedId)
            }
            transition.value
        }
    }

    override fun logContribution(
        goalId: String,
        amountPaise: Long,
        note: String?,
        occurredAtEpochMillis: Long?,
    ): PassbookSavingsGoalContribution? {
        if (goalId.trim().isEmpty() || amountPaise == 0L) return null
        return coordinator.withLock {
            val transition =
                PassbookSavingsGoalStateTransitions.logContribution(
                    goals = _goals.value,
                    contributions = _contributions.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    goalId = goalId,
                    amountPaise = amountPaise,
                    note = note,
                    occurredAtEpochMillis = occurredAtEpochMillis,
                )
            val updatedGoal = transition.affectedGoal ?: return@withLock null
            val contribution = transition.affectedContribution ?: return@withLock null
            _contributions.value = transition.contributions
            _goals.value = transition.goals
            val goalEntity = updatedGoal.toEntity()
            val contributionEntity = contribution.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertGoal(goalEntity)
                dao.upsertContribution(contributionEntity)
            }
            transition.value
        }
    }

    override fun deleteContribution(contributionId: String): Boolean {
        if (contributionId.trim().isEmpty()) return false
        return coordinator.withLock {
            val transition =
                PassbookSavingsGoalStateTransitions.deleteContribution(
                    goals = _goals.value,
                    contributions = _contributions.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    contributionId = contributionId,
                )
            val deletedContribution = transition.affectedContribution ?: return@withLock false
            _contributions.value = transition.contributions
            val deletedId = deletedContribution.contributionId
            coordinator.enqueuePersistLocked {
                dao.deleteContributionById(deletedId)
            }
            transition.value
        }
    }
}

private data class SavingsGoalTransitionResult<T>(
    val goals: List<PassbookSavingsGoal>,
    val contributions: List<PassbookSavingsGoalContribution>,
    val value: T,
    val affectedGoal: PassbookSavingsGoal? = null,
    val affectedContribution: PassbookSavingsGoalContribution? = null,
)

private object PassbookSavingsGoalStateTransitions {
    fun parseCreateGoalName(
        name: String,
        targetAmountPaise: Long,
    ): String? {
        val sanitizedName = PassbookSavingsGoalCalculator.sanitizeName(name)
        if (sanitizedName.isEmpty() || targetAmountPaise <= 0L) return null
        return sanitizedName
    }

    fun parseUpdateGoalInput(
        goalId: String,
        name: String,
        targetAmountPaise: Long,
    ): Pair<String, String>? {
        val normalizedId = goalId.trim()
        val sanitizedName = PassbookSavingsGoalCalculator.sanitizeName(name)
        if (normalizedId.isEmpty() || sanitizedName.isEmpty() || targetAmountPaise <= 0L) return null
        return normalizedId to sanitizedName
    }

    @Suppress("LongParameterList")
    fun createGoal(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String,
        targetDateEpochMillis: Long?,
        note: String?,
    ): SavingsGoalTransitionResult<PassbookSavingsGoal?> {
        val sanitizedName =
            parseCreateGoalName(name, targetAmountPaise)
                ?: return SavingsGoalTransitionResult(goals, contributions, null)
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
        return SavingsGoalTransitionResult(
            goals = (goals + goal).sortedGoals(),
            contributions = contributions,
            value = goal,
            affectedGoal = goal,
        )
    }

    @Suppress("LongParameterList", "UnusedParameter")
    fun updateGoal(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        goalId: String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String?,
        targetDateEpochMillis: Long?,
        note: String?,
    ): SavingsGoalTransitionResult<Boolean> {
        val (normalizedId, sanitizedName) =
            parseUpdateGoalInput(goalId, name, targetAmountPaise)
                ?: return SavingsGoalTransitionResult(goals, contributions, false)
        val existing =
            goals.firstOrNull { it.goalId == normalizedId }
                ?: return SavingsGoalTransitionResult(goals, contributions, false)
        val resolvedCurrencyCode =
            currencyCode?.let(PassbookSavingsGoalCalculator::normalizeCurrencyCode)
                ?: PassbookSavingsGoalCalculator.normalizeCurrencyCode(existing.currencyCode)
        val updated =
            existing.copy(
                name = sanitizedName,
                targetAmountPaise = targetAmountPaise,
                currencyCode = resolvedCurrencyCode,
                targetDateEpochMillis = targetDateEpochMillis,
                note = PassbookSavingsGoalCalculator.sanitizeNote(note),
                updatedAtEpochMillis = clockMillis(),
            )
        return SavingsGoalTransitionResult(
            goals = (goals.filterNot { it.goalId == normalizedId } + updated).sortedGoals(),
            contributions = contributions,
            value = true,
            affectedGoal = updated,
        )
    }

    @Suppress("LongParameterList", "UnusedParameter")
    fun setGoalArchived(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        goalId: String,
        archived: Boolean,
    ): SavingsGoalTransitionResult<Boolean> {
        val normalizedId = goalId.trim()
        if (normalizedId.isEmpty()) return SavingsGoalTransitionResult(goals, contributions, false)
        val existing =
            goals.firstOrNull { it.goalId == normalizedId }
                ?: return SavingsGoalTransitionResult(goals, contributions, false)
        val updated =
            existing.copy(
                isArchived = archived,
                updatedAtEpochMillis = clockMillis(),
            )
        return SavingsGoalTransitionResult(
            goals = (goals.filterNot { it.goalId == normalizedId } + updated).sortedGoals(),
            contributions = contributions,
            value = true,
            affectedGoal = updated,
        )
    }

    @Suppress("UnusedParameter")
    fun deleteGoal(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        goalId: String,
    ): SavingsGoalTransitionResult<Boolean> {
        val normalizedId = goalId.trim()
        if (normalizedId.isEmpty()) return SavingsGoalTransitionResult(goals, contributions, false)
        val existing =
            goals.firstOrNull { it.goalId == normalizedId }
                ?: return SavingsGoalTransitionResult(goals, contributions, false)
        return SavingsGoalTransitionResult(
            goals = goals.filterNot { it.goalId == normalizedId },
            contributions = contributions.filterNot { it.goalId == normalizedId },
            value = true,
            affectedGoal = existing,
        )
    }

    @Suppress("LongParameterList")
    fun logContribution(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        goalId: String,
        amountPaise: Long,
        note: String?,
        occurredAtEpochMillis: Long?,
    ): SavingsGoalTransitionResult<PassbookSavingsGoalContribution?> {
        val normalizedGoalId = goalId.trim()
        if (normalizedGoalId.isEmpty() || amountPaise == 0L) {
            return SavingsGoalTransitionResult(goals, contributions, null)
        }
        val goal =
            goals.firstOrNull { it.goalId == normalizedGoalId }
                ?: return SavingsGoalTransitionResult(goals, contributions, null)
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
        return SavingsGoalTransitionResult(
            goals = (goals.filterNot { it.goalId == normalizedGoalId } + updatedGoal).sortedGoals(),
            contributions = (contributions + contribution).sortedContributions(),
            value = contribution,
            affectedGoal = updatedGoal,
            affectedContribution = contribution,
        )
    }

    @Suppress("UnusedParameter")
    fun deleteContribution(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        contributionId: String,
    ): SavingsGoalTransitionResult<Boolean> {
        val normalizedId = contributionId.trim()
        if (normalizedId.isEmpty()) return SavingsGoalTransitionResult(goals, contributions, false)
        val existing =
            contributions.firstOrNull { it.contributionId == normalizedId }
                ?: return SavingsGoalTransitionResult(goals, contributions, false)
        return SavingsGoalTransitionResult(
            goals = goals,
            contributions = contributions.filterNot { it.contributionId == normalizedId },
            value = true,
            affectedContribution = existing,
        )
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
