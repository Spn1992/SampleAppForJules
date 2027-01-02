package com.mysmsapp.privatesms.feature.scheduler

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.DateTimeDeltaAdjusterControls
import com.mysmsapp.privatesms.core.designsystem.component.DateTimeDeltaAdjusterTestTags
import com.mysmsapp.privatesms.core.designsystem.component.DateTimePickerMath
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsDatePickerModal
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.MySmsTimePickerModal
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsChipFlowRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleRecurrenceLabelFormatter
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPresetResolver
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceOption
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceSelector
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendSheetTestTags
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import java.time.Instant
import java.time.ZoneId

object ScheduledMessageActionSheetTestTags {
    const val SHEET = "scheduled_message_action_sheet"
    const val SEND_NOW_ROW = "scheduled_action_sheet_send_now_row"
    const val SNOOZE_ROW = "scheduled_action_sheet_snooze_row"
    const val SKIP_NEXT_ROW = "scheduled_action_sheet_skip_next_row"
    const val PAUSE_RESUME_ROW = "scheduled_action_sheet_pause_resume_row"
    const val EDIT_ROW = "scheduled_action_sheet_edit_row"
    const val DUPLICATE_ROW = "scheduled_action_sheet_duplicate_row"
    const val SCHEDULE_AGAIN_ROW = "scheduled_action_sheet_schedule_again_row"
    const val CANCEL_ROW = "scheduled_action_sheet_cancel_row"
    const val DISMISS_BUTTON = "scheduled_action_sheet_dismiss_button"
    const val PRIMARY_ACTIONS_SECTION = "scheduled_action_sheet_primary_section"
    const val MANAGEMENT_ACTIONS_SECTION = "scheduled_action_sheet_management_section"
    const val DESTRUCTIVE_ACTIONS_SECTION = "scheduled_action_sheet_destructive_section"
    const val DESTRUCTIVE_DIVIDER = "scheduled_action_sheet_destructive_divider"
    const val EDIT_BODY_FIELD = "scheduled_action_sheet_edit_body_field"
    const val EDIT_BODY_ERROR = "scheduled_action_sheet_edit_body_error"
    const val EDIT_SAVE_BUTTON = "scheduled_action_sheet_edit_save_button"
    const val EDIT_BACK_BUTTON = "scheduled_action_sheet_edit_back_button"
    const val EDIT_STICKY_FOOTER = "scheduled_action_sheet_edit_sticky_footer"
    const val OPTIONS_DISCLOSURE_TOGGLE = "scheduled_action_sheet_options_toggle"
    const val OPTIONS_DISCLOSURE_SUMMARY = "scheduled_action_sheet_options_summary"
    const val EDIT_DISCARD_DIALOG = "scheduled_edit_discard_dialog"
    const val EDIT_DISCARD_CONFIRM_BUTTON = "scheduled_edit_discard_confirm_button"
    const val EDIT_DISCARD_KEEP_BUTTON = "scheduled_edit_discard_keep_button"
    const val PRESET_KEEP = "scheduled_action_sheet_preset_keep"
    const val PRESET_PLUS_15M = "scheduled_action_sheet_preset_15m"
    const val PRESET_PLUS_1H = "scheduled_action_sheet_preset_1h"
    const val PRESET_TOMORROW = "scheduled_action_sheet_preset_tomorrow"
    const val PRESET_CUSTOM = "scheduled_action_sheet_preset_custom"
    const val CANCEL_CONFIRM_DIALOG = "scheduled_cancel_confirm_dialog"
    const val CANCEL_CONFIRM_BUTTON = "scheduled_cancel_confirm_button"
    const val CANCEL_DISMISS_BUTTON = "scheduled_cancel_dismiss_button"
    const val SEND_NOW_CONFIRM_DIALOG = "scheduled_send_now_confirm_dialog"
    const val SEND_NOW_CONFIRM_BUTTON = "scheduled_send_now_confirm_button"
    const val SEND_NOW_DISMISS_BUTTON = "scheduled_send_now_dismiss_button"
    const val SKIP_NEXT_CONFIRM_DIALOG = "scheduled_skip_next_confirm_dialog"
    const val SKIP_NEXT_CONFIRM_BUTTON = "scheduled_skip_next_confirm_button"
    const val SKIP_NEXT_DISMISS_BUTTON = "scheduled_skip_next_dismiss_button"
    const val BODY_LOCKED_BANNER = "scheduled_action_sheet_body_locked_banner"
    const val CLONE_MMS_ATTACHMENT_WARNING = "scheduled_action_sheet_clone_mms_warning"
    const val SIM_SELECTOR_ROW = "scheduled_action_sheet_sim_selector_row"
    const val REPEAT_SELECTOR_ROW = "scheduled_action_sheet_repeat_selector_row"
    const val TIME_PREVIEW = "scheduled_action_sheet_time_preview"
    const val PAST_TIME_ERROR = "scheduled_action_sheet_past_time_error"
    const val ADJUST_MINUS_1D = "scheduled_action_sheet_adjust_minus_1d"
    const val ADJUST_PLUS_1D = "scheduled_action_sheet_adjust_plus_1d"
    const val ADJUST_MINUS_1H = "scheduled_action_sheet_adjust_minus_1h"
    const val ADJUST_PLUS_1H = "scheduled_action_sheet_adjust_plus_1h"
    const val ADJUST_MINUS_15M = "scheduled_action_sheet_adjust_minus_15m"
    const val ADJUST_PLUS_15M = "scheduled_action_sheet_adjust_plus_15m"
    const val ADJUST_MINUS_1M = "scheduled_action_sheet_adjust_minus_1m"
    const val ADJUST_PLUS_1M = "scheduled_action_sheet_adjust_plus_1m"
    const val PICK_DATE_BUTTON = "scheduled_action_sheet_pick_date_button"
    const val PICK_TIME_BUTTON = "scheduled_action_sheet_pick_time_button"
    const val DATE_PICKER_CONFIRM = "scheduled_action_sheet_date_picker_confirm"
    const val DATE_PICKER_DISMISS = "scheduled_action_sheet_date_picker_dismiss"
    const val TIME_PICKER_MODAL = "scheduled_action_sheet_time_picker_modal"
    const val TIME_PICKER_CONFIRM = "scheduled_action_sheet_time_picker_confirm"
    const val TIME_PICKER_DISMISS = "scheduled_action_sheet_time_picker_dismiss"

    fun simChip(subId: Int?): String = if (subId == null) "scheduled_action_sheet_sim_default" else "scheduled_action_sheet_sim_$subId"

    fun repeatChip(option: ScheduleSendRecurrenceOption): String = "scheduled_action_sheet_repeat_${option.name.lowercase()}"
}

