package com.mysmsapp.privatesms.feature.reminders

import com.mysmsapp.privatesms.core.common.CalendarGridMath
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

enum class RemindersViewMode {
    LIST,
    CALENDAR,
}

data class RemindersCalendarDaySummary(
    val date: LocalDate,
    val isToday: Boolean,
    val isSelected: Boolean,
    val reminders: List<ReminderCardUiModel> = emptyList(),
    val overdueCount: Int = 0,
    val dueTodayCount: Int = 0,
    val upcomingCount: Int = 0,
    val completedCount: Int = 0,
) {
    val totalCount: Int
        get() = reminders.size

    val hasReminders: Boolean
        get() = reminders.isNotEmpty()

    val hasOverdue: Boolean
        get() = overdueCount > 0

    val hasDueToday: Boolean
        get() = dueTodayCount > 0

    val hasUpcoming: Boolean
        get() = upcomingCount > 0

    val hasCompleted: Boolean
        get() = completedCount > 0
}

data class RemindersCalendarMonth(
    val displayedYearMonth: YearMonth,
    val today: LocalDate,
    val leadingEmptyCellCount: Int,
    val days: List<RemindersCalendarDaySummary>,
    val selectedDate: LocalDate?,
    val agendaReminders: List<ReminderCardUiModel>,
    val monthReminderCount: Int,
) {
    val showTodayButton: Boolean
        get() = displayedYearMonth != YearMonth.from(today) || selectedDate != null
}

object RemindersCalendarCalculator {
    private const val ONE_MINUTE_MILLIS = 60_000L
    private const val ONE_HOUR_MILLIS = 3_600_000L
    private const val DEFAULT_CREATE_HOUR = 9

    fun localDateOf(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): LocalDate = CalendarGridMath.localDateOf(epochMillis, zoneId)

    /**
     * Resolves a safe future local timestamp for prefilling [ReminderEditorBottomSheet] from a
     * selected calendar date. Returns `null` when [selectedDate] is null or in the past so the
     * editor falls back cleanly to its default tomorrow 9:00 AM seed without scheduling a past alarm.
     */
    fun defaultCreateEventEpochMillis(
        selectedDate: LocalDate?,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val targetDate = selectedDate ?: return null
        val today = localDateOf(nowMillis, zoneId)
        if (targetDate.isBefore(today)) {
            return null
        }
        val nineAmMillis =
            targetDate
                .atTime(DEFAULT_CREATE_HOUR, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        if (targetDate.isAfter(today) || nineAmMillis > nowMillis + ONE_MINUTE_MILLIS) {
            return nineAmMillis
        }
        val inOneHourMillis = nowMillis + ONE_HOUR_MILLIS
        return inOneHourMillis.takeIf { localDateOf(it, zoneId) == targetDate }
    }

    fun effectiveEpochMillis(reminder: ReminderCardUiModel): Long? =
        reminder.eventEpochMillis.takeIf { it > 0L }
            ?: reminder.triggerEpochMillis.takeIf { it > 0L }

    fun resolveReminderDate(
        reminder: ReminderCardUiModel,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): LocalDate? = effectiveEpochMillis(reminder)?.let { localDateOf(it, zoneId) }

    fun collectCalendarReminders(
        activeReminders: List<ReminderCardUiModel>,
        suggestedReminders: List<ReminderCardUiModel>,
        completedReminders: List<ReminderCardUiModel>,
        isCompletedFilter: Boolean,
    ): List<ReminderCardUiModel> {
        if (isCompletedFilter) {
            return completedReminders
        }
        val combined = LinkedHashMap<String, ReminderCardUiModel>(activeReminders.size + suggestedReminders.size)
        activeReminders.forEach { combined[it.reminderId] = it }
        suggestedReminders.forEach { combined.putIfAbsent(it.reminderId, it) }
        return combined.values.toList()
    }

    fun groupRemindersByDate(
        reminders: List<ReminderCardUiModel>,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Map<LocalDate, List<ReminderCardUiModel>> {
        val grouped = LinkedHashMap<LocalDate, MutableList<ReminderCardUiModel>>()
        reminders.forEach { reminder ->
            val date = resolveReminderDate(reminder, zoneId) ?: return@forEach
            grouped.getOrPut(date) { mutableListOf() }.add(reminder)
        }
        val comparator =
            compareBy<ReminderCardUiModel> { effectiveEpochMillis(it) ?: Long.MAX_VALUE }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.reminderId }
        return grouped.mapValues { (_, items) -> items.sortedWith(comparator) }
    }

    @Suppress("LongParameterList")
    fun buildCalendarMonth(
        reminders: List<ReminderCardUiModel>,
        displayedYearMonth: YearMonth? = null,
        selectedDate: LocalDate? = null,
        referenceTimeMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): RemindersCalendarMonth {
        val today = localDateOf(referenceTimeMillis, zoneId)
        val targetMonth = displayedYearMonth ?: selectedDate?.let(YearMonth::from) ?: YearMonth.from(today)
        val effectiveSelectedDate = selectedDate?.takeIf { YearMonth.from(it) == targetMonth }
        val remindersByDate = groupRemindersByDate(reminders, zoneId)
        val daysInMonth = targetMonth.lengthOfMonth()
        val days =
            (1..daysInMonth).map { dayOfMonth ->
                val date = targetMonth.atDay(dayOfMonth)
                buildDaySummary(
                    date = date,
                    today = today,
                    isSelected = date == effectiveSelectedDate,
                    dayReminders = remindersByDate[date].orEmpty(),
                )
            }
        val monthReminders = days.flatMap { it.reminders }
        val agendaReminders =
            if (effectiveSelectedDate != null) {
                remindersByDate[effectiveSelectedDate].orEmpty()
            } else {
                monthReminders
            }
        val leadingEmptyCellCount = CalendarGridMath.leadingEmptyCellCount(targetMonth, locale)
        return RemindersCalendarMonth(
            displayedYearMonth = targetMonth,
            today = today,
            leadingEmptyCellCount = leadingEmptyCellCount,
            days = days,
            selectedDate = effectiveSelectedDate,
            agendaReminders = agendaReminders,
            monthReminderCount = monthReminders.size,
        )
    }

    private fun buildDaySummary(
        date: LocalDate,
        today: LocalDate,
        isSelected: Boolean,
        dayReminders: List<ReminderCardUiModel>,
    ): RemindersCalendarDaySummary {
        var overdueCount = 0
        var dueTodayCount = 0
        var upcomingCount = 0
        var completedCount = 0
        dayReminders.forEach { reminder ->
            when {
                reminder.isCompleted -> completedCount += 1
                reminder.isOverdue || date.isBefore(today) -> overdueCount += 1
                date == today -> dueTodayCount += 1
                else -> upcomingCount += 1
            }
        }
        return RemindersCalendarDaySummary(
            date = date,
            isToday = date == today,
            isSelected = isSelected,
            reminders = dayReminders,
            overdueCount = overdueCount,
            dueTodayCount = dueTodayCount,
            upcomingCount = upcomingCount,
            completedCount = completedCount,
        )
    }
}
