package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader

@Composable
internal fun PassbookRenewalReminderControls(
    reminderEnabled: Boolean,
    onToggleReminderEnabled: (Boolean) -> Unit,
    selectedLeadDays: Int?,
    onSelectLeadDays: (Int) -> Unit,
    toggleTestTag: String,
    leadDaysChipTestTag: (Int) -> String,
    defaultLeadDays: Int = PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS,
) {
    val effectiveLeadDays =
        PassbookRecurringRenewalAlertKeys.resolveEffectiveLeadDays(
            itemLeadDays = selectedLeadDays,
            globalDefaultLeadDays = defaultLeadDays,
        )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(
            title = stringResource(R.string.passbook_recurring_reminder_section_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PrivateSmsFilterChip(
                selected = reminderEnabled,
                onClick = { onToggleReminderEnabled(!reminderEnabled) },
                label = {
                    Text(
                        stringResource(
                            if (reminderEnabled) {
                                R.string.passbook_recurring_reminder_toggle_on
                            } else {
                                R.string.passbook_recurring_reminder_toggle_off
                            },
                        ),
                    )
                },
                role = Role.Switch,
                modifier = Modifier.testTag(toggleTestTag),
            )
            if (reminderEnabled) {
                PassbookRecurringRenewalAlertKeys.REMINDER_LEAD_DAYS_PRESETS.forEach { days ->
                    val labelRes =
                        when (days) {
                            0 -> R.string.passbook_recurring_reminder_lead_same_day
                            1 -> R.string.passbook_recurring_reminder_lead_1_day
                            3 -> R.string.passbook_recurring_reminder_lead_3_days
                            else -> R.string.passbook_recurring_reminder_lead_7_days
                        }
                    PrivateSmsFilterChip(
                        selected = effectiveLeadDays == days,
                        onClick = { onSelectLeadDays(days) },
                        label = { Text(stringResource(labelRes)) },
                        role = Role.RadioButton,
                        modifier = Modifier.testTag(leadDaysChipTestTag(days)),
                    )
                }
            }
        }
    }
}