private val SchedulerDateTimeDeltaAdjusterTestTags =
    DateTimeDeltaAdjusterTestTags(
        pickDateButton = ScheduledMessageActionSheetTestTags.PICK_DATE_BUTTON,
        pickTimeButton = ScheduledMessageActionSheetTestTags.PICK_TIME_BUTTON,
        minusDayButton = ScheduledMessageActionSheetTestTags.ADJUST_MINUS_1D,
        plusDayButton = ScheduledMessageActionSheetTestTags.ADJUST_PLUS_1D,
        minusHourButton = ScheduledMessageActionSheetTestTags.ADJUST_MINUS_1H,
        plusHourButton = ScheduledMessageActionSheetTestTags.ADJUST_PLUS_1H,
        minus15MinButton = ScheduledMessageActionSheetTestTags.ADJUST_MINUS_15M,
        plus15MinButton = ScheduledMessageActionSheetTestTags.ADJUST_PLUS_15M,
        minus1MinButton = ScheduledMessageActionSheetTestTags.ADJUST_MINUS_1M,
        plus1MinButton = ScheduledMessageActionSheetTestTags.ADJUST_PLUS_1M,
    )

data class ScheduledMessageActionSheetTarget(
    val scheduleUuid: String,
    val recipientTitle: String,
    val scheduleSubtitle: String,
    val bodyText: String = "",
    val scheduledForEpochMillis: Long = 0L,
    val sentPartCount: Int = 0,
    val subId: Int? = null,
    val simLabel: String? = null,
    val recurrenceRule: String? = null,
    val isMms: Boolean = false,
    val mmsSubject: String? = null,
    val attachmentCount: Int = 0,
    val groupRecipientCount: Int = 1,
    val recurrenceEndEpochMillis: Long? = null,
    val recurrenceMaxOccurrences: Int? = null,
    val recurrenceCompletedCount: Int = 0,
    val isPaused: Boolean = false,
    val isPending: Boolean = true,
    val isSentHistory: Boolean = false,
    val isAwaitingConfirmation: Boolean = false,
    val askBeforeSending: Boolean = false,
)

private const val FIFTEEN_MINUTES_MILLIS = 15L * 60L * 1_000L
private const val ONE_HOUR_MILLIS = 60L * 60L * 1_000L

/**
 * Material 3 bottom sheet for managing queued or needs-attention scheduled SMS messages,
 * matching approved Stitch mockup `0c27aba3f1de4cde903bbe187e7b63d4`.
 */
