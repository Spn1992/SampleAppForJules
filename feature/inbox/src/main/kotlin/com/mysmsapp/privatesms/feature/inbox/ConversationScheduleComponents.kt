package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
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
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveEqualButtonRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleRecurrenceLabelFormatter
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendAskBeforeSendingRow
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPickerModals
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceEndSelector
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceOption
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceSelector
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendSheetTestTags
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialog
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.RecurrenceRuleParser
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
    val askBeforeSending: Boolean = false,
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
    nowEpochMillis: Long = System.currentTimeMillis(),
    askBeforeSending: Boolean = false,
    onAskBeforeSendingChange: (Boolean) -> Unit = {},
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
        nowEpochMillis = nowEpochMillis,
        askBeforeSending = askBeforeSending,
        onAskBeforeSendingChange = onAskBeforeSendingChange,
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
    val locale = LocalLocale.current.platformLocale
    val formattedTime =
        remember(scheduled.scheduledForEpochMillis, locale) {
            ScheduleSendTimeCalculator.formatDateTime(scheduled.scheduledForEpochMillis, locale = locale)
        }
    val normalizedRecurrenceRule =
        remember(scheduled.recurrenceRule) {
            RecurrenceRuleParser.normalize(scheduled.recurrenceRule)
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
        color = colors.secondaryContainer,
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
                normalizedRecurrenceRule = normalizedRecurrenceRule,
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
    normalizedRecurrenceRule: String?,
) {
    val colors = MaterialTheme.colorScheme
    val recurrenceLabel = ScheduleRecurrenceLabelFormatter.format(normalizedRecurrenceRule)
    val progressLabel = resolveInlineRecurrenceProgressLabel(scheduled, normalizedRecurrenceRule)
    if (recurrenceLabel != null || scheduled.isPaused) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (recurrenceLabel != null) {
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
                            text = recurrenceLabel,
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
    normalizedRecurrenceRule: String?,
): String? {
    if (normalizedRecurrenceRule == null) return null
    val maxOccurrences = scheduled.recurrenceMaxOccurrences?.takeIf { it > 0 }
    val endEpochMillis = scheduled.recurrenceEndEpochMillis
    val locale = LocalLocale.current.platformLocale
    val formattedEndDate =
        remember(endEpochMillis, locale) {
            endEpochMillis?.let { ScheduleSendTimeCalculator.formatDateOnly(it, locale = locale) }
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
    isVaultOwnedThread: Boolean = false,
    onConfirmEditWithConfirmation: (
        (
            updatedBody: String,
            updatedEpochMillis: Long,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
            recurrenceEndEpochMillis: Long?,
            recurrenceMaxOccurrences: Int?,
            updateRecurrenceEndRules: Boolean,
            askBeforeSending: Boolean,
            updateAskBeforeSending: Boolean,
        ) -> Unit
    )? = null,
) {
    val colors = MaterialTheme.colorScheme
    var bodyText by rememberSaveable(
        scheduled.scheduleUuid,
        isVaultOwnedThread,
        stateSaver =
            vaultRedactedStringSaver(
                isVaultOwnedThread = isVaultOwnedThread,
                fallback = scheduled.bodyText,
            ),
    ) {
        mutableStateOf(scheduled.bodyText)
    }
    var targetEpochMillis by rememberSaveable(scheduled.scheduleUuid) {
        mutableLongStateOf(scheduled.scheduledForEpochMillis)
    }
    val initialRecurrenceRule =
        remember(scheduled.scheduleUuid, scheduled.recurrenceRule) {
            RecurrenceRuleParser.normalize(scheduled.recurrenceRule)
        }
    var selectedRecurrenceRule by rememberSaveable(
        scheduled.scheduleUuid,
        scheduled.recurrenceRule,
    ) {
        mutableStateOf(initialRecurrenceRule)
    }
    var hasModifiedRecurrence by rememberSaveable(scheduled.scheduleUuid, scheduled.recurrenceRule) {
        mutableStateOf(false)
    }
    var selectedRecurrenceEndEpochMillis by rememberSaveable(
        scheduled.scheduleUuid,
        scheduled.recurrenceEndEpochMillis,
    ) {
        mutableStateOf(scheduled.recurrenceEndEpochMillis)
    }
    var selectedRecurrenceMaxOccurrences by rememberSaveable(
        scheduled.scheduleUuid,
        scheduled.recurrenceMaxOccurrences,
    ) {
        mutableStateOf(scheduled.recurrenceMaxOccurrences)
    }
    var hasModifiedRecurrenceEndRules by rememberSaveable(
        scheduled.scheduleUuid,
        scheduled.recurrenceEndEpochMillis,
        scheduled.recurrenceMaxOccurrences,
    ) {
        mutableStateOf(false)
    }
    var askBeforeSending by rememberSaveable(scheduled.scheduleUuid, scheduled.askBeforeSending) {
        mutableStateOf(scheduled.askBeforeSending)
    }
    var hasModifiedAskBeforeSending by rememberSaveable(scheduled.scheduleUuid, scheduled.askBeforeSending) {
        mutableStateOf(false)
    }
    var validationError by rememberSaveable(scheduled.scheduleUuid) { mutableStateOf<String?>(null) }
    var showDatePicker by rememberSaveable(scheduled.scheduleUuid) { mutableStateOf(false) }
    var showTimePicker by rememberSaveable(scheduled.scheduleUuid) { mutableStateOf(false) }
    var showDiscardConfirmDialog by rememberSaveable(scheduled.scheduleUuid) { mutableStateOf(false) }
    val emptyBodyError = stringResource(R.string.inbox_inline_scheduled_edit_empty_error)
    val pastTimeError = stringResource(R.string.inbox_schedule_future_time_error)
    val hasUnsavedChanges =
        hasUnsavedScheduledEditChanges(
            scheduled = scheduled,
            draft =
                InlineScheduledEditDraft(
                    bodyText = bodyText,
                    targetEpochMillis = targetEpochMillis,
                    selectedRecurrenceOption = ScheduleSendRecurrenceOption.fromRule(selectedRecurrenceRule),
                    selectedRecurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
                    selectedRecurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
                    selectedRecurrenceRule = selectedRecurrenceRule,
                    askBeforeSending = askBeforeSending,
                ),
        )
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirmDialog = true
        } else {
            onDismiss()
        }
    }
    ScheduleSendPickerModals(
        showDatePicker = showDatePicker,
        showTimePicker = showTimePicker,
        baseCustomMillis = targetEpochMillis,
        testTags = InboxScheduleSendTestTags,
        onDismissDatePicker = { showDatePicker = false },
        onDismissTimePicker = { showTimePicker = false },
        onSetCustomScheduleEpochMillis = { updatedMillis ->
            targetEpochMillis = updatedMillis
            validationError = null
        },
    )

    val locale = LocalLocale.current.platformLocale
    val formattedTime =
        remember(targetEpochMillis, locale) {
            ScheduleSendTimeCalculator.formatDateTime(targetEpochMillis, locale = locale)
        }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        confirmDismiss = {
            if (hasUnsavedChanges) {
                showDiscardConfirmDialog = true
                false
            } else {
                true
            }
        },
        modifier = Modifier.testTag("inline_scheduled_edit_dialog"),
        scrollable = false,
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
                    onPickDate = { showDatePicker = true },
                    onPickTime = { showTimePicker = true },
                )
                if (onConfirmEditWithConfirmation != null ||
                    onConfirmEditWithRecurrence != null ||
                    onConfirmEditWithRecurrenceEndRules != null
                ) {
                    val normalizedSelectedRule = RecurrenceRuleParser.normalize(selectedRecurrenceRule)
                    ScheduleSendRecurrenceSelector(
                        selectedRecurrenceRule = normalizedSelectedRule,
                        onSelectRecurrenceRule = { rule ->
                            val normalized = RecurrenceRuleParser.normalize(rule)
                            selectedRecurrenceRule = normalized
                            hasModifiedRecurrence = true
                            if (normalized == null) {
                                selectedRecurrenceEndEpochMillis = null
                                selectedRecurrenceMaxOccurrences = null
                                hasModifiedRecurrenceEndRules = true
                            }
                        },
                        referenceEpochMillis = targetEpochMillis,
                        testTags = InboxScheduleSendTestTags,
                    )
                    if (normalizedSelectedRule != null &&
                        (onConfirmEditWithConfirmation != null || onConfirmEditWithRecurrenceEndRules != null)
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
                    if (onConfirmEditWithConfirmation != null) {
                        ScheduleSendAskBeforeSendingRow(
                            checked = askBeforeSending,
                            onCheckedChange = { enabled ->
                                askBeforeSending = enabled
                                hasModifiedAskBeforeSending = true
                            },
                            rowTestTag = InboxScheduleSendTestTags.askBeforeSendingRow,
                            switchTestTag = InboxScheduleSendTestTags.askBeforeSendingSwitch,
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
                        val normalizedRule = RecurrenceRuleParser.normalize(selectedRecurrenceRule)
                        val updateRecurrence =
                            hasModifiedRecurrence || normalizedRule != initialRecurrenceRule
                        val updateEndRules =
                            hasModifiedRecurrenceEndRules ||
                                selectedRecurrenceEndEpochMillis != scheduled.recurrenceEndEpochMillis ||
                                selectedRecurrenceMaxOccurrences != scheduled.recurrenceMaxOccurrences
                        val updateAskBeforeSending =
                            hasModifiedAskBeforeSending || askBeforeSending != scheduled.askBeforeSending
                        val effectiveEndEpochMillis =
                            if (normalizedRule == null) {
                                null
                            } else {
                                selectedRecurrenceEndEpochMillis
                            }
                        val effectiveMaxOccurrences =
                            if (normalizedRule == null) {
                                null
                            } else {
                                selectedRecurrenceMaxOccurrences
                            }
                        when {
                            onConfirmEditWithConfirmation != null ->
                                onConfirmEditWithConfirmation(
                                    trimmed,
                                    targetEpochMillis,
                                    normalizedRule,
                                    updateRecurrence,
                                    effectiveEndEpochMillis,
                                    effectiveMaxOccurrences,
                                    updateEndRules,
                                    askBeforeSending,
                                    updateAskBeforeSending,
                                )
                            onConfirmEditWithRecurrenceEndRules != null ->
                                onConfirmEditWithRecurrenceEndRules(
                                    trimmed,
                                    targetEpochMillis,
                                    normalizedRule,
                                    updateRecurrence,
                                    effectiveEndEpochMillis,
                                    effectiveMaxOccurrences,
                                    updateEndRules,
                                )
                            onConfirmEditWithRecurrence != null ->
                                onConfirmEditWithRecurrence(
                                    trimmed,
                                    targetEpochMillis,
                                    normalizedRule,
                                    updateRecurrence,
                                )
                            else -> onConfirmEdit(trimmed, targetEpochMillis)
                        }
                    }
                }
            }
            EditScheduledMessageActionButtons(
                onDismiss = requestDismiss,
                onSaveClick = onSaveClick,
            )
        }
    }

    if (showDiscardConfirmDialog && hasUnsavedChanges) {
        UnsavedChangesDiscardDialog(
            dialogTestTag = "inline_scheduled_edit_discard_dialog",
            confirmTestTag = "inline_scheduled_edit_discard_confirm_btn",
            dismissTestTag = "inline_scheduled_edit_discard_keep_btn",
            onConfirmDiscard = {
                showDiscardConfirmDialog = false
                onDismiss()
            },
            onKeepEditing = {
                showDiscardConfirmDialog = false
            },
        )
    }
}

