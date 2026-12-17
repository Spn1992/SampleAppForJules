package com.mysmsapp.privatesms.feature.scheduler

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

object ScheduledMessageActionSheetTestTags {
    const val SCRIM = "scheduled_action_sheet_scrim"
    const val SHEET = "scheduled_message_action_sheet"
    const val EDIT_ROW = "scheduled_action_sheet_edit_row"
    const val CANCEL_ROW = "scheduled_action_sheet_cancel_row"
    const val DISMISS_BUTTON = "scheduled_action_sheet_dismiss_button"
    const val EDIT_BODY_FIELD = "scheduled_action_sheet_edit_body_field"
    const val EDIT_SAVE_BUTTON = "scheduled_action_sheet_edit_save_button"
    const val EDIT_BACK_BUTTON = "scheduled_action_sheet_edit_back_button"
    const val PRESET_KEEP = "scheduled_action_sheet_preset_keep"
    const val PRESET_PLUS_15M = "scheduled_action_sheet_preset_15m"
    const val PRESET_PLUS_1H = "scheduled_action_sheet_preset_1h"
    const val PRESET_TOMORROW = "scheduled_action_sheet_preset_tomorrow"
    const val CANCEL_CONFIRM_DIALOG = "scheduled_cancel_confirm_dialog"
    const val CANCEL_CONFIRM_BUTTON = "scheduled_cancel_confirm_button"
    const val CANCEL_DISMISS_BUTTON = "scheduled_cancel_dismiss_button"
    const val BODY_LOCKED_BANNER = "scheduled_action_sheet_body_locked_banner"
    const val SIM_SELECTOR_ROW = "scheduled_action_sheet_sim_selector_row"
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

    fun simChip(subId: Int?): String = if (subId == null) "scheduled_action_sheet_sim_default" else "scheduled_action_sheet_sim_$subId"
}

data class ScheduledMessageActionSheetTarget(
    val scheduleUuid: String,
    val recipientTitle: String,
    val scheduleSubtitle: String,
    val bodyText: String = "",
    val scheduledForEpochMillis: Long = 0L,
    val sentPartCount: Int = 0,
    val subId: Int? = null,
    val simLabel: String? = null,
)

private enum class ActionSheetMode {
    ACTIONS,
    EDIT,
}

private enum class ReschedulePreset {
    KEEP_CURRENT,
    PLUS_15_MIN,
    PLUS_1_HOUR,
    TOMORROW_MORNING,
    CUSTOM,
}

private const val FIFTEEN_MINUTES_MILLIS = 15L * 60L * 1_000L
private const val ONE_HOUR_MILLIS = 60L * 60L * 1_000L

