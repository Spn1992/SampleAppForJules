package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter

@Composable
internal fun SettingsPerSimNotificationChannelsSection(
    enabled: Boolean,
    simChannels: List<NotificationChannelStatus>,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenChannelSettings: (String) -> Unit,
    showTitle: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsToggleRow(
            title =
                stringResource(
                    if (showTitle) {
                        R.string.settings_notifications_per_sim_title
                    } else {
                        R.string.settings_notifications_per_sim_enable_title
                    },
                ),
            subtitle = stringResource(R.string.settings_notifications_per_sim_subtitle),
            checked = enabled,
            onCheckedChange = onToggleEnabled,
            modifier = Modifier.testTag(SettingsTestTags.SETTINGS_PER_SIM_NOTIFICATION_CHANNELS_SWITCH),
        )
        if (enabled) {
            if (simChannels.isEmpty()) {
                AccessibleInlineStatusText(
                    text = stringResource(R.string.settings_notifications_per_sim_empty_note),
                )
            } else {
                Text(
                    text = stringResource(R.string.settings_notifications_per_sim_section_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    simChannels.forEach { channel ->
                        SettingsNotificationChannelRow(
                            channel = channel,
                            onOpenChannelSettings = onOpenChannelSettings,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsNotificationChannelRow(
    channel: NotificationChannelStatus,
    onOpenChannelSettings: (String) -> Unit,
) {
    val openCd = stringResource(R.string.settings_notifications_channel_open_cd, channel.title)
    val channelIcon =
        when {
            NotificationChannelRouter.isSimSlotChannelId(channel.channelId) -> Icons.Filled.SimCard
            channel.channelId == NotificationChannelStatusReader.CHANNEL_PERSONAL -> Icons.Filled.Person
            channel.channelId == NotificationChannelStatusReader.CHANNEL_TRANSACTIONS -> Icons.Filled.AccountBalance
            channel.channelId == NotificationChannelStatusReader.CHANNEL_OTP -> Icons.Filled.Lock
            else -> Icons.Filled.LocalOffer
        }
    val channelRowCd =
        stringResource(
            R.string.settings_notifications_channel_row_cd,
            openCd,
            channel.statusLabel,
        )
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button, onClick = { onOpenChannelSettings(channel.channelId) })
                .padding(horizontal = 4.dp, vertical = 6.dp)
                .testTag(SettingsTestTags.notificationChannelRow(channel.channelId))
                .semantics { contentDescription = channelRowCd },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = channelIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = channel.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = channel.statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun SettingsAskSimEveryTimeCard(
    enabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCardSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_ASK_SIM_EVERY_TIME_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_ask_sim_every_time_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_ask_sim_every_time_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SettingsToggleRow(
                title = stringResource(R.string.settings_ask_sim_every_time_toggle_title),
                subtitle = stringResource(R.string.settings_ask_sim_every_time_toggle_subtitle),
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_ASK_SIM_EVERY_TIME_SWITCH),
            )
        }
    }
}
