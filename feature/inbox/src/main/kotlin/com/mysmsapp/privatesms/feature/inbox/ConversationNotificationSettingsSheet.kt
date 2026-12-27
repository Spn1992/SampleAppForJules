package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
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
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.common.SafeActivityLauncher
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveStepperRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

private const val ONE_HOUR_MILLIS_MUTE: Long = 60L * 60L * 1000L
private const val TWO_HOURS_MILLIS_MUTE: Long = 2L * ONE_HOUR_MILLIS_MUTE
private const val EIGHT_HOURS_MILLIS_MUTE: Long = 8L * ONE_HOUR_MILLIS_MUTE
private const val TWENTY_FOUR_HOURS_MILLIS_MUTE: Long = 24L * ONE_HOUR_MILLIS_MUTE
private const val CUSTOM_MUTE_MINUTE_STEP: Int = 15
private const val MAX_CUSTOM_MUTE_DAY_OFFSET: Int = 30
private const val DEFAULT_VIBRATION_PREVIEW_MS: Long = 150L

/**
 * Inline timed mute duration options offered in [ChatNotificationSettingsSheet].
 */
enum class TimedMuteDurationOption {
    ONE_HOUR,
    TWO_HOURS,
    EIGHT_HOURS,
    TWENTY_FOUR_HOURS,
    CUSTOM,
    ALWAYS,
}

internal fun computeTimedMuteUntilEpochMillis(
    option: TimedMuteDurationOption,
    nowMillis: Long = System.currentTimeMillis(),
    customUntilEpochMillis: Long? = null,
): Long? =
    when (option) {
        TimedMuteDurationOption.ONE_HOUR -> nowMillis + ONE_HOUR_MILLIS_MUTE
        TimedMuteDurationOption.TWO_HOURS -> nowMillis + TWO_HOURS_MILLIS_MUTE
        TimedMuteDurationOption.EIGHT_HOURS -> nowMillis + EIGHT_HOURS_MILLIS_MUTE
        TimedMuteDurationOption.TWENTY_FOUR_HOURS -> nowMillis + TWENTY_FOUR_HOURS_MILLIS_MUTE
        TimedMuteDurationOption.CUSTOM -> customUntilEpochMillis?.takeIf { it > nowMillis } ?: (nowMillis + ONE_HOUR_MILLIS_MUTE)
        TimedMuteDurationOption.ALWAYS -> null
    }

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

