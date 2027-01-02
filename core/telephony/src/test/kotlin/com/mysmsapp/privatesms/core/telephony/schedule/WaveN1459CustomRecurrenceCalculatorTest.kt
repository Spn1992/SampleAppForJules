package com.mysmsapp.privatesms.core.telephony.schedule

import com.mysmsapp.privatesms.core.model.ParsedRecurrenceRule
import com.mysmsapp.privatesms.core.model.RecurrenceFrequency
import com.mysmsapp.privatesms.core.model.RecurrenceRuleParser
import com.mysmsapp.privatesms.core.model.RecurrenceWeekday
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class WaveN1459CustomRecurrenceCalculatorTest {
    private val utc: ZoneId = ZoneId.of("UTC")
    private val newYork: ZoneId = ZoneId.of("America/New_York")

    @Test
    fun `normalizeSupportedRule accepts bounded intervals and canonicalizes weekly BYDAY`() {
        assertEquals("FREQ=DAILY;INTERVAL=1", ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=DAILY"))
        assertEquals("FREQ=DAILY;INTERVAL=365", ReminderRecurrenceCalculator.normalizeSupportedRule("freq=daily;interval=365"))
        assertEquals("FREQ=WEEKLY;INTERVAL=52", ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=WEEKLY;INTERVAL=52"))
        assertEquals("FREQ=MONTHLY;INTERVAL=120", ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=MONTHLY;INTERVAL=120"))
        assertEquals("FREQ=YEARLY;INTERVAL=10", ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=YEARLY;INTERVAL=10"))

        assertEquals(
            "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR",
            ReminderRecurrenceCalculator.normalizeSupportedRule("  freq=weekly ; byday=fr, mo, we ; interval=2 "),
        )
        assertEquals(
            "FREQ=WEEKLY;INTERVAL=1;BYDAY=SA,SU",
            ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=WEEKLY;BYDAY=SU,SA"),
        )
    }

    @Test
    fun `normalizeSupportedRule rejects unknown keys, duplicate keys, out-of-range intervals, and invalid BYDAY`() {
        val invalidRules =
            listOf(
                "",
                "   ",
                "FREQ=HOURLY;INTERVAL=1",
                "FREQ=DAILY;INTERVAL=0",
                "FREQ=DAILY;INTERVAL=-1",
                "FREQ=DAILY;INTERVAL=366",
                "FREQ=WEEKLY;INTERVAL=53",
                "FREQ=MONTHLY;INTERVAL=121",
                "FREQ=YEARLY;INTERVAL=11",
                "FREQ=DAILY;INTERVAL=1;BYDAY=MO",
                "FREQ=MONTHLY;INTERVAL=1;BYDAY=MO",
                "FREQ=YEARLY;INTERVAL=1;BYDAY=MO",
                "FREQ=WEEKLY;INTERVAL=1;BYDAY=",
                "FREQ=WEEKLY;INTERVAL=1;BYDAY=XX",
                "FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,,WE",
                "FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,MO",
                "FREQ=WEEKLY;INTERVAL=1;COUNT=5",
                "FREQ=WEEKLY;FREQ=DAILY",
                "FREQ=WEEKLY;INTERVAL=1;INTERVAL=2",
                "FREQ=WEEKLY;BYDAY=MO;BYDAY=TU",
                "MALFORMED_TOKEN",
            )
        invalidRules.forEach { rule ->
            assertNull("Expected null for invalid rule: '$rule'", ReminderRecurrenceCalculator.normalizeSupportedRule(rule))
            assertNull("Expected RecurrenceRuleParser.parse to reject: '$rule'", RecurrenceRuleParser.parse(rule))
        }
    }

    @Test
    fun `weekly BYDAY advances within week and jumps by interval across week boundaries`() {
        // 2026-01-05 is Monday 09:00 UTC. Every 2 weeks on MO, WE, FR.
        val mon = ZonedDateTime.of(2026, 1, 5, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        val rule = "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR"

        // Next after Mon Jan 5 -> Wed Jan 7 (same active week)
        val expectedWed = ZonedDateTime.of(2026, 1, 7, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            expectedWed,
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = mon,
                recurrenceRule = rule,
                nowEpochMillis = mon + 1_000L,
                zoneId = utc,
            ),
        )

        // Next after Wed Jan 7 -> Fri Jan 9 (same active week)
        val expectedFri = ZonedDateTime.of(2026, 1, 9, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            expectedFri,
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = expectedWed,
                recurrenceRule = rule,
                nowEpochMillis = expectedWed + 1_000L,
                zoneId = utc,
            ),
        )

        // Next after Fri Jan 9 -> Mon Jan 19 (skips week of Jan 12 because INTERVAL=2)
        val expectedNextCycleMon = ZonedDateTime.of(2026, 1, 19, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            expectedNextCycleMon,
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = expectedFri,
                recurrenceRule = rule,
                nowEpochMillis = expectedFri + 1_000L,
                zoneId = utc,
            ),
        )

        // Overdue catch-up: base Mon Jan 5, now is Thu Jan 22 -> next occurrence is Fri Jan 23
        val thuJan22 = ZonedDateTime.of(2026, 1, 22, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        val expectedFriJan23 = ZonedDateTime.of(2026, 1, 23, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            expectedFriJan23,
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = mon,
                recurrenceRule = rule,
                nowEpochMillis = thuJan22,
                zoneId = utc,
            ),
        )
    }

    @Test
    fun `daily and yearly custom intervals preserve wall-clock time across DST and leap days`() {
        // Spring forward in America/New_York: 2026-03-08 02:00 -> 03:00
        val satBeforeDst = ZonedDateTime.of(2026, 3, 7, 9, 30, 0, 0, newYork).toInstant().toEpochMilli()
        val expectedTueAfterDst = ZonedDateTime.of(2026, 3, 10, 9, 30, 0, 0, newYork).toInstant().toEpochMilli()
        assertEquals(
            expectedTueAfterDst,
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = satBeforeDst,
                recurrenceRule = "FREQ=DAILY;INTERVAL=3",
                nowEpochMillis = satBeforeDst + 1_000L,
                zoneId = newYork,
            ),
        )

        // Fall back in America/New_York: 2026-11-01 02:00 -> 01:00
        val satBeforeFallBack = ZonedDateTime.of(2026, 10, 31, 8, 15, 0, 0, newYork).toInstant().toEpochMilli()
        val expectedMonAfterFallBack = ZonedDateTime.of(2026, 11, 2, 8, 15, 0, 0, newYork).toInstant().toEpochMilli()
        assertEquals(
            expectedMonAfterFallBack,
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = satBeforeFallBack,
                recurrenceRule = "FREQ=DAILY;INTERVAL=2",
                nowEpochMillis = satBeforeFallBack + 1_000L,
                zoneId = newYork,
            ),
        )

        // Leap day Feb 29, 2024 + 2 years -> Feb 28, 2026; + 4 years -> Feb 29, 2028
        val feb29 = ZonedDateTime.of(2024, 2, 29, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 2, 28, 10, 0, 0, 0, utc).toInstant().toEpochMilli(),
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = feb29,
                recurrenceRule = "FREQ=YEARLY;INTERVAL=2",
                nowEpochMillis = feb29 + 1_000L,
                zoneId = utc,
            ),
        )
        assertEquals(
            ZonedDateTime.of(2028, 2, 29, 10, 0, 0, 0, utc).toInstant().toEpochMilli(),
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = feb29,
                recurrenceRule = "FREQ=YEARLY;INTERVAL=4",
                nowEpochMillis = feb29 + 1_000L,
                zoneId = utc,
            ),
        )
    }

    @Test
    fun `ParsedRecurrenceRule canonicalizes and detects standard vs custom rules`() {
        val standard = RecurrenceRuleParser.parse("FREQ=WEEKLY;INTERVAL=1")!!
        assertEquals(RecurrenceFrequency.WEEKLY, standard.frequency)
        assertEquals(1, standard.interval)
        assertEquals(emptyList<RecurrenceWeekday>(), standard.byDays)
        assertEquals("FREQ=WEEKLY;INTERVAL=1", standard.canonicalRule)

        val custom =
            ParsedRecurrenceRule(
                frequency = RecurrenceFrequency.WEEKLY,
                interval = 2,
                byDays = listOf(RecurrenceWeekday.FR, RecurrenceWeekday.MO),
            )
        assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,FR", custom.canonicalRule)
    }
}
