package com.mysmsapp.privatesms.feature.reminders

import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class RemindersCalendarCalculatorTest {
    private val zoneId: ZoneId = ZoneId.of("Asia/Kolkata")
    private val fixedNowMillis: Long = epochMillis(2026, 5, 15, 10, 0)

    @Test
    fun resolveReminderDate_prefersEventEpochAndFallsBackToTriggerEpoch() {
        val withEvent =
            sampleReminder(
                id = "r1",
                eventEpochMillis = epochMillis(2026, 5, 20, 9, 0),
                triggerEpochMillis = epochMillis(2026, 5, 18, 9, 0),
            )
        val fallbackTrigger =
            sampleReminder(
                id = "r2",
                eventEpochMillis = 0L,
                triggerEpochMillis = epochMillis(2026, 5, 18, 9, 0),
            )
        val missingBoth =
            sampleReminder(
                id = "r3",
                eventEpochMillis = 0L,
                triggerEpochMillis = 0L,
            )

        assertEquals(
            LocalDate.of(2026, 5, 20),
            RemindersCalendarCalculator.resolveReminderDate(withEvent, zoneId),
        )
        assertEquals(
            LocalDate.of(2026, 5, 18),
            RemindersCalendarCalculator.resolveReminderDate(fallbackTrigger, zoneId),
        )
        assertNull(RemindersCalendarCalculator.resolveReminderDate(missingBoth, zoneId))
    }

    @Test
    fun buildCalendarMonth_classifiesOverdueDueTodayUpcomingAndCompleted() {
        val overduePast =
            sampleReminder(
                id = "over-past",
                eventEpochMillis = epochMillis(2026, 5, 10, 12, 0),
                isOverdue = true,
            )
        val overdueImplicit =
            sampleReminder(
                id = "over-implicit",
                eventEpochMillis = epochMillis(2026, 5, 10, 18, 0),
                isOverdue = false,
            )
        val dueToday =
            sampleReminder(
                id = "today-1",
                eventEpochMillis = epochMillis(2026, 5, 15, 15, 0),
            )
        val upcoming =
            sampleReminder(
                id = "upcoming-1",
                eventEpochMillis = epochMillis(2026, 5, 22, 9, 0),
            )
        val completed =
            sampleReminder(
                id = "done-1",
                eventEpochMillis = epochMillis(2026, 5, 12, 9, 0),
                isCompleted = true,
            )

        val month =
            RemindersCalendarCalculator.buildCalendarMonth(
                reminders = listOf(overduePast, overdueImplicit, dueToday, upcoming, completed),
                displayedYearMonth = YearMonth.of(2026, 5),
                referenceTimeMillis = fixedNowMillis,
                zoneId = zoneId,
            )

        val day10 = month.days[9]
        val day12 = month.days[11]
        val day15 = month.days[14]
        val day22 = month.days[21]

        assertEquals(2, day10.overdueCount)
        assertTrue(day10.hasOverdue)
        assertEquals(1, day12.completedCount)
        assertTrue(day12.hasCompleted)
        assertTrue(day15.isToday)
        assertEquals(1, day15.dueTodayCount)
        assertEquals(1, day22.upcomingCount)
        assertEquals(5, month.monthReminderCount)
        assertEquals(5, month.agendaReminders.size)
        assertFalse(month.showTodayButton)
    }

    @Test
    fun buildCalendarMonth_filtersAgendaToSelectedDateAndClearsAcrossMonthChange() {
        val may15 = sampleReminder(id = "r15", eventEpochMillis = epochMillis(2026, 5, 15, 11, 0))
        val may20 = sampleReminder(id = "r20", eventEpochMillis = epochMillis(2026, 5, 20, 11, 0))
        val june05 = sampleReminder(id = "r05", eventEpochMillis = epochMillis(2026, 6, 5, 11, 0))

        val selectedMay20 =
            RemindersCalendarCalculator.buildCalendarMonth(
                reminders = listOf(may15, may20, june05),
                displayedYearMonth = YearMonth.of(2026, 5),
                selectedDate = LocalDate.of(2026, 5, 20),
                referenceTimeMillis = fixedNowMillis,
                zoneId = zoneId,
            )

        assertEquals(LocalDate.of(2026, 5, 20), selectedMay20.selectedDate)
        assertEquals(listOf("r20"), selectedMay20.agendaReminders.map { it.reminderId })
        assertTrue(selectedMay20.showTodayButton)

        val juneMonth =
            RemindersCalendarCalculator.buildCalendarMonth(
                reminders = listOf(may15, may20, june05),
                displayedYearMonth = YearMonth.of(2026, 6),
                selectedDate = LocalDate.of(2026, 5, 20),
                referenceTimeMillis = fixedNowMillis,
                zoneId = zoneId,
            )

        assertNull(juneMonth.selectedDate)
        assertEquals(listOf("r05"), juneMonth.agendaReminders.map { it.reminderId })
        assertTrue(juneMonth.showTodayButton)
    }

    @Test
    fun collectCalendarReminders_respectsCompletedFilterAndDeduplicatesActiveSuggested() {
        val active = sampleReminder(id = "a1", eventEpochMillis = epochMillis(2026, 5, 16, 9, 0))
        val suggested = sampleReminder(id = "s1", eventEpochMillis = epochMillis(2026, 5, 17, 9, 0))
        val duplicateSuggested = sampleReminder(id = "a1", eventEpochMillis = epochMillis(2026, 5, 16, 9, 0))
        val completed =
            sampleReminder(
                id = "c1",
                eventEpochMillis = epochMillis(2026, 5, 14, 9, 0),
                isCompleted = true,
            )

        val activeCollected =
            RemindersCalendarCalculator.collectCalendarReminders(
                activeReminders = listOf(active),
                suggestedReminders = listOf(suggested, duplicateSuggested),
                completedReminders = listOf(completed),
                isCompletedFilter = false,
            )
        assertEquals(listOf("a1", "s1"), activeCollected.map { it.reminderId })

        val completedCollected =
            RemindersCalendarCalculator.collectCalendarReminders(
                activeReminders = listOf(active),
                suggestedReminders = listOf(suggested),
                completedReminders = listOf(completed),
                isCompletedFilter = true,
            )
        assertEquals(listOf("c1"), completedCollected.map { it.reminderId })
    }

    @Test
    fun buildCalendarMonth_computesSundayFirstLeadingEmptyCellsAcrossMonths() {
        // May 1, 2026 is Friday -> Sunday-first offset is 5 (Sun..Thu empty).
        val may2026 =
            RemindersCalendarCalculator.buildCalendarMonth(
                reminders = emptyList(),
                displayedYearMonth = YearMonth.of(2026, 5),
                referenceTimeMillis = fixedNowMillis,
                zoneId = zoneId,
                locale = Locale.US,
            )
        assertEquals(5, may2026.leadingEmptyCellCount)
        assertEquals(31, may2026.days.size)

        // February 1, 2026 is Sunday -> Sunday-first offset is 0.
        val feb2026 =
            RemindersCalendarCalculator.buildCalendarMonth(
                reminders = emptyList(),
                displayedYearMonth = YearMonth.of(2026, 2),
                referenceTimeMillis = fixedNowMillis,
                zoneId = zoneId,
                locale = Locale.US,
            )
        assertEquals(0, feb2026.leadingEmptyCellCount)
        assertEquals(28, feb2026.days.size)
    }

    @Test
    fun buildCalendarMonth_computesMondayFirstLeadingEmptyCellsForUkAndFranceLocales() {
        // May 1, 2026 is Friday -> Monday-first offset is 4 (Mon..Thu empty).
        val mayUk =
            RemindersCalendarCalculator.buildCalendarMonth(
                reminders = emptyList(),
                displayedYearMonth = YearMonth.of(2026, 5),
                referenceTimeMillis = fixedNowMillis,
                zoneId = zoneId,
                locale = Locale.UK,
            )
        assertEquals(4, mayUk.leadingEmptyCellCount)

        // February 1, 2026 is Sunday -> Monday-first offset is 6 (Mon..Sat empty).
        val febFrance =
            RemindersCalendarCalculator.buildCalendarMonth(
                reminders = emptyList(),
                displayedYearMonth = YearMonth.of(2026, 2),
                referenceTimeMillis = fixedNowMillis,
                zoneId = zoneId,
                locale = Locale.FRANCE,
            )
        assertEquals(6, febFrance.leadingEmptyCellCount)

        // June 1, 2026 is Monday -> Monday-first offset is 0.
        val juneUk =
            RemindersCalendarCalculator.buildCalendarMonth(
                reminders = emptyList(),
                displayedYearMonth = YearMonth.of(2026, 6),
                referenceTimeMillis = fixedNowMillis,
                zoneId = zoneId,
                locale = Locale.UK,
            )
        assertEquals(0, juneUk.leadingEmptyCellCount)
    }

    @Test
    fun defaultCreateEventEpochMillis_handlesFutureTodayPastAndNullDates() {
        // Null selected date -> null (retains tomorrow 9:00 AM default).
        assertNull(
            RemindersCalendarCalculator.defaultCreateEventEpochMillis(
                selectedDate = null,
                nowMillis = fixedNowMillis,
                zoneId = zoneId,
            ),
        )

        // Future selected date -> 9:00 AM local time on that date.
        assertEquals(
            epochMillis(2026, 5, 22, 9, 0),
            RemindersCalendarCalculator.defaultCreateEventEpochMillis(
                selectedDate = LocalDate.of(2026, 5, 22),
                nowMillis = fixedNowMillis,
                zoneId = zoneId,
            ),
        )

        // Past selected date -> null (prevents silently scheduling a past alarm).
        assertNull(
            RemindersCalendarCalculator.defaultCreateEventEpochMillis(
                selectedDate = LocalDate.of(2026, 5, 10),
                nowMillis = fixedNowMillis,
                zoneId = zoneId,
            ),
        )

        // Today before 9:00 AM -> today at 9:00 AM.
        val earlyTodayMillis = epochMillis(2026, 5, 15, 7, 30)
        assertEquals(
            epochMillis(2026, 5, 15, 9, 0),
            RemindersCalendarCalculator.defaultCreateEventEpochMillis(
                selectedDate = LocalDate.of(2026, 5, 15),
                nowMillis = earlyTodayMillis,
                zoneId = zoneId,
            ),
        )

        // Today after 9:00 AM -> 1 hour from now (still today and strictly future).
        assertEquals(
            epochMillis(2026, 5, 15, 11, 0),
            RemindersCalendarCalculator.defaultCreateEventEpochMillis(
                selectedDate = LocalDate.of(2026, 5, 15),
                nowMillis = fixedNowMillis,
                zoneId = zoneId,
            ),
        )

        // Today at 23:30 (1 hour later rolls to tomorrow) -> null (falls back to tomorrow 9:00 AM).
        val lateNightMillis = epochMillis(2026, 5, 15, 23, 30)
        assertNull(
            RemindersCalendarCalculator.defaultCreateEventEpochMillis(
                selectedDate = LocalDate.of(2026, 5, 15),
                nowMillis = lateNightMillis,
                zoneId = zoneId,
            ),
        )
    }

    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zoneId).toInstant().toEpochMilli()

    private fun sampleReminder(
        id: String,
        eventEpochMillis: Long,
        triggerEpochMillis: Long = eventEpochMillis,
        isCompleted: Boolean = false,
        isOverdue: Boolean = false,
    ): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = id,
            reminderType = ReminderType.BILL,
            title = "Reminder $id",
            subtitle = "Provider",
            scheduleSummary = "Summary",
            eventEpochMillis = eventEpochMillis,
            triggerEpochMillis = triggerEpochMillis,
            isCompleted = isCompleted,
            isOverdue = isOverdue,
        )
}
