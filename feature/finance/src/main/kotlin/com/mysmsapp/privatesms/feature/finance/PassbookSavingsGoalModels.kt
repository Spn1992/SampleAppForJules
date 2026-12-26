package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

enum class PassbookSavingsGoalStatus {
    ON_TRACK,
    BEHIND,
    COMPLETED,
    PAST_DUE,
}

data class PassbookSavingsGoal(
    val goalId: String,
    val name: String,
    val targetAmountPaise: Long,
    val currencyCode: String = "INR",
    val targetDateEpochMillis: Long? = null,
    val note: String? = null,
    val isArchived: Boolean = false,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
)

data class PassbookSavingsGoalContribution(
    val contributionId: String,
    val goalId: String,
    val amountPaise: Long,
    val note: String? = null,
    val occurredAtEpochMillis: Long = 0L,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
)

data class PassbookSavingsGoalProgress(
    val goal: PassbookSavingsGoal,
    val contributions: List<PassbookSavingsGoalContribution>,
    val savedPaise: Long,
    val targetPaise: Long,
    val remainingPaise: Long,
    val progressRatio: Float,
    val progressPercent: Int,
    val remainingMonths: Int?,
    val requiredMonthlyPacePaise: Long?,
    val status: PassbookSavingsGoalStatus,
)

/**
 * Pure-Kotlin savings goal progress and monthly pace calculator.
 */
object PassbookSavingsGoalCalculator {
    private const val PERCENT_SCALE = 100L

    fun sanitizeName(raw: String): String =
        AccountMaskValidator
            .redactAccountRuns(raw)
            .trim()
            .take(MAX_GOAL_NAME_LENGTH)

    fun sanitizeNote(raw: String?): String? =
        raw
            ?.let { AccountMaskValidator.redactAccountRuns(it).trim() }
            ?.takeIf { it.isNotEmpty() }
            ?.take(MAX_GOAL_NOTE_LENGTH)

    fun normalizeCurrencyCode(raw: String?): String =
        raw
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.length == 3 && it.all(Char::isLetter) }
            ?: "INR"

    fun evaluateGoal(
        goal: PassbookSavingsGoal,
        contributions: List<PassbookSavingsGoalContribution>,
        referenceTimeMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): PassbookSavingsGoalProgress {
        val sortedContributions =
            contributions
                .asSequence()
                .filter { it.goalId == goal.goalId }
                .sortedWith(
                    compareByDescending<PassbookSavingsGoalContribution> { it.occurredAtEpochMillis }
                        .thenByDescending { it.updatedAtEpochMillis }
                        .thenBy { it.contributionId },
                ).toList()

        val targetPaise = goal.targetAmountPaise.coerceAtLeast(1L)
        val savedPaise = sortedContributions.sumOf { it.amountPaise }
        val nonNegativeSavedPaise = savedPaise.coerceAtLeast(0L)
        val remainingPaise = (targetPaise - nonNegativeSavedPaise).coerceAtLeast(0L)
        val progressRatio = (nonNegativeSavedPaise.toDouble() / targetPaise.toDouble()).toFloat().coerceIn(0f, 1f)
        val progressPercent = ((nonNegativeSavedPaise * PERCENT_SCALE) / targetPaise).toInt().coerceAtLeast(0)

        val today = Instant.ofEpochMilli(referenceTimeMillis).atZone(zoneId).toLocalDate()
        val targetDate = goal.targetDateEpochMillis?.let { Instant.ofEpochMilli(it).atZone(zoneId).toLocalDate() }
        val remainingMonths = computeRemainingMonths(today, targetDate)
        val requiredMonthlyPacePaise = computeRequiredMonthlyPacePaise(targetDate, remainingPaise, remainingMonths)
        val status = computeGoalStatus(goal, savedPaise, targetPaise, today, targetDate, referenceTimeMillis, zoneId)

        return PassbookSavingsGoalProgress(
            goal = goal,
            contributions = sortedContributions,
            savedPaise = savedPaise,
            targetPaise = targetPaise,
            remainingPaise = remainingPaise,
            progressRatio = progressRatio,
            progressPercent = progressPercent,
            remainingMonths = remainingMonths,
            requiredMonthlyPacePaise = requiredMonthlyPacePaise,
            status = status,
        )
    }

    private fun computeRemainingMonths(
        today: LocalDate,
        targetDate: LocalDate?,
    ): Int? =
        when {
            targetDate == null -> null
            today.isAfter(targetDate) -> 0
            else ->
                ChronoUnit.MONTHS
                    .between(YearMonth.from(today), YearMonth.from(targetDate))
                    .toInt()
                    .coerceAtLeast(1)
        }

    private fun computeRequiredMonthlyPacePaise(
        targetDate: LocalDate?,
        remainingPaise: Long,
        remainingMonths: Int?,
    ): Long? =
        when {
            targetDate == null -> null
            remainingPaise == 0L -> 0L
            remainingMonths == null || remainingMonths <= 0 -> null
            else -> (remainingPaise + remainingMonths - 1L) / remainingMonths
        }

    @Suppress("LongParameterList")
    private fun computeGoalStatus(
        goal: PassbookSavingsGoal,
        savedPaise: Long,
        targetPaise: Long,
        today: LocalDate,
        targetDate: LocalDate?,
        referenceTimeMillis: Long,
        zoneId: ZoneId,
    ): PassbookSavingsGoalStatus {
        if (savedPaise >= targetPaise) return PassbookSavingsGoalStatus.COMPLETED
        if (targetDate == null) return PassbookSavingsGoalStatus.ON_TRACK
        if (today.isAfter(targetDate)) return PassbookSavingsGoalStatus.PAST_DUE
        val createdMillis = goal.createdAtEpochMillis.takeIf { it > 0L } ?: referenceTimeMillis
        val createdDate = Instant.ofEpochMilli(createdMillis).atZone(zoneId).toLocalDate()
        if (!today.isAfter(createdDate) || !targetDate.isAfter(createdDate)) {
            return PassbookSavingsGoalStatus.ON_TRACK
        }
        val totalDays = ChronoUnit.DAYS.between(createdDate, targetDate).coerceAtLeast(1L)
        val elapsedDays = ChronoUnit.DAYS.between(createdDate, today).coerceAtLeast(0L)
        val expectedSavedPaise = (targetPaise * elapsedDays) / totalDays
        return if (savedPaise < expectedSavedPaise) {
            PassbookSavingsGoalStatus.BEHIND
        } else {
            PassbookSavingsGoalStatus.ON_TRACK
        }
    }

    fun evaluateAll(
        goals: List<PassbookSavingsGoal>,
        contributions: List<PassbookSavingsGoalContribution>,
        referenceTimeMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<PassbookSavingsGoalProgress> {
        if (goals.isEmpty()) return emptyList()
        val contributionsByGoalId = contributions.groupBy { it.goalId }
        return goals
            .sortedWith(
                compareBy<PassbookSavingsGoal> { it.isArchived }
                    .thenByDescending { it.updatedAtEpochMillis }
                    .thenBy { it.goalId },
            ).map { goal ->
                evaluateGoal(
                    goal = goal,
                    contributions = contributionsByGoalId[goal.goalId].orEmpty(),
                    referenceTimeMillis = referenceTimeMillis,
                    zoneId = zoneId,
                )
            }
    }

    const val MAX_GOAL_NAME_LENGTH = 80
    const val MAX_GOAL_NOTE_LENGTH = 240
}
