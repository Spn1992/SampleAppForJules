package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalContributionEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalDao
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalLinkEntity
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
import java.util.Locale
import java.util.UUID
import javax.inject.Singleton

/**
 * Local-only persistence for Passbook savings goals and contribution logs stored inside
 * SQLCipher (`passbook_savings_goals` and `passbook_savings_goal_contributions`).
 */
interface PassbookSavingsGoalStore {
    val goals: StateFlow<List<PassbookSavingsGoal>>
    val contributions: StateFlow<List<PassbookSavingsGoalContribution>>
    val links: StateFlow<List<PassbookSavingsGoalLink>>

    @Suppress("LongParameterList")
    fun createGoal(
        name: String,
        targetAmountPaise: Long,
        currencyCode: String = "INR",
        targetDateEpochMillis: Long? = null,
        note: String? = null,
        links: List<PassbookSavingsGoalLinkInput> = emptyList(),
    ): PassbookSavingsGoal?

    @Suppress("LongParameterList")
    fun updateGoal(
        goalId: String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String? = null,
        targetDateEpochMillis: Long? = null,
        note: String? = null,
        links: List<PassbookSavingsGoalLinkInput>? = null,
    ): Boolean

    fun setGoalLinks(
        goalId: String,
        links: List<PassbookSavingsGoalLinkInput>,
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
    initialLinks: List<PassbookSavingsGoalLink> = emptyList(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : PassbookSavingsGoalStore {
    private val _goals = MutableStateFlow(initialGoals.sortedGoals())
    override val goals: StateFlow<List<PassbookSavingsGoal>> = _goals.asStateFlow()

    private val _contributions = MutableStateFlow(initialContributions.sortedContributions())
    override val contributions: StateFlow<List<PassbookSavingsGoalContribution>> = _contributions.asStateFlow()

    private val _links = MutableStateFlow(initialLinks.sortedLinks())
    override val links: StateFlow<List<PassbookSavingsGoalLink>> = _links.asStateFlow()

    override fun createGoal(
        name: String,
        targetAmountPaise: Long,
        currencyCode: String,
        targetDateEpochMillis: Long?,
        note: String?,
        links: List<PassbookSavingsGoalLinkInput>,
    ): PassbookSavingsGoal? {
        val transition =
            PassbookSavingsGoalStateTransitions.createGoal(
                goals = _goals.value,
                contributions = _contributions.value,
                links = _links.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                name = name,
                targetAmountPaise = targetAmountPaise,
                currencyCode = currencyCode,
                targetDateEpochMillis = targetDateEpochMillis,
                note = note,
                linkInputs = links,
            )
        if (transition.value != null) {
            _goals.value = transition.goals
            _links.value = transition.links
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
        links: List<PassbookSavingsGoalLinkInput>?,
    ): Boolean {
        val transition =
            PassbookSavingsGoalStateTransitions.updateGoal(
                goals = _goals.value,
                contributions = _contributions.value,
                links = _links.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                goalId = goalId,
                name = name,
                targetAmountPaise = targetAmountPaise,
                currencyCode = currencyCode,
                targetDateEpochMillis = targetDateEpochMillis,
                note = note,
                linkInputs = links,
            )
        if (transition.value) {
            _goals.value = transition.goals
            _links.value = transition.links
        }
        return transition.value
    }

    override fun setGoalLinks(
        goalId: String,
        links: List<PassbookSavingsGoalLinkInput>,
    ): Boolean {
        val transition =
            PassbookSavingsGoalStateTransitions.setGoalLinks(
                goals = _goals.value,
                contributions = _contributions.value,
                links = _links.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                goalId = goalId,
                linkInputs = links,
            )
        if (transition.value) {
            _goals.value = transition.goals
            _links.value = transition.links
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
                links = _links.value,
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
                links = _links.value,
                clockMillis = clockMillis,
                idGenerator = idGenerator,
                goalId = goalId,
            )
        if (transition.value) {
            _goals.value = transition.goals
            _contributions.value = transition.contributions
            _links.value = transition.links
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
                links = _links.value,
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
                links = _links.value,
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
        _links.value = emptyList()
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

    private val _links = MutableStateFlow<List<PassbookSavingsGoalLink>>(emptyList())
    override val links: StateFlow<List<PassbookSavingsGoalLink>> = _links.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                _goals.value = emptyList()
                _contributions.value = emptyList()
                _links.value = emptyList()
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
        coordinator.observeStream(
            flow = dao.observeAllLinks(),
            fetchSnapshot = { dao.getAllLinksSnapshot() },
            map = { entities -> entities.mapNotNull { it.toDomain() }.sortedLinks() },
            applyLocked = { mapped -> _links.value = mapped },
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
        links: List<PassbookSavingsGoalLinkInput>,
    ): PassbookSavingsGoal? {
        if (PassbookSavingsGoalStateTransitions.parseCreateGoalName(name, targetAmountPaise) == null) {
            return null
        }
        return coordinator.withLock {
            val transition =
                PassbookSavingsGoalStateTransitions.createGoal(
                    goals = _goals.value,
                    contributions = _contributions.value,
                    links = _links.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    name = name,
                    targetAmountPaise = targetAmountPaise,
                    currencyCode = currencyCode,
                    targetDateEpochMillis = targetDateEpochMillis,
                    note = note,
                    linkInputs = links,
                )
            val createdGoal = transition.affectedGoal ?: return@withLock null
            _goals.value = transition.goals
            _links.value = transition.links
            val entity = createdGoal.toEntity()
            val linkEntities = transition.affectedLinks?.map { it.toEntity() }
            coordinator.enqueuePersistLocked {
                if (linkEntities != null) {
                    dao.upsertGoalWithLinks(entity, linkEntities)
                } else {
                    dao.upsertGoal(entity)
                }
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
        links: List<PassbookSavingsGoalLinkInput>?,
    ): Boolean {
        if (PassbookSavingsGoalStateTransitions.parseUpdateGoalInput(goalId, name, targetAmountPaise) == null) {
            return false
        }
        return coordinator.withLock {
            val transition =
                PassbookSavingsGoalStateTransitions.updateGoal(
                    goals = _goals.value,
                    contributions = _contributions.value,
                    links = _links.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    goalId = goalId,
                    name = name,
                    targetAmountPaise = targetAmountPaise,
                    currencyCode = currencyCode,
                    targetDateEpochMillis = targetDateEpochMillis,
                    note = note,
                    linkInputs = links,
                )
            val updatedGoal = transition.affectedGoal ?: return@withLock false
            _goals.value = transition.goals
            _links.value = transition.links
            val entity = updatedGoal.toEntity()
            val linkEntities = transition.affectedLinks?.map { it.toEntity() }
            coordinator.enqueuePersistLocked {
                if (linkEntities != null) {
                    dao.upsertGoalWithLinks(entity, linkEntities)
                } else {
                    dao.upsertGoal(entity)
                }
            }
            transition.value
        }
    }

    override fun setGoalLinks(
        goalId: String,
        links: List<PassbookSavingsGoalLinkInput>,
    ): Boolean {
        if (goalId.trim().isEmpty()) return false
        return coordinator.withLock {
            val transition =
                PassbookSavingsGoalStateTransitions.setGoalLinks(
                    goals = _goals.value,
                    contributions = _contributions.value,
                    links = _links.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    goalId = goalId,
                    linkInputs = links,
                )
            val updatedGoal = transition.affectedGoal ?: return@withLock false
            _goals.value = transition.goals
            _links.value = transition.links
            val entity = updatedGoal.toEntity()
            val linkEntities = transition.affectedLinks.orEmpty().map { it.toEntity() }
            coordinator.enqueuePersistLocked {
                dao.upsertGoalWithLinks(entity, linkEntities)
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
                    links = _links.value,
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
                    links = _links.value,
                    clockMillis = clockMillis,
                    idGenerator = idGenerator,
                    goalId = goalId,
                )
            val deletedGoal = transition.affectedGoal ?: return@withLock false
            _goals.value = transition.goals
            _contributions.value = transition.contributions
            _links.value = transition.links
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
                    links = _links.value,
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
                    links = _links.value,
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
    val links: List<PassbookSavingsGoalLink>,
    val value: T,
    val affectedGoal: PassbookSavingsGoal? = null,
    val affectedContribution: PassbookSavingsGoalContribution? = null,
    val affectedLinks: List<PassbookSavingsGoalLink>? = null,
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
        links: List<PassbookSavingsGoalLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String,
        targetDateEpochMillis: Long?,
        note: String?,
        linkInputs: List<PassbookSavingsGoalLinkInput> = emptyList(),
    ): SavingsGoalTransitionResult<PassbookSavingsGoal?> {
        val sanitizedName =
            parseCreateGoalName(name, targetAmountPaise)
                ?: return SavingsGoalTransitionResult(goals, contributions, links, null)
        val now = clockMillis()
        val goalId = "goal_${idGenerator()}"
        val goal =
            PassbookSavingsGoal(
                goalId = goalId,
                name = sanitizedName,
                targetAmountPaise = targetAmountPaise,
                currencyCode = PassbookSavingsGoalCalculator.normalizeCurrencyCode(currencyCode),
                targetDateEpochMillis = targetDateEpochMillis,
                note = PassbookSavingsGoalCalculator.sanitizeNote(note),
                isArchived = false,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val createdLinks =
            sanitizeLinkInputs(
                goalId = goalId,
                rawLinks = linkInputs,
                nowMillis = now,
                idGenerator = idGenerator,
            )
        return SavingsGoalTransitionResult(
            goals = (goals + goal).sortedGoals(),
            contributions = contributions,
            links = (links + createdLinks).sortedLinks(),
            value = goal,
            affectedGoal = goal,
            affectedLinks = createdLinks.takeIf { it.isNotEmpty() },
        )
    }

    @Suppress("LongParameterList")
    fun updateGoal(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        links: List<PassbookSavingsGoalLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        goalId: String,
        name: String,
        targetAmountPaise: Long,
        currencyCode: String?,
        targetDateEpochMillis: Long?,
        note: String?,
        linkInputs: List<PassbookSavingsGoalLinkInput>? = null,
    ): SavingsGoalTransitionResult<Boolean> {
        val (normalizedId, sanitizedName) =
            parseUpdateGoalInput(goalId, name, targetAmountPaise)
                ?: return SavingsGoalTransitionResult(goals, contributions, links, false)
        val existing =
            goals.firstOrNull { it.goalId == normalizedId }
                ?: return SavingsGoalTransitionResult(goals, contributions, links, false)
        val now = clockMillis()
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
                updatedAtEpochMillis = now,
            )
        val replacedLinks =
            linkInputs?.let { inputs ->
                sanitizeLinkInputs(
                    goalId = normalizedId,
                    rawLinks = inputs,
                    nowMillis = now,
                    idGenerator = idGenerator,
                )
            }
        val nextLinks =
            if (replacedLinks != null) {
                (links.filterNot { it.goalId == normalizedId } + replacedLinks).sortedLinks()
            } else {
                links
            }
        return SavingsGoalTransitionResult(
            goals = (goals.filterNot { it.goalId == normalizedId } + updated).sortedGoals(),
            contributions = contributions,
            links = nextLinks,
            value = true,
            affectedGoal = updated,
            affectedLinks = replacedLinks,
        )
    }

    @Suppress("LongParameterList")
    fun setGoalLinks(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        links: List<PassbookSavingsGoalLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        goalId: String,
        linkInputs: List<PassbookSavingsGoalLinkInput>,
    ): SavingsGoalTransitionResult<Boolean> {
        val normalizedId = goalId.trim()
        if (normalizedId.isEmpty()) return SavingsGoalTransitionResult(goals, contributions, links, false)
        val existing =
            goals.firstOrNull { it.goalId == normalizedId }
                ?: return SavingsGoalTransitionResult(goals, contributions, links, false)
        val now = clockMillis()
        val updatedGoal = existing.copy(updatedAtEpochMillis = now)
        val sanitizedLinks =
            sanitizeLinkInputs(
                goalId = normalizedId,
                rawLinks = linkInputs,
                nowMillis = now,
                idGenerator = idGenerator,
            )
        return SavingsGoalTransitionResult(
            goals = (goals.filterNot { it.goalId == normalizedId } + updatedGoal).sortedGoals(),
            contributions = contributions,
            links = (links.filterNot { it.goalId == normalizedId } + sanitizedLinks).sortedLinks(),
            value = true,
            affectedGoal = updatedGoal,
            affectedLinks = sanitizedLinks,
        )
    }

    @Suppress("LongParameterList", "UnusedParameter")
    fun setGoalArchived(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        links: List<PassbookSavingsGoalLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        goalId: String,
        archived: Boolean,
    ): SavingsGoalTransitionResult<Boolean> {
        val normalizedId = goalId.trim()
        if (normalizedId.isEmpty()) return SavingsGoalTransitionResult(goals, contributions, links, false)
        val existing =
            goals.firstOrNull { it.goalId == normalizedId }
                ?: return SavingsGoalTransitionResult(goals, contributions, links, false)
        val updated =
            existing.copy(
                isArchived = archived,
                updatedAtEpochMillis = clockMillis(),
            )
        return SavingsGoalTransitionResult(
            goals = (goals.filterNot { it.goalId == normalizedId } + updated).sortedGoals(),
            contributions = contributions,
            links = links,
            value = true,
            affectedGoal = updated,
        )
    }

    @Suppress("LongParameterList", "UnusedParameter")
    fun deleteGoal(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        links: List<PassbookSavingsGoalLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        goalId: String,
    ): SavingsGoalTransitionResult<Boolean> {
        val normalizedId = goalId.trim()
        if (normalizedId.isEmpty()) return SavingsGoalTransitionResult(goals, contributions, links, false)
        val existing =
            goals.firstOrNull { it.goalId == normalizedId }
                ?: return SavingsGoalTransitionResult(goals, contributions, links, false)
        return SavingsGoalTransitionResult(
            goals = goals.filterNot { it.goalId == normalizedId },
            contributions = contributions.filterNot { it.goalId == normalizedId },
            links = links.filterNot { it.goalId == normalizedId },
            value = true,
            affectedGoal = existing,
        )
    }

    @Suppress("LongParameterList")
    fun logContribution(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        links: List<PassbookSavingsGoalLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        goalId: String,
        amountPaise: Long,
        note: String?,
        occurredAtEpochMillis: Long?,
    ): SavingsGoalTransitionResult<PassbookSavingsGoalContribution?> {
        val normalizedGoalId = goalId.trim()
        if (normalizedGoalId.isEmpty() || amountPaise == 0L) {
            return SavingsGoalTransitionResult(goals, contributions, links, null)
        }
        val goal =
            goals.firstOrNull { it.goalId == normalizedGoalId }
                ?: return SavingsGoalTransitionResult(goals, contributions, links, null)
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
            links = links,
            value = contribution,
            affectedGoal = updatedGoal,
            affectedContribution = contribution,
        )
    }

    @Suppress("LongParameterList", "UnusedParameter")
    fun deleteContribution(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        links: List<PassbookSavingsGoalLink>,
        clockMillis: () -> Long,
        idGenerator: () -> String,
        contributionId: String,
    ): SavingsGoalTransitionResult<Boolean> {
        val normalizedId = contributionId.trim()
        if (normalizedId.isEmpty()) return SavingsGoalTransitionResult(goals, contributions, links, false)
        val existing =
            contributions.firstOrNull { it.contributionId == normalizedId }
                ?: return SavingsGoalTransitionResult(goals, contributions, links, false)
        return SavingsGoalTransitionResult(
            goals = goals,
            contributions = contributions.filterNot { it.contributionId == normalizedId },
            links = links,
            value = true,
            affectedContribution = existing,
        )
    }

    private fun sanitizeLinkInputs(
        goalId: String,
        rawLinks: List<PassbookSavingsGoalLinkInput>,
        nowMillis: Long,
        idGenerator: () -> String,
    ): List<PassbookSavingsGoalLink> {
        if (rawLinks.isEmpty()) return emptyList()
        val deduped = LinkedHashMap<Pair<PassbookSavingsGoalLinkType, String>, PassbookSavingsGoalLink>()
        for (input in rawLinks) {
            val sanitizedTarget =
                PassbookSavingsGoalCalculator.sanitizeLinkTargetId(input.linkType, input.targetId)
            if (sanitizedTarget.isEmpty()) continue
            val isTagRule = input.linkType == PassbookSavingsGoalLinkType.TAG_RULE
            val key =
                input.linkType to
                    if (isTagRule) {
                        sanitizedTarget.lowercase(Locale.ROOT)
                    } else {
                        sanitizedTarget
                    }
            val capPaise = if (isTagRule) null else input.allocationCapPaise?.takeIf { it > 0L }
            val percentBps =
                if (isTagRule) {
                    null
                } else {
                    input.allocationPercentBps?.takeIf {
                        it in 1..PassbookSavingsGoalCalculator.MAX_ALLOCATION_PERCENT_BPS
                    }
                }
            deduped[key] =
                PassbookSavingsGoalLink(
                    linkId = "glink_${idGenerator()}",
                    goalId = goalId,
                    linkType = input.linkType,
                    targetId = sanitizedTarget,
                    allocationCapPaise = capPaise,
                    allocationPercentBps = percentBps,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                )
        }
        return deduped.values.toList().sortedLinks()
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

private fun List<PassbookSavingsGoalLink>.sortedLinks(): List<PassbookSavingsGoalLink> =
    sortedWith(
        compareBy<PassbookSavingsGoalLink> { it.goalId }
            .thenBy { it.linkType.storageValue }
            .thenBy { it.targetId }
            .thenBy { it.linkId },
    )

private fun PassbookSavingsGoalLinkEntity.toDomain(): PassbookSavingsGoalLink? {
    val parsedType = PassbookSavingsGoalLinkType.fromStorageValue(linkType) ?: return null
    val sanitizedTarget = PassbookSavingsGoalCalculator.sanitizeLinkTargetId(parsedType, targetId)
    if (sanitizedTarget.isEmpty()) return null
    val isTagRule = parsedType == PassbookSavingsGoalLinkType.TAG_RULE
    return PassbookSavingsGoalLink(
        linkId = linkId,
        goalId = goalId,
        linkType = parsedType,
        targetId = sanitizedTarget,
        allocationCapPaise = if (isTagRule) null else allocationCapPaise?.takeIf { it > 0L },
        allocationPercentBps =
            if (isTagRule) {
                null
            } else {
                allocationPercentBps?.takeIf {
                    it in 1..PassbookSavingsGoalCalculator.MAX_ALLOCATION_PERCENT_BPS
                }
            },
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )
}

private fun PassbookSavingsGoalLink.toEntity(): PassbookSavingsGoalLinkEntity =
    PassbookSavingsGoalLinkEntity(
        linkId = linkId,
        goalId = goalId,
        linkType = linkType.storageValue,
        targetId = targetId,
        allocationCapPaise = allocationCapPaise,
        allocationPercentBps = allocationPercentBps,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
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
