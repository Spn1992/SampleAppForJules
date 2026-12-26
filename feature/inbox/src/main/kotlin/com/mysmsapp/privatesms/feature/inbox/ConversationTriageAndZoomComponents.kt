package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionBlockedBanner
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val CHAT_FONT_SCALE_STEP = 0.15f

private const val ONE_HOUR_MILLIS = 60L * 60L * 1000L
private const val THREE_HOURS_MILLIS = 3L * ONE_HOUR_MILLIS
private const val ONE_WEEK_MILLIS = 7L * 24L * ONE_HOUR_MILLIS
private const val FLOAT_EPSILON = 0.001f

enum class ChatSnoozePreset {
    ONE_HOUR,
    THREE_HOURS,
    TOMORROW_MORNING,
    ONE_WEEK,
}

enum class RemindMePreset {
    IN_ONE_HOUR,
    LATER_TODAY,
    TOMORROW_MORNING,
    NEXT_WEEK,
}

internal fun stepChatFontScale(
    currentScale: Float,
    delta: Float,
): Float {
    val stepped = sanitizeChatFontScale(currentScale) + delta
    val rounded = (stepped * 100f).roundToInt() / 100f
    return sanitizeChatFontScale(rounded)
}

internal fun formatChatFontScalePercent(scale: Float): Int = (sanitizeChatFontScale(scale) * 100f).roundToInt()

internal fun computeChatSnoozeUntilEpochMillis(
    preset: ChatSnoozePreset,
    nowMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): Long =
    when (preset) {
        ChatSnoozePreset.ONE_HOUR -> nowMillis + ONE_HOUR_MILLIS
        ChatSnoozePreset.THREE_HOURS -> nowMillis + THREE_HOURS_MILLIS
        ChatSnoozePreset.TOMORROW_MORNING -> {
            val tomorrowMorning =
                Instant
                    .ofEpochMilli(nowMillis)
                    .atZone(zoneId)
                    .toLocalDate()
                    .plusDays(1)
                    .atTime(LocalTime.of(9, 0))
                    .atZone(zoneId)
            tomorrowMorning.toInstant().toEpochMilli()
        }
        ChatSnoozePreset.ONE_WEEK -> nowMillis + ONE_WEEK_MILLIS
    }

internal fun computeRemindMeEpochMillis(
    preset: RemindMePreset,
    nowMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): Long {
    val zonedNow = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
    return when (preset) {
        RemindMePreset.IN_ONE_HOUR -> nowMillis + ONE_HOUR_MILLIS
        RemindMePreset.LATER_TODAY -> {
            val todayEvening =
                zonedNow
                    .toLocalDate()
                    .atTime(LocalTime.of(18, 0))
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
            if (todayEvening > nowMillis + 15L * 60L * 1000L) {
                todayEvening
            } else {
                nowMillis + THREE_HOURS_MILLIS
            }
        }
        RemindMePreset.TOMORROW_MORNING ->
            zonedNow
                .toLocalDate()
                .plusDays(1)
                .atTime(LocalTime.of(9, 0))
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        RemindMePreset.NEXT_WEEK -> nowMillis + ONE_WEEK_MILLIS
    }
}

internal fun formatScheduleTargetTime(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    if (epochMillis <= 0L) return ""
    return runCatching {
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(InboxFormattingCache.dateTimeFormatter("d MMM, h:mm a", locale))
    }.getOrDefault("")
}

/**
 * Single-pointer text-size control bar satisfying WCAG 2.2 Level A SC 2.5.1 alongside pinch-to-zoom.
 */
@Composable
internal fun ConversationTextSizeControlBar(
    chatFontScale: Float,
    onScaleChange: (Float) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val percent = formatChatFontScalePercent(chatFontScale)
    val canDecrease = chatFontScale > CHAT_FONT_SCALE_MIN + FLOAT_EPSILON
    val canIncrease = chatFontScale < CHAT_FONT_SCALE_MAX - FLOAT_EPSILON
    val canReset = abs(chatFontScale - CHAT_FONT_SCALE_DEFAULT) > FLOAT_EPSILON

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("conversation_text_size_bar"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.inbox_text_size_label, percent),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .padding(end = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("conversation_text_size_value"),
                )
                IconButton(
                    onClick = { onScaleChange(stepChatFontScale(chatFontScale, -CHAT_FONT_SCALE_STEP)) },
                    enabled = canDecrease,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_text_size_decrease_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Remove,
                        contentDescription = stringResource(R.string.inbox_text_size_decrease_cd),
                        tint = if (canDecrease) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                    )
                }
                IconButton(
                    onClick = { onScaleChange(stepChatFontScale(chatFontScale, CHAT_FONT_SCALE_STEP)) },
                    enabled = canIncrease,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_text_size_increase_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.inbox_text_size_increase_cd),
                        tint = if (canIncrease) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                    )
                }
                val resetCd = stringResource(R.string.inbox_text_size_reset_cd)
                TextButton(
                    onClick = { onScaleChange(CHAT_FONT_SCALE_DEFAULT) },
                    enabled = canReset,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = resetCd }
                            .testTag("conversation_text_size_reset_btn"),
                ) {
                    Text(text = stringResource(R.string.inbox_text_size_reset))
                }
                IconButton(
                    onClick = onClose,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_text_size_close_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.inbox_text_size_close_cd),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = LocalPrivateSmsExtendedColors.current.cardBorder,
            )
        }
    }
}

