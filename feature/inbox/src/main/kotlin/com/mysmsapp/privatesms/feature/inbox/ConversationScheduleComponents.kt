package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.DateTimePickerMath
import com.mysmsapp.privatesms.core.designsystem.component.MySmsDatePickerModal
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.MySmsTimePickerModal
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceEndSelector
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceOption
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceSelector
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendSheetTestTags
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.Instant
import java.time.ZoneId
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

/**
 * Pending scheduled message rendered inline inside a thread conversation view.
 */
data class InlineScheduledMessageUiModel(
    val scheduleUuid: String,
    val bodyText: String,
    val scheduledForEpochMillis: Long,
    val simLabel: String? = null,
    val exactAlarmGranted: Boolean = true,
    val recurrenceRule: String? = null,
    val recurrenceEndEpochMillis: Long? = null,
    val recurrenceMaxOccurrences: Int? = null,
    val recurrenceCompletedCount: Int = 0,
    val isPaused: Boolean = false,
    val isMms: Boolean = false,
    val mmsSubject: String? = null,
    val attachmentCount: Int = 0,
    val groupRecipientCount: Int = 1,
)

internal val InboxScheduleSendTestTags =
    ScheduleSendSheetTestTags.Default.copy(
        customPickDateButton = "inbox_schedule_pick_date_btn",
        customPickTimeButton = "inbox_schedule_pick_time_btn",
        datePickerDialog = "inbox_schedule_date_picker_dialog",
        datePickerConfirmButton = "inbox_schedule_date_picker_confirm",
        timePickerDialog = "inbox_schedule_time_picker_dialog",
        timePickerConfirmButton = "inbox_schedule_time_picker_confirm",
    )

@Composable
@Suppress("LongParameterList")
internal fun InboxScheduleSendModalSheet(
    selectedPreset: ScheduleSendPreset,
    customScheduledEpochMillis: Long?,
    simAndPartSummary: String,
    canScheduleExactAlarms: Boolean,
    validationError: String?,
    onSelectPreset: (ScheduleSendPreset) -> Unit,
    onAdjustCustomSchedule: (Long, Long) -> Unit,
    onSetCustomScheduleEpochMillis: (Long) -> Unit,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
    modalTestTag: String = "conversation_schedule_scrim",
    testTags: ScheduleSendSheetTestTags = InboxScheduleSendTestTags,
    selectedRecurrenceRule: String? = null,
    onSelectRecurrenceRule: (String?) -> Unit = {},
    selectedRecurrenceEndEpochMillis: Long? = null,
    onSelectRecurrenceEndEpochMillis: (Long?) -> Unit = {},
    selectedRecurrenceMaxOccurrences: Int? = null,
    onSelectRecurrenceMaxOccurrences: (Int?) -> Unit = {},
) {
    ScheduleSendModalBottomSheet(
        selectedPreset = selectedPreset,
        customScheduledEpochMillis = customScheduledEpochMillis,
        simAndPartSummary = simAndPartSummary,
        canScheduleExactAlarms = canScheduleExactAlarms,
        onSelectPreset = onSelectPreset,
        onAdjustCustomSchedule = onAdjustCustomSchedule,
        onSetCustomScheduleEpochMillis = onSetCustomScheduleEpochMillis,
        onConfirmClick = onConfirmClick,
        onCancelClick = onCancelClick,
        validationError = validationError,
        testTags = testTags,
        modalTestTag = modalTestTag,
        selectedRecurrenceRule = selectedRecurrenceRule,
        onSelectRecurrenceRule = onSelectRecurrenceRule,
        selectedRecurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
        onSelectRecurrenceEndEpochMillis = onSelectRecurrenceEndEpochMillis,
        selectedRecurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
        onSelectRecurrenceMaxOccurrences = onSelectRecurrenceMaxOccurrences,
    )
}