internal data class InlineScheduledEditDraft(
    val bodyText: String,
    val targetEpochMillis: Long,
    val selectedRecurrenceOption: ScheduleSendRecurrenceOption,
    val selectedRecurrenceEndEpochMillis: Long?,
    val selectedRecurrenceMaxOccurrences: Int?,
    val selectedRecurrenceRule: String? = selectedRecurrenceOption.rfc5545Rule,
    val askBeforeSending: Boolean = false,
)

internal fun hasUnsavedScheduledEditChanges(
    scheduled: InlineScheduledMessageUiModel,
    draft: InlineScheduledEditDraft,
): Boolean {
    val initialNormalizedRule = RecurrenceRuleParser.normalize(scheduled.recurrenceRule)
    val effectiveDraftRule =
        if (draft.selectedRecurrenceOption == ScheduleSendRecurrenceOption.CUSTOM) {
            draft.selectedRecurrenceRule
        } else {
            draft.selectedRecurrenceOption.rfc5545Rule
        }
    val currentNormalizedRule = RecurrenceRuleParser.normalize(effectiveDraftRule)
    val initialEffectiveEndEpochMillis =
        if (initialNormalizedRule == null) {
            null
        } else {
            scheduled.recurrenceEndEpochMillis
        }
    val initialEffectiveMaxOccurrences =
        if (initialNormalizedRule == null) {
            null
        } else {
            scheduled.recurrenceMaxOccurrences
        }
    val currentEffectiveEndEpochMillis =
        if (currentNormalizedRule == null) {
            null
        } else {
            draft.selectedRecurrenceEndEpochMillis
        }
    val currentEffectiveMaxOccurrences =
        if (currentNormalizedRule == null) {
            null
        } else {
            draft.selectedRecurrenceMaxOccurrences
        }
    return draft.bodyText != scheduled.bodyText ||
        draft.targetEpochMillis != scheduled.scheduledForEpochMillis ||
        currentNormalizedRule != initialNormalizedRule ||
        currentEffectiveEndEpochMillis != initialEffectiveEndEpochMillis ||
        currentEffectiveMaxOccurrences != initialEffectiveMaxOccurrences ||
        draft.askBeforeSending != scheduled.askBeforeSending
}