@Suppress("CyclomaticComplexMethod", "LongParameterList")
@Composable
fun ScheduledMessageActionSheet(
    target: ScheduledMessageActionSheetTarget,
    onDismiss: () -> Unit,
    onConfirmCancel: (String) -> Unit,
    onEditInComposer: ((String) -> Unit)? = null,
    onSaveEdit: ((scheduleUuid: String, bodyText: String, scheduledForEpochMillis: Long) -> Unit)? = null,
    clockMillis: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier,
    availableSims: List<ActiveSimSlot> = emptyList(),
    openDirectlyInEditMode: Boolean = false,
    confirmCancelInternally: Boolean = true,
    onSaveEditWithDetails: (
        (
            scheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
        ) -> Unit
    )? = null,
    onSaveEditWithRecurrence: (
        (
            scheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
        ) -> Unit
    )? = null,
    onSendNow: ((String) -> Unit)? = null,
    onSkipNext: ((String) -> Unit)? = null,
    onTogglePause: ((scheduleUuid: String, pause: Boolean) -> Unit)? = null,
    onSaveEditWithRecurrenceEndRules: (
        (
            scheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
            recurrenceEndEpochMillis: Long?,
            recurrenceMaxOccurrences: Int?,
            updateRecurrenceEndRules: Boolean,
        ) -> Unit
    )? = null,
    onDuplicate: (
        (
            sourceScheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
            recurrenceEndEpochMillis: Long?,
            recurrenceMaxOccurrences: Int?,
            updateRecurrenceEndRules: Boolean,
        ) -> Unit
    )? = null,
    draftState: SchedulerActionSheetDraftState? = null,
    onDraftStateChange: ((SchedulerActionSheetDraftState) -> Unit)? = null,
    onSnooze: ((String) -> Unit)? = null,
    onSaveEditWithConfirmation: (
        (
            scheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
            recurrenceEndEpochMillis: Long?,
            recurrenceMaxOccurrences: Int?,
            updateRecurrenceEndRules: Boolean,
            askBeforeSending: Boolean,
            updateAskBeforeSending: Boolean,
        ) -> Unit
    )? = null,
    onDuplicateWithConfirmation: (
        (
            sourceScheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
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
    val canEditInline =
        onSaveEditWithConfirmation != null ||
            onSaveEditWithRecurrenceEndRules != null ||
            onSaveEditWithRecurrence != null ||
            onSaveEditWithDetails != null ||
            onSaveEdit != null
    var localDraft by remember(target.scheduleUuid, openDirectlyInEditMode) {
        mutableStateOf(SchedulerActionSheetDraftState.fromTarget(target, openDirectlyInEditMode))
    }
    val effectiveDraft =
        if (onDraftStateChange != null) {
            if (draftState != null &&
                draftState.scheduleUuid == target.scheduleUuid &&
                draftState.openedDirectlyInEditMode == openDirectlyInEditMode
            ) {
                draftState
            } else {
                SchedulerActionSheetDraftState.fromTarget(target, openDirectlyInEditMode)
            }
        } else {
            localDraft
        }
    val latestDraft by rememberUpdatedState(effectiveDraft)
    val updateDraft: (SchedulerActionSheetDraftState.() -> SchedulerActionSheetDraftState) -> Unit = { transform ->
        val next = latestDraft.transform()
        if (onDraftStateChange != null) {
            onDraftStateChange(next)
        } else {
            localDraft = next
        }
    }

    val mode = effectiveDraft.mode
    val isCloneMode = mode == ActionSheetMode.DUPLICATE
    val isFormMode = mode == ActionSheetMode.EDIT || isCloneMode
    val isBodyLocked = !isCloneMode && target.sentPartCount > 0
    val pendingActionConfirmation =
        effectiveDraft.pendingActionConfirmation
            ?: if (effectiveDraft.showCancelConfirmDialog) SchedulerPendingActionType.CANCEL else null
    val showDatePicker = effectiveDraft.showDatePicker
    val showTimePicker = effectiveDraft.showTimePicker
    val draftBody = effectiveDraft.draftBody
    val bodyDirty = effectiveDraft.bodyDirty
    val submitAttempted = effectiveDraft.submitAttempted
    val initialFormPreset = effectiveDraft.initialFormPreset
    val selectedPreset = effectiveDraft.selectedPreset
    val customEpochMillis = effectiveDraft.customEpochMillis
    val selectedSubId = effectiveDraft.selectedSubId
    val simSelectionChanged = effectiveDraft.simSelectionChanged
    val selectedRecurrenceRule = effectiveDraft.selectedRecurrenceRule
    val recurrenceSelectionChanged = effectiveDraft.recurrenceSelectionChanged
    val selectedRecurrenceEndEpochMillis = effectiveDraft.selectedRecurrenceEndEpochMillis
    val selectedRecurrenceMaxOccurrences = effectiveDraft.selectedRecurrenceMaxOccurrences
    val recurrenceEndRulesChanged = effectiveDraft.recurrenceEndRulesChanged
    val askBeforeSending = effectiveDraft.askBeforeSending
    val askBeforeSendingChanged = effectiveDraft.askBeforeSendingChanged
    val showPastTimeError = effectiveDraft.showPastTimeError
    val pendingDiscardTarget = effectiveDraft.pendingDiscardTarget

    val nowEpochMillis = clockMillis()
    val effectiveEpochMillis =
        resolveRescheduleEpochMillis(
            preset = selectedPreset,
            currentScheduledEpochMillis = target.scheduledForEpochMillis,
            customEpochMillis = customEpochMillis,
            nowEpochMillis = nowEpochMillis,
        )
    val isFutureTime = effectiveEpochMillis > nowEpochMillis
    val bodyChanged = !isBodyLocked && draftBody != target.bodyText
    val scheduleTimeChanged =
        when (selectedPreset) {
            initialFormPreset -> false
            ReschedulePreset.CUSTOM ->
                customEpochMillis != null && customEpochMillis != target.scheduledForEpochMillis
            else -> true
        }
    val simChanged = selectedSubId != target.subId
    val recurrenceChanged = selectedRecurrenceRule != target.recurrenceRule
    val endRulesChanged =
        selectedRecurrenceEndEpochMillis != target.recurrenceEndEpochMillis ||
            selectedRecurrenceMaxOccurrences != target.recurrenceMaxOccurrences
    val askChanged = askBeforeSending != target.askBeforeSending
    val hasUnsavedEditChanges =
        isFormMode &&
            (bodyChanged || scheduleTimeChanged || simChanged || recurrenceChanged || endRulesChanged || askChanged)

    val latestHasUnsavedEditChanges by rememberUpdatedState(hasUnsavedEditChanges)
    val latestHasInnerModal by rememberUpdatedState(
        pendingActionConfirmation != null || showDatePicker || showTimePicker || pendingDiscardTarget != null,
    )
    val latestMode by rememberUpdatedState(mode)

    val requestExitEdit: (PendingEditDiscardTarget) -> Unit = { exitTarget ->
        if (latestHasUnsavedEditChanges) {
            updateDraft { copy(pendingDiscardTarget = exitTarget) }
        } else {
            when (exitTarget) {
                PendingEditDiscardTarget.BACK_TO_ACTIONS -> {
                    updateDraft {
                        resetForForm(
                            target = target,
                            defaultPreset = ReschedulePreset.KEEP_CURRENT,
                            nextMode = ActionSheetMode.ACTIONS,
                        )
                    }
                }
                PendingEditDiscardTarget.DISMISS_SHEET -> onDismiss()
            }
        }
    }

    MySmsModalBottomSheet(
        onDismissRequest = {
            if (!latestHasInnerModal) {
                if (latestMode != ActionSheetMode.ACTIONS) {
                    val exitTarget =
                        if (openDirectlyInEditMode && latestMode == ActionSheetMode.EDIT) {
                            PendingEditDiscardTarget.DISMISS_SHEET
                        } else {
                            PendingEditDiscardTarget.BACK_TO_ACTIONS
                        }
                    requestExitEdit(exitTarget)
                } else {
                    onDismiss()
                }
            }
        },
        confirmDismiss = {
            if (latestHasInnerModal) {
                false
            } else if (latestMode != ActionSheetMode.ACTIONS && latestHasUnsavedEditChanges) {
                val exitTarget =
                    if (openDirectlyInEditMode && latestMode == ActionSheetMode.EDIT) {
                        PendingEditDiscardTarget.DISMISS_SHEET
                    } else {
                        PendingEditDiscardTarget.BACK_TO_ACTIONS
                    }
                updateDraft { copy(pendingDiscardTarget = exitTarget) }
                false
            } else {
                true
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        testTag = ScheduledMessageActionSheetTestTags.SHEET,
        modifier = modifier,
        scrollable = false,
    ) {
        if (mode == ActionSheetMode.ACTIONS) {
            val canManagePending = !target.isSentHistory && target.isPending
            val canManageRecurring = canManagePending && !target.recurrenceRule.isNullOrBlank()
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .imePadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ActionSheetMainContent(
                    target = target,
                    onSendNowClick =
                        if (canManagePending && !target.isPaused && onSendNow != null) {
                            {
                                if (confirmCancelInternally) {
                                    updateDraft {
                                        copy(
                                            showCancelConfirmDialog = false,
                                            pendingActionConfirmation = SchedulerPendingActionType.SEND_NOW,
                                        )
                                    }
                                } else {
                                    onSendNow(target.scheduleUuid)
                                    onDismiss()
                                }
                            }
                        } else {
                            null
                        },
                    onSnoozeClick =
                        if (target.isAwaitingConfirmation && onSnooze != null) {
                            {
                                onSnooze(target.scheduleUuid)
                                onDismiss()
                            }
                        } else {
                            null
                        },
                    onSkipNextClick =
                        if (canManageRecurring && onSkipNext != null) {
                            {
                                if (confirmCancelInternally) {
                                    updateDraft {
                                        copy(
                                            showCancelConfirmDialog = false,
                                            pendingActionConfirmation = SchedulerPendingActionType.SKIP_NEXT,
                                        )
                                    }
                                } else {
                                    onSkipNext(target.scheduleUuid)
                                    onDismiss()
                                }
                            }
                        } else {
                            null
                        },
                    onTogglePauseClick =
                        if (canManageRecurring && onTogglePause != null) {
                            {
                                onTogglePause(target.scheduleUuid, !target.isPaused)
                                onDismiss()
                            }
                        } else {
                            null
                        },
                    onEditClick =
                        if (!target.isSentHistory) {
                            {
                                if (canEditInline) {
                                    updateDraft {
                                        resetForForm(
                                            target = target,
                                            defaultPreset = ReschedulePreset.KEEP_CURRENT,
                                            nextMode = ActionSheetMode.EDIT,
                                        )
                                    }
                                } else {
                                    onEditInComposer?.invoke(target.scheduleUuid)
                                    onDismiss()
                                }
                            }
                        } else {
                            null
                        },
                    onDuplicateClick =
                        if (onDuplicateWithConfirmation != null || onDuplicate != null) {
                            {
                                val liveNow = clockMillis()
                                val defaultClonePreset =
                                    if (target.scheduledForEpochMillis > liveNow) {
                                        ReschedulePreset.KEEP_CURRENT
                                    } else {
                                        ReschedulePreset.PLUS_15_MIN
                                    }
                                updateDraft {
                                    resetForForm(
                                        target = target,
                                        defaultPreset = defaultClonePreset,
                                        nextMode = ActionSheetMode.DUPLICATE,
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    onCancelClick =
                        if (!target.isSentHistory) {
                            {
                                if (confirmCancelInternally) {
                                    updateDraft {
                                        copy(
                                            showCancelConfirmDialog = true,
                                            pendingActionConfirmation = SchedulerPendingActionType.CANCEL,
                                        )
                                    }
                                } else {
                                    onConfirmCancel(target.scheduleUuid)
                                    onDismiss()
                                }
                            }
                        } else {
                            null
                        },
                )
            }
        } else {
            val showMissingMmsAttachmentsWarning =
                isCloneMode && target.isSentHistory && target.isMms && target.attachmentCount > 0
            val hasMmsPayload =
                if (showMissingMmsAttachmentsWarning) {
                    !target.mmsSubject.isNullOrBlank()
                } else {
                    target.attachmentCount > 0 || !target.mmsSubject.isNullOrBlank()
                }
            val showBodyError =
                !isBodyLocked && !hasMmsPayload && (bodyDirty || submitAttempted) && draftBody.isBlank()
            val showKeepCurrentPreset = !isCloneMode || target.scheduledForEpochMillis > nowEpochMillis
            val hasNonDefaultOptions =
                (availableSims.isNotEmpty() && selectedSubId != null) ||
                    ScheduleSendRecurrenceOption.fromRule(selectedRecurrenceRule) != ScheduleSendRecurrenceOption.NEVER ||
                    selectedRecurrenceEndEpochMillis != null ||
                    selectedRecurrenceMaxOccurrences != null ||
                    askBeforeSending
            val isOptionsExpanded = effectiveDraft.isOptionsExpanded ?: hasNonDefaultOptions
            ActionSheetEditContent(
                target = target,
                isCloneMode = isCloneMode,
                showMissingMmsAttachmentsWarning = showMissingMmsAttachmentsWarning,
                showKeepCurrentPreset = showKeepCurrentPreset,
                openDirectlyInEditMode = openDirectlyInEditMode && !isCloneMode,
                isBodyLocked = isBodyLocked,
                draftBody = draftBody,
                showBodyError = showBodyError,
                onDraftBodyChange = {
                    if (!isBodyLocked) {
                        updateDraft { copy(draftBody = it, bodyDirty = true) }
                    }
                },
                selectedPreset = selectedPreset,
                effectiveEpochMillis = effectiveEpochMillis,
                isPastTimeError = !isFutureTime || showPastTimeError,
                availableSims = availableSims,
                selectedSubId = selectedSubId,
                onSelectSim = { nextSubId ->
                    updateDraft { copy(selectedSubId = nextSubId, simSelectionChanged = true) }
                },
                selectedRecurrenceRule = selectedRecurrenceRule,
                onSelectRecurrenceRule = { nextRule ->
                    updateDraft {
                        if (nextRule == null) {
                            copy(
                                selectedRecurrenceRule = null,
                                recurrenceSelectionChanged = true,
                                selectedRecurrenceEndEpochMillis = null,
                                selectedRecurrenceMaxOccurrences = null,
                                recurrenceEndRulesChanged = true,
                            )
                        } else {
                            copy(
                                selectedRecurrenceRule = nextRule,
                                recurrenceSelectionChanged = true,
                            )
                        }
                    }
                },
                selectedRecurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
                selectedRecurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
                onSelectRecurrenceEndEpochMillis = { nextEnd ->
                    updateDraft {
                        copy(selectedRecurrenceEndEpochMillis = nextEnd, recurrenceEndRulesChanged = true)
                    }
                },
                onSelectRecurrenceMaxOccurrences = { nextMax ->
                    updateDraft {
                        copy(selectedRecurrenceMaxOccurrences = nextMax, recurrenceEndRulesChanged = true)
                    }
                },
                askBeforeSending = askBeforeSending,
                onAskBeforeSendingChange = { enabled ->
                    updateDraft {
                        copy(askBeforeSending = enabled, askBeforeSendingChanged = true)
                    }
                },
                isOptionsExpanded = isOptionsExpanded,
                onToggleOptionsExpanded = {
                    updateDraft { copy(isOptionsExpanded = !isOptionsExpanded) }
                },
                onSelectPreset = { preset ->
                    if (preset == ReschedulePreset.CUSTOM) {
                        val liveNow = clockMillis()
                        val base =
                            resolveRescheduleEpochMillis(
                                preset = selectedPreset,
                                currentScheduledEpochMillis = target.scheduledForEpochMillis,
                                customEpochMillis = customEpochMillis,
                                nowEpochMillis = liveNow,
                            )
                        updateDraft {
                            copy(
                                selectedPreset = ReschedulePreset.CUSTOM,
                                customEpochMillis = base,
                                showPastTimeError = base <= liveNow,
                            )
                        }
                    } else {
                        updateDraft {
                            copy(
                                selectedPreset = preset,
                                customEpochMillis = null,
                                showPastTimeError = false,
                            )
                        }
                    }
                },
                onAdjustTime = { deltaDays, deltaMinutes ->
                    val liveNow = clockMillis()
                    val base =
                        resolveRescheduleEpochMillis(
                            preset = selectedPreset,
                            currentScheduledEpochMillis = target.scheduledForEpochMillis,
                            customEpochMillis = customEpochMillis,
                            nowEpochMillis = liveNow,
                        )
                    val adjusted =
                        ScheduleSendTimeCalculator.adjustCustomEpochMillis(
                            baseEpochMillis = base,
                            deltaDays = deltaDays,
                            deltaMinutes = deltaMinutes,
                        )
                    updateDraft {
                        copy(
                            selectedPreset = ReschedulePreset.CUSTOM,
                            customEpochMillis = adjusted,
                            showPastTimeError = adjusted <= liveNow,
                        )
                    }
                },
                onOpenDatePicker = { updateDraft { copy(showDatePicker = true) } },
                onOpenTimePicker = { updateDraft { copy(showTimePicker = true) } },
                onBack = {
                    val exitTarget =
                        if (openDirectlyInEditMode && !isCloneMode) {
                            PendingEditDiscardTarget.DISMISS_SHEET
                        } else {
                            PendingEditDiscardTarget.BACK_TO_ACTIONS
                        }
                    requestExitEdit(exitTarget)
                },
                onSave = {
                    val liveNow = clockMillis()
                    val updatedEpochMillis =
                        resolveRescheduleEpochMillis(
                            preset = selectedPreset,
                            currentScheduledEpochMillis = target.scheduledForEpochMillis,
                            customEpochMillis = customEpochMillis,
                            nowEpochMillis = liveNow,
                        )
                    if (updatedEpochMillis <= liveNow) {
                        updateDraft { copy(submitAttempted = true, showPastTimeError = true) }
                        return@ActionSheetEditContent
                    }
                    val trimmed = draftBody.trim()
                    if (!isBodyLocked && trimmed.isEmpty() && !hasMmsPayload) {
                        updateDraft { copy(submitAttempted = true) }
                        return@ActionSheetEditContent
                    }
                    val selectedSimLabel =
                        selectedSubId?.let { id ->
                            availableSims.firstOrNull { it.subscriptionId == id }?.chipLabel ?: target.simLabel
                        }
                    if (isCloneMode) {
                        if (onDuplicateWithConfirmation != null) {
                            onDuplicateWithConfirmation(
                                target.scheduleUuid,
                                trimmed,
                                updatedEpochMillis,
                                selectedSubId,
                                simSelectionChanged,
                                selectedSimLabel,
                                selectedRecurrenceRule,
                                recurrenceSelectionChanged,
                                selectedRecurrenceEndEpochMillis,
                                selectedRecurrenceMaxOccurrences,
                                recurrenceEndRulesChanged || recurrenceSelectionChanged,
                                askBeforeSending,
                                askBeforeSendingChanged,
                            )
                        } else {
                            onDuplicate?.invoke(
                                target.scheduleUuid,
                                trimmed,
                                updatedEpochMillis,
                                selectedSubId,
                                simSelectionChanged,
                                selectedSimLabel,
                                selectedRecurrenceRule,
                                recurrenceSelectionChanged,
                                selectedRecurrenceEndEpochMillis,
                                selectedRecurrenceMaxOccurrences,
                                recurrenceEndRulesChanged || recurrenceSelectionChanged,
                            )
                        }
                    } else if (onSaveEditWithConfirmation != null) {
                        onSaveEditWithConfirmation(
                            target.scheduleUuid,
                            if (isBodyLocked) null else trimmed,
                            updatedEpochMillis,
                            selectedSubId,
                            simSelectionChanged,
                            selectedSimLabel,
                            selectedRecurrenceRule,
                            recurrenceSelectionChanged,
                            selectedRecurrenceEndEpochMillis,
                            selectedRecurrenceMaxOccurrences,
                            recurrenceEndRulesChanged || recurrenceSelectionChanged,
                            askBeforeSending,
                            askBeforeSendingChanged,
                        )
                    } else if (onSaveEditWithRecurrenceEndRules != null) {
                        onSaveEditWithRecurrenceEndRules(
                            target.scheduleUuid,
                            if (isBodyLocked) null else trimmed,
                            updatedEpochMillis,
                            selectedSubId,
                            simSelectionChanged,
                            selectedSimLabel,
                            selectedRecurrenceRule,
                            recurrenceSelectionChanged,
                            selectedRecurrenceEndEpochMillis,
                            selectedRecurrenceMaxOccurrences,
                            recurrenceEndRulesChanged || recurrenceSelectionChanged,
                        )
                    } else if (onSaveEditWithRecurrence != null) {
                        onSaveEditWithRecurrence(
                            target.scheduleUuid,
                            if (isBodyLocked) null else trimmed,
                            updatedEpochMillis,
                            selectedSubId,
                            simSelectionChanged,
                            selectedSimLabel,
                            selectedRecurrenceRule,
                            recurrenceSelectionChanged,
                        )
                    } else if (onSaveEditWithDetails != null) {
                        onSaveEditWithDetails(
                            target.scheduleUuid,
                            if (isBodyLocked) null else trimmed,
                            updatedEpochMillis,
                            selectedSubId,
                            simSelectionChanged,
                            selectedSimLabel,
                        )
                    } else {
                        onSaveEdit?.invoke(
                            target.scheduleUuid,
                            if (isBodyLocked) target.bodyText else trimmed,
                            updatedEpochMillis,
                        )
                    }
                    onDismiss()
                },
            )
        }
    }

    if (pendingActionConfirmation != null) {
        ActionSheetPendingActionConfirmDialog(
            actionType = pendingActionConfirmation,
            recipientTitle = target.recipientTitle,
            onDismiss = {
                updateDraft {
                    copy(showCancelConfirmDialog = false, pendingActionConfirmation = null)
                }
            },
            onConfirm = {
                updateDraft {
                    copy(showCancelConfirmDialog = false, pendingActionConfirmation = null)
                }
                when (pendingActionConfirmation) {
                    SchedulerPendingActionType.CANCEL -> onConfirmCancel(target.scheduleUuid)
                    SchedulerPendingActionType.SEND_NOW -> onSendNow?.invoke(target.scheduleUuid)
                    SchedulerPendingActionType.SKIP_NEXT -> onSkipNext?.invoke(target.scheduleUuid)
                }
                onDismiss()
            },
        )
    }

    if (showDatePicker) {
        val zone = ZoneId.systemDefault()
        val initialZoned = Instant.ofEpochMilli(effectiveEpochMillis).atZone(zone)
        MySmsDatePickerModal(
            initialEpochDay = initialZoned.toLocalDate().toEpochDay(),
            onDismiss = { updateDraft { copy(showDatePicker = false) } },
            onConfirmEpochDay = { selectedEpochDay ->
                val liveNow = clockMillis()
                val base =
                    resolveRescheduleEpochMillis(
                        preset = selectedPreset,
                        currentScheduledEpochMillis = target.scheduledForEpochMillis,
                        customEpochMillis = customEpochMillis,
                        nowEpochMillis = liveNow,
                    )
                val pickedUtcMillis = DateTimePickerMath.epochDayToUtcDatePickerMillis(selectedEpochDay)
                val updated =
                    DateTimePickerMath.combinePickedDateUtcMillisWithTime(
                        pickedUtcDateMillis = pickedUtcMillis,
                        baseEpochMillis = base,
                        zoneId = zone,
                    )
                updateDraft {
                    copy(
                        selectedPreset = ReschedulePreset.CUSTOM,
                        customEpochMillis = updated,
                        showPastTimeError = updated <= liveNow,
                        showDatePicker = false,
                    )
                }
            },
            confirmTestTag = ScheduledMessageActionSheetTestTags.DATE_PICKER_CONFIRM,
            dismissTestTag = ScheduledMessageActionSheetTestTags.DATE_PICKER_DISMISS,
        )
    }

    if (showTimePicker) {
        val zone = ZoneId.systemDefault()
        val initialZoned = Instant.ofEpochMilli(effectiveEpochMillis).atZone(zone)
        MySmsTimePickerModal(
            initialHour = initialZoned.hour,
            initialMinute = initialZoned.minute,
            onDismiss = { updateDraft { copy(showTimePicker = false) } },
            onConfirmTime = { hour, minute ->
                val liveNow = clockMillis()
                val base =
                    resolveRescheduleEpochMillis(
                        preset = selectedPreset,
                        currentScheduledEpochMillis = target.scheduledForEpochMillis,
                        customEpochMillis = customEpochMillis,
                        nowEpochMillis = liveNow,
                    )
                val updated =
                    DateTimePickerMath.combineDateWithPickedTime(
                        baseEpochMillis = base,
                        hour = hour,
                        minute = minute,
                        zoneId = zone,
                    )
                updateDraft {
                    copy(
                        selectedPreset = ReschedulePreset.CUSTOM,
                        customEpochMillis = updated,
                        showPastTimeError = updated <= liveNow,
                        showTimePicker = false,
                    )
                }
            },
            modalTestTag = ScheduledMessageActionSheetTestTags.TIME_PICKER_MODAL,
            confirmTestTag = ScheduledMessageActionSheetTestTags.TIME_PICKER_CONFIRM,
            dismissTestTag = ScheduledMessageActionSheetTestTags.TIME_PICKER_DISMISS,
        )
    }

    val discardTarget = pendingDiscardTarget
    if (discardTarget != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.scheduler_edit_discard_title),
            impactSummary = stringResource(R.string.scheduler_edit_discard_body),
            confirmLabel = stringResource(R.string.scheduler_edit_discard_confirm_cta),
            cancelLabel = stringResource(R.string.scheduler_edit_discard_keep_cta),
            dialogTestTag = ScheduledMessageActionSheetTestTags.EDIT_DISCARD_DIALOG,
            confirmTestTag = ScheduledMessageActionSheetTestTags.EDIT_DISCARD_CONFIRM_BUTTON,
            dismissTestTag = ScheduledMessageActionSheetTestTags.EDIT_DISCARD_KEEP_BUTTON,
            onConfirm = {
                when (discardTarget) {
                    PendingEditDiscardTarget.BACK_TO_ACTIONS -> {
                        updateDraft {
                            resetForForm(
                                target = target,
                                defaultPreset = ReschedulePreset.KEEP_CURRENT,
                                nextMode = ActionSheetMode.ACTIONS,
                            )
                        }
                    }
                    PendingEditDiscardTarget.DISMISS_SHEET -> {
                        updateDraft {
                            resetForForm(
                                target = target,
                                defaultPreset = ReschedulePreset.KEEP_CURRENT,
                            )
                        }
                        onDismiss()
                    }
                }
            },
            onDismiss = { updateDraft { copy(pendingDiscardTarget = null) } },
        )
    }
}

internal enum class ActionSheetRowTone {
    Primary,
    Secondary,
    Destructive,
}

@Composable
@Suppress("LongParameterList", "CyclomaticComplexMethod")
private fun ActionSheetMainContent(
    target: ScheduledMessageActionSheetTarget,
    onSendNowClick: (() -> Unit)?,
    onSnoozeClick: (() -> Unit)?,
    onSkipNextClick: (() -> Unit)?,
    onTogglePauseClick: (() -> Unit)?,
    onEditClick: (() -> Unit)?,
    onDuplicateClick: (() -> Unit)?,
    onCancelClick: (() -> Unit)?,
) {
    val hasPrimaryActions =
        if (target.isSentHistory) {
            onDuplicateClick != null
        } else {
            onSendNowClick != null || onSnoozeClick != null
        }
    val hasManagementActions =
        !target.isSentHistory &&
            (onEditClick != null || onTogglePauseClick != null || onSkipNextClick != null || onDuplicateClick != null)
    val hasDestructiveActions = !target.isSentHistory && onCancelClick != null

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (target.isSentHistory) {
                            R.string.scheduler_sheet_sent_title
                        } else {
                            R.string.scheduler_sheet_title
                        },
                    ),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text =
                    stringResource(
                        R.string.scheduler_sheet_subtitle_format,
                        target.recipientTitle,
                        target.scheduleSubtitle,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ActionSheetMmsSummary(target = target)
        }

        if (hasPrimaryActions) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(ScheduledMessageActionSheetTestTags.PRIMARY_ACTIONS_SECTION),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!target.isSentHistory) {
                    Text(
                        text = stringResource(R.string.scheduler_sheet_section_delivery),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .padding(horizontal = 4.dp)
                                .semantics { heading() },
                    )
                }
                if (target.isSentHistory && onDuplicateClick != null) {
                    ActionSheetRowCard(
                        title = stringResource(R.string.scheduler_sheet_schedule_again_title),
                        subtitle = stringResource(R.string.scheduler_sheet_schedule_again_subtitle),
                        icon = Icons.Outlined.Schedule,
                        testTag = ScheduledMessageActionSheetTestTags.SCHEDULE_AGAIN_ROW,
                        tone = ActionSheetRowTone.Primary,
                        onClick = onDuplicateClick,
                    )
                } else {
                    if (onSendNowClick != null) {
                        ActionSheetRowCard(
                            title = stringResource(R.string.scheduler_sheet_send_now_title),
                            subtitle = stringResource(R.string.scheduler_sheet_send_now_subtitle),
                            icon = Icons.AutoMirrored.Outlined.Send,
                            testTag = ScheduledMessageActionSheetTestTags.SEND_NOW_ROW,
                            tone = ActionSheetRowTone.Primary,
                            onClick = onSendNowClick,
                        )
                    }
                    if (onSnoozeClick != null) {
                        ActionSheetRowCard(
                            title = stringResource(R.string.scheduler_sheet_snooze_title),
                            subtitle = stringResource(R.string.scheduler_sheet_snooze_subtitle),
                            icon = Icons.Outlined.Snooze,
                            testTag = ScheduledMessageActionSheetTestTags.SNOOZE_ROW,
                            tone = ActionSheetRowTone.Secondary,
                            onClick = onSnoozeClick,
                        )
                    }
                }
            }
        }

        if (hasManagementActions) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(ScheduledMessageActionSheetTestTags.MANAGEMENT_ACTIONS_SECTION),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.scheduler_sheet_section_manage),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .padding(horizontal = 4.dp)
                            .semantics { heading() },
                )
                if (onEditClick != null) {
                    ActionSheetRowCard(
                        title = stringResource(R.string.scheduler_sheet_edit_title),
                        subtitle = stringResource(R.string.scheduler_sheet_edit_subtitle),
                        icon = Icons.Outlined.Edit,
                        testTag = ScheduledMessageActionSheetTestTags.EDIT_ROW,
                        tone = ActionSheetRowTone.Secondary,
                        onClick = onEditClick,
                    )
                }
                if (onTogglePauseClick != null) {
                    ActionSheetRowCard(
                        title =
                            stringResource(
                                if (target.isPaused) {
                                    R.string.scheduler_sheet_resume_title
                                } else {
                                    R.string.scheduler_sheet_pause_title
                                },
                            ),
                        subtitle =
                            stringResource(
                                if (target.isPaused) {
                                    R.string.scheduler_sheet_resume_subtitle
                                } else {
                                    R.string.scheduler_sheet_pause_subtitle
                                },
                            ),
                        icon =
                            if (target.isPaused) {
                                Icons.Outlined.PlayCircleOutline
                            } else {
                                Icons.Outlined.PauseCircleOutline
                            },
                        testTag = ScheduledMessageActionSheetTestTags.PAUSE_RESUME_ROW,
                        tone = ActionSheetRowTone.Secondary,
                        onClick = onTogglePauseClick,
                    )
                }
                if (onSkipNextClick != null) {
                    ActionSheetRowCard(
                        title = stringResource(R.string.scheduler_sheet_skip_next_title),
                        subtitle = stringResource(R.string.scheduler_sheet_skip_next_subtitle),
                        icon = Icons.Outlined.SkipNext,
                        testTag = ScheduledMessageActionSheetTestTags.SKIP_NEXT_ROW,
                        tone = ActionSheetRowTone.Secondary,
                        onClick = onSkipNextClick,
                    )
                }
                if (onDuplicateClick != null) {
                    ActionSheetRowCard(
                        title = stringResource(R.string.scheduler_sheet_duplicate_title),
                        subtitle = stringResource(R.string.scheduler_sheet_duplicate_subtitle),
                        icon = Icons.Outlined.ContentCopy,
                        testTag = ScheduledMessageActionSheetTestTags.DUPLICATE_ROW,
                        tone = ActionSheetRowTone.Secondary,
                        onClick = onDuplicateClick,
                    )
                }
            }
        }

        if (hasDestructiveActions && onCancelClick != null) {
            if (hasPrimaryActions || hasManagementActions) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.testTag(ScheduledMessageActionSheetTestTags.DESTRUCTIVE_DIVIDER),
                )
            }
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(ScheduledMessageActionSheetTestTags.DESTRUCTIVE_ACTIONS_SECTION),
            ) {
                ActionSheetRowCard(
                    title = stringResource(R.string.scheduler_sheet_cancel_title),
                    subtitle = stringResource(R.string.scheduler_sheet_cancel_subtitle),
                    icon = Icons.Outlined.DeleteOutline,
                    testTag = ScheduledMessageActionSheetTestTags.CANCEL_ROW,
                    tone = ActionSheetRowTone.Destructive,
                    onClick = onCancelClick,
                )
            }
        }
    }
}