@Suppress("LongParameterList")
internal fun buildSystemNotificationSettingsIntent(
    context: Context,
    threadId: Long? = null,
    senderAddress: String? = null,
    notificationMode: ChatNotificationMode = ChatNotificationMode.DEFAULT,
    channelId: String? = null,
    vibrationPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT,
): Intent =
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
            vibrationPattern = vibrationPattern,
        )
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongParameterList", "LongMethod")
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
    mutedUntilEpochMillis: Long? = null,
    onSelectTimedMuteDuration: ((TimedMuteDurationOption, Long?) -> Unit)? = null,
    nowMillisProvider: () -> Long = System::currentTimeMillis,
    onShowActionFeedback: ((String) -> Unit)? = null,
    vibrationPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT,
    onSelectVibrationPattern: ((ConversationVibrationPattern) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val context = LocalContext.current
    val systemSettingsUnavailableMessage = stringResource(R.string.inbox_notif_system_settings_unavailable)
    val muteStateLabel =
        stringResource(
            if (isMuted) R.string.inbox_notif_state_muted else R.string.inbox_notif_state_active,
        )
    var showCustomMutePicker by remember { mutableStateOf(false) }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        testTag = "chat_notification_settings_sheet",
        containerColor = colors.surfaceContainerLowest,
        scrollable = false,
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
                shape = MaterialTheme.shapes.medium,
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

            if (isMuted) {
                ActiveMuteExpiryBanner(
                    mutedUntilEpochMillis = mutedUntilEpochMillis,
                    onUnmute = {
                        showCustomMutePicker = false
                        onToggleMute(false)
                    },
                )
            }

            if (onSelectTimedMuteDuration != null) {
                TimedMuteDurationPicker(
                    isMuted = isMuted,
                    mutedUntilEpochMillis = mutedUntilEpochMillis,
                    showCustomPicker = showCustomMutePicker,
                    onSelectOption = { option ->
                        if (option == TimedMuteDurationOption.CUSTOM) {
                            showCustomMutePicker = !showCustomMutePicker
                        } else {
                            showCustomMutePicker = false
                            onSelectTimedMuteDuration(option, null)
                        }
                    },
                )
                if (showCustomMutePicker) {
                    CustomMuteDateTimeInlinePicker(
                        nowMillisProvider = nowMillisProvider,
                        onApplyCustomEpochMillis = { customEpochMillis ->
                            showCustomMutePicker = false
                            onSelectTimedMuteDuration(TimedMuteDurationOption.CUSTOM, customEpochMillis)
                        },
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

            if (onSelectVibrationPattern != null) {
                VibrationPatternPicker(
                    selectedPattern = vibrationPattern,
                    isMuted = isMuted,
                    notificationMode = notificationMode,
                    onSelectPattern = onSelectVibrationPattern,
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
                        val result =
                            SafeActivityLauncher.startActivity(
                                context = context,
                                primaryIntent =
                                    buildSystemNotificationSettingsIntent(
                                        context = context,
                                        threadId = threadId,
                                        senderAddress = senderAddress,
                                        notificationMode = notificationMode,
                                        vibrationPattern = vibrationPattern,
                                    ),
                                fallbackIntent = SafeActivityLauncher.buildAppDetailsSettingsIntent(context.packageName),
                            )
                        if (!result.isSuccess) {
                            onDismiss()
                            onShowActionFeedback?.invoke(systemSettingsUnavailableMessage)
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun ActiveMuteExpiryBanner(
    mutedUntilEpochMillis: Long?,
    onUnmute: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val statusText =
        if (mutedUntilEpochMillis != null && mutedUntilEpochMillis > 0L) {
            val formatted = formatScheduleTargetTime(epochMillis = mutedUntilEpochMillis, locale = locale)
            stringResource(R.string.inbox_notif_mute_until_format, formatted)
        } else {
            stringResource(R.string.inbox_notif_mute_indefinite)
        }
    AccessibleStatusBanner(
        message = statusText,
        severity = AccessibleStatusBannerSeverity.Info,
        liveRegionMode = LiveRegionMode.Polite,
        modifier = Modifier.testTag("chat_notif_mute_expiry_banner"),
        hasInteractiveTrailingContent = true,
        trailingContent = {
            OutlinedButton(
                onClick = onUnmute,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chat_notif_unmute_btn"),
            ) {
                Text(text = stringResource(R.string.inbox_notif_unmute_cta))
            }
        },
    )
}

@Composable
private fun TimedMuteDurationPicker(
    isMuted: Boolean,
    mutedUntilEpochMillis: Long?,
    showCustomPicker: Boolean,
    onSelectOption: (TimedMuteDurationOption) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val options =
        listOf(
            TimedMuteDurationOption.ONE_HOUR to R.string.inbox_notif_mute_duration_1h,
            TimedMuteDurationOption.TWO_HOURS to R.string.inbox_notif_mute_duration_2h,
            TimedMuteDurationOption.EIGHT_HOURS to R.string.inbox_notif_mute_duration_8h,
            TimedMuteDurationOption.TWENTY_FOUR_HOURS to R.string.inbox_notif_mute_duration_24h,
            TimedMuteDurationOption.CUSTOM to R.string.inbox_notif_mute_duration_custom,
            TimedMuteDurationOption.ALWAYS to R.string.inbox_notif_mute_duration_always,
        )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("chat_notif_mute_duration_picker"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.inbox_notif_mute_duration_heading),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
        ) {
            options.forEach { (option, labelRes) ->
                val selected =
                    when (option) {
                        TimedMuteDurationOption.ALWAYS -> isMuted && (mutedUntilEpochMillis == null || mutedUntilEpochMillis <= 0L)
                        TimedMuteDurationOption.CUSTOM -> showCustomPicker
                        else -> false
                    }
                RadioChip(
                    selected = selected,
                    onClick = { onSelectOption(option) },
                    label = { Text(text = stringResource(labelRes)) },
                    modifier = Modifier.testTag("chat_notif_mute_duration_${option.name}"),
                )
            }
        }
    }
}

internal object VibrationPatternPreviewSupport {
    private fun resolveVibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    private fun isSystemHapticFeedbackEnabled(context: Context): Boolean =
        runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
        }.getOrDefault(true)

    @SuppressLint("MissingPermission")
    fun triggerVibrationPatternPreview(
        context: Context,
        pattern: ConversationVibrationPattern,
        hapticFeedback: HapticFeedback? = null,
    ): Boolean {
        if (pattern == ConversationVibrationPattern.OFF) return false
        if (!isSystemHapticFeedbackEnabled(context)) return false
        val vibrator = resolveVibrator(context)
        if (vibrator == null || !vibrator.hasVibrator()) return false

        val hasVibratePermission =
            ContextCompat.checkSelfPermission(context, Manifest.permission.VIBRATE) == PackageManager.PERMISSION_GRANTED
        if (hasVibratePermission) {
            val effect =
                when (pattern) {
                    ConversationVibrationPattern.SHORT,
                    ConversationVibrationPattern.LONG,
                    -> {
                        val timings = PerThreadNotificationChannelManager.vibrationTimingsForPattern(pattern)
                        if (timings != null) {
                            VibrationEffect.createWaveform(timings, -1)
                        } else {
                            VibrationEffect.createOneShot(DEFAULT_VIBRATION_PREVIEW_MS, VibrationEffect.DEFAULT_AMPLITUDE)
                        }
                    }
                    ConversationVibrationPattern.DEFAULT ->
                        VibrationEffect.createOneShot(DEFAULT_VIBRATION_PREVIEW_MS, VibrationEffect.DEFAULT_AMPLITUDE)
                    ConversationVibrationPattern.OFF -> return false
                }
            val vibrated = runCatching { vibrator.vibrate(effect) }.isSuccess
            if (vibrated) return true
        }

        if (hapticFeedback != null) {
            val feedbackType =
                if (pattern == ConversationVibrationPattern.LONG) {
                    HapticFeedbackType.LongPress
                } else {
                    HapticFeedbackType.TextHandleMove
                }
            return runCatching { hapticFeedback.performHapticFeedback(feedbackType) }.isSuccess
        }
        return false
    }
}

@Composable
private fun VibrationPatternPicker(
    selectedPattern: ConversationVibrationPattern,
    isMuted: Boolean,
    notificationMode: ChatNotificationMode,
    onSelectPattern: (ConversationVibrationPattern) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current
    val isAudibleAlertsPaused = isMuted || notificationMode == ChatNotificationMode.SILENT
    val options =
        listOf(
            ConversationVibrationPattern.DEFAULT to R.string.inbox_notif_vibration_default,
            ConversationVibrationPattern.SHORT to R.string.inbox_notif_vibration_short,
            ConversationVibrationPattern.LONG to R.string.inbox_notif_vibration_long,
            ConversationVibrationPattern.OFF to R.string.inbox_notif_vibration_off,
        )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .testTag("chat_notif_vibration_picker"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.inbox_notif_vibration_heading),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
        ) {
            options.forEach { (pattern, labelRes) ->
                RadioChip(
                    selected = selectedPattern == pattern,
                    onClick = {
                        VibrationPatternPreviewSupport.triggerVibrationPatternPreview(
                            context = context,
                            pattern = pattern,
                            hapticFeedback = hapticFeedback,
                        )
                        onSelectPattern(pattern)
                    },
                    label = { Text(text = stringResource(labelRes)) },
                    modifier = Modifier.testTag("chat_notif_vibration_${pattern.name}"),
                )
            }
        }
        Text(
            text = stringResource(R.string.inbox_notif_vibration_timing_caption),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.testTag("chat_notif_vibration_timing_caption"),
        )
        if (isAudibleAlertsPaused) {
            Text(
                text = stringResource(R.string.inbox_notif_vibration_muted_or_silent_note),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("chat_notif_vibration_muted_hint"),
            )
        }
    }
}

@Composable
private fun CustomMuteDateTimeInlinePicker(
    nowMillisProvider: () -> Long,
    onApplyCustomEpochMillis: (Long) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val initialZoned =
        remember {
            Instant
                .ofEpochMilli(nowMillisProvider() + ONE_HOUR_MILLIS_MUTE)
                .atZone(ZoneId.systemDefault())
        }
    var dayOffset by remember { mutableIntStateOf(0) }
    var selectedHour by remember { mutableIntStateOf(initialZoned.hour) }
    var selectedMinute by remember {
        mutableIntStateOf((initialZoned.minute / CUSTOM_MUTE_MINUTE_STEP) * CUSTOM_MUTE_MINUTE_STEP)
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, extended.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("chat_notif_mute_custom_picker"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.inbox_notif_custom_mute_heading),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            CustomMuteStepperControl(
                label = stringResource(R.string.inbox_notif_custom_mute_day_label),
                valueLabel = "+${dayOffset}d",
                testTagPrefix = "chat_notif_custom_day",
                onDecrement = { dayOffset = (dayOffset - 1).coerceAtLeast(0) },
                onIncrement = { dayOffset = (dayOffset + 1).coerceAtMost(MAX_CUSTOM_MUTE_DAY_OFFSET) },
            )
            CustomMuteStepperControl(
                label = stringResource(R.string.inbox_notif_custom_mute_hour_label),
                valueLabel = selectedHour.toString().padStart(2, '0'),
                testTagPrefix = "chat_notif_custom_hour",
                onDecrement = { selectedHour = (selectedHour + 23) % 24 },
                onIncrement = { selectedHour = (selectedHour + 1) % 24 },
            )
            CustomMuteStepperControl(
                label = stringResource(R.string.inbox_notif_custom_mute_minute_label),
                valueLabel = selectedMinute.toString().padStart(2, '0'),
                testTagPrefix = "chat_notif_custom_minute",
                onDecrement = { selectedMinute = (selectedMinute + 60 - CUSTOM_MUTE_MINUTE_STEP) % 60 },
                onIncrement = { selectedMinute = (selectedMinute + CUSTOM_MUTE_MINUTE_STEP) % 60 },
            )
            Button(
                onClick = {
                    val nowMillis = nowMillisProvider()
                    val zone = ZoneId.systemDefault()
                    val baseDate =
                        Instant
                            .ofEpochMilli(nowMillis)
                            .atZone(zone)
                            .toLocalDate()
                            .plusDays(dayOffset.toLong())
                    val targetMillis =
                        baseDate
                            .atTime(LocalTime.of(selectedHour, selectedMinute))
                            .atZone(zone)
                            .toInstant()
                            .toEpochMilli()
                    onApplyCustomEpochMillis(targetMillis.coerceAtLeast(nowMillis + CUSTOM_MUTE_MINUTE_STEP * 60_000L))
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("chat_notif_mute_custom_apply"),
            ) {
                Text(text = stringResource(R.string.inbox_notif_custom_mute_apply))
            }
        }
    }
}

@Composable
private fun CustomMuteStepperControl(
    label: String,
    valueLabel: String,
    testTagPrefix: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
) {
    val decreaseCd = stringResource(R.string.inbox_notif_custom_mute_decrease_format, label)
    val increaseCd = stringResource(R.string.inbox_notif_custom_mute_increase_format, label)
    AdaptiveStepperRow(
        label = label,
        value = valueLabel,
        onDecrement = onDecrement,
        onIncrement = onIncrement,
        decrementContentDescription = decreaseCd,
        incrementContentDescription = increaseCd,
        testTagPrefix = testTagPrefix,
    )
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
        shape = MaterialTheme.shapes.medium,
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
        shape = MaterialTheme.shapes.medium,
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