/**
 * Material 3 bottom sheet for managing queued or needs-attention scheduled SMS messages,
 * matching approved Stitch mockup `0c27aba3f1de4cde903bbe187e7b63d4`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("CyclomaticComplexMethod")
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
) {
    val isBodyLocked = target.sentPartCount > 0
    val canEditInline = onSaveEditWithDetails != null || onSaveEdit != null
    var mode by remember(target.scheduleUuid, openDirectlyInEditMode) {
        mutableStateOf(if (openDirectlyInEditMode) ActionSheetMode.EDIT else ActionSheetMode.ACTIONS)
    }
    var showCancelConfirmDialog by remember(target.scheduleUuid) { mutableStateOf(false) }
    var draftBody by remember(target.scheduleUuid, target.bodyText) { mutableStateOf(target.bodyText) }
    var selectedPreset by remember(target.scheduleUuid) { mutableStateOf(ReschedulePreset.KEEP_CURRENT) }
    var customEpochMillis by remember(target.scheduleUuid, target.scheduledForEpochMillis) {
        mutableStateOf<Long?>(null)
    }
    var selectedSubId by remember(target.scheduleUuid, target.subId) { mutableStateOf(target.subId) }
    var simSelectionChanged by remember(target.scheduleUuid) { mutableStateOf(false) }
    var showPastTimeError by remember(target.scheduleUuid) { mutableStateOf(false) }

    val nowEpochMillis = clockMillis()
    val effectiveEpochMillis =
        resolveRescheduleEpochMillis(
            preset = selectedPreset,
            currentScheduledEpochMillis = target.scheduledForEpochMillis,
            customEpochMillis = customEpochMillis,
            nowEpochMillis = nowEpochMillis,
        )
    val isFutureTime = effectiveEpochMillis > nowEpochMillis

    MySmsModalBottomSheet(
        onDismissRequest = {
            if (!showCancelConfirmDialog) {
                if (mode == ActionSheetMode.EDIT && !openDirectlyInEditMode) {
                    mode = ActionSheetMode.ACTIONS
                } else {
                    onDismiss()
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        testTag = ScheduledMessageActionSheetTestTags.SHEET,
        modifier = modifier,
    ) {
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
            if (mode == ActionSheetMode.ACTIONS) {
                ActionSheetMainContent(
                    target = target,
                    onEditClick = {
                        if (canEditInline) {
                            mode = ActionSheetMode.EDIT
                        } else {
                            onEditInComposer?.invoke(target.scheduleUuid)
                            onDismiss()
                        }
                    },
                    onCancelClick = {
                        showCancelConfirmDialog = true
                    },
                    onDismiss = onDismiss,
                )
            } else {
                ActionSheetEditContent(
                    target = target,
                    isBodyLocked = isBodyLocked,
                    draftBody = draftBody,
                    onDraftBodyChange = {
                        if (!isBodyLocked) {
                            draftBody = it
                        }
                    },
                    selectedPreset = selectedPreset,
                    effectiveEpochMillis = effectiveEpochMillis,
                    isPastTimeError = !isFutureTime || showPastTimeError,
                    availableSims = availableSims,
                    selectedSubId = selectedSubId,
                    onSelectSim = { nextSubId ->
                        selectedSubId = nextSubId
                        simSelectionChanged = true
                    },
                    onSelectPreset = { preset ->
                        selectedPreset = preset
                        customEpochMillis = null
                        showPastTimeError = false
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
                        selectedPreset = ReschedulePreset.CUSTOM
                        customEpochMillis = adjusted
                        showPastTimeError = adjusted <= liveNow
                    },
                    onBack = {
                        if (openDirectlyInEditMode) {
                            onDismiss()
                        } else {
                            mode = ActionSheetMode.ACTIONS
                        }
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
                            showPastTimeError = true
                            return@ActionSheetEditContent
                        }
                        val trimmed = draftBody.trim()
                        if (!isBodyLocked && trimmed.isEmpty()) {
                            return@ActionSheetEditContent
                        }
                        val selectedSimLabel =
                            selectedSubId?.let { id ->
                                availableSims.firstOrNull { it.subscriptionId == id }?.chipLabel ?: target.simLabel
                            }
                        if (onSaveEditWithDetails != null) {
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
    }

    if (showCancelConfirmDialog) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.scheduler_cancel_confirm_title),
            impactSummary =
                stringResource(
                    R.string.scheduler_cancel_confirm_body_format,
                    target.recipientTitle,
                ),
            confirmLabel = stringResource(R.string.scheduler_cancel_confirm_cta),
            cancelLabel = stringResource(R.string.scheduler_cancel_dismiss_cta),
            dialogTestTag = ScheduledMessageActionSheetTestTags.CANCEL_CONFIRM_DIALOG,
            confirmTestTag = ScheduledMessageActionSheetTestTags.CANCEL_CONFIRM_BUTTON,
            dismissTestTag = ScheduledMessageActionSheetTestTags.CANCEL_DISMISS_BUTTON,
            onDismiss = { showCancelConfirmDialog = false },
            onConfirm = {
                showCancelConfirmDialog = false
                onConfirmCancel(target.scheduleUuid)
                onDismiss()
            },
        )
    }
}

@Composable
private fun ActionSheetMainContent(
    target: ScheduledMessageActionSheetTarget,
    onEditClick: () -> Unit,
    onCancelClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.scheduler_sheet_title),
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
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val editTitle = stringResource(R.string.scheduler_sheet_edit_title)
            val editSubtitle = stringResource(R.string.scheduler_sheet_edit_subtitle)
            Surface(
                onClick = onEditClick,
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.50f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondaryContainer),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.EDIT_ROW)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "$editTitle. $editSubtitle"
                        },
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier =
                            Modifier
                                .padding(top = 2.dp)
                                .size(22.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = editTitle,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = editSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            val cancelTitle = stringResource(R.string.scheduler_sheet_cancel_title)
            val cancelSubtitle = stringResource(R.string.scheduler_sheet_cancel_subtitle)
            Surface(
                onClick = onCancelClick,
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.errorContainer),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "$cancelTitle. $cancelSubtitle"
                        },
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier =
                            Modifier
                                .padding(top = 2.dp)
                                .size(22.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = cancelTitle,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            text = cancelSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }

        val dismissLabel = stringResource(R.string.scheduler_sheet_dismiss)
        TextButton(
            onClick = onDismiss,
            shape = CircleShape,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(ScheduledMessageActionSheetTestTags.DISMISS_BUTTON)
                    .semantics {
                        contentDescription = dismissLabel
                    },
        ) {
            Text(
                text = dismissLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ActionSheetEditContent(
    target: ScheduledMessageActionSheetTarget,
    isBodyLocked: Boolean,
    draftBody: String,
    onDraftBodyChange: (String) -> Unit,
    selectedPreset: ReschedulePreset,
    effectiveEpochMillis: Long,
    isPastTimeError: Boolean,
    availableSims: List<ActiveSimSlot>,
    selectedSubId: Int?,
    onSelectSim: (Int?) -> Unit,
    onSelectPreset: (ReschedulePreset) -> Unit,
    onAdjustTime: (deltaDays: Long, deltaMinutes: Long) -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val formattedPreview = formatScheduledDateTime(effectiveEpochMillis, locale = locale)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.scheduler_sheet_edit_header),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = target.recipientTitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (isBodyLocked) {
            Surface(
                shape = RoundedCornerShape(10.dp),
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

        OutlinedTextField(
            value = draftBody,
            onValueChange = onDraftBodyChange,
            enabled = !isBodyLocked,
            readOnly = isBodyLocked,
            label = { Text(stringResource(R.string.scheduler_sheet_edit_body_label)) },
            minLines = 2,
            maxLines = 4,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD),
        )

        if (availableSims.isNotEmpty()) {
            SimSelectorSection(
                availableSims = availableSims,
                selectedSubId = selectedSubId,
                onSelectSim = onSelectSim,
            )
        }

        Text(
            text = stringResource(R.string.scheduler_sheet_edit_reschedule_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        ReschedulePresetAndMinuteControls(
            selectedPreset = selectedPreset,
            formattedPreview = formattedPreview,
            isPastTimeError = isPastTimeError,
            onSelectPreset = onSelectPreset,
            onAdjustTime = onAdjustTime,
        )

        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onBack,
                shape = CircleShape,
                border = BorderStroke(1.dp, extendedColors.controlBorder),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON),
            ) {
                Text(text = stringResource(R.string.scheduler_sheet_edit_back_cta))
            }
            Button(
                onClick = onSave,
                enabled = (isBodyLocked || draftBody.isNotBlank()) && !isPastTimeError,
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON),
            ) {
                Text(text = stringResource(R.string.scheduler_sheet_edit_save_cta))
            }
        }
    }
}

@Composable
private fun SimSelectorSection(
    availableSims: List<ActiveSimSlot>,
    selectedSubId: Int?,
    onSelectSim: (Int?) -> Unit,
) {
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.scheduler_sheet_edit_sim_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .testTag(ScheduledMessageActionSheetTestTags.SIM_SELECTOR_ROW),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = selectedSubId == null,
                onClick = { onSelectSim(null) },
                label = { Text(stringResource(R.string.scheduler_edit_default_sim)) },
                border =
                    FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selectedSubId == null,
                        borderColor = controlBorder,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.simChip(null)),
            )
            availableSims.forEach { slot ->
                val isSelected = selectedSubId == slot.subscriptionId
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectSim(slot.subscriptionId) },
                    label = { Text(slot.chipLabel) },
                    border =
                        FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = controlBorder,
                        ),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ScheduledMessageActionSheetTestTags.simChip(slot.subscriptionId)),
                )
            }
        }
    }
}

@Composable
private fun ReschedulePresetAndMinuteControls(
    selectedPreset: ReschedulePreset,
    formattedPreview: String,
    isPastTimeError: Boolean,
    onSelectPreset: (ReschedulePreset) -> Unit,
    onAdjustTime: (deltaDays: Long, deltaMinutes: Long) -> Unit,
) {
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = selectedPreset == ReschedulePreset.KEEP_CURRENT,
            onClick = { onSelectPreset(ReschedulePreset.KEEP_CURRENT) },
            label = { Text(stringResource(R.string.scheduler_sheet_edit_preset_keep)) },
            border =
                FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selectedPreset == ReschedulePreset.KEEP_CURRENT,
                    borderColor = controlBorder,
                ),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(ScheduledMessageActionSheetTestTags.PRESET_KEEP),
        )
        FilterChip(
            selected = selectedPreset == ReschedulePreset.PLUS_15_MIN,
            onClick = { onSelectPreset(ReschedulePreset.PLUS_15_MIN) },
            label = { Text(stringResource(R.string.scheduler_sheet_edit_preset_15m)) },
            border =
                FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selectedPreset == ReschedulePreset.PLUS_15_MIN,
                    borderColor = controlBorder,
                ),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_15M),
        )
        FilterChip(
            selected = selectedPreset == ReschedulePreset.PLUS_1_HOUR,
            onClick = { onSelectPreset(ReschedulePreset.PLUS_1_HOUR) },
            label = { Text(stringResource(R.string.scheduler_sheet_edit_preset_1h)) },
            border =
                FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selectedPreset == ReschedulePreset.PLUS_1_HOUR,
                    borderColor = controlBorder,
                ),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_1H),
        )
        FilterChip(
            selected = selectedPreset == ReschedulePreset.TOMORROW_MORNING,
            onClick = { onSelectPreset(ReschedulePreset.TOMORROW_MORNING) },
            label = { Text(stringResource(R.string.scheduler_sheet_edit_preset_tomorrow)) },
            border =
                FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selectedPreset == ReschedulePreset.TOMORROW_MORNING,
                    borderColor = controlBorder,
                ),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(ScheduledMessageActionSheetTestTags.PRESET_TOMORROW),
        )
    }

    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TimeAdjustButton(
            label = stringResource(R.string.scheduler_sheet_adjust_minus_1d),
            testTag = ScheduledMessageActionSheetTestTags.ADJUST_MINUS_1D,
            onClick = { onAdjustTime(-1L, 0L) },
        )
        TimeAdjustButton(
            label = stringResource(R.string.scheduler_sheet_adjust_plus_1d),
            testTag = ScheduledMessageActionSheetTestTags.ADJUST_PLUS_1D,
            onClick = { onAdjustTime(1L, 0L) },
        )
        TimeAdjustButton(
            label = stringResource(R.string.scheduler_sheet_adjust_minus_1h),
            testTag = ScheduledMessageActionSheetTestTags.ADJUST_MINUS_1H,
            onClick = { onAdjustTime(0L, -60L) },
        )
        TimeAdjustButton(
            label = stringResource(R.string.scheduler_sheet_adjust_plus_1h),
            testTag = ScheduledMessageActionSheetTestTags.ADJUST_PLUS_1H,
            onClick = { onAdjustTime(0L, 60L) },
        )
        TimeAdjustButton(
            label = stringResource(R.string.scheduler_sheet_adjust_minus_15m),
            testTag = ScheduledMessageActionSheetTestTags.ADJUST_MINUS_15M,
            onClick = { onAdjustTime(0L, -15L) },
        )
        TimeAdjustButton(
            label = stringResource(R.string.scheduler_sheet_adjust_plus_15m),
            testTag = ScheduledMessageActionSheetTestTags.ADJUST_PLUS_15M,
            onClick = { onAdjustTime(0L, 15L) },
        )
        TimeAdjustButton(
            label = stringResource(R.string.scheduler_sheet_adjust_minus_1m),
            testTag = ScheduledMessageActionSheetTestTags.ADJUST_MINUS_1M,
            onClick = { onAdjustTime(0L, -1L) },
        )
        TimeAdjustButton(
            label = stringResource(R.string.scheduler_sheet_adjust_plus_1m),
            testTag = ScheduledMessageActionSheetTestTags.ADJUST_PLUS_1M,
            onClick = { onAdjustTime(0L, 1L) },
        )
    }

    Text(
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
}

@Composable
private fun TimeAdjustButton(
    label: String,
    testTag: String,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        shape = CircleShape,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag(testTag),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium)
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
        ReschedulePreset.TOMORROW_MORNING -> {
            val zone = ZoneId.systemDefault()
            val tomorrow =
                Instant
                    .ofEpochMilli(nowEpochMillis)
                    .atZone(zone)
                    .toLocalDate()
                    .plusDays(1)
            tomorrow
                .atTime(LocalTime.of(8, 30))
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
        }
        ReschedulePreset.CUSTOM ->
            customEpochMillis ?: (nowEpochMillis + FIFTEEN_MINUTES_MILLIS)
    }
