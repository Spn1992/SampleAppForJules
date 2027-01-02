package com.mysmsapp.privatesms.core.designsystem.component

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.topOnly
import com.mysmsapp.privatesms.core.model.ParsedRecurrenceRule
import com.mysmsapp.privatesms.core.model.RecurrenceFrequency
import com.mysmsapp.privatesms.core.model.RecurrenceRuleParser
import com.mysmsapp.privatesms.core.model.RecurrenceWeekday
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class ScheduleSendPreset {
    LATER_TODAY,
    TOMORROW_MORNING,
    CUSTOM,
}

enum class ScheduleSendRecurrenceOption(
    val rfc5545Rule: String?,
    val labelRes: Int,
) {
    NEVER(null, R.string.schedule_send_repeat_never),
    DAILY("FREQ=DAILY;INTERVAL=1", R.string.schedule_send_repeat_daily),
    WEEKLY("FREQ=WEEKLY;INTERVAL=1", R.string.schedule_send_repeat_weekly),
    MONTHLY("FREQ=MONTHLY;INTERVAL=1", R.string.schedule_send_repeat_monthly),
    YEARLY("FREQ=YEARLY;INTERVAL=1", R.string.schedule_send_repeat_yearly),
    CUSTOM(null, R.string.schedule_send_repeat_custom),
    ;

    companion object {
        fun fromRule(rawRule: String?): ScheduleSendRecurrenceOption {
            val normalized = RecurrenceRuleParser.normalize(rawRule) ?: return NEVER
            return entries.firstOrNull { it.rfc5545Rule != null && it.rfc5545Rule == normalized }
                ?: CUSTOM
        }
    }
}

@Suppress("LongParameterList")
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
    val customPickDateButton: String = "schedule_custom_pick_date_button",
    val customPickTimeButton: String = "schedule_custom_pick_time_button",
    val datePickerDialog: String = "schedule_custom_date_picker_dialog",
    val datePickerConfirmButton: String = "schedule_custom_date_picker_confirm",
    val timePickerDialog: String = "schedule_custom_time_picker_dialog",
    val timePickerConfirmButton: String = "schedule_custom_time_picker_confirm",
    val repeatGroup: String = "schedule_repeat_group",
    val repeatNever: String = "schedule_repeat_never",
    val repeatDaily: String = "schedule_repeat_daily",
    val repeatWeekly: String = "schedule_repeat_weekly",
    val repeatMonthly: String = "schedule_repeat_monthly",
    val repeatYearly: String = "schedule_repeat_yearly",
    val repeatCustom: String = "schedule_repeat_custom",
    val repeatCustomIntervalMinus: String = "schedule_repeat_custom_interval_minus",
    val repeatCustomIntervalPlus: String = "schedule_repeat_custom_interval_plus",
    val repeatCustomIntervalValue: String = "schedule_repeat_custom_interval_value",
    val repeatCustomUnitDaily: String = "schedule_repeat_custom_unit_daily",
    val repeatCustomUnitWeekly: String = "schedule_repeat_custom_unit_weekly",
    val repeatCustomUnitMonthly: String = "schedule_repeat_custom_unit_monthly",
    val repeatCustomUnitYearly: String = "schedule_repeat_custom_unit_yearly",
    val repeatCustomWeekdayPrefix: String = "schedule_repeat_custom_weekday_",
    val askBeforeSendingRow: String = "schedule_ask_before_sending_row",
    val askBeforeSendingSwitch: String = "schedule_ask_before_sending_switch",
    val repeatEndGroup: String = "schedule_repeat_end_group",
    val repeatEndNever: String = "schedule_repeat_end_never",
    val repeatEndOnDate: String = "schedule_repeat_end_on_date",
    val repeatEndAfterCount: String = "schedule_repeat_end_after_count",
    val repeatEndPickDateButton: String = "schedule_repeat_end_pick_date_button",
    val repeatEndDatePickerDialog: String = "schedule_repeat_end_date_picker_dialog",
    val repeatEndDatePickerConfirmButton: String = "schedule_repeat_end_date_picker_confirm",
    val repeatEndCountMinusButton: String = "schedule_repeat_end_count_minus",
    val repeatEndCountPlusButton: String = "schedule_repeat_end_count_plus",
    val repeatEndCountValue: String = "schedule_repeat_end_count_value",
) {
    fun repeatTagFor(option: ScheduleSendRecurrenceOption): String =
        when (option) {
            ScheduleSendRecurrenceOption.NEVER -> repeatNever
            ScheduleSendRecurrenceOption.DAILY -> repeatDaily
            ScheduleSendRecurrenceOption.WEEKLY -> repeatWeekly
            ScheduleSendRecurrenceOption.MONTHLY -> repeatMonthly
            ScheduleSendRecurrenceOption.YEARLY -> repeatYearly
            ScheduleSendRecurrenceOption.CUSTOM -> repeatCustom
        }

    fun repeatCustomUnitTag(frequency: RecurrenceFrequency): String =
        when (frequency) {
            RecurrenceFrequency.DAILY -> repeatCustomUnitDaily
            RecurrenceFrequency.WEEKLY -> repeatCustomUnitWeekly
            RecurrenceFrequency.MONTHLY -> repeatCustomUnitMonthly
            RecurrenceFrequency.YEARLY -> repeatCustomUnitYearly
        }

    fun repeatCustomWeekdayTag(weekday: RecurrenceWeekday): String =
        "$repeatCustomWeekdayPrefix${weekday.rfc5545Code.lowercase(Locale.ROOT)}"

    fun repeatEndTagFor(mode: ScheduleSendRecurrenceEndMode): String =
        when (mode) {
            ScheduleSendRecurrenceEndMode.NEVER -> repeatEndNever
            ScheduleSendRecurrenceEndMode.ON_DATE -> repeatEndOnDate
            ScheduleSendRecurrenceEndMode.AFTER_COUNT -> repeatEndAfterCount
        }

    companion object {
        val Default = ScheduleSendSheetTestTags()
    }
}

