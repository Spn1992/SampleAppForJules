@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

const val MANUAL_RECURRING_POSTED_ID_PREFIX: String = "${MANUAL_CASH_ID_PREFIX}rec_"

fun isManualRecurringPostedTransaction(txn: FinancialTransaction): Boolean = isManualRecurringPostedTransactionId(txn.id)

fun isManualRecurringPostedTransactionId(transactionId: String): Boolean = transactionId.startsWith(MANUAL_RECURRING_POSTED_ID_PREFIX)

enum class PassbookManualRecurringPostingMode(
    @StringRes val labelResId: Int,
) {
    CONFIRM_ON_DUE(R.string.passbook_manual_recurring_mode_confirm),
    AUTO_POST(R.string.passbook_manual_recurring_mode_auto),
    ;

    companion object {
        fun fromPersistedNameOrNull(raw: String?): PassbookManualRecurringPostingMode? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        }
    }
}

enum class PassbookManualRecurringOccurrenceStatus {
    POSTED,
    SKIPPED,
    ;

    companion object {
        fun fromPersistedNameOrNull(raw: String?): PassbookManualRecurringOccurrenceStatus? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        }
    }
}

data class ManualRecurringTemplate(
    val id: String = "$MANUAL_RECURRING_TEMPLATE_ID_PREFIX${UUID.randomUUID()}",
    val direction: TransactionDirection = TransactionDirection.DEBIT,
    val merchantName: String,
    val amountPaise: Long,
    val categoryKey: PassbookCategoryKey? = null,
    val cadence: PassbookRecurringCadence = PassbookRecurringCadence.MONTHLY,
    val startDate: LocalDate,
    val endDate: LocalDate? = null,
    val remainingCount: Int? = null,
    val postingMode: PassbookManualRecurringPostingMode = PassbookManualRecurringPostingMode.CONFIRM_ON_DUE,
    val lifecycleState: PassbookCommitmentLifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val lastProcessedDueDate: LocalDate? = null,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
    val reminderEnabled: Boolean = true,
    val reminderLeadDays: Int? = null,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
) {
    val merchantKey: String
        get() = merchantName.trim().lowercase(Locale.ROOT)

    val isActive: Boolean
        get() =
            lifecycleState == PassbookCommitmentLifecycleState.ACTIVE &&
                (remainingCount == null || remainingCount > 0)

    val isDebit: Boolean
        get() = direction == TransactionDirection.DEBIT

    val isCredit: Boolean
        get() = direction == TransactionDirection.CREDIT

    companion object {
        const val MANUAL_RECURRING_TEMPLATE_ID_PREFIX: String = "mrt_"
    }
}

data class ManualRecurringOccurrenceRecord(
    val occurrenceKey: String,
    val templateId: String,
    val dueLocalDate: LocalDate,
    val status: PassbookManualRecurringOccurrenceStatus,
    val postedExpenseId: String? = null,
    val processedAtEpochMillis: Long = 0L,
)

data class DueManualRecurringOccurrence(
    val template: ManualRecurringTemplate,
    val dueDate: LocalDate,
    val occurrenceKey: String = PassbookManualRecurringScheduleEngine.occurrenceKey(template.id, dueDate),
)

data class ManualRecurringDueEvaluation(
    val autoPostDue: List<DueManualRecurringOccurrence> = emptyList(),
    val confirmDue: List<DueManualRecurringOccurrence> = emptyList(),
)

/**
 * Pure, deterministic offline schedule calculator and due-occurrence evaluator operating strictly
 * in `Asia/Kolkata` local calendar dates.
 */
object PassbookManualRecurringScheduleEngine {
    val INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
    private const val DEFAULT_MAX_DUE_OCCURRENCES = 366
    private const val DEFAULT_MAX_PROJECTED_OCCURRENCES = 180
    private const val MAX_STEP_ITERATIONS = 4_000

    fun localDateOf(
        epochMillis: Long,
        zoneId: ZoneId = INDIA_ZONE,
    ): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()

    fun dueDateNoonEpochMillis(
        dueDate: LocalDate,
        zoneId: ZoneId = INDIA_ZONE,
    ): Long =
        dueDate
            .atTime(12, 0)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()

    fun occurrenceKey(
        templateId: String,
        dueDate: LocalDate,
    ): String = "$templateId:$dueDate"

    fun deterministicExpenseId(
        templateId: String,
        dueDate: LocalDate,
    ): String = "$MANUAL_RECURRING_POSTED_ID_PREFIX${templateId}_$dueDate"