@Composable
@Suppress("LongParameterList", "LongMethod")
private fun ActionSheetEditContent(
    target: ScheduledMessageActionSheetTarget,
    isCloneMode: Boolean,
    showMissingMmsAttachmentsWarning: Boolean,
    showKeepCurrentPreset: Boolean,
    openDirectlyInEditMode: Boolean,
    isBodyLocked: Boolean,
    draftBody: String,
    showBodyError: Boolean,
    onDraftBodyChange: (String) -> Unit,
    selectedPreset: ReschedulePreset,
    effectiveEpochMillis: Long,
    isPastTimeError: Boolean,
    availableSims: List<ActiveSimSlot>,
    selectedSubId: Int?,
    onSelectSim: (Int?) -> Unit,
    selectedRecurrenceRule: String?,
    onSelectRecurrenceRule: (String?) -> Unit,
    selectedRecurrenceEndEpochMillis: Long?,
    selectedRecurrenceMaxOccurrences: Int?,
    onSelectRecurrenceEndEpochMillis: (Long?) -> Unit,
    onSelectRecurrenceMaxOccurrences: (Int?) -> Unit,
    askBeforeSending: Boolean,
    onAskBeforeSendingChange: (Boolean) -> Unit,
    isOptionsExpanded: Boolean,
    onToggleOptionsExpanded: () -> Unit,
    onSelectPreset: (ReschedulePreset) -> Unit,
    onAdjustTime: (deltaDays: Long, deltaMinutes: Long) -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val formattedPreview = TelephonyTimeFormatters.formatDateTime(effectiveEpochMillis, locale = locale)
    val headerTitleRes =
        when {
            isCloneMode && target.isSentHistory -> R.string.scheduler_sheet_schedule_again_header
            isCloneMode -> R.string.scheduler_sheet_duplicate_header
            else -> R.string.scheduler_sheet_edit_header
        }

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(headerTitleRes),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = target.recipientTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ActionSheetMmsSummary(target = target)
            }

            if (showMissingMmsAttachmentsWarning) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(ScheduledMessageActionSheetTestTags.CLONE_MMS_ATTACHMENT_WARNING),
                ) {
                    Text(
                        text = stringResource(R.string.scheduler_sheet_clone_mms_attachments_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            if (isBodyLocked) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(ScheduledMessageActionSheetTestTags.BODY_LOCKED_BANNER),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    R.string.scheduler_sheet_edit_partial_warning,
                                    target.sentPartCount,
                                ),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = stringResource(R.string.scheduler_edit_body_locked_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            val bodyErrorMessage =
                if (showBodyError) {
                    stringResource(R.string.scheduler_sheet_edit_body_required_error)
                } else {
                    null
                }
            PrivateSmsLabeledTextField(
                value = draftBody,
                onValueChange = onDraftBodyChange,
                label = stringResource(R.string.scheduler_sheet_edit_body_label),
                enabled = !isBodyLocked,
                readOnly = isBodyLocked,
                errorMessage = bodyErrorMessage,
                errorTestTag = ScheduledMessageActionSheetTestTags.EDIT_BODY_ERROR,
                minLines = 2,
                maxLines = 4,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD),
            )

            Text(
                text = stringResource(R.string.scheduler_sheet_edit_reschedule_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            ReschedulePresetAndMinuteControls(
                selectedPreset = selectedPreset,
                showKeepCurrentPreset = showKeepCurrentPreset,
                onSelectPreset = onSelectPreset,
                onAdjustTime = onAdjustTime,
                onOpenDatePicker = onOpenDatePicker,
                onOpenTimePicker = onOpenTimePicker,
            )

            SchedulerOptionsDisclosureSection(
                expanded = isOptionsExpanded,
                onToggleExpanded = onToggleOptionsExpanded,
                availableSims = availableSims,
                selectedSubId = selectedSubId,
                fallbackSimLabel = target.simLabel,
                selectedRecurrenceRule = selectedRecurrenceRule,
                selectedRecurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
                selectedRecurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
                onSelectRecurrenceEndEpochMillis = onSelectRecurrenceEndEpochMillis,
                onSelectRecurrenceMaxOccurrences = onSelectRecurrenceMaxOccurrences,
                effectiveEpochMillis = effectiveEpochMillis,
                simSelectorContent = {
                    SimSelectorSection(
                        availableSims = availableSims,
                        selectedSubId = selectedSubId,
                        onSelectSim = onSelectSim,
                    )
                },
                recurrenceSelectorContent = {
                    RecurrenceSelectorSection(
                        selectedRecurrenceRule = selectedRecurrenceRule,
                        onSelectRecurrenceRule = onSelectRecurrenceRule,
                        referenceEpochMillis = effectiveEpochMillis,
                    )
                },
                baseRepeatLabel =
                    ScheduleRecurrenceLabelFormatter.format(selectedRecurrenceRule)
                        ?: stringResource(R.string.scheduler_sheet_edit_repeat_never),
                askBeforeSending = askBeforeSending,
                onAskBeforeSendingChange = onAskBeforeSendingChange,
            )
        }

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .testTag(ScheduledMessageActionSheetTestTags.EDIT_STICKY_FOOTER),
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AccessibleInlineStatusText(
                    text = stringResource(R.string.scheduler_sheet_edit_time_preview_format, formattedPreview),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag(ScheduledMessageActionSheetTestTags.TIME_PREVIEW),
                )

                if (isPastTimeError) {
                    Text(
                        text = stringResource(R.string.scheduler_edit_future_time_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Assertive }
                                .testTag(ScheduledMessageActionSheetTestTags.PAST_TIME_ERROR),
                    )
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val secondaryActionLabel =
                        stringResource(
                            if (openDirectlyInEditMode) {
                                R.string.scheduler_sheet_edit_cancel_cta
                            } else {
                                R.string.scheduler_sheet_edit_back_cta
                            },
                        )
                    OutlinedButton(
                        onClick = onBack,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, extendedColors.controlBorder),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON),
                    ) {
                        Text(text = secondaryActionLabel)
                    }
                    PrivateSmsPrimaryButton(
                        onClick = onSave,
                        enabled = !isPastTimeError,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (isCloneMode) {
                                        R.string.scheduler_sheet_duplicate_save_cta
                                    } else {
                                        R.string.scheduler_sheet_edit_save_cta
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionSheetMmsSummary(target: ScheduledMessageActionSheetTarget) {
    if (!target.isMms) return
    val mmsSummaryParts =
        buildList {
            if (!target.mmsSubject.isNullOrBlank()) {
                add(stringResource(R.string.scheduler_mms_subject_format, target.mmsSubject))
            }
            if (target.groupRecipientCount > 1) {
                add(
                    stringResource(
                        R.string.scheduler_group_mms_badge_format,
                        target.groupRecipientCount,
                    ),
                )
            }
            if (target.attachmentCount > 0) {
                add(
                    pluralStringResource(
                        R.plurals.scheduler_mms_attachments_count,
                        target.attachmentCount,
                        target.attachmentCount,
                    ),
                )
            }
        }
    if (mmsSummaryParts.isNotEmpty()) {
        Text(
            text = mmsSummaryParts.joinToString(" · "),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("scheduler_sheet_mms_summary"),
        )
    }
}

@Composable
private fun RecurrenceSelectorSection(
    selectedRecurrenceRule: String?,
    onSelectRecurrenceRule: (String?) -> Unit,
    referenceEpochMillis: Long,
) {
    val testTags =
        remember {
            ScheduleSendSheetTestTags(
                repeatGroup = ScheduledMessageActionSheetTestTags.REPEAT_SELECTOR_ROW,
                repeatNever = ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.NEVER),
                repeatDaily = ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.DAILY),
                repeatWeekly = ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.WEEKLY),
                repeatMonthly = ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.MONTHLY),
                repeatYearly = ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.YEARLY),
                repeatCustom = ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.CUSTOM),
            )
        }
    ScheduleSendRecurrenceSelector(
        selectedRecurrenceRule = selectedRecurrenceRule,
        onSelectRecurrenceRule = onSelectRecurrenceRule,
        referenceEpochMillis = referenceEpochMillis,
        testTags = testTags,
    )
}

