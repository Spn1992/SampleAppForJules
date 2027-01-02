package com.mysmsapp.privatesms.core.designsystem.component

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.model.ParsedRecurrenceRule
import com.mysmsapp.privatesms.core.model.RecurrenceFrequency
import com.mysmsapp.privatesms.core.model.RecurrenceRuleParser
import com.mysmsapp.privatesms.core.model.RecurrenceWeekday

/**
 * Shared human-readable localized recurrence label formatter used across Scheduler list badges,
 * Scheduler edit summaries, and inline Conversation scheduled message cards.
 */
object ScheduleRecurrenceLabelFormatter {
    fun format(
        rawRule: String?,
        resources: Resources,
    ): String? {
        val parsed = RecurrenceRuleParser.parse(rawRule) ?: return null
        return formatParsed(parsed, resources)
    }

    @Composable
    fun format(rawRule: String?): String? = format(rawRule = rawRule, resources = LocalResources.current)

    fun formatBadge(
        rawRule: String?,
        resources: Resources,
    ): String? {
        val parsed = RecurrenceRuleParser.parse(rawRule) ?: return null
        return formatParsedBadge(parsed, resources)
    }

    @Composable
    fun formatBadge(rawRule: String?): String? = formatBadge(rawRule = rawRule, resources = LocalResources.current)

    fun formatParsedBadge(
        parsed: ParsedRecurrenceRule,
        resources: Resources,
    ): String {
        val interval = parsed.interval
        val hasByDays = parsed.frequency == RecurrenceFrequency.WEEKLY && parsed.byDays.isNotEmpty()
        return when {
            hasByDays -> {
                val daysLabel = parsed.byDays.joinToString(", ") { shortWeekdayLabel(it, resources) }
                if (interval == 1) {
                    resources.getString(R.string.schedule_send_repeat_badge_on_days, daysLabel)
                } else {
                    resources.getString(
                        R.string.schedule_send_repeat_badge_every_n_weeks_on_days,
                        interval,
                        daysLabel,
                    )
                }
            }
            interval == 1 ->
                when (parsed.frequency) {
                    RecurrenceFrequency.DAILY -> resources.getString(R.string.schedule_send_repeat_badge_daily)
                    RecurrenceFrequency.WEEKLY -> resources.getString(R.string.schedule_send_repeat_badge_weekly)
                    RecurrenceFrequency.MONTHLY -> resources.getString(R.string.schedule_send_repeat_badge_monthly)
                    RecurrenceFrequency.YEARLY -> resources.getString(R.string.schedule_send_repeat_badge_yearly)
                }
            else ->
                when (parsed.frequency) {
                    RecurrenceFrequency.DAILY ->
                        resources.getQuantityString(R.plurals.schedule_send_repeat_badge_every_n_days, interval, interval)
                    RecurrenceFrequency.WEEKLY ->
                        resources.getQuantityString(R.plurals.schedule_send_repeat_badge_every_n_weeks, interval, interval)
                    RecurrenceFrequency.MONTHLY ->
                        resources.getQuantityString(R.plurals.schedule_send_repeat_badge_every_n_months, interval, interval)
                    RecurrenceFrequency.YEARLY ->
                        resources.getQuantityString(R.plurals.schedule_send_repeat_badge_every_n_years, interval, interval)
                }
        }
    }

    fun formatParsed(
        parsed: ParsedRecurrenceRule,
        resources: Resources,
    ): String {
        val interval = parsed.interval
        val hasByDays = parsed.frequency == RecurrenceFrequency.WEEKLY && parsed.byDays.isNotEmpty()
        return when {
            hasByDays -> {
                val daysLabel = parsed.byDays.joinToString(", ") { shortWeekdayLabel(it, resources) }
                if (interval == 1) {
                    daysLabel
                } else {
                    resources.getString(
                        R.string.schedule_send_repeat_every_n_weeks_on_days,
                        interval,
                        daysLabel,
                    )
                }
            }
            interval == 1 ->
                when (parsed.frequency) {
                    RecurrenceFrequency.DAILY -> resources.getString(R.string.schedule_send_repeat_daily)
                    RecurrenceFrequency.WEEKLY -> resources.getString(R.string.schedule_send_repeat_weekly)
                    RecurrenceFrequency.MONTHLY -> resources.getString(R.string.schedule_send_repeat_monthly)
                    RecurrenceFrequency.YEARLY -> resources.getString(R.string.schedule_send_repeat_yearly)
                }
            else ->
                when (parsed.frequency) {
                    RecurrenceFrequency.DAILY ->
                        resources.getQuantityString(R.plurals.schedule_send_repeat_every_n_days, interval, interval)
                    RecurrenceFrequency.WEEKLY ->
                        resources.getQuantityString(R.plurals.schedule_send_repeat_every_n_weeks, interval, interval)
                    RecurrenceFrequency.MONTHLY ->
                        resources.getQuantityString(R.plurals.schedule_send_repeat_every_n_months, interval, interval)
                    RecurrenceFrequency.YEARLY ->
                        resources.getQuantityString(R.plurals.schedule_send_repeat_every_n_years, interval, interval)
                }
        }
    }

    fun shortWeekdayLabel(
        weekday: RecurrenceWeekday,
        resources: Resources,
    ): String =
        resources.getString(
            when (weekday) {
                RecurrenceWeekday.MO -> R.string.schedule_send_weekday_short_mon
                RecurrenceWeekday.TU -> R.string.schedule_send_weekday_short_tue
                RecurrenceWeekday.WE -> R.string.schedule_send_weekday_short_wed
                RecurrenceWeekday.TH -> R.string.schedule_send_weekday_short_thu
                RecurrenceWeekday.FR -> R.string.schedule_send_weekday_short_fri
                RecurrenceWeekday.SA -> R.string.schedule_send_weekday_short_sat
                RecurrenceWeekday.SU -> R.string.schedule_send_weekday_short_sun
            },
        )
}
