package com.mysmsapp.privatesms.feature.settings

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.notifications.NotificationShadeSnoozeDuration

@StringRes
internal fun NotificationActionSlotOption.labelRes(): Int =
    when (this) {
        NotificationActionSlotOption.REPLY -> R.string.settings_notification_actions_option_reply
        NotificationActionSlotOption.MARK_AS_READ -> R.string.settings_notification_actions_option_mark_as_read
        NotificationActionSlotOption.MUTE -> R.string.settings_notification_actions_option_mute
        NotificationActionSlotOption.SNOOZE -> R.string.settings_notification_actions_option_snooze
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

@StringRes
internal fun NotificationShadeSnoozeDuration.labelRes(): Int =
    when (this) {
        NotificationShadeSnoozeDuration.FIFTEEN_MINUTES -> R.string.settings_notification_actions_snooze_duration_15m
        NotificationShadeSnoozeDuration.THIRTY_MINUTES -> R.string.settings_notification_actions_snooze_duration_30m
        NotificationShadeSnoozeDuration.ONE_HOUR -> R.string.settings_notification_actions_snooze_duration_1h
        NotificationShadeSnoozeDuration.THREE_HOURS -> R.string.settings_notification_actions_snooze_duration_3h
        NotificationShadeSnoozeDuration.EIGHT_HOURS -> R.string.settings_notification_actions_snooze_duration_8h
    }

@Composable
internal fun SettingsNotificationActionSlotsSection(
    config: NotificationActionSlotsConfig,
    onSelectSlotAction: (slotIndex: Int, action: NotificationActionSlotOption) -> Unit,
    onSelectShadeMuteDuration: (NotificationShadeMuteDuration) -> Unit,
    onResetToDefaults: () -> Unit,
    modifier: Modifier = Modifier,
    previewPrivacyMode: NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.DEFAULT,
    onSelectShadeSnoozeDuration: (NotificationShadeSnoozeDuration) -> Unit = {},
    showTitle: Boolean = true,
) {
    val normalized = config.normalize()
    var activePickerSlotIndex by rememberSaveable { mutableStateOf<Int?>(null) }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SECTION),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (showTitle) {
                SectionHeader(
                    title = stringResource(R.string.settings_notification_actions_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.settings_notification_actions_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (previewPrivacyMode.hidesMessageContent) {
            AccessibleStatusBanner(
                message =
                    stringResource(
                        R.string.settings_notification_actions_privacy_paused_notice_format,
                        stringResource(previewPrivacyMode.labelRes()),
                    ),
                severity = AccessibleStatusBannerSeverity.Info,
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PRIVACY_NOTICE),
            )
        }

        NotificationShadePreviewCard(
            config = normalized,
            previewPrivacyMode = previewPrivacyMode,
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            normalized.orderedSlots.forEachIndexed { slotIndex, selectedAction ->
                NotificationActionSlotRow(
                    slotIndex = slotIndex,
                    selectedAction = selectedAction,
                    onClick = { activePickerSlotIndex = slotIndex },
                )
            }
        }

        AnimatedVisibility(visible = normalized.hasMuteAction) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_MUTE_DURATION_SECTION),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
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
        }

        AnimatedVisibility(visible = normalized.hasSnoozeAction) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SNOOZE_DURATION_SECTION),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_notification_actions_snooze_duration_label),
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
                    NotificationShadeSnoozeDuration.entries.forEach { duration ->
                        SettingsSelectablePill(
                            label = stringResource(duration.labelRes()),
                            selected = normalized.defaultSnoozeDuration == duration,
                            onClick = { onSelectShadeSnoozeDuration(duration) },
                            testTag = SettingsTestTags.notificationShadeSnoozeDurationOption(duration),
                        )
                    }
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

    activePickerSlotIndex?.let { slotIndex ->
        NotificationActionSlotPickerSheet(
            slotIndex = slotIndex,
            config = normalized,
            onSelectAction = { option ->
                onSelectSlotAction(slotIndex, option)
                activePickerSlotIndex = null
            },
            onDismiss = { activePickerSlotIndex = null },
        )
    }
}

private data class NotificationShadePreviewPresentation(
    @StringRes val senderRes: Int,
    @StringRes val bodyRes: Int,
    val showsActionButtons: Boolean,
)

private fun NotificationPreviewPrivacyMode.toShadePreviewPresentation(): NotificationShadePreviewPresentation =
    when (this) {
        NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS ->
            NotificationShadePreviewPresentation(
                senderRes = R.string.settings_notification_actions_preview_sender,
                bodyRes = R.string.settings_notification_actions_preview_body,
                showsActionButtons = true,
            )
        NotificationPreviewPrivacyMode.HIDE_OTP_CODES ->
            NotificationShadePreviewPresentation(
                senderRes = R.string.settings_notification_actions_preview_sender,
                bodyRes = R.string.settings_notification_actions_preview_body_hide_otp,
                showsActionButtons = true,
            )
        NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY ->
            NotificationShadePreviewPresentation(
                senderRes = R.string.settings_notification_actions_preview_sender,
                bodyRes = R.string.settings_notification_actions_preview_body_redacted,
                showsActionButtons = false,
            )
        NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT ->
            NotificationShadePreviewPresentation(
                senderRes = R.string.settings_notification_actions_preview_sender_hidden,
                bodyRes = R.string.settings_notification_actions_preview_body_redacted,
                showsActionButtons = false,
            )
    }

