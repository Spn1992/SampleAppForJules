package com.mysmsapp.privatesms.core.model

import java.time.DayOfWeek
import java.util.EnumSet
import java.util.Locale

enum class RecurrenceFrequency(
    val maxInterval: Int,
) {
    DAILY(maxInterval = RecurrenceRuleParser.MAX_DAILY_INTERVAL),
    WEEKLY(maxInterval = RecurrenceRuleParser.MAX_WEEKLY_INTERVAL),
    MONTHLY(maxInterval = RecurrenceRuleParser.MAX_MONTHLY_INTERVAL),
    YEARLY(maxInterval = RecurrenceRuleParser.MAX_YEARLY_INTERVAL),
}

enum class RecurrenceWeekday(
    val rfc5545Code: String,
    val dayOfWeek: DayOfWeek,
) {
    MO("MO", DayOfWeek.MONDAY),
    TU("TU", DayOfWeek.TUESDAY),
    WE("WE", DayOfWeek.WEDNESDAY),
    TH("TH", DayOfWeek.THURSDAY),
    FR("FR", DayOfWeek.FRIDAY),
    SA("SA", DayOfWeek.SATURDAY),
    SU("SU", DayOfWeek.SUNDAY),
    ;

    companion object {
        fun fromCode(code: String): RecurrenceWeekday? =
            when (code) {
                "MO" -> MO
                "TU" -> TU
                "WE" -> WE
                "TH" -> TH
                "FR" -> FR
                "SA" -> SA
                "SU" -> SU
                else -> null
            }

        fun fromDayOfWeek(dayOfWeek: DayOfWeek): RecurrenceWeekday =
            when (dayOfWeek) {
                DayOfWeek.MONDAY -> MO
                DayOfWeek.TUESDAY -> TU
                DayOfWeek.WEDNESDAY -> WE
                DayOfWeek.THURSDAY -> TH
                DayOfWeek.FRIDAY -> FR
                DayOfWeek.SATURDAY -> SA
                DayOfWeek.SUNDAY -> SU
            }
    }
}

data class ParsedRecurrenceRule(
    val frequency: RecurrenceFrequency,
    val interval: Int = 1,
    val byDays: List<RecurrenceWeekday> = emptyList(),
) {
    init {
        require(interval in 1..frequency.maxInterval) {
            "Interval $interval out of range 1..${frequency.maxInterval} for $frequency"
        }
        require(byDays.isEmpty() || frequency == RecurrenceFrequency.WEEKLY) {
            "BYDAY is only supported for WEEKLY frequency"
        }
    }

    val canonicalRule: String
        get() =
            buildString {
                append("FREQ=")
                append(frequency.name)
                append(";INTERVAL=")
                append(interval)
                if (frequency == RecurrenceFrequency.WEEKLY && byDays.isNotEmpty()) {
                    append(";BYDAY=")
                    append(
                        byDays
                            .distinct()
                            .sortedBy { it.ordinal }
                            .joinToString(",") { it.rfc5545Code },
                    )
                }
            }
}

/**
 * Pure RFC 5545 RRULE parser and normalizer shared between telephony scheduling,
 * backup/restore, and UI components.
 *
 * Supported clauses:
 * - `FREQ=DAILY|WEEKLY|MONTHLY|YEARLY`
 * - `INTERVAL=<1..max>` (defaults to 1 when omitted)
 * - `BYDAY=MO,TU,WE,TH,FR,SA,SU` (only valid when `FREQ=WEEKLY`, normalized to Mon..Sun order)
 *
 * Rejects unknown keys, duplicate keys, malformed tokens, out-of-range intervals,
 * empty/invalid/duplicate `BYDAY` entries, and `BYDAY` on non-weekly frequencies.
 */
object RecurrenceRuleParser {
    const val RULE_DAILY = "FREQ=DAILY;INTERVAL=1"
    const val RULE_WEEKLY = "FREQ=WEEKLY;INTERVAL=1"
    const val RULE_MONTHLY = "FREQ=MONTHLY;INTERVAL=1"
    const val RULE_YEARLY = "FREQ=YEARLY;INTERVAL=1"

    const val MAX_DAILY_INTERVAL = 365
    const val MAX_WEEKLY_INTERVAL = 52
    const val MAX_MONTHLY_INTERVAL = 120
    const val MAX_YEARLY_INTERVAL = 10

    fun normalize(rawRule: String?): String? = parse(rawRule)?.canonicalRule

    @Suppress("ReturnCount")
    fun parse(rawRule: String?): ParsedRecurrenceRule? {
        val trimmed = rawRule?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        val parts = parseRuleParts(trimmed) ?: return null
        if (parts.keys.any { it != "FREQ" && it != "INTERVAL" && it != "BYDAY" }) return null
        val frequency = parseFrequency(parts["FREQ"]) ?: return null
        val interval = parseInterval(parts["INTERVAL"], frequency) ?: return null
        val rawByDay = parts["BYDAY"]
        val byDays =
            if (rawByDay == null) {
                emptyList()
            } else {
                if (frequency != RecurrenceFrequency.WEEKLY) return null
                parseByDays(rawByDay) ?: return null
            }
        return ParsedRecurrenceRule(
            frequency = frequency,
            interval = interval,
            byDays = byDays,
        )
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

    private fun parseFrequency(rawFreq: String?): RecurrenceFrequency? =
        when (rawFreq) {
            "DAILY" -> RecurrenceFrequency.DAILY
            "WEEKLY" -> RecurrenceFrequency.WEEKLY
            "MONTHLY" -> RecurrenceFrequency.MONTHLY
            "YEARLY" -> RecurrenceFrequency.YEARLY
            else -> null
        }

    private fun parseInterval(
        rawInterval: String?,
        frequency: RecurrenceFrequency,
    ): Int? {
        val interval =
            if (rawInterval == null) {
                1
            } else {
                rawInterval.takeIf { it.all(Char::isDigit) }?.toIntOrNull() ?: return null
            }
        return interval.takeIf { it in 1..frequency.maxInterval }
    }

    @Suppress("ReturnCount")
    private fun parseByDays(rawByDay: String): List<RecurrenceWeekday>? {
        val tokens = rawByDay.split(',')
        if (tokens.isEmpty()) return null
        val seen = EnumSet.noneOf(RecurrenceWeekday::class.java)
        for (rawToken in tokens) {
            val code = rawToken.trim()
            if (code.isEmpty()) return null
            val day = RecurrenceWeekday.fromCode(code) ?: return null
            if (!seen.add(day)) return null
        }
        return seen.takeIf { it.isNotEmpty() }?.toList()?.sortedBy { it.ordinal }
    }
}
