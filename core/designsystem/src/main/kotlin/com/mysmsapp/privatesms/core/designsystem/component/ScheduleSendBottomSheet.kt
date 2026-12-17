package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ScheduleSendPreset {
    LATER_TODAY,
    TOMORROW_MORNING,
    CUSTOM,
}

data class ScheduleSendSheetTestTags(
    val sheet: String = "schedule_send_sheet",
    val presetLaterToday: String = "schedule_preset_later_today",
    val presetTomorrowMorning: String = "schedule_preset_tomorrow_morning",
    val presetCustom: String = "schedule_preset_custom",
    val customMinusDay: String = "schedule_custom_minus_day",
    val customPlusDay: String = "schedule_custom_plus_day",
    val customMinus15Min: String = "schedule_custom_minus_15_min",
    val customPlusHour: String = "schedule_custom_plus_hour",
    val bodyInput: String = "schedule_edit_body_input",
    val exactAlarmNotice: String = "schedule_exact_alarm_notice",
    val validationError: String = "schedule_validation_error",
    val confirmButton: String = "schedule_confirm_button",
    val cancelButton: String = "schedule_cancel_button",
) {
    companion object {
        val Default = ScheduleSendSheetTestTags()
    }
}

object ScheduleSendTimeCalculator {
    private val displayDateTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.US)

    private val timeOnlyFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    @Suppress("LongParameterList")
    fun computePresetEpochMillis(
        preset: ScheduleSendPreset,
        nowEpochMillis: Long = System.currentTimeMillis(),
        customEpochMillis: Long? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
        laterTodayHour: Int = 18,
        laterTodayMinute: Int = 0,
        tomorrowHour: Int = 8,
        tomorrowMinute: Int = 0,
    ): Long {
        val nowZdt = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId)
        return when (preset) {
            ScheduleSendPreset.LATER_TODAY -> {
                val todayTarget =
                    nowZdt
                        .toLocalDate()
                        .atTime(LocalTime.of(laterTodayHour, laterTodayMinute))
                        .atZone(zoneId)
                val target =
                    if (todayTarget.isAfter(nowZdt.plusMinutes(1))) {
                        todayTarget
                    } else {
                        todayTarget.plusDays(1)
                    }
                target.toInstant().toEpochMilli()
            }

            ScheduleSendPreset.TOMORROW_MORNING -> {
                nowZdt
                    .toLocalDate()
                    .plusDays(1)
                    .atTime(LocalTime.of(tomorrowHour, tomorrowMinute))
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
            }

            ScheduleSendPreset.CUSTOM -> {
                customEpochMillis ?: nowZdt
                    .toLocalDate()
                    .plusDays(1)
                    .atTime(LocalTime.of(9, 0))
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
            }
        }
    }

    fun adjustCustomEpochMillis(
        baseEpochMillis: Long,
        deltaDays: Long = 0L,
        deltaMinutes: Long = 0L,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long =
        Instant
            .ofEpochMilli(baseEpochMillis)
            .atZone(zoneId)
            .plusDays(deltaDays)
            .plusMinutes(deltaMinutes)
            .toInstant()
            .toEpochMilli()

    fun isFutureTimestamp(
        targetEpochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean = targetEpochMillis > nowEpochMillis

    fun formatDateTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String = Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(displayDateTimeFormatter)

    fun formatTimeOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String = Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(timeOnlyFormatter)
}

/**
 * Shared Material 3 `Schedule send` bottom sheet matching approved Stitch mockup
 * (`be860e6f4fe2496693f0bec406d026fb`).
 *
 * Used across Conversation, Compose, and Scheduler edit flows with >= 48dp touch targets,
 * TalkBack labels, SIM/part context, exact vs. approximate alarm notice, and past-date validation.
 */
@Composable
fun ScheduleSendBottomSheet(
    selectedPreset: ScheduleSendPreset,
    customScheduledEpochMillis: Long?,
    simAndPartSummary: String,
    canScheduleExactAlarms: Boolean,
    onSelectPreset: (ScheduleSendPreset) -> Unit,
    onAdjustCustomSchedule: (deltaDays: Long, deltaMinutes: Long) -> Unit,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Schedule send",
    laterTodayLabel: String = "Later today",
    laterTodayTimeText: String = "6:00 PM",
    tomorrowMorningLabel: String = "Tomorrow morning",
    tomorrowMorningTimeText: String = "8:00 AM",
    confirmButtonText: String = "Schedule SMS",
    validationError: String? = null,
    confirmEnabled: Boolean = true,
    editableBodyText: String? = null,
    onEditableBodyChanged: ((String) -> Unit)? = null,
    bodyLockedNote: String? = null,
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
    handleBackPress: Boolean = true,
) {
    SheetBackPressEffect(enabled = handleBackPress, onBack = onCancelClick)
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(testTags.sheet),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = colors.surfaceContainerLowest,
        tonalElevation = 4.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val contentModifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScrollIfBounded(constraints.hasBoundedHeight)
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            Column(
                modifier = contentModifier,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(32.dp)
                            .height(4.dp)
                            .background(
                                color = colors.outlineVariant,
                                shape = CircleShape,
                            ),
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (simAndPartSummary.isNotBlank()) {
                        Text(
                            text = simAndPartSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }

                if (editableBodyText != null && onEditableBodyChanged != null) {
                    OutlinedTextField(
                        value = editableBodyText,
                        onValueChange = onEditableBodyChanged,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .testTag(testTags.bodyInput),
                        label = { Text("Message text") },
                        maxLines = 3,
                        shape = RoundedCornerShape(12.dp),
                    )
                } else if (!bodyLockedNote.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = bodyLockedNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ScheduleSendPresetRow(
                        icon = Icons.Outlined.Schedule,
                        label = laterTodayLabel,
                        trailingTime = laterTodayTimeText,
                        selected = selectedPreset == ScheduleSendPreset.LATER_TODAY,
                        showChevron = false,
                        onClick = { onSelectPreset(ScheduleSendPreset.LATER_TODAY) },
                        testTag = testTags.presetLaterToday,
                    )

                    ScheduleSendPresetRow(
                        icon = Icons.Outlined.Schedule,
                        label = tomorrowMorningLabel,
                        trailingTime = tomorrowMorningTimeText,
                        selected = selectedPreset == ScheduleSendPreset.TOMORROW_MORNING,
                        showChevron = false,
                        onClick = { onSelectPreset(ScheduleSendPreset.TOMORROW_MORNING) },
                        testTag = testTags.presetTomorrowMorning,
                    )

                    val customSummary =
                        if (
                            selectedPreset == ScheduleSendPreset.CUSTOM && customScheduledEpochMillis != null
                        ) {
                            ScheduleSendTimeCalculator.formatDateTime(customScheduledEpochMillis)
                        } else {
                            ""
                        }
                    ScheduleSendPresetRow(
                        icon = Icons.Outlined.CalendarToday,
                        label = "Pick date & time",
                        trailingTime = customSummary,
                        selected = selectedPreset == ScheduleSendPreset.CUSTOM,
                        showChevron = selectedPreset != ScheduleSendPreset.CUSTOM,
                        onClick = { onSelectPreset(ScheduleSendPreset.CUSTOM) },
                        testTag = testTags.presetCustom,
                    )
                }

                if (selectedPreset == ScheduleSendPreset.CUSTOM) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onAdjustCustomSchedule(-1L, 0L) },
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(testTags.customMinusDay)
                                    .semantics { contentDescription = "Subtract one day" },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("-1 Day", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { onAdjustCustomSchedule(1L, 0L) },
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(testTags.customPlusDay)
                                    .semantics { contentDescription = "Add one day" },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("+1 Day", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { onAdjustCustomSchedule(0L, -15L) },
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(testTags.customMinus15Min)
                                    .semantics { contentDescription = "Subtract fifteen minutes" },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("-15m", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { onAdjustCustomSchedule(0L, 60L) },
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(testTags.customPlusHour)
                                    .semantics { contentDescription = "Add one hour" },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("+1 Hr", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                if (!validationError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.errorContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(testTags.validationError)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = colors.error,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = validationError,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onErrorContainer,
                            )
                        }
                    }
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                            .testTag(testTags.exactAlarmNotice),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!canScheduleExactAlarms) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = colors.error,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text =
                            if (canScheduleExactAlarms) {
                                "Exact timing enabled · Works after reboot"
                            } else {
                                "Approximate timing (±10 min) · Exact alarm permission is off"
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color =
                            if (canScheduleExactAlarms) {
                                colors.onSurfaceVariant
                            } else {
                                colors.error
                            },
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = onConfirmClick,
                        enabled = confirmEnabled && validationError.isNullOrBlank(),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(testTags.confirmButton)
                                .semantics { contentDescription = confirmButtonText },
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = colors.primaryContainer,
                                contentColor = colors.onPrimary,
                            ),
                    ) {
                        Text(
                            text = confirmButtonText,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    TextButton(
                        onClick = onCancelClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(testTags.cancelButton)
                                .semantics { contentDescription = "Cancel scheduling" },
                        shape = CircleShape,
                    ) {
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.primary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Modal-hosted variant of [ScheduleSendBottomSheet] rendered inside [MySmsModalBottomSheet]
 * so TalkBack and hardware keyboard focus remain trapped inside the sheet window with
 * Escape/Back dismissal and optional [securePolicy] enforcement.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleSendModalBottomSheet(
    selectedPreset: ScheduleSendPreset,
    customScheduledEpochMillis: Long?,
    simAndPartSummary: String,
    canScheduleExactAlarms: Boolean,
    onSelectPreset: (ScheduleSendPreset) -> Unit,
    onAdjustCustomSchedule: (deltaDays: Long, deltaMinutes: Long) -> Unit,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Schedule send",
    laterTodayLabel: String = "Later today",
    laterTodayTimeText: String = "6:00 PM",
    tomorrowMorningLabel: String = "Tomorrow morning",
    tomorrowMorningTimeText: String = "8:00 AM",
    confirmButtonText: String = "Schedule SMS",
    validationError: String? = null,
    confirmEnabled: Boolean = true,
    editableBodyText: String? = null,
    onEditableBodyChanged: ((String) -> Unit)? = null,
    bodyLockedNote: String? = null,
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
    allowScrimDismiss: Boolean = true,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    modalTestTag: String? = null,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onCancelClick,
        allowScrimDismiss = allowScrimDismiss,
        testTag = modalTestTag,
        containerColor = Color.Transparent,
        dragHandle = null,
        securePolicy = securePolicy,
    ) {
        ScheduleSendBottomSheet(
            selectedPreset = selectedPreset,
            customScheduledEpochMillis = customScheduledEpochMillis,
            simAndPartSummary = simAndPartSummary,
            canScheduleExactAlarms = canScheduleExactAlarms,
            onSelectPreset = onSelectPreset,
            onAdjustCustomSchedule = onAdjustCustomSchedule,
            onConfirmClick = onConfirmClick,
            onCancelClick = onCancelClick,
            modifier = modifier,
            title = title,
            laterTodayLabel = laterTodayLabel,
            laterTodayTimeText = laterTodayTimeText,
            tomorrowMorningLabel = tomorrowMorningLabel,
            tomorrowMorningTimeText = tomorrowMorningTimeText,
            confirmButtonText = confirmButtonText,
            validationError = validationError,
            confirmEnabled = confirmEnabled,
            editableBodyText = editableBodyText,
            onEditableBodyChanged = onEditableBodyChanged,
            bodyLockedNote = bodyLockedNote,
            testTags = testTags,
            handleBackPress = false,
        )
    }
}

@Composable
private fun ScheduleSendPresetRow(
    icon: ImageVector,
    label: String,
    trailingTime: String,
    selected: Boolean,
    showChevron: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = MaterialTheme.colorScheme
    val backgroundColor =
        if (selected) {
            colors.secondaryContainer
        } else {
            colors.surfaceContainerLowest
        }
    val iconTint = if (selected) colors.primary else colors.onSurfaceVariant
    val description =
        buildString {
            append(label)
            if (trailingTime.isNotBlank()) {
                append(", ")
                append(trailingTime)
            }
            if (selected) {
                append(", selected")
            }
        }

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag(testTag)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ).semantics(mergeDescendants = true) {
                    contentDescription = description
                },
        shape = RoundedCornerShape(12.dp),
        color = backgroundColor,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = label,
                    style =
                        MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        ),
                    color = colors.onSurface,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (trailingTime.isNotBlank()) {
                    Text(
                        text = trailingTime,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) colors.primary else colors.onSurfaceVariant,
                    )
                }
                when {
                    selected ->
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    showChevron ->
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                }
            }
        }
    }
}

@Composable
private fun Modifier.verticalScrollIfBounded(hasBoundedHeight: Boolean): Modifier =
    if (hasBoundedHeight) {
        verticalScroll(rememberScrollState())
    } else {
        this
    }