@Suppress("TooManyFunctions")
object ScheduleSendTimeCalculator {
    private const val DISPLAY_DATE_TIME_PATTERN = "EEE, MMM d · h:mm a"
    private const val DISPLAY_DATE_ONLY_PATTERN = "MMM d, yyyy"
    private const val TIME_ONLY_PATTERN = "h:mm a"
    private val dateTimeFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val timeOnlyFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val dateOnlyFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()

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

    fun toUtcDatePickerInitialMillis(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long =
        DateTimePickerMath.toUtcDatePickerInitialMillis(
            epochMillis = epochMillis,
            zoneId = zoneId,
        )

    fun combinePickedDateUtcMillisWithTime(
        pickedUtcDateMillis: Long,
        baseEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long =
        DateTimePickerMath.combinePickedDateUtcMillisWithTime(
            pickedUtcDateMillis = pickedUtcDateMillis,
            baseEpochMillis = baseEpochMillis,
            zoneId = zoneId,
        )

    fun combineDateWithPickedTime(
        baseEpochMillis: Long,
        hour: Int,
        minute: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long =
        DateTimePickerMath.combineDateWithPickedTime(
            baseEpochMillis = baseEpochMillis,
            hour = hour,
            minute = minute,
            zoneId = zoneId,
        )

    fun formatDateTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(dateTimeFormatter(locale))

    fun formatTimeOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(timeOnlyFormatter(locale))

    fun formatDateOnly(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        Instant
            .ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(dateOnlyFormatter(locale))

    internal fun dateTimeFormatter(locale: Locale): DateTimeFormatter =
        dateTimeFormatters.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(DISPLAY_DATE_TIME_PATTERN, it) }

    internal fun timeOnlyFormatter(locale: Locale): DateTimeFormatter =
        timeOnlyFormatters.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(TIME_ONLY_PATTERN, it) }

    internal fun dateOnlyFormatter(locale: Locale): DateTimeFormatter =
        dateOnlyFormatters.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(DISPLAY_DATE_ONLY_PATTERN, it) }

    fun endOfLocalDayEpochMillis(
        epochDay: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long =
        LocalDate
            .ofEpochDay(epochDay)
            .atTime(23, 59, 59, 999_000_000)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()
}

/**
 * Shared Material 3 `Schedule send` bottom sheet matching approved Stitch mockup
 * (`be860e6f4fe2496693f0bec406d026fb`).
 *
 * Used across Conversation, Compose, and Scheduler edit flows with >= 48dp touch targets,
 * TalkBack labels, SIM/part context, exact vs. approximate alarm notice, and past-date validation.
 */
@Composable
@Suppress("CyclomaticComplexMethod")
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
    title: String = stringResource(R.string.schedule_send_title),
    confirmButtonText: String = stringResource(R.string.schedule_send_confirm_default),
    validationError: String? = null,
    confirmEnabled: Boolean = true,
    editableBodyText: String? = null,
    onEditableBodyChanged: ((String) -> Unit)? = null,
    bodyLockedNote: String? = null,
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
    handleBackPress: Boolean = true,
    onSetCustomScheduleEpochMillis: ((Long) -> Unit)? = null,
    pickDateButtonLabel: String = stringResource(R.string.schedule_send_pick_date_cta),
    pickTimeButtonLabel: String = stringResource(R.string.schedule_send_pick_time_cta),
    pickerConfirmLabel: String = stringResource(R.string.date_time_picker_ok),
    pickerDismissLabel: String = stringResource(R.string.date_time_picker_cancel),
    timePickerTitle: String = stringResource(R.string.date_time_picker_select_time),
    selectedRecurrenceRule: String? = null,
    onSelectRecurrenceRule: (String?) -> Unit = {},
    selectedRecurrenceEndEpochMillis: Long? = null,
    selectedRecurrenceMaxOccurrences: Int? = null,
    onSelectRecurrenceEndEpochMillis: (Long?) -> Unit = {},
    onSelectRecurrenceMaxOccurrences: (Int?) -> Unit = {},
    nowEpochMillis: Long = System.currentTimeMillis(),
    askBeforeSending: Boolean = false,
    onAskBeforeSendingChange: (Boolean) -> Unit = {},
) {
    BackHandler(enabled = handleBackPress, onBack = onCancelClick)
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = DateFormat.is24HourFormat(context)
    val zoneId = remember { ZoneId.systemDefault() }
    val resolvedPresets =
        remember(nowEpochMillis, zoneId, locale, is24Hour) {
            ScheduleSendPresetResolver.resolvePresets(
                nowEpochMillis = nowEpochMillis,
                zoneId = zoneId,
                locale = locale,
                is24Hour = is24Hour,
            )
        }
    val fallbackCustomMillis =
        remember(nowEpochMillis, zoneId) {
            ScheduleSendTimeCalculator.computePresetEpochMillis(
                preset = ScheduleSendPreset.CUSTOM,
                nowEpochMillis = nowEpochMillis,
                zoneId = zoneId,
            )
        }
    val baseCustomMillis = customScheduledEpochMillis ?: fallbackCustomMillis

    ScheduleSendPickerModals(
        showDatePicker = showDatePicker,
        showTimePicker = showTimePicker,
        baseCustomMillis = baseCustomMillis,
        testTags = testTags,
        pickerConfirmLabel = pickerConfirmLabel,
        pickerDismissLabel = pickerDismissLabel,
        timePickerTitle = timePickerTitle,
        onDismissDatePicker = { showDatePicker = false },
        onDismissTimePicker = { showTimePicker = false },
        onSetCustomScheduleEpochMillis = onSetCustomScheduleEpochMillis,
        onAdjustCustomSchedule = onAdjustCustomSchedule,
    )

    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(testTags.sheet),
        shape = MaterialTheme.shapes.extraLarge.topOnly(),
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
                    PrivateSmsLabeledTextField(
                        value = editableBodyText,
                        onValueChange = onEditableBodyChanged,
                        label = stringResource(R.string.schedule_send_message_text_label),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .testTag(testTags.bodyInput),
                        maxLines = 3,
                        shape = MaterialTheme.shapes.medium,
                    )
                } else if (!bodyLockedNote.isNullOrBlank()) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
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
                    resolvedPresets.forEach { resolved ->
                        val presetTag =
                            if (resolved.preset == ScheduleSendPreset.LATER_TODAY) {
                                testTags.presetLaterToday
                            } else {
                                testTags.presetTomorrowMorning
                            }
                        ScheduleSendPresetRow(
                            icon = Icons.Outlined.Schedule,
                            label = stringResource(resolved.labelRes),
                            trailingTime = resolved.formattedTime,
                            selected = selectedPreset == resolved.preset,
                            showChevron = false,
                            onClick = { onSelectPreset(resolved.preset) },
                            testTag = presetTag,
                        )
                    }

