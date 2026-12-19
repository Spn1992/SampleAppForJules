package com.mysmsapp.privatesms.feature.reminders

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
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
            val interval = parts["INTERVAL"]
            if (interval != null && interval != "1") return null
            if (parts.keys.any { it != "FREQ" && it != "INTERVAL" }) return null
            return when (freq) {
                "DAILY" -> DAILY
                "WEEKLY" -> WEEKLY
                "MONTHLY" -> MONTHLY
                "YEARLY" -> YEARLY
                else -> null
            }
        }

        /**
         * Returns a concise user-facing repeat label (e.g. `"Daily"`, `"Weekly"`, `"Monthly"`,
         * `"Yearly"`), `null` for non-repeating reminders, or `"Repeats"` for unknown/custom rules.
         */
        fun formatLabel(rule: String?): String? {
            val normalized = normalizeRule(rule) ?: return null
            return when (val preset = fromRecurrenceRule(normalized)) {
                NONE -> null
                DAILY, WEEKLY, MONTHLY, YEARLY -> preset.label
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
                DAILY, WEEKLY, MONTHLY, YEARLY -> preset.labelRes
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
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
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