    fun advanceDueDate(
        anchorStartDate: LocalDate,
        occurrenceIndex: Int,
        cadence: PassbookRecurringCadence,
    ): LocalDate =
        when (cadence) {
            PassbookRecurringCadence.DAILY -> anchorStartDate.plusDays(occurrenceIndex.toLong())
            PassbookRecurringCadence.WEEKLY -> anchorStartDate.plusWeeks(occurrenceIndex.toLong())
            PassbookRecurringCadence.MONTHLY -> anchorStartDate.plusMonths(occurrenceIndex.toLong())
            PassbookRecurringCadence.QUARTERLY -> anchorStartDate.plusMonths(occurrenceIndex.toLong() * 3L)
            PassbookRecurringCadence.ANNUAL -> anchorStartDate.plusYears(occurrenceIndex.toLong())
            PassbookRecurringCadence.IRREGULAR -> anchorStartDate
        }

    fun generateDueDatesUpTo(
        template: ManualRecurringTemplate,
        processedKeys: Set<String>,
        upToDate: LocalDate,
        maxOccurrences: Int = DEFAULT_MAX_DUE_OCCURRENCES,
    ): List<LocalDate> {
        if (!template.isActive || template.amountPaise <= 0L) return emptyList()
        val effectiveEnd = minDate(upToDate, template.endDate)
        if (effectiveEnd.isBefore(template.startDate)) return emptyList()
        val remainingCap = (template.remainingCount ?: maxOccurrences).coerceAtMost(maxOccurrences)
        if (remainingCap <= 0) return emptyList()

        val result = ArrayList<LocalDate>()
        var stepIndex = 0
        while (stepIndex < MAX_STEP_ITERATIONS && result.size < remainingCap) {
            val candidate = advanceDueDate(template.startDate, stepIndex, template.cadence)
            if (candidate.isAfter(effectiveEnd)) break
            val alreadyProcessed = isOccurrenceAlreadyProcessed(template, candidate, processedKeys)
            if (!alreadyProcessed) {
                result.add(candidate)
            }
            if (!template.cadence.isPeriodic) break
            stepIndex += 1
        }
        return result
    }

    fun projectUpcomingDatesInRange(
        template: ManualRecurringTemplate,
        processedKeys: Set<String>,
        rangeStart: LocalDate,
        rangeEnd: LocalDate,
        maxOccurrences: Int = DEFAULT_MAX_PROJECTED_OCCURRENCES,
    ): List<LocalDate> {
        val effectiveEnd = minDate(rangeEnd, template.endDate)
        val remainingCap = template.remainingCount ?: Int.MAX_VALUE
        if (!canProjectTemplateInRange(template, rangeStart, rangeEnd, effectiveEnd, remainingCap)) {
            return emptyList()
        }

        val result = ArrayList<LocalDate>()
        var unprocessedSeen = 0
        var stepIndex = 0
        while (stepIndex < MAX_STEP_ITERATIONS && result.size < maxOccurrences && unprocessedSeen < remainingCap) {
            val candidate = advanceDueDate(template.startDate, stepIndex, template.cadence)
            if (candidate.isAfter(effectiveEnd)) break
            if (!isOccurrenceAlreadyProcessed(template, candidate, processedKeys)) {
                unprocessedSeen += 1
                if (!candidate.isBefore(rangeStart)) result.add(candidate)
            }
            if (!template.cadence.isPeriodic) break
            stepIndex += 1
        }
        return result
    }

    private fun canProjectTemplateInRange(
        template: ManualRecurringTemplate,
        rangeStart: LocalDate,
        rangeEnd: LocalDate,
        effectiveEnd: LocalDate,
        remainingCap: Int,
    ): Boolean =
        template.isActive &&
            template.amountPaise > 0L &&
            !rangeEnd.isBefore(rangeStart) &&
            !effectiveEnd.isBefore(template.startDate) &&
            remainingCap > 0

    fun nextUpcomingDueDate(
        template: ManualRecurringTemplate,
        processedKeys: Set<String>,
        fromDate: LocalDate,
    ): LocalDate? {
        if (!template.isActive || template.amountPaise <= 0L) return null
        val horizonEnd = template.endDate ?: fromDate.plusYears(2)
        val dates =
            projectUpcomingDatesInRange(
                template = template,
                processedKeys = processedKeys,
                rangeStart = minDate(template.startDate, fromDate),
                rangeEnd = horizonEnd,
                maxOccurrences = 1,
            )
        return dates.firstOrNull()
    }

