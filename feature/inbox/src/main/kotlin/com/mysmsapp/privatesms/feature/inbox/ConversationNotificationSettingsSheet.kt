package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager

/**
 * Per-conversation notification alert style stored locally on device.
 */
enum class ChatNotificationMode(
    val storageValue: String,
) {
    DEFAULT("DEFAULT"),
    PRIORITY("PRIORITY"),
    SILENT("SILENT"),
    ;

    fun toAlertLevel(): ConversationAlertLevel =
        when (this) {
            DEFAULT -> ConversationAlertLevel.DEFAULT
            PRIORITY -> ConversationAlertLevel.HIGH_PRIORITY
            SILENT -> ConversationAlertLevel.SILENT
        }

    companion object {
        fun fromStorageValue(raw: String?): ChatNotificationMode =
            when (raw?.trim()?.uppercase()) {
                "PRIORITY",
                ConversationAlertLevel.HIGH_PRIORITY.name,
                -> PRIORITY
                "SILENT",
                ConversationAlertLevel.SILENT.name,
                -> SILENT
                else -> DEFAULT
            }

        fun fromAlertLevel(level: ConversationAlertLevel): ChatNotificationMode =
            when (level) {
                ConversationAlertLevel.HIGH_PRIORITY -> PRIORITY
                ConversationAlertLevel.SILENT -> SILENT
                ConversationAlertLevel.DEFAULT,
                ConversationAlertLevel.MUTED,
                -> DEFAULT
            }
    }
}

internal const val PERSONAL_NOTIFICATION_CHANNEL_ID = "messages_personal"

internal fun buildSystemNotificationSettingsIntent(
    context: Context,
    threadId: Long? = null,
    senderAddress: String? = null,
    notificationMode: ChatNotificationMode = ChatNotificationMode.DEFAULT,
    channelId: String? = null,
): Intent =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        if (channelId != null) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            PerThreadNotificationChannelManager.buildChannelSettingsIntent(
                context = context,
                threadId = threadId,
                sender = senderAddress,
                alertLevel = notificationMode.toAlertLevel(),
            )
        }
    } else {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongParameterList")
internal fun ChatNotificationSettingsSheet(
    isMuted: Boolean,
    isSnoozed: Boolean,
    notificationMode: ChatNotificationMode,
    onToggleMute: (Boolean) -> Unit,
    onSelectNotificationMode: (ChatNotificationMode) -> Unit,
    onOpenSnoozeSheet: () -> Unit,
    onOpenSystemNotificationSettings: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    threadId: Long? = null,
    senderAddress: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val context = LocalContext.current
    val muteStateLabel =
        stringResource(
            if (isMuted) R.string.inbox_notif_state_muted else R.string.inbox_notif_state_active,
        )

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        testTag = "chat_notification_settings_sheet",
        containerColor = colors.surfaceContainerLowest,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.inbox_notif_sheet_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.inbox_notif_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, extended.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .semantics { stateDescription = muteStateLabel }
                        .toggleable(
                            value = isMuted,
                            role = Role.Switch,
                            onValueChange = onToggleMute,
                        ).testTag("chat_notif_mute_row"),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = if (isMuted) Icons.Outlined.NotificationsOff else Icons.Outlined.NotificationsActive,
                        contentDescription = null,
                        tint = if (isMuted) colors.error else colors.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_notif_mute_title),
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = colors.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.inbox_notif_mute_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = isMuted,
                        onCheckedChange = null,
                        modifier = Modifier.testTag("chat_notif_mute_switch"),
                    )
                }
            }

            Text(
                text = stringResource(R.string.inbox_notif_alert_style_heading),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(top = 4.dp)
                        .semantics { heading() },
            )

            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NotificationModeOptionRow(
                    title = stringResource(R.string.inbox_notif_mode_default_title),
                    subtitle = stringResource(R.string.inbox_notif_mode_default_subtitle),
                    icon = Icons.Outlined.NotificationsActive,
                    selected = notificationMode == ChatNotificationMode.DEFAULT,
                    testTag = "chat_notif_mode_DEFAULT",
                    onClick = { onSelectNotificationMode(ChatNotificationMode.DEFAULT) },
                )
                NotificationModeOptionRow(
                    title = stringResource(R.string.inbox_notif_mode_priority_title),
                    subtitle = stringResource(R.string.inbox_notif_mode_priority_subtitle),
                    icon = Icons.Outlined.PriorityHigh,
                    selected = notificationMode == ChatNotificationMode.PRIORITY,
                    testTag = "chat_notif_mode_PRIORITY",
                    onClick = { onSelectNotificationMode(ChatNotificationMode.PRIORITY) },
                )
                NotificationModeOptionRow(
                    title = stringResource(R.string.inbox_notif_mode_silent_title),
                    subtitle = stringResource(R.string.inbox_notif_mode_silent_subtitle),
                    icon = Icons.AutoMirrored.Outlined.VolumeOff,
                    selected = notificationMode == ChatNotificationMode.SILENT,
                    testTag = "chat_notif_mode_SILENT",
                    onClick = { onSelectNotificationMode(ChatNotificationMode.SILENT) },
                )
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = extended.cardBorder,
                modifier = Modifier.padding(vertical = 2.dp),
            )

            NotificationActionLinkRow(
                title =
                    stringResource(
                        if (isSnoozed) R.string.inbox_menu_snooze_chat_active else R.string.inbox_menu_snooze_chat,
                    ),
                subtitle = stringResource(R.string.inbox_snooze_sheet_subtitle),
                icon = Icons.Outlined.Snooze,
                testTag = "chat_notif_snooze_action",
                onClick = {
                    onDismiss()
                    onOpenSnoozeSheet()
                },
            )

            NotificationActionLinkRow(
                title = stringResource(R.string.inbox_notif_system_channel_title),
                subtitle = stringResource(R.string.inbox_notif_system_channel_subtitle),
                icon = Icons.Outlined.Tune,
                testTag = "chat_notif_system_channel_btn",
                onClick = {
                    if (onOpenSystemNotificationSettings != null) {
                        onOpenSystemNotificationSettings()
                    } else {
                        runCatching {
                            context.startActivity(
                                buildSystemNotificationSettingsIntent(
                                    context = context,
                                    threadId = threadId,
                                    senderAddress = senderAddress,
                                    notificationMode = notificationMode,
                                ),
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun NotificationModeOptionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) colors.primary else controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).testTag(testTag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.onSecondaryContainer else colors.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun NotificationActionLinkRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .testTag(testTag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
