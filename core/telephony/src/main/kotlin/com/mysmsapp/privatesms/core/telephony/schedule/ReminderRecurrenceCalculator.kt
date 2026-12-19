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
    const val RULE_BIMONTHLY = "FREQ=MONTHLY;INTERVAL=2"
    const val RULE_QUARTERLY = "FREQ=MONTHLY;INTERVAL=3"
    const val RULE_SEMIANNUALLY = "FREQ=MONTHLY;INTERVAL=6"
    const val RULE_YEARLY = "FREQ=YEARLY;INTERVAL=1"
    const val MAX_MONTHLY_INTERVAL = 120

    private enum class Frequency {
        DAILY,
        WEEKLY,
        MONTHLY,
        YEARLY,
    }

    private data class ParsedRule(
        val frequency: Frequency,
        val interval: Int,
    ) {
        val canonicalRule: String
            get() = "FREQ=${frequency.name};INTERVAL=$interval"
    }

    /**
     * Returns the canonical uppercase rule string if [rawRule] is a supported RFC 5545 rule
     * (daily, weekly, yearly with `INTERVAL=1`, or monthly with a positive integer `INTERVAL`
     * up to [MAX_MONTHLY_INTERVAL]), or `null` for null, blank, or unsupported rules.
     */
    fun normalizeSupportedRule(rawRule: String?): String? = parseSupportedRule(rawRule)?.canonicalRule

    fun isRecurring(rawRule: String?): Boolean = parseSupportedRule(rawRule) != null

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
        val parsedRule = parseSupportedRule(recurrenceRule) ?: return null
        val baseDateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(baseEpochMillis), zoneId)
        val nowDateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMillis), zoneId)

        var step = estimateStartingStep(baseDateTime, nowDateTime, parsedRule)
        var candidate = advanceBySteps(baseDateTime, parsedRule, step)
        while (candidate.toInstant().toEpochMilli() <= nowEpochMillis) {
            step += 1L
            candidate = advanceBySteps(baseDateTime, parsedRule, step)
        }
        return candidate.toInstant().toEpochMilli()
    }

    @Suppress("ReturnCount")
    private fun parseSupportedRule(rawRule: String?): ParsedRule? {
        val trimmed = rawRule?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        val parts = parseRuleParts(trimmed) ?: return null
        if (parts.keys.any { it != "FREQ" && it != "INTERVAL" }) return null
        val frequency = parseFrequency(parts["FREQ"]) ?: return null
        val interval = parseIntervalForFrequency(parts["INTERVAL"], frequency) ?: return null
        return ParsedRule(frequency = frequency, interval = interval)
    }

    @Suppress("ReturnCount")
    private fun parseRuleParts(trimmedRule: String): Map<String, String>? {
        val parts = LinkedHashMap<String, String>()
        for (rawToken in trimmedRule.split(';')) {
            val token = rawToken.trim()
            if (token.isEmpty()) continue
            val sep = token.indexOf('=')
            if (sep <= 0 || sep == token.lastIndex) return null
            val key = token.substring(0, sep).trim()
            val value = token.substring(sep + 1).trim()
            if (key.isEmpty() || value.isEmpty() || key in parts) return null
            parts[key] = value
        }
        return parts.takeIf { it.isNotEmpty() }
    }

    private fun parseFrequency(rawFreq: String?): Frequency? =
        when (rawFreq) {
            "DAILY" -> Frequency.DAILY
            "WEEKLY" -> Frequency.WEEKLY
            "MONTHLY" -> Frequency.MONTHLY
            "YEARLY" -> Frequency.YEARLY
            else -> null
        }

    private fun parseIntervalForFrequency(
        rawInterval: String?,
        frequency: Frequency,
    ): Int? {
        val interval =
            if (rawInterval == null) {
                1
            } else {
                rawInterval.takeIf { it.all(Char::isDigit) }?.toIntOrNull() ?: return null
            }
        val valid =
            when (frequency) {
                Frequency.MONTHLY -> interval in 1..MAX_MONTHLY_INTERVAL
                Frequency.DAILY, Frequency.WEEKLY, Frequency.YEARLY -> interval == 1
            }
        return interval.takeIf { valid }
    }

    private fun estimateStartingStep(
        baseDateTime: ZonedDateTime,
        nowDateTime: ZonedDateTime,
        parsedRule: ParsedRule,
    ): Long {
        if (!nowDateTime.isAfter(baseDateTime)) return 1L
        val unit =
            when (parsedRule.frequency) {
                Frequency.DAILY -> ChronoUnit.DAYS
                Frequency.WEEKLY -> ChronoUnit.WEEKS
                Frequency.MONTHLY -> ChronoUnit.MONTHS
                Frequency.YEARLY -> ChronoUnit.YEARS
            }
        val elapsedUnits = unit.between(baseDateTime, nowDateTime)
        val elapsedCycles = elapsedUnits / parsedRule.interval.toLong()
        return (elapsedCycles - 1L).coerceAtLeast(1L)
    }

    private fun advanceBySteps(
        baseDateTime: ZonedDateTime,
        parsedRule: ParsedRule,
        steps: Long,
    ): ZonedDateTime =
        when (parsedRule.frequency) {
            Frequency.DAILY -> baseDateTime.plusDays(steps)
            Frequency.WEEKLY -> baseDateTime.plusWeeks(steps)
            Frequency.MONTHLY -> baseDateTime.plusMonths(steps * parsedRule.interval.toLong())
            Frequency.YEARLY -> baseDateTime.plusYears(steps)
        }
}
