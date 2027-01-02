package com.mysmsapp.privatesms.core.telephony.schedule

import com.mysmsapp.privatesms.core.model.ParsedRecurrenceRule
import com.mysmsapp.privatesms.core.model.RecurrenceFrequency
import com.mysmsapp.privatesms.core.model.RecurrenceRuleParser
import com.mysmsapp.privatesms.core.model.RecurrenceWeekday
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * Pure RFC 5545 recurrence calculator for preset and custom reminder / scheduled-SMS rules.
 *
 * Uses [ZoneId] and [ZonedDateTime] so wall-clock local times are preserved across Daylight
 * Saving Time transitions, month-end dates clamp cleanly (e.g., Jan 31 -> Feb 28/29), leap-day
 * yearly reminders clamp to Feb 28 in non-leap years, weekly `BYDAY` sets advance across
 * multi-week intervals accurately, and overdue completions advance step-by-step until the next
 * occurrence is strictly in the future relative to `nowEpochMillis`.
 */
object ReminderRecurrenceCalculator {
    const val RULE_DAILY = RecurrenceRuleParser.RULE_DAILY
    const val RULE_WEEKLY = RecurrenceRuleParser.RULE_WEEKLY
    const val RULE_MONTHLY = RecurrenceRuleParser.RULE_MONTHLY
    const val RULE_YEARLY = RecurrenceRuleParser.RULE_YEARLY
    const val MAX_DAILY_INTERVAL = RecurrenceRuleParser.MAX_DAILY_INTERVAL
    const val MAX_WEEKLY_INTERVAL = RecurrenceRuleParser.MAX_WEEKLY_INTERVAL
    const val MAX_MONTHLY_INTERVAL = RecurrenceRuleParser.MAX_MONTHLY_INTERVAL
    const val MAX_YEARLY_INTERVAL = RecurrenceRuleParser.MAX_YEARLY_INTERVAL

    /**
     * Returns the canonical uppercase rule string if [rawRule] is a supported RFC 5545 rule
     * (bounded `INTERVAL` for `DAILY`/`WEEKLY`/`MONTHLY`/`YEARLY`, plus optional canonical
     * `BYDAY` weekday sets on `FREQ=WEEKLY`), or `null` for null, blank, or unsupported rules.
     */
    fun normalizeSupportedRule(rawRule: String?): String? = RecurrenceRuleParser.normalize(rawRule)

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
        val parsedRule = RecurrenceRuleParser.parse(recurrenceRule) ?: return null
        val baseDateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(baseEpochMillis), zoneId)
        val nowDateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMillis), zoneId)

        if (parsedRule.frequency == RecurrenceFrequency.WEEKLY && parsedRule.byDays.isNotEmpty()) {
            return computeNextWeeklyByDayEpochMillis(
                baseDateTime = baseDateTime,
                nowDateTime = nowDateTime,
                nowEpochMillis = nowEpochMillis,
                intervalWeeks = parsedRule.interval,
                byDays = parsedRule.byDays,
            )
        }

        var step = estimateStartingStep(baseDateTime, nowDateTime, parsedRule)
        var candidate = advanceBySteps(baseDateTime, parsedRule, step)
        while (candidate.toInstant().toEpochMilli() <= nowEpochMillis) {
            step += 1L
            candidate = advanceBySteps(baseDateTime, parsedRule, step)
        }
        return candidate.toInstant().toEpochMilli()
    }

    private fun computeNextWeeklyByDayEpochMillis(
        baseDateTime: ZonedDateTime,
        nowDateTime: ZonedDateTime,
        nowEpochMillis: Long,
        intervalWeeks: Int,
        byDays: List<RecurrenceWeekday>,
    ): Long {
        val zoneId = baseDateTime.zone
        val baseEpochMillis = baseDateTime.toInstant().toEpochMilli()
        val localTime: LocalTime = baseDateTime.toLocalTime()
        val baseWeekStart: LocalDate =
            baseDateTime.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val effectiveFloorMillis = maxOf(baseEpochMillis, nowEpochMillis)

        var weekCycle =
            if (!nowDateTime.isAfter(baseDateTime)) {
                0L
            } else {
                val nowWeekStart = nowDateTime.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val elapsedWeeks = ChronoUnit.WEEKS.between(baseWeekStart, nowWeekStart).coerceAtLeast(0L)
                (elapsedWeeks / intervalWeeks.toLong() - 1L).coerceAtLeast(0L)
            }

        while (true) {
            val cycleWeekStart = baseWeekStart.plusWeeks(weekCycle * intervalWeeks.toLong())
            for (weekday in byDays) {
                val candidateDate = cycleWeekStart.plusDays(weekday.ordinal.toLong())
                val candidateMillis =
                    candidateDate
                        .atTime(localTime)
                        .atZone(zoneId)
                        .toInstant()
                        .toEpochMilli()
                if (candidateMillis > effectiveFloorMillis) {
                    return candidateMillis
                }
            }
            weekCycle += 1L
        }
    }

    private fun estimateStartingStep(
        baseDateTime: ZonedDateTime,
        nowDateTime: ZonedDateTime,
        parsedRule: ParsedRecurrenceRule,
    ): Long {
        if (!nowDateTime.isAfter(baseDateTime)) return 1L
        val unit =
            when (parsedRule.frequency) {
                RecurrenceFrequency.DAILY -> ChronoUnit.DAYS
                RecurrenceFrequency.WEEKLY -> ChronoUnit.WEEKS
                RecurrenceFrequency.MONTHLY -> ChronoUnit.MONTHS
                RecurrenceFrequency.YEARLY -> ChronoUnit.YEARS
            }
        val elapsedUnits = unit.between(baseDateTime, nowDateTime)
        val elapsedCycles = elapsedUnits / parsedRule.interval.toLong()
        return (elapsedCycles - 1L).coerceAtLeast(1L)
    }

    private fun advanceBySteps(
        baseDateTime: ZonedDateTime,
        parsedRule: ParsedRecurrenceRule,
        steps: Long,
    ): ZonedDateTime {
        val totalUnits = steps * parsedRule.interval.toLong()
        return when (parsedRule.frequency) {
            RecurrenceFrequency.DAILY -> baseDateTime.plusDays(totalUnits)
            RecurrenceFrequency.WEEKLY -> baseDateTime.plusWeeks(totalUnits)
            RecurrenceFrequency.MONTHLY -> baseDateTime.plusMonths(totalUnits)
            RecurrenceFrequency.YEARLY -> baseDateTime.plusYears(totalUnits)
        }
    }
}