@Composable
private fun EditScheduledMessageDateTimeButtons(
    onPickDate: () -> Unit,
    onPickTime: () -> Unit,
) {
    AdaptiveEqualButtonRow(
        firstButton = { buttonModifier, isStacked ->
            PrivateSmsOutlinedButton(
                onClick = onPickDate,
                modifier =
                    buttonModifier
                        .heightIn(min = 48.dp)
                        .testTag("inline_scheduled_edit_date_btn"),
            ) {
                Text(
                    text = stringResource(DesignSystemR.string.schedule_send_pick_date_cta),
                    maxLines = if (isStacked) Int.MAX_VALUE else 2,
                )
            }
        },
        secondButton = { buttonModifier, isStacked ->
            PrivateSmsOutlinedButton(
                onClick = onPickTime,
                modifier =
                    buttonModifier
                        .heightIn(min = 48.dp)
                        .testTag("inline_scheduled_edit_time_btn"),
            ) {
                Text(
                    text = stringResource(DesignSystemR.string.schedule_send_pick_time_cta),
                    maxLines = if (isStacked) Int.MAX_VALUE else 2,
                )
            }
        },
    )
}

@Composable
private fun EditScheduledMessageActionButtons(
    onDismiss: () -> Unit,
    onSaveClick: () -> Unit,
) {
    AdaptiveEqualButtonRow(
        horizontalSpacing = 10.dp,
        verticalSpacing = 8.dp,
        reverseOrderWhenStacked = true,
        firstButton = { buttonModifier, _ ->
            PrivateSmsOutlinedButton(
                onClick = onDismiss,
                modifier =
                    buttonModifier
                        .heightIn(min = 48.dp)
                        .testTag("inline_scheduled_edit_cancel_btn"),
            ) {
                Text(stringResource(DesignSystemR.string.schedule_send_cancel_label))
            }
        },
        secondButton = { buttonModifier, _ ->
            PrivateSmsPrimaryButton(
                onClick = onSaveClick,
                modifier =
                    buttonModifier
                        .heightIn(min = 48.dp)
                        .testTag("inline_scheduled_edit_save_btn"),
            ) {
                Text(stringResource(R.string.inbox_inline_scheduled_save_cta))
            }
        },
    )
}