@Composable
internal fun ConversationSnoozeBanner(
    snoozedUntilEpochMillis: Long,
    onUnsnooze: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val formattedUntil = formatScheduleTargetTime(snoozedUntilEpochMillis)
    AccessibleStatusBanner(
        message = stringResource(R.string.inbox_snooze_banner_format, formattedUntil),
        severity = AccessibleStatusBannerSeverity.Info,
        leadingIcon = Icons.Outlined.NotificationsOff,
        leadingIconContentDescription = null,
        hasInteractiveTrailingContent = true,
        trailingContent = {
            TextButton(
                onClick = onUnsnooze,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conversation_unsnooze_btn"),
            ) {
                Text(text = stringResource(R.string.inbox_snooze_clear_cta))
            }
        },
        modifier = modifier.testTag("conversation_snooze_banner"),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatSnoozeBottomSheet(
    isCurrentlySnoozed: Boolean,
    onSelectPreset: (ChatSnoozePreset) -> Unit,
    onClearSnooze: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        testTag = "chat_snooze_sheet",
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.inbox_snooze_sheet_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.inbox_snooze_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            val options =
                listOf(
                    ChatSnoozePreset.ONE_HOUR to R.string.inbox_snooze_preset_1h,
                    ChatSnoozePreset.THREE_HOURS to R.string.inbox_snooze_preset_3h,
                    ChatSnoozePreset.TOMORROW_MORNING to R.string.inbox_snooze_preset_tomorrow,
                    ChatSnoozePreset.ONE_WEEK to R.string.inbox_snooze_preset_1w,
                )
            for ((preset, labelRes) in options) {
                TriagePresetOptionRow(
                    label = stringResource(labelRes),
                    icon = Icons.Outlined.NotificationsOff,
                    testTag = "chat_snooze_preset_${preset.name}",
                    onClick = { onSelectPreset(preset) },
                )
            }
            if (isCurrentlySnoozed) {
                TextButton(
                    onClick = onClearSnooze,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("chat_snooze_clear_btn"),
                ) {
                    Text(text = stringResource(R.string.inbox_snooze_clear_cta))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RemindMeBottomSheet(
    previewText: String?,
    onSchedule: (RemindMeScheduleRequest) -> Unit,
    onDismiss: () -> Unit,
    defaultNotePlaceholder: String = "",
    showNotificationPermissionBlockedBanner: Boolean = false,
    onOpenNotificationSettings: () -> Unit = {},
    nowProvider: () -> Long = System::currentTimeMillis,
    externalValidationNowMillis: Long = 0L,
) {
    val colors = MaterialTheme.colorScheme
    var noteInput by rememberSaveable { mutableStateOf("") }
    var showCustomPicker by rememberSaveable { mutableStateOf(false) }
    val resolvedNotePlaceholder =
        defaultNotePlaceholder.ifBlank {
            stringResource(R.string.inbox_remind_me_note_placeholder_fallback)
        }
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        testTag = "remind_me_sheet",
        containerColor = colors.surfaceContainerLowest,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.inbox_remind_me_sheet_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text =
                    previewText?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.inbox_remind_me_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            PrivateSmsLabeledTextField(
                value = noteInput,
                onValueChange = { noteInput = it.take(REMIND_ME_NOTE_MAX_LENGTH) },
                label = stringResource(R.string.inbox_remind_me_note_label),
                placeholderContent = {
                    Text(
                        text = resolvedNotePlaceholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                maxLines = 2,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .testTag("remind_me_note_input"),
            )
            if (showNotificationPermissionBlockedBanner) {
                NotificationPermissionBlockedBanner(
                    message = stringResource(R.string.inbox_remind_me_notification_permission_blocked),
                    onOpenSettings = onOpenNotificationSettings,
                    bannerTestTag = "remind_me_notification_permission_banner",
                    settingsButtonTestTag = "remind_me_notification_permission_open_settings_button",
                )
            }
            val options =
                listOf(
                    RemindMePreset.IN_ONE_HOUR to R.string.inbox_remind_me_preset_1h,
                    RemindMePreset.LATER_TODAY to R.string.inbox_remind_me_preset_later_today,
                    RemindMePreset.TOMORROW_MORNING to R.string.inbox_remind_me_preset_tomorrow,
                    RemindMePreset.NEXT_WEEK to R.string.inbox_remind_me_preset_next_week,
                )
            for ((preset, labelRes) in options) {
                TriagePresetOptionRow(
                    label = stringResource(labelRes),
                    icon = Icons.Outlined.NotificationsActive,
                    testTag = "remind_me_preset_${preset.name}",
                    onClick = {
                        onSchedule(
                            RemindMeScheduleRequest.forPreset(
                                preset = preset,
                                customNote = sanitizeRemindMeNote(noteInput),
                            ),
                        )
                    },
                )
            }
            TriagePresetOptionRow(
                label = stringResource(R.string.inbox_remind_me_pick_date_time),
                icon = Icons.Outlined.DateRange,
                testTag = "remind_me_custom_date_time_option",
                expanded = showCustomPicker,
                onClick = { showCustomPicker = !showCustomPicker },
            )
            if (showCustomPicker) {
                RemindMeCustomPickerSection(
                    nowProvider = nowProvider,
                    externalValidationNowMillis = externalValidationNowMillis,
                    onConfirmEpochMillis = { targetEpochMillis ->
                        onSchedule(
                            RemindMeScheduleRequest.forCustomTime(
                                targetEpochMillis = targetEpochMillis,
                                customNote = sanitizeRemindMeNote(noteInput),
                            ),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun TriagePresetOptionRow(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    testTag: String,
    onClick: () -> Unit,
    expanded: Boolean? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .let { base -> if (expanded != null) base.disclosureState(expanded) else base }
                .testTag(testTag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
        }
    }
}
