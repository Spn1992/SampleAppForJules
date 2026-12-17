package com.mysmsapp.privatesms.core.telephony.schedule

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Pure RFC 5545 recurrence calculator for canonical preset reminder rules.
 *
 * Uses [ZoneId] and [ZonedDateTime] so wall-clock local times are preserved across Daylight
 * Saving Time transitions, month-end dates clamp cleanly (e.g., Jan 31 -> Feb 28/29), leap-day
 * yearly reminders clamp to Feb 28 in non-leap years, and overdue completions advance
 * step-by-step until the next occurrence is strictly in the future relative to `nowEpochMillis`.
 */
object ReminderRecurrenceCalculator {
    const val RULE_DAILY = "FREQ=DAILY;INTERVAL=1"
    const val RULE_WEEKLY = "FREQ=WEEKLY;INTERVAL=1"
    const val RULE_MONTHLY = "FREQ=MONTHLY;INTERVAL=1"
    const val RULE_YEARLY = "FREQ=YEARLY;INTERVAL=1"

    private val SUPPORTED_RULES: Set<String> =
        setOf(
            RULE_DAILY,
            RULE_WEEKLY,
            RULE_MONTHLY,
            RULE_YEARLY,
        )

    /**
     * Returns the canonical uppercase rule string if [rawRule] is one of the supported preset
     * RFC 5545 rules, or `null` for null, blank, or unsupported rules (treated as non-recurring).
     */
    fun normalizeSupportedRule(rawRule: String?): String? {
        val candidate = rawRule?.trim()?.uppercase(Locale.ROOT) ?: return null
        return candidate.takeIf { it in SUPPORTED_RULES }
    }

    fun isRecurring(rawRule: String?): Boolean = normalizeSupportedRule(rawRule) != null

    /**
     * Computes the next occurrence strictly after [nowEpochMillis] (and at least one recurrence
     * cycle after [baseEpochMillis]) in [zoneId], or `null` if [recurrenceRule] is not a
     * supported recurring rule.
     */
    fun computeNextOccurrenceEpochMillis(
        baseEpochMillis: Long,
        recurrenceRule: String?,
        nowEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val canonicalRule = normalizeSupportedRule(recurrenceRule) ?: return null
        val baseDateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(baseEpochMillis), zoneId)
        val nowDateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMillis), zoneId)

        var step = estimateStartingStep(baseDateTime, nowDateTime, canonicalRule)
        var candidate = advanceBySteps(baseDateTime, canonicalRule, step)
        while (candidate.toInstant().toEpochMilli() <= nowEpochMillis) {
            step += 1L
            candidate = advanceBySteps(baseDateTime, canonicalRule, step)
        }
        return candidate.toInstant().toEpochMilli()
    }

    private fun estimateStartingStep(
        baseDateTime: ZonedDateTime,
        nowDateTime: ZonedDateTime,
        canonicalRule: String,
    ): Long {
        if (!nowDateTime.isAfter(baseDateTime)) return 1L
        val unit =
            when (canonicalRule) {
                RULE_DAILY -> ChronoUnit.DAYS
                RULE_WEEKLY -> ChronoUnit.WEEKS
                RULE_MONTHLY -> ChronoUnit.MONTHS
                RULE_YEARLY -> ChronoUnit.YEARS
                else -> return 1L
            }
        val elapsedUnits = unit.between(baseDateTime, nowDateTime)
        return (elapsedUnits - 1L).coerceAtLeast(1L)
    }

    private fun advanceBySteps(
        baseDateTime: ZonedDateTime,
        canonicalRule: String,
        steps: Long,
    ): ZonedDateTime =
        when (canonicalRule) {
            RULE_DAILY -> baseDateTime.plusDays(steps)
            RULE_WEEKLY -> baseDateTime.plusWeeks(steps)
            RULE_MONTHLY -> baseDateTime.plusMonths(steps)
            RULE_YEARLY -> baseDateTime.plusYears(steps)
            else -> baseDateTime
        }
}