@Composable
private fun SimSelectorSection(
    availableSims: List<ActiveSimSlot>,
    selectedSubId: Int?,
    onSelectSim: (Int?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.scheduler_sheet_edit_sim_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsChipFlowRow(
            modifier = Modifier.testTag(ScheduledMessageActionSheetTestTags.SIM_SELECTOR_ROW),
            selectableGroup = true,
        ) {
            SchedulerOptionFilterChip(
                selected = selectedSubId == null,
                onClick = { onSelectSim(null) },
                label = stringResource(R.string.scheduler_edit_default_sim),
                testTag = ScheduledMessageActionSheetTestTags.simChip(null),
            )
            availableSims.forEach { slot ->
                val isSelected = selectedSubId == slot.subscriptionId
                SchedulerOptionFilterChip(
                    selected = isSelected,
                    onClick = { onSelectSim(slot.subscriptionId) },
                    label = slot.chipLabel,
                    testTag = ScheduledMessageActionSheetTestTags.simChip(slot.subscriptionId),
                )
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun ReschedulePresetAndMinuteControls(
    selectedPreset: ReschedulePreset,
    showKeepCurrentPreset: Boolean,
    onSelectPreset: (ReschedulePreset) -> Unit,
    onAdjustTime: (deltaDays: Long, deltaMinutes: Long) -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = DateFormat.is24HourFormat(context)
    val zoneId = remember { ZoneId.systemDefault() }
    val tomorrowMorningTime =
        remember(zoneId, locale, is24Hour) {
            ScheduleSendPresetResolver
                .resolvePreset(
                    preset = ScheduleSendPreset.TOMORROW_MORNING,
                    zoneId = zoneId,
                    locale = locale,
                    is24Hour = is24Hour,
                ).formattedTime
        }
    PrivateSmsChipFlowRow(
        modifier = Modifier.testTag("scheduled_edit_presets_row"),
        selectableGroup = true,
    ) {
        if (showKeepCurrentPreset) {
            SchedulerOptionFilterChip(
                selected = selectedPreset == ReschedulePreset.KEEP_CURRENT,
                onClick = { onSelectPreset(ReschedulePreset.KEEP_CURRENT) },
                label = stringResource(R.string.scheduler_sheet_edit_preset_keep),
                testTag = ScheduledMessageActionSheetTestTags.PRESET_KEEP,
            )
        }
        SchedulerOptionFilterChip(
            selected = selectedPreset == ReschedulePreset.PLUS_15_MIN,
            onClick = { onSelectPreset(ReschedulePreset.PLUS_15_MIN) },
            label = stringResource(R.string.scheduler_sheet_edit_preset_15m),
            testTag = ScheduledMessageActionSheetTestTags.PRESET_PLUS_15M,
        )
        SchedulerOptionFilterChip(
            selected = selectedPreset == ReschedulePreset.PLUS_1_HOUR,
            onClick = { onSelectPreset(ReschedulePreset.PLUS_1_HOUR) },
            label = stringResource(R.string.scheduler_sheet_edit_preset_1h),
            testTag = ScheduledMessageActionSheetTestTags.PRESET_PLUS_1H,
        )
        SchedulerOptionFilterChip(
            selected = selectedPreset == ReschedulePreset.TOMORROW_MORNING,
            onClick = { onSelectPreset(ReschedulePreset.TOMORROW_MORNING) },
            label = stringResource(R.string.scheduler_sheet_edit_preset_tomorrow_format, tomorrowMorningTime),
            testTag = ScheduledMessageActionSheetTestTags.PRESET_TOMORROW,
        )
        SchedulerOptionFilterChip(
            selected = selectedPreset == ReschedulePreset.CUSTOM,
            onClick = { onSelectPreset(ReschedulePreset.CUSTOM) },
            label = stringResource(R.string.scheduler_sheet_edit_preset_custom),
            testTag = ScheduledMessageActionSheetTestTags.PRESET_CUSTOM,
        )
    }

    if (selectedPreset == ReschedulePreset.CUSTOM) {
        DateTimeDeltaAdjusterControls(
            onOpenDatePicker = onOpenDatePicker,
            onOpenTimePicker = onOpenTimePicker,
            onAdjustDelta = onAdjustTime,
            testTags = SchedulerDateTimeDeltaAdjusterTestTags,
        )
    }
}

private fun resolveRescheduleEpochMillis(
    preset: ReschedulePreset,
    currentScheduledEpochMillis: Long,
    customEpochMillis: Long?,
    nowEpochMillis: Long,
): Long =
    when (preset) {
        ReschedulePreset.KEEP_CURRENT ->
            if (currentScheduledEpochMillis > nowEpochMillis) {
                currentScheduledEpochMillis
            } else {
                nowEpochMillis + FIFTEEN_MINUTES_MILLIS
            }
        ReschedulePreset.PLUS_15_MIN -> nowEpochMillis + FIFTEEN_MINUTES_MILLIS
        ReschedulePreset.PLUS_1_HOUR -> nowEpochMillis + ONE_HOUR_MILLIS
        ReschedulePreset.TOMORROW_MORNING ->
            ScheduleSendPresetResolver
                .resolvePreset(
                    preset = ScheduleSendPreset.TOMORROW_MORNING,
                    nowEpochMillis = nowEpochMillis,
                ).epochMillis
        ReschedulePreset.CUSTOM ->
            customEpochMillis ?: (nowEpochMillis + FIFTEEN_MINUTES_MILLIS)
    }

@Composable
private fun SchedulerOptionFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    testTag: String,
) {
    PrivateSmsFilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        role = Role.RadioButton,
        modifier = Modifier.testTag(testTag),
    )
}