    fun evaluateDueOccurrences(
        templates: List<ManualRecurringTemplate>,
        processedKeys: Set<String>,
        referenceTimeMillis: Long,
        zoneId: ZoneId = INDIA_ZONE,
    ): ManualRecurringDueEvaluation {
        val today = localDateOf(referenceTimeMillis, zoneId)
        val autoPost = ArrayList<DueManualRecurringOccurrence>()
        val confirm = ArrayList<DueManualRecurringOccurrence>()
        templates
            .asSequence()
            .filter { it.isActive && it.amountPaise > 0L }
            .forEach { template ->
                val dueDates =
                    generateDueDatesUpTo(
                        template = template,
                        processedKeys = processedKeys,
                        upToDate = today,
                    )
                dueDates.forEach { dueDate ->
                    val item =
                        DueManualRecurringOccurrence(
                            template = template,
                            dueDate = dueDate,
                            occurrenceKey = occurrenceKey(template.id, dueDate),
                        )
                    when (template.postingMode) {
                        PassbookManualRecurringPostingMode.AUTO_POST -> autoPost.add(item)
                        PassbookManualRecurringPostingMode.CONFIRM_ON_DUE -> confirm.add(item)
                    }
                }
            }
        val order =
            compareBy<DueManualRecurringOccurrence> { it.dueDate }
                .thenBy { it.template.merchantName.lowercase(Locale.ROOT) }
                .thenBy { it.template.id }
        return ManualRecurringDueEvaluation(
            autoPostDue = autoPost.sortedWith(order),
            confirmDue = confirm.sortedWith(order),
        )
    }

    @Suppress("LongParameterList")
    fun buildManualCashExpenseForOccurrence(
        template: ManualRecurringTemplate,
        dueDate: LocalDate,
        amountPaiseOverride: Long? = null,
        merchantNameOverride: String? = null,
        categoryKeyOverride: PassbookCategoryKey? = null,
        noteOverride: String? = null,
        tagsOverride: List<String>? = null,
        occurredAtEpochMillisOverride: Long? = null,
        zoneId: ZoneId = INDIA_ZONE,
    ): ManualCashExpense {
        val resolvedCategoryKey = categoryKeyOverride ?: template.categoryKey
        val occurredAt = occurredAtEpochMillisOverride ?: dueDateNoonEpochMillis(dueDate, zoneId)
        return ManualCashExpense(
            id = deterministicExpenseId(template.id, dueDate),
            merchantName = (merchantNameOverride ?: template.merchantName).trim(),
            amountPaise = amountPaiseOverride ?: template.amountPaise,
            category = resolvedCategoryKey?.builtInOrNull,
            occurredAtEpochMillis = occurredAt,
            note = (noteOverride ?: template.note).trim(),
            tags = tagsOverride ?: template.tags,
            updatedAtEpochMillis = occurredAt,
            direction = template.direction,
        )
    }

    fun computeContiguousLastProcessedDueDate(
        template: ManualRecurringTemplate,
        processedKeys: Set<String>,
    ): LocalDate? {
        val existingWatermark = template.lastProcessedDueDate
        if (existingWatermark != null && occurrenceKey(template.id, existingWatermark) !in processedKeys) {
            return existingWatermark
        }
        val effectiveEnd = template.endDate
        var frontier: LocalDate? = null
        var stepIndex = 0
        while (stepIndex < MAX_STEP_ITERATIONS) {
            val candidate = advanceDueDate(template.startDate, stepIndex, template.cadence)
            if (effectiveEnd != null && candidate.isAfter(effectiveEnd)) break
            if (occurrenceKey(template.id, candidate) !in processedKeys) break
            frontier = candidate
            if (!template.cadence.isPeriodic) break
            stepIndex += 1
        }
        return frontier
    }

    private fun isOccurrenceAlreadyProcessed(
        template: ManualRecurringTemplate,
        candidate: LocalDate,
        processedKeys: Set<String>,
    ): Boolean {
        if (occurrenceKey(template.id, candidate) in processedKeys) {
            return true
        }
        val lastProcessed = template.lastProcessedDueDate
        return lastProcessed != null &&
            !candidate.isAfter(lastProcessed) &&
            occurrenceKey(template.id, lastProcessed) !in processedKeys
    }

    private fun minDate(
        a: LocalDate,
        b: LocalDate?,
    ): LocalDate = if (b != null && b.isBefore(a)) b else a
}
