package com.mysmsapp.privatesms.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode

private val NOTIFICATION_PREVIEW_PRIVACY_OPTIONS =
    listOf(
        NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
        NotificationPreviewPrivacyMode.HIDE_OTP_CODES,
        NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY,
        NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
    )

@StringRes
internal fun NotificationPreviewPrivacyMode.labelRes(): Int =
    when (this) {
        NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS -> R.string.settings_notifications_preview_mode_full_title
        NotificationPreviewPrivacyMode.HIDE_OTP_CODES -> R.string.settings_notifications_preview_mode_hide_otp_title
        NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY -> R.string.settings_notifications_preview_mode_sender_only_title
        NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT -> R.string.settings_notifications_preview_mode_hide_all_title
    }

@StringRes
private fun NotificationPreviewPrivacyMode.descriptionRes(): Int =
    when (this) {
        NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS -> R.string.settings_notifications_preview_mode_full_description
        NotificationPreviewPrivacyMode.HIDE_OTP_CODES -> R.string.settings_notifications_preview_mode_hide_otp_description
        NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY -> R.string.settings_notifications_preview_mode_sender_only_description
        NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT ->
            R.string.settings_notifications_preview_mode_hide_all_description
    }

@Composable
internal fun SettingsNotificationPreviewPrivacySection(
    selectedMode: NotificationPreviewPrivacyMode,
    onSelectMode: (NotificationPreviewPrivacyMode) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.settings_notifications_preview_privacy_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_notifications_preview_privacy_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .testTag(SettingsTestTags.SETTINGS_NOTIFICATION_PREVIEW_PRIVACY_GROUP),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NOTIFICATION_PREVIEW_PRIVACY_OPTIONS.forEach { mode ->
                NotificationPreviewPrivacyOptionRow(
                    mode = mode,
                    selected = selectedMode == mode,
                    onClick = { onSelectMode(mode) },
                )
            }
        }
    }
}

@Composable
private fun NotificationPreviewPrivacyOptionRow(
    mode: NotificationPreviewPrivacyMode,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(shape)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).testTag(SettingsTestTags.notificationPreviewPrivacyModeOption(mode)),
        shape = shape,
        color =
            if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            },
        border =
            if (selected) {
                BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            } else {
                BorderStroke(1.dp, extended.controlBorder)
            },
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(mode.labelRes()),
                    style =
                        MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    color =
                        if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                )
                Text(
                    text = stringResource(mode.descriptionRes()),
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