@Composable
internal fun InlineScheduledMessageCard(
    scheduled: InlineScheduledMessageUiModel,
    onEditClick: () -> Unit,
    onSendNowClick: () -> Unit,
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val formattedTime =
        remember(scheduled.scheduledForEpochMillis) {
            ScheduleSendTimeCalculator.formatDateTime(scheduled.scheduledForEpochMillis)
        }
    val recurrenceOption =
        remember(scheduled.recurrenceRule) {
            ScheduleSendRecurrenceOption.fromRule(scheduled.recurrenceRule)
        }
    val subtitleText =
        when {
            scheduled.isMms && !scheduled.simLabel.isNullOrBlank() ->
                stringResource(R.string.inbox_inline_scheduled_mms_meta_with_sim, formattedTime, scheduled.simLabel)
            scheduled.isMms ->
                stringResource(R.string.inbox_inline_scheduled_mms_meta, formattedTime)
            !scheduled.simLabel.isNullOrBlank() ->
                stringResource(R.string.inbox_inline_scheduled_meta_with_sim, formattedTime, scheduled.simLabel)
            else ->
                stringResource(R.string.inbox_inline_scheduled_meta, formattedTime)
        }
    val mmsMetadataParts =
        buildList {
            if (scheduled.groupRecipientCount > 1) {
                add(
                    stringResource(
                        R.string.inbox_inline_scheduled_group_recipients_format,
                        scheduled.groupRecipientCount,
                    ),
                )
            }
            if (scheduled.attachmentCount > 0) {
                add(
                    pluralStringResource(
                        R.plurals.inbox_inline_scheduled_attachments_count,
                        scheduled.attachmentCount,
                        scheduled.attachmentCount,
                    ),
                )
            }
        }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = colors.secondaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("inline_scheduled_message_${scheduled.scheduleUuid}"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSecondaryContainer,
                    modifier = Modifier.weight(1f),
                )
            }
            InlineScheduledRecurrenceAndStatusMeta(
                scheduled = scheduled,
                recurrenceOption = recurrenceOption,
            )
            if (!scheduled.mmsSubject.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.inbox_inline_scheduled_subject_format, scheduled.mmsSubject),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("inline_scheduled_subject_${scheduled.scheduleUuid}"),
                )
            }
            if (mmsMetadataParts.isNotEmpty()) {
                Text(
                    text = mmsMetadataParts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("inline_scheduled_mms_meta_${scheduled.scheduleUuid}"),
                )
            }
            if (scheduled.bodyText.isNotBlank()) {
                Text(
                    text = scheduled.bodyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("inline_scheduled_body_${scheduled.scheduleUuid}"),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onEditClick,
                    shape = MaterialTheme.shapes.small,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_${scheduled.scheduleUuid}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(text = stringResource(R.string.inbox_inline_scheduled_edit_cta))
                }
                if (!scheduled.isPaused) {
                    PrivateSmsOutlinedButton(
                        onClick = onSendNowClick,
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("inline_scheduled_send_now_${scheduled.scheduleUuid}"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(text = stringResource(R.string.inbox_inline_scheduled_send_now_cta))
                    }
                }
                TextButton(
                    onClick = onCancelClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_cancel_${scheduled.scheduleUuid}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = null,
                        tint = colors.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.inbox_inline_scheduled_cancel_cta),
                        color = colors.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineScheduledRecurrenceAndStatusMeta(
    scheduled: InlineScheduledMessageUiModel,
    recurrenceOption: ScheduleSendRecurrenceOption,
) {
    val colors = MaterialTheme.colorScheme
    val progressLabel = resolveInlineRecurrenceProgressLabel(scheduled, recurrenceOption)
    if (recurrenceOption != ScheduleSendRecurrenceOption.NEVER || scheduled.isPaused) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (recurrenceOption != ScheduleSendRecurrenceOption.NEVER) {
                Surface(
                    modifier =
                        Modifier
                            .testTag("inline_scheduled_recurrence_badge_${scheduled.scheduleUuid}")
                            .semantics(mergeDescendants = true) {},
                    shape = CircleShape,
                    color = colors.tertiaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Repeat,
                            contentDescription = null,
                            tint = colors.onTertiaryContainer,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = stringResource(recurrenceOption.labelRes),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.onTertiaryContainer,
                        )
                    }
                }
            }
            if (scheduled.isPaused) {
                Surface(
                    modifier = Modifier.testTag("inline_scheduled_paused_badge_${scheduled.scheduleUuid}"),
                    shape = CircleShape,
                    color = colors.surfaceVariant,
                ) {
                    Text(
                        text = stringResource(R.string.inbox_inline_scheduled_paused_badge),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
    if (!progressLabel.isNullOrBlank()) {
        Text(
            text = progressLabel,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSecondaryContainer,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("inline_scheduled_recurrence_progress_${scheduled.scheduleUuid}"),
        )
    }
}

@Composable
private fun resolveInlineRecurrenceProgressLabel(
    scheduled: InlineScheduledMessageUiModel,
    recurrenceOption: ScheduleSendRecurrenceOption,
): String? {
    if (recurrenceOption == ScheduleSendRecurrenceOption.NEVER) return null
    val maxOccurrences = scheduled.recurrenceMaxOccurrences?.takeIf { it > 0 }
    val endEpochMillis = scheduled.recurrenceEndEpochMillis
    val formattedEndDate =
        remember(endEpochMillis) {
            endEpochMillis?.let { ScheduleSendTimeCalculator.formatDateOnly(it) }
        }
    val completedCount = scheduled.recurrenceCompletedCount.coerceAtLeast(0)
    return when {
        maxOccurrences != null && formattedEndDate != null ->
            stringResource(
                R.string.inbox_inline_scheduled_recurrence_progress_and_end_format,
                completedCount,
                maxOccurrences,
                formattedEndDate,
            )
        maxOccurrences != null ->
            stringResource(
                R.string.inbox_inline_scheduled_recurrence_progress_count_format,
                completedCount,
                maxOccurrences,
            )
        formattedEndDate != null ->
            stringResource(
                R.string.inbox_inline_scheduled_recurrence_ends_on_format,
                formattedEndDate,
            )
        else -> null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod")
internal fun EditScheduledMessageDialog(
    scheduled: InlineScheduledMessageUiModel,
    onConfirmEdit: (updatedBody: String, updatedEpochMillis: Long) -> Unit,
    onDismiss: () -> Unit,
    onConfirmEditWithRecurrence: (
        (
            updatedBody: String,
            updatedEpochMillis: Long,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
        ) -> Unit
    )? = null,
    onConfirmEditWithRecurrenceEndRules: (
        (
            updatedBody: String,
            updatedEpochMillis: Long,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
            recurrenceEndEpochMillis: Long?,
            recurrenceMaxOccurrences: Int?,
            updateRecurrenceEndRules: Boolean,
        ) -> Unit
    )? = null,
) {
    val colors = MaterialTheme.colorScheme
    val zoneId = remember { ZoneId.systemDefault() }
    val fontScale = LocalDensity.current.fontScale
    var bodyText by remember(scheduled.scheduleUuid) { mutableStateOf(scheduled.bodyText) }
    var targetEpochMillis by remember(scheduled.scheduleUuid) { mutableStateOf(scheduled.scheduledForEpochMillis) }
    val initialRecurrenceOption =
        remember(scheduled.scheduleUuid, scheduled.recurrenceRule) {
            ScheduleSendRecurrenceOption.fromRule(scheduled.recurrenceRule)
        }
    var selectedRecurrenceOption by remember(scheduled.scheduleUuid, scheduled.recurrenceRule) {
        mutableStateOf(initialRecurrenceOption)
    }
    var hasModifiedRecurrence by remember(scheduled.scheduleUuid, scheduled.recurrenceRule) {
        mutableStateOf(false)
    }
    var selectedRecurrenceEndEpochMillis by remember(scheduled.scheduleUuid, scheduled.recurrenceEndEpochMillis) {
        mutableStateOf(scheduled.recurrenceEndEpochMillis)
    }
    var selectedRecurrenceMaxOccurrences by remember(scheduled.scheduleUuid, scheduled.recurrenceMaxOccurrences) {
        mutableStateOf(scheduled.recurrenceMaxOccurrences)
    }
    var hasModifiedRecurrenceEndRules by remember(
        scheduled.scheduleUuid,
        scheduled.recurrenceEndEpochMillis,
        scheduled.recurrenceMaxOccurrences,
    ) {
        mutableStateOf(false)
    }
    var validationError by remember(scheduled.scheduleUuid) { mutableStateOf<String?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    val emptyBodyError = stringResource(R.string.inbox_inline_scheduled_edit_empty_error)
    val pastTimeError = stringResource(R.string.inbox_schedule_future_time_error)

    if (showDatePicker) {
        val initialEpochDay =
            remember(targetEpochMillis, zoneId) {
                DateTimePickerMath.utcDatePickerMillisToEpochDay(
                    ScheduleSendTimeCalculator.toUtcDatePickerInitialMillis(targetEpochMillis, zoneId),
                )
            }
        MySmsDatePickerModal(
            initialEpochDay = initialEpochDay,
            onDismiss = { showDatePicker = false },
            onConfirmEpochDay = { pickedEpochDay ->
                val pickedUtcMillis = DateTimePickerMath.epochDayToUtcDatePickerMillis(pickedEpochDay)
                targetEpochMillis =
                    ScheduleSendTimeCalculator.combinePickedDateUtcMillisWithTime(
                        pickedUtcDateMillis = pickedUtcMillis,
                        baseEpochMillis = targetEpochMillis,
                        zoneId = zoneId,
                    )
                validationError = null
                showDatePicker = false
            },
            dialogTestTag = "inbox_schedule_date_picker_dialog",
            confirmTestTag = "inbox_schedule_date_picker_confirm",
        )
    }

    if (showTimePicker) {
        val initialZdt =
            remember(targetEpochMillis, zoneId) {
                Instant.ofEpochMilli(targetEpochMillis).atZone(zoneId)
            }
        MySmsTimePickerModal(
            initialHour = initialZdt.hour,
            initialMinute = initialZdt.minute,
            onDismiss = { showTimePicker = false },
            onConfirmTime = { hour, minute ->
                targetEpochMillis =
                    ScheduleSendTimeCalculator.combineDateWithPickedTime(
                        baseEpochMillis = targetEpochMillis,
                        hour = hour,
                        minute = minute,
                        zoneId = zoneId,
                    )
                validationError = null
                showTimePicker = false
            },
            modalTestTag = "inbox_schedule_time_picker_dialog",
            confirmTestTag = "inbox_schedule_time_picker_confirm",
        )
    }

    val formattedTime =
        remember(targetEpochMillis) {
            ScheduleSendTimeCalculator.formatDateTime(targetEpochMillis)
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("inline_scheduled_edit_dialog"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.inbox_inline_scheduled_edit_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                val bodyValidationError = validationError?.takeIf { it == emptyBodyError }
                PrivateSmsLabeledTextField(
                    value = bodyText,
                    onValueChange = {
                        bodyText = it
                        validationError = null
                    },
                    label = stringResource(R.string.inbox_inline_scheduled_edit_message_label),
                    minLines = 2,
                    maxLines = 4,
                    errorMessage = bodyValidationError,
                    errorTestTag = "inline_scheduled_edit_error",
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.primary,
                            unfocusedBorderColor = colors.outline,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("inline_scheduled_edit_body_field"),
                )
                Text(
                    text = formattedTime,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                    modifier = Modifier.testTag("inline_scheduled_edit_time_value"),
                )
                EditScheduledMessageDateTimeButtons(
                    fontScale = fontScale,
                    onPickDate = { showDatePicker = true },
                    onPickTime = { showTimePicker = true },
                )
                if (onConfirmEditWithRecurrence != null || onConfirmEditWithRecurrenceEndRules != null) {
                    ScheduleSendRecurrenceSelector(
                        selectedOption = selectedRecurrenceOption,
                        onSelectOption = { option ->
                            selectedRecurrenceOption = option
                            hasModifiedRecurrence = true
                            if (option == ScheduleSendRecurrenceOption.NEVER) {
                                selectedRecurrenceEndEpochMillis = null
                                selectedRecurrenceMaxOccurrences = null
                                hasModifiedRecurrenceEndRules = true
                            }
                        },
                        testTags = InboxScheduleSendTestTags,
                    )
                    if (selectedRecurrenceOption != ScheduleSendRecurrenceOption.NEVER &&
                        onConfirmEditWithRecurrenceEndRules != null
                    ) {
                        ScheduleSendRecurrenceEndSelector(
                            recurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
                            recurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
                            onSelectRecurrenceEndEpochMillis = { endEpochMillis ->
                                selectedRecurrenceEndEpochMillis = endEpochMillis
                                hasModifiedRecurrenceEndRules = true
                            },
                            onSelectRecurrenceMaxOccurrences = { maxOccurrences ->
                                selectedRecurrenceMaxOccurrences = maxOccurrences
                                hasModifiedRecurrenceEndRules = true
                            },
                            referenceEpochMillis = targetEpochMillis,
                            testTags = InboxScheduleSendTestTags,
                        )
                    }
                }
                if (!validationError.isNullOrBlank() && bodyValidationError == null) {
                    Text(
                        text = validationError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("inline_scheduled_edit_error"),
                    )
                }
            }
            val onSaveClick = {
                val trimmed = bodyText.trim()
                val hasMmsNonBodyPayload =
                    scheduled.attachmentCount > 0 || !scheduled.mmsSubject.isNullOrBlank()
                when {
                    trimmed.isEmpty() && !hasMmsNonBodyPayload -> validationError = emptyBodyError
                    !ScheduleSendTimeCalculator.isFutureTimestamp(targetEpochMillis, System.currentTimeMillis()) ->
                        validationError = pastTimeError
                    else -> {
                        val updateRecurrence =
                            hasModifiedRecurrence || selectedRecurrenceOption != initialRecurrenceOption
                        val updateEndRules =
                            hasModifiedRecurrenceEndRules ||
                                selectedRecurrenceEndEpochMillis != scheduled.recurrenceEndEpochMillis ||
                                selectedRecurrenceMaxOccurrences != scheduled.recurrenceMaxOccurrences
                        val effectiveEndEpochMillis =
                            if (selectedRecurrenceOption == ScheduleSendRecurrenceOption.NEVER) {
                                null
                            } else {
                                selectedRecurrenceEndEpochMillis
                            }
                        val effectiveMaxOccurrences =
                            if (selectedRecurrenceOption == ScheduleSendRecurrenceOption.NEVER) {
                                null
                            } else {
                                selectedRecurrenceMaxOccurrences
                            }
                        when {
                            onConfirmEditWithRecurrenceEndRules != null ->
                                onConfirmEditWithRecurrenceEndRules(
                                    trimmed,
                                    targetEpochMillis,
                                    selectedRecurrenceOption.rfc5545Rule,
                                    updateRecurrence,
                                    effectiveEndEpochMillis,
                                    effectiveMaxOccurrences,
                                    updateEndRules,
                                )
                            onConfirmEditWithRecurrence != null ->
                                onConfirmEditWithRecurrence(
                                    trimmed,
                                    targetEpochMillis,
                                    selectedRecurrenceOption.rfc5545Rule,
                                    updateRecurrence,
                                )
                            else -> onConfirmEdit(trimmed, targetEpochMillis)
                        }
                    }
                }
            }
            EditScheduledMessageActionButtons(
                fontScale = fontScale,
                onDismiss = onDismiss,
                onSaveClick = onSaveClick,
            )
        }
    }
}

@Composable
private fun EditScheduledMessageDateTimeButtons(
    fontScale: Float,
    onPickDate: () -> Unit,
    onPickTime: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stackButtons = fontScale >= 1.5f || maxWidth < 340.dp
        if (stackButtons) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onPickDate,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_date_btn"),
                ) {
                    Text(text = stringResource(DesignSystemR.string.schedule_send_pick_date_cta))
                }
                PrivateSmsOutlinedButton(
                    onClick = onPickTime,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_time_btn"),
                ) {
                    Text(text = stringResource(DesignSystemR.string.schedule_send_pick_time_cta))
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onPickDate,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_date_btn"),
                ) {
                    Text(
                        text = stringResource(DesignSystemR.string.schedule_send_pick_date_cta),
                        maxLines = 2,
                    )
                }
                PrivateSmsOutlinedButton(
                    onClick = onPickTime,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_time_btn"),
                ) {
                    Text(
                        text = stringResource(DesignSystemR.string.schedule_send_pick_time_cta),
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

@Composable
private fun EditScheduledMessageActionButtons(
    fontScale: Float,
    onDismiss: () -> Unit,
    onSaveClick: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stackActions = fontScale >= 1.5f || maxWidth < 340.dp
        if (stackActions) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsPrimaryButton(
                    onClick = onSaveClick,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_save_btn"),
                ) {
                    Text(stringResource(R.string.inbox_inline_scheduled_save_cta))
                }
                PrivateSmsOutlinedButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(DesignSystemR.string.schedule_send_cancel_label))
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(DesignSystemR.string.schedule_send_cancel_label))
                }
                PrivateSmsPrimaryButton(
                    onClick = onSaveClick,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("inline_scheduled_edit_save_btn"),
                ) {
                    Text(stringResource(R.string.inbox_inline_scheduled_save_cta))
                }
            }
        }
    }
}