@Composable
private fun NotificationShadePreviewCard(
    config: NotificationActionSlotsConfig,
    previewPrivacyMode: NotificationPreviewPrivacyMode,
    modifier: Modifier = Modifier,
) {
    val presentation = previewPrivacyMode.toShadePreviewPresentation()
    val activeSlots =
        config.orderedSlots
            .mapIndexedNotNull { index, option ->
                if (option == NotificationActionSlotOption.NONE) null else index to option
            }
    val previewLabel = stringResource(R.string.settings_notification_actions_preview_label)
    val privacyModeLabel = stringResource(previewPrivacyMode.labelRes())
    val activeActionLabels = activeSlots.map { (_, option) -> stringResource(option.labelRes()) }
    val previewContentDescription =
        when {
            !presentation.showsActionButtons ->
                stringResource(
                    R.string.settings_notification_actions_preview_empty_cd_format,
                    previewLabel,
                    privacyModeLabel,
                    stringResource(R.string.settings_notification_actions_preview_actions_paused),
                )
            activeActionLabels.isEmpty() ->
                stringResource(
                    R.string.settings_notification_actions_preview_empty_cd_format,
                    previewLabel,
                    privacyModeLabel,
                    stringResource(R.string.settings_notification_actions_preview_no_actions),
                )
            else ->
                stringResource(
                    R.string.settings_notification_actions_preview_actions_cd_format,
                    previewLabel,
                    privacyModeLabel,
                    activeActionLabels.joinToString(", "),
                )
        }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = previewContentDescription
                },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.NotificationsNone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = previewLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "·",
                    modifier = Modifier.decorativeSemantics(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.settings_notification_actions_preview_time),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val relaxLineCaps = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(presentation.senderRes),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(presentation.bodyRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (relaxLineCaps) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            when {
                !presentation.showsActionButtons -> {
                    Text(
                        text = stringResource(R.string.settings_notification_actions_preview_actions_paused),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                activeSlots.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.settings_notification_actions_preview_no_actions),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        activeSlots.forEach { (slotIndex, option) ->
                            Text(
                                text = stringResource(option.labelRes()),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier =
                                    Modifier.testTag(
                                        SettingsTestTags.notificationActionPreviewButton(slotIndex, option),
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationActionSlotRow(
    slotIndex: Int,
    selectedAction: NotificationActionSlotOption,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val shape = RoundedCornerShape(14.dp)
    val fontScale = LocalDensity.current.fontScale
    val slotLabel = stringResource(R.string.settings_notification_actions_slot_label_format, slotIndex + 1)
    val actionLabel = stringResource(selectedAction.labelRes())
    val actionLabelColor =
        if (selectedAction == NotificationActionSlotOption.NONE) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.primary
        }
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(shape)
                .clickable(role = Role.Button, onClick = onClick)
                .testTag(SettingsTestTags.notificationActionSlotRow(slotIndex)),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, extended.controlBorder),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackSlotRow = fontScale >= 1.5f || maxWidth < 320.dp
            if (stackSlotRow) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = slotLabel,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = actionLabel,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelLarge,
                            color = actionLabelColor,
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            } else {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = slotLabel,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = actionLabelColor,
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationActionSlotPickerSheet(
    slotIndex: Int,
    config: NotificationActionSlotsConfig,
    onSelectAction: (NotificationActionSlotOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val currentSelection = config.orderedSlots[slotIndex]
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PICKER_SHEET,
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = true,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text =
                        stringResource(
                            R.string.settings_notification_actions_picker_title_format,
                            slotIndex + 1,
                        ),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_notification_actions_picker_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .padding(top = 4.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NotificationActionSlotOption.entries.forEach { option ->
                    val isSelected = currentSelection == option
                    val otherSlotIndex =
                        if (option == NotificationActionSlotOption.NONE) {
                            null
                        } else {
                            config.orderedSlots
                                .indexOfFirst { it == option }
                                .takeIf { it >= 0 && it != slotIndex }
                        }
                    SettingsSelectableOptionCard(
                        title = stringResource(option.labelRes()),
                        selected = isSelected,
                        onClick = { onSelectAction(option) },
                        subtitle =
                            otherSlotIndex?.let { otherIndex ->
                                stringResource(
                                    R.string.settings_notification_actions_picker_swap_indicator_format,
                                    otherIndex + 1,
                                )
                            },
                        subtitleTestTag =
                            otherSlotIndex?.let {
                                SettingsTestTags.notificationActionSlotSwapIndicator(option)
                            },
                        testTag = SettingsTestTags.notificationActionSlotOption(slotIndex, option),
                    )
                }
            }
        }
    }
}
