package com.mysmsapp.privatesms.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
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
internal fun SettingsNotificationPreviewPrivacyCard(
    selectedMode: NotificationPreviewPrivacyMode,
    onSelectMode: (NotificationPreviewPrivacyMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCardSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_NOTIFICATION_PREVIEW_PRIVACY_CARD),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            SettingsNotificationPreviewPrivacySection(
                selectedMode = selectedMode,
                onSelectMode = onSelectMode,
            )
        }
    }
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
            SectionHeader(
                title = stringResource(R.string.settings_notifications_preview_privacy_title),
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
                SettingsSelectableOptionCard(
                    title = stringResource(mode.labelRes()),
                    selected = selectedMode == mode,
                    onClick = { onSelectMode(mode) },
                    subtitle = stringResource(mode.descriptionRes()),
                    testTag = SettingsTestTags.notificationPreviewPrivacyModeOption(mode),
                )
            }
        }
    }
}