enum class InlineScheduledActionConfirmType {
    SEND_NOW,
    CANCEL,
}

object InlineScheduledActionConfirmTestTags {
    const val SEND_NOW_DIALOG = "inline_scheduled_send_now_confirm_dialog"
    const val SEND_NOW_CONFIRM_BUTTON = "inline_scheduled_send_now_confirm_button"
    const val SEND_NOW_DISMISS_BUTTON = "inline_scheduled_send_now_dismiss_button"
    const val CANCEL_DIALOG = "inline_scheduled_cancel_confirm_dialog"
    const val CANCEL_CONFIRM_BUTTON = "inline_scheduled_cancel_confirm_button"
    const val CANCEL_DISMISS_BUTTON = "inline_scheduled_cancel_dismiss_button"
}

@Composable
internal fun ConversationInlineScheduledActionConfirmDialog(
    actionType: InlineScheduledActionConfirmType,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (actionType) {
        InlineScheduledActionConfirmType.SEND_NOW ->
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.inbox_inline_scheduled_send_now_confirm_title),
                impactSummary = stringResource(R.string.inbox_inline_scheduled_send_now_confirm_body),
                confirmLabel = stringResource(R.string.inbox_inline_scheduled_send_now_confirm_cta),
                cancelLabel = stringResource(R.string.inbox_inline_scheduled_confirm_keep_cta),
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                dialogTestTag = InlineScheduledActionConfirmTestTags.SEND_NOW_DIALOG,
                confirmTestTag = InlineScheduledActionConfirmTestTags.SEND_NOW_CONFIRM_BUTTON,
                dismissTestTag = InlineScheduledActionConfirmTestTags.SEND_NOW_DISMISS_BUTTON,
            )

        InlineScheduledActionConfirmType.CANCEL ->
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.inbox_inline_scheduled_cancel_confirm_title),
                impactSummary = stringResource(R.string.inbox_inline_scheduled_cancel_confirm_body),
                confirmLabel = stringResource(R.string.inbox_inline_scheduled_cancel_confirm_cta),
                cancelLabel = stringResource(R.string.inbox_inline_scheduled_confirm_keep_cta),
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                dialogTestTag = InlineScheduledActionConfirmTestTags.CANCEL_DIALOG,
                confirmTestTag = InlineScheduledActionConfirmTestTags.CANCEL_CONFIRM_BUTTON,
                dismissTestTag = InlineScheduledActionConfirmTestTags.CANCEL_DISMISS_BUTTON,
            )
    }
}