                    val customSummary =
                        if (
                            selectedPreset == ScheduleSendPreset.CUSTOM && customScheduledEpochMillis != null
                        ) {
                            ScheduleSendTimeCalculator.formatDateTime(customScheduledEpochMillis, locale = locale)
                        } else {
                            ""
                        }
                    ScheduleSendPresetRow(
                        icon = Icons.Outlined.CalendarToday,
                        label = stringResource(R.string.schedule_send_pick_date_time),
                        trailingTime = customSummary,
                        selected = selectedPreset == ScheduleSendPreset.CUSTOM,
                        showChevron = selectedPreset != ScheduleSendPreset.CUSTOM,
                        onClick = { onSelectPreset(ScheduleSendPreset.CUSTOM) },
                        testTag = testTags.presetCustom,
                    )
                }

                if (selectedPreset == ScheduleSendPreset.CUSTOM) {
                    ScheduleSendCustomControls(
                        pickDateButtonLabel = pickDateButtonLabel,
                        pickTimeButtonLabel = pickTimeButtonLabel,
                        testTags = testTags,
                        onOpenDatePicker = { showDatePicker = true },
                        onOpenTimePicker = { showTimePicker = true },
                        onAdjustCustomSchedule = onAdjustCustomSchedule,
                    )
                }

                val normalizedRecurrenceRule = RecurrenceRuleParser.normalize(selectedRecurrenceRule)
                ScheduleSendRecurrenceSelector(
                    selectedRecurrenceRule = normalizedRecurrenceRule,
                    onSelectRecurrenceRule = onSelectRecurrenceRule,
                    referenceEpochMillis = baseCustomMillis,
                    testTags = testTags,
                )

                if (normalizedRecurrenceRule != null) {
                    ScheduleSendRecurrenceEndSelector(
                        recurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
                        recurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
                        onSelectRecurrenceEndEpochMillis = onSelectRecurrenceEndEpochMillis,
                        onSelectRecurrenceMaxOccurrences = onSelectRecurrenceMaxOccurrences,
                        referenceEpochMillis = baseCustomMillis,
                        pickerConfirmLabel = pickerConfirmLabel,
                        pickerDismissLabel = pickerDismissLabel,
                        testTags = testTags,
                    )
                }

                ScheduleSendAskBeforeSendingRow(
                    checked = askBeforeSending,
                    onCheckedChange = onAskBeforeSendingChange,
                    rowTestTag = testTags.askBeforeSendingRow,
                    switchTestTag = testTags.askBeforeSendingSwitch,
                )

                if (!validationError.isNullOrBlank()) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = colors.errorContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(testTags.validationError)
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                },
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
                            .testTag(testTags.exactAlarmNotice)
                            .semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            },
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
                                stringResource(R.string.schedule_send_exact_timing_enabled)
                            } else {
                                stringResource(R.string.schedule_send_approximate_timing_notice)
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
                    PrivateSmsPrimaryButton(
                        onClick = onConfirmClick,
                        enabled = confirmEnabled && validationError.isNullOrBlank(),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(testTags.confirmButton)
                                .semantics { contentDescription = confirmButtonText },
                        shape = CircleShape,
                    ) {
                        Text(
                            text = confirmButtonText,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    val cancelSchedulingCd = stringResource(R.string.schedule_send_cancel_cd)
                    TextButton(
                        onClick = onCancelClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(testTags.cancelButton)
                                .semantics { contentDescription = cancelSchedulingCd },
                        shape = CircleShape,
                    ) {
                        Text(
                            text = stringResource(R.string.schedule_send_cancel_label),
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
    title: String = stringResource(R.string.schedule_send_title),
    confirmButtonText: String = stringResource(R.string.schedule_send_confirm_default),
    validationError: String? = null,
    confirmEnabled: Boolean = true,
    editableBodyText: String? = null,
    onEditableBodyChanged: ((String) -> Unit)? = null,
    bodyLockedNote: String? = null,
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
    allowScrimDismiss: Boolean = true,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    modalTestTag: String? = null,
    onSetCustomScheduleEpochMillis: ((Long) -> Unit)? = null,
    pickDateButtonLabel: String = stringResource(R.string.schedule_send_pick_date_cta),
    pickTimeButtonLabel: String = stringResource(R.string.schedule_send_pick_time_cta),
    pickerConfirmLabel: String = stringResource(R.string.date_time_picker_ok),
    pickerDismissLabel: String = stringResource(R.string.date_time_picker_cancel),
    timePickerTitle: String = stringResource(R.string.date_time_picker_select_time),
    selectedRecurrenceRule: String? = null,
    onSelectRecurrenceRule: (String?) -> Unit = {},
    selectedRecurrenceEndEpochMillis: Long? = null,
    selectedRecurrenceMaxOccurrences: Int? = null,
    onSelectRecurrenceEndEpochMillis: (Long?) -> Unit = {},
    onSelectRecurrenceMaxOccurrences: (Int?) -> Unit = {},
    nowEpochMillis: Long = System.currentTimeMillis(),
    askBeforeSending: Boolean = false,
    onAskBeforeSendingChange: (Boolean) -> Unit = {},
) {
    MySmsModalBottomSheet(
        onDismissRequest = onCancelClick,
        allowScrimDismiss = allowScrimDismiss,
        testTag = modalTestTag,
        containerColor = Color.Transparent,
        dragHandle = null,
        securePolicy = securePolicy,
        scrollable = false,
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
            confirmButtonText = confirmButtonText,
            validationError = validationError,
            confirmEnabled = confirmEnabled,
            editableBodyText = editableBodyText,
            onEditableBodyChanged = onEditableBodyChanged,
            bodyLockedNote = bodyLockedNote,
            testTags = testTags,
            handleBackPress = false,
            onSetCustomScheduleEpochMillis = onSetCustomScheduleEpochMillis,
            pickDateButtonLabel = pickDateButtonLabel,
            pickTimeButtonLabel = pickTimeButtonLabel,
            pickerConfirmLabel = pickerConfirmLabel,
            pickerDismissLabel = pickerDismissLabel,
            timePickerTitle = timePickerTitle,
            selectedRecurrenceRule = selectedRecurrenceRule,
            onSelectRecurrenceRule = onSelectRecurrenceRule,
            selectedRecurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
            selectedRecurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
            onSelectRecurrenceEndEpochMillis = onSelectRecurrenceEndEpochMillis,
            onSelectRecurrenceMaxOccurrences = onSelectRecurrenceMaxOccurrences,
            nowEpochMillis = nowEpochMillis,
            askBeforeSending = askBeforeSending,
            onAskBeforeSendingChange = onAskBeforeSendingChange,
        )
    }
}

/**
 * Shared date and time picker modals for custom schedule selection with UTC-to-local timezone
 * conversions, configurable labels, and test tags.
 */
@Composable
fun ScheduleSendPickerModals(
    showDatePicker: Boolean,
    showTimePicker: Boolean,
    baseCustomMillis: Long,
    onDismissDatePicker: () -> Unit,
    onDismissTimePicker: () -> Unit,
    onSetCustomScheduleEpochMillis: ((Long) -> Unit)? = null,
    onAdjustCustomSchedule: (deltaDays: Long, deltaMinutes: Long) -> Unit = { _, _ -> },
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
    pickerConfirmLabel: String = stringResource(R.string.date_time_picker_ok),
    pickerDismissLabel: String = stringResource(R.string.date_time_picker_cancel),
    timePickerTitle: String = stringResource(R.string.date_time_picker_select_time),
) {
    if (showDatePicker) {
        val zoneId = remember { ZoneId.systemDefault() }
        val initialEpochDay =
            remember(baseCustomMillis, zoneId) {
                DateTimePickerMath.utcDatePickerMillisToEpochDay(
                    ScheduleSendTimeCalculator.toUtcDatePickerInitialMillis(baseCustomMillis, zoneId),
                )
            }
        MySmsDatePickerModal(
            initialEpochDay = initialEpochDay,
            onDismiss = onDismissDatePicker,
            onConfirmEpochDay = { pickedEpochDay ->
                if (onSetCustomScheduleEpochMillis != null) {
                    val pickedUtcMillis = DateTimePickerMath.epochDayToUtcDatePickerMillis(pickedEpochDay)
                    onSetCustomScheduleEpochMillis(
                        ScheduleSendTimeCalculator.combinePickedDateUtcMillisWithTime(
                            pickedUtcDateMillis = pickedUtcMillis,
                            baseEpochMillis = baseCustomMillis,
                            zoneId = zoneId,
                        ),
                    )
                } else {
                    onAdjustCustomSchedule(pickedEpochDay - initialEpochDay, 0L)
                }
                onDismissDatePicker()
            },
            confirmLabel = pickerConfirmLabel,
            dismissLabel = pickerDismissLabel,
            dialogTestTag = testTags.datePickerDialog,
            confirmTestTag = testTags.datePickerConfirmButton,
        )
    }

    if (showTimePicker) {
        val zoneId = remember { ZoneId.systemDefault() }
        val initialZdt =
            remember(baseCustomMillis, zoneId) {
                Instant.ofEpochMilli(baseCustomMillis).atZone(zoneId)
            }
        MySmsTimePickerModal(
            initialHour = initialZdt.hour,
            initialMinute = initialZdt.minute,
            onDismiss = onDismissTimePicker,
            onConfirmTime = { hour, minute ->
                if (onSetCustomScheduleEpochMillis != null) {
                    onSetCustomScheduleEpochMillis(
                        ScheduleSendTimeCalculator.combineDateWithPickedTime(
                            baseEpochMillis = baseCustomMillis,
                            hour = hour,
                            minute = minute,
                            zoneId = zoneId,
                        ),
                    )
                } else {
                    val deltaMinutes = ((hour - initialZdt.hour) * 60 + (minute - initialZdt.minute)).toLong()
                    onAdjustCustomSchedule(0L, deltaMinutes)
                }
                onDismissTimePicker()
            },
            title = timePickerTitle,
            confirmLabel = pickerConfirmLabel,
            dismissLabel = pickerDismissLabel,
            modalTestTag = testTags.timePickerDialog,
            confirmTestTag = testTags.timePickerConfirmButton,
        )
    }
}

@Composable
private fun ScheduleSendCustomControls(
    pickDateButtonLabel: String,
    pickTimeButtonLabel: String,
    testTags: ScheduleSendSheetTestTags,
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
    onAdjustCustomSchedule: (deltaDays: Long, deltaMinutes: Long) -> Unit,
) {
    val minusDayCd = stringResource(R.string.schedule_send_subtract_day_cd)
    val plusDayCd = stringResource(R.string.schedule_send_add_day_cd)
    val minus15MinCd = stringResource(R.string.schedule_send_subtract_15_min_cd)
    val plusHourCd = stringResource(R.string.schedule_send_add_hour_cd)
    val adjustPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AdaptiveEqualButtonRow(
            firstButton = { buttonModifier, _ ->
                ScheduleSendPickActionButton(
                    icon = Icons.Outlined.CalendarToday,
                    label = pickDateButtonLabel,
                    testTag = testTags.customPickDateButton,
                    contentPadding = adjustPadding,
                    onClick = onOpenDatePicker,
                    modifier = buttonModifier,
                )
            },
            secondButton = { buttonModifier, _ ->
                ScheduleSendPickActionButton(
                    icon = Icons.Outlined.Schedule,
                    label = pickTimeButtonLabel,
                    testTag = testTags.customPickTimeButton,
                    contentPadding = adjustPadding,
                    onClick = onOpenTimePicker,
                    modifier = buttonModifier,
                )
            },
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsOutlinedButton(
                onClick = { onAdjustCustomSchedule(-1L, 0L) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.customMinusDay)
                        .semantics { contentDescription = minusDayCd },
                shape = MaterialTheme.shapes.medium,
                contentPadding = adjustPadding,
            ) {
                Text(
                    text = stringResource(R.string.schedule_send_subtract_day_label),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            PrivateSmsOutlinedButton(
                onClick = { onAdjustCustomSchedule(1L, 0L) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.customPlusDay)
                        .semantics { contentDescription = plusDayCd },
                shape = MaterialTheme.shapes.medium,
                contentPadding = adjustPadding,
            ) {
                Text(
                    text = stringResource(R.string.schedule_send_add_day_label),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            PrivateSmsOutlinedButton(
                onClick = { onAdjustCustomSchedule(0L, -15L) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.customMinus15Min)
                        .semantics { contentDescription = minus15MinCd },
                shape = MaterialTheme.shapes.medium,
                contentPadding = adjustPadding,
            ) {
                Text(
                    text = stringResource(R.string.schedule_send_subtract_15_min_label),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            PrivateSmsOutlinedButton(
                onClick = { onAdjustCustomSchedule(0L, 60L) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.customPlusHour)
                        .semantics { contentDescription = plusHourCd },
                shape = MaterialTheme.shapes.medium,
                contentPadding = adjustPadding,
            ) {
                Text(
                    text = stringResource(R.string.schedule_send_add_hour_label),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun ScheduleSendPickActionButton(
    icon: ImageVector,
    label: String,
    testTag: String,
    contentPadding: PaddingValues,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PrivateSmsOutlinedButton(
        onClick = onClick,
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .testTag(testTag),
        shape = MaterialTheme.shapes.medium,
        contentPadding = contentPadding,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier =
                Modifier
                    .padding(end = 6.dp)
                    .size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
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
        shape = MaterialTheme.shapes.medium,
        color = backgroundColor,
    ) {
        val fontScale = LocalDensity.current.fontScale
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackTrailingTime = trailingTime.isNotBlank() && (fontScale >= 1.3f || maxWidth < 320.dp)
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
                    ScheduleSendPresetRowLabel(
                        label = label,
                        trailingTime = trailingTime,
                        selected = selected,
                        stackTrailingTime = stackTrailingTime,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (trailingTime.isNotBlank() && !stackTrailingTime) {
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
}

@Composable
private fun ScheduleSendPresetRowLabel(
    label: String,
    trailingTime: String,
    selected: Boolean,
    stackTrailingTime: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val labelStyle =
        MaterialTheme.typography.bodyLarge.copy(
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    if (stackTrailingTime) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                style = labelStyle,
                color = colors.onSurface,
            )
            Text(
                text = trailingTime,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) colors.primary else colors.onSurfaceVariant,
            )
        }
    } else {
        Text(
            text = label,
            style = labelStyle,
            color = colors.onSurface,
        )
    }
}

@Composable
fun ScheduleSendRecurrenceSelector(
    selectedRecurrenceRule: String?,
    onSelectRecurrenceRule: (String?) -> Unit,
    referenceEpochMillis: Long = System.currentTimeMillis(),
    modifier: Modifier = Modifier,
    testTags: ScheduleSendSheetTestTags = ScheduleSendSheetTestTags.Default,
) {
    val selectedOption = ScheduleSendRecurrenceOption.fromRule(selectedRecurrenceRule)
    var customExpanded by remember(selectedOption) {
        mutableStateOf(selectedOption == ScheduleSendRecurrenceOption.CUSTOM)
    }
    val effectiveSelectedOption =
        if (customExpanded) ScheduleSendRecurrenceOption.CUSTOM else selectedOption
    val selectedSuffix = stringResource(R.string.schedule_send_preset_selected_suffix)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.schedule_send_repeat_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .testTag(testTags.repeatGroup),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ScheduleSendRecurrenceOption.entries.forEach { option ->
                val isSelected = option == effectiveSelectedOption
                val label = stringResource(option.labelRes)
                val baseCd = stringResource(R.string.schedule_send_repeat_option_cd_format, label)
                ScheduleSendRadioOptionChip(
                    label = label,
                    isSelected = isSelected,
                    contentDescription = if (isSelected) "$baseCd$selectedSuffix" else baseCd,
                    testTag = testTags.repeatTagFor(option),
                    onClick = {
                        if (option == ScheduleSendRecurrenceOption.CUSTOM) {
                            customExpanded = true
                            val currentParsed = RecurrenceRuleParser.parse(selectedRecurrenceRule)
                            val initialCustomRule =
                                when {
                                    currentParsed != null &&
                                        ScheduleSendRecurrenceOption.fromRule(currentParsed.canonicalRule) ==
                                        ScheduleSendRecurrenceOption.CUSTOM -> currentParsed.canonicalRule
                                    currentParsed != null ->
                                        ParsedRecurrenceRule(
                                            frequency = currentParsed.frequency,
                                            interval = 2.coerceAtMost(currentParsed.frequency.maxInterval),
                                            byDays = currentParsed.byDays,
                                        ).canonicalRule
                                    else ->
                                        ParsedRecurrenceRule(
                                            frequency = RecurrenceFrequency.WEEKLY,
                                            interval = 2,
                                        ).canonicalRule
                                }
                            onSelectRecurrenceRule(initialCustomRule)
                        } else {
                            customExpanded = false
                            onSelectRecurrenceRule(option.rfc5545Rule)
                        }
                    },
                )
            }
        }
        if (customExpanded || selectedOption == ScheduleSendRecurrenceOption.CUSTOM) {
            ScheduleSendCustomRecurrenceBuilder(
                selectedRecurrenceRule = selectedRecurrenceRule,
                onSelectRecurrenceRule = onSelectRecurrenceRule,
                referenceEpochMillis = referenceEpochMillis,
                testTags = testTags,
            )
        }
    }
}

@Composable
internal fun ScheduleSendRadioOptionChip(
    label: String,
    isSelected: Boolean,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = CircleShape,
        color = if (isSelected) colors.primaryContainer else colors.surfaceContainerLow,
        border =
            BorderStroke(
                width = 1.dp,
                color = if (isSelected) colors.primary else extendedColors.controlBorder,
            ),
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag(testTag)
                .selectable(
                    selected = isSelected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ).semantics(mergeDescendants = true) {
                    this.contentDescription = contentDescription
                },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = colors.onPrimaryContainer,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
            )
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
