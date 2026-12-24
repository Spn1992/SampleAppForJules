package com.mysmsapp.privatesms.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration

@StringRes
internal fun NotificationActionSlotOption.labelRes(): Int =
    when (this) {
        NotificationActionSlotOption.REPLY -> R.string.settings_notification_actions_option_reply
        NotificationActionSlotOption.MARK_AS_READ -> R.string.settings_notification_actions_option_mark_as_read
        NotificationActionSlotOption.MUTE -> R.string.settings_notification_actions_option_mute
        NotificationActionSlotOption.ARCHIVE -> R.string.settings_notification_actions_option_archive
        NotificationActionSlotOption.DELETE -> R.string.settings_notification_actions_option_delete
        NotificationActionSlotOption.BLOCK_SENDER -> R.string.settings_notification_actions_option_block_sender
        NotificationActionSlotOption.NONE -> R.string.settings_notification_actions_option_none
    }

@StringRes
internal fun NotificationShadeMuteDuration.labelRes(): Int =
    when (this) {
        NotificationShadeMuteDuration.ONE_HOUR -> R.string.settings_notification_actions_mute_duration_1h
        NotificationShadeMuteDuration.TWO_HOURS -> R.string.settings_notification_actions_mute_duration_2h
        NotificationShadeMuteDuration.EIGHT_HOURS -> R.string.settings_notification_actions_mute_duration_8h
        NotificationShadeMuteDuration.TWENTY_FOUR_HOURS -> R.string.settings_notification_actions_mute_duration_24h
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsNotificationActionSlotsSection(
    config: NotificationActionSlotsConfig,
    onSelectSlotAction: (slotIndex: Int, action: NotificationActionSlotOption) -> Unit,
    onSelectShadeMuteDuration: (NotificationShadeMuteDuration) -> Unit,
    onResetToDefaults: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val normalized = config.normalize()
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SECTION),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.settings_notification_actions_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_notification_actions_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        normalized.orderedSlots.forEachIndexed { slotIndex, selectedAction ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.settings_notification_actions_slot_label_format, slotIndex + 1),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NotificationActionSlotOption.entries.forEach { option ->
                        SettingsSelectablePill(
                            label = stringResource(option.labelRes()),
                            selected = selectedAction == option,
                            onClick = { onSelectSlotAction(slotIndex, option) },
                            testTag = SettingsTestTags.notificationActionSlotOption(slotIndex, option),
                        )
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.settings_notification_actions_mute_duration_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NotificationShadeMuteDuration.entries.forEach { duration ->
                    SettingsSelectablePill(
                        label = stringResource(duration.labelRes()),
                        selected = normalized.defaultMuteDuration == duration,
                        onClick = { onSelectShadeMuteDuration(duration) },
                        testTag = SettingsTestTags.notificationShadeMuteDurationOption(duration),
                    )
                }
            }
        }

        OutlinedButton(
            onClick = onResetToDefaults,
            enabled = !normalized.isDefault,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_RESET_BUTTON),
            shape = CircleShape,
        ) {
            Text(
                text = stringResource(R.string.settings_notification_actions_reset_cta),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}
