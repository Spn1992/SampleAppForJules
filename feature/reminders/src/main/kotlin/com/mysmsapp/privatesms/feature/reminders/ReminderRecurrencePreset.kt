package com.mysmsapp.privatesms.feature.reminders

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip

/**
 * Supported repeat cadence presets for recurring reminders, mapped to canonical RFC 5545 RRULE
 * strings stored in `ReminderEntity.recurrenceRule`.
 */
enum class ReminderRecurrencePreset(
    val label: String,
    @StringRes val labelRes: Int,
    val rrule: String?,
) {
    NONE("Does not repeat", R.string.reminder_repeat_none, null),
    DAILY("Daily", R.string.reminder_repeat_daily, "FREQ=DAILY;INTERVAL=1"),
    WEEKLY("Weekly", R.string.reminder_repeat_weekly, "FREQ=WEEKLY;INTERVAL=1"),
    MONTHLY("Monthly", R.string.reminder_repeat_monthly, "FREQ=MONTHLY;INTERVAL=1"),
    BIMONTHLY("Every 2 months", R.string.reminder_repeat_bimonthly, "FREQ=MONTHLY;INTERVAL=2"),
    QUARTERLY("Every 3 months", R.string.reminder_repeat_quarterly, "FREQ=MONTHLY;INTERVAL=3"),
    YEARLY("Yearly", R.string.reminder_repeat_yearly, "FREQ=YEARLY;INTERVAL=1"),
    ;

    companion object {
        private const val CUSTOM_REPEAT_FALLBACK_LABEL = "Repeats"

        /**
         * Normalizes a raw recurrence rule string, returning `null` when null or blank.
         */
        fun normalizeRule(rule: String?): String? = rule?.trim()?.takeIf { it.isNotEmpty() }

        /**
         * Maps an RFC 5545 [rule] string to a matching [ReminderRecurrencePreset], or `null` when
         * [rule] is a non-blank unknown/custom rule that does not correspond to a built-in preset.
         * Never throws on malformed input.
         */
        fun fromRecurrenceRule(rule: String?): ReminderRecurrencePreset? {
            val normalized = normalizeRule(rule) ?: return NONE
            val parts = parseRruleParts(normalized) ?: return null
            val freq = parts["FREQ"] ?: return null
            if (parts.keys.any { it != "FREQ" && it != "INTERVAL" }) return null
            val interval = parts["INTERVAL"] ?: "1"
            return matchBuiltInPreset(freq = freq, interval = interval)
        }

        private fun matchBuiltInPreset(
            freq: String,
            interval: String,
        ): ReminderRecurrencePreset? =
            when (freq to interval) {
                "DAILY" to "1" -> DAILY
                "WEEKLY" to "1" -> WEEKLY
                "MONTHLY" to "1" -> MONTHLY
                "MONTHLY" to "2" -> BIMONTHLY
                "MONTHLY" to "3" -> QUARTERLY
                "YEARLY" to "1" -> YEARLY
                else -> null
            }

        /**
         * Returns a concise user-facing repeat label (e.g. `"Daily"`, `"Weekly"`, `"Monthly"`,
         * `"Every 2 months"`, `"Every 3 months"`, `"Yearly"`), `null` for non-repeating reminders,
         * or `"Repeats"` for unknown/custom rules.
         */
        fun formatLabel(rule: String?): String? {
            val normalized = normalizeRule(rule) ?: return null
            return when (val preset = fromRecurrenceRule(normalized)) {
                NONE -> null
                DAILY, WEEKLY, MONTHLY, BIMONTHLY, QUARTERLY, YEARLY -> preset.label
                null -> CUSTOM_REPEAT_FALLBACK_LABEL
            }
        }

        /**
         * Returns a localized string resource ID for the recurrence badge, `null` for non-repeating
         * reminders, or `R.string.reminder_repeat_custom` for unknown/custom rules.
         */
        @StringRes
        fun formatLabelRes(rule: String?): Int? {
            val normalized = normalizeRule(rule) ?: return null
            return when (val preset = fromRecurrenceRule(normalized)) {
                NONE -> null
                DAILY, WEEKLY, MONTHLY, BIMONTHLY, QUARTERLY, YEARLY -> preset.labelRes
                null -> R.string.reminder_repeat_custom
            }
        }

        private fun parseRruleParts(rule: String): Map<String, String>? {
            val result = LinkedHashMap<String, String>()
            val tokens = rule.split(';')
            for (rawToken in tokens) {
                val token = rawToken.trim()
                if (token.isEmpty()) continue
                val separatorIndex = token.indexOf('=')
                if (separatorIndex <= 0 || separatorIndex == token.lastIndex) return null
                val key = token.substring(0, separatorIndex).trim().uppercase()
                val value = token.substring(separatorIndex + 1).trim().uppercase()
                if (key.isEmpty() || value.isEmpty()) return null
                result[key] = value
            }
            return result.takeIf { it.isNotEmpty() }
        }
    }
}

@Composable
internal fun ReminderRecurrenceChipRow(
    selectedPreset: ReminderRecurrencePreset?,
    onSelectPreset: (ReminderRecurrencePreset) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.reminder_repeat_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ReminderRecurrencePreset.entries.forEach { preset ->
                val selected = selectedPreset == preset
                ReminderOptionFilterChip(
                    selected = selected,
                    onClick = { onSelectPreset(preset) },
                    label = stringResource(preset.labelRes),
                    testTag = "new_reminder_repeat_${preset.name}",
                )
            }
        }
    }
}

@Composable
internal fun ReminderOptionFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    testTag: String,
) {
    PrivateSmsFilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        modifier = Modifier.testTag(testTag),
    )
}
