package com.mysmsapp.privatesms.feature.scheduler

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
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
}

data class ScheduledMessageActionSheetTarget(
    val scheduleUuid: String,
    val recipientTitle: String,
    val scheduleSubtitle: String,
    val bodyText: String = "",
    val scheduledForEpochMillis: Long = 0L,
    val sentPartCount: Int = 0,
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
}

private const val FIFTEEN_MINUTES_MILLIS = 15L * 60L * 1_000L
private const val ONE_HOUR_MILLIS = 60L * 60L * 1_000L

/**
 * Material 3 bottom sheet for managing queued or needs-attention scheduled SMS messages,
 * matching approved Stitch mockup `0c27aba3f1de4cde903bbe187e7b63d4`.
 */
@Composable
fun ScheduledMessageActionSheet(
    target: ScheduledMessageActionSheetTarget,
    onDismiss: () -> Unit,
    onConfirmCancel: (String) -> Unit,
    onEditInComposer: ((String) -> Unit)? = null,
    onSaveEdit: ((scheduleUuid: String, bodyText: String, scheduledForEpochMillis: Long) -> Unit)? = null,
    clockMillis: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier,
) {
    var mode by remember(target.scheduleUuid) { mutableStateOf(ActionSheetMode.ACTIONS) }
    var showCancelConfirmDialog by remember(target.scheduleUuid) { mutableStateOf(false) }
    var draftBody by remember(target.scheduleUuid, target.bodyText) { mutableStateOf(target.bodyText) }
    var selectedPreset by remember(target.scheduleUuid) { mutableStateOf(ReschedulePreset.KEEP_CURRENT) }

    BackHandler(enabled = !showCancelConfirmDialog) {
        if (mode == ActionSheetMode.EDIT) {
            mode = ActionSheetMode.ACTIONS
        } else {
            onDismiss()
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))
                    .testTag(ScheduledMessageActionSheetTestTags.SCRIM)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
        )

        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(ScheduledMessageActionSheetTestTags.SHEET),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            shadowElevation = 8.dp,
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
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .width(32.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                }

                if (mode == ActionSheetMode.ACTIONS) {
                    ActionSheetMainContent(
                        target = target,
                        onEditClick = {
                            if (onSaveEdit != null) {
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
                        draftBody = draftBody,
                        onDraftBodyChange = { draftBody = it },
                        selectedPreset = selectedPreset,
                        onSelectPreset = { selectedPreset = it },
                        onBack = { mode = ActionSheetMode.ACTIONS },
                        onSave = {
                            val trimmed = draftBody.trim()
                            if (trimmed.isNotEmpty()) {
                                val updatedEpochMillis =
                                    resolveRescheduleEpochMillis(
                                        preset = selectedPreset,
                                        currentScheduledEpochMillis = target.scheduledForEpochMillis,
                                        nowEpochMillis = clockMillis(),
                                    )
                                onSaveEdit?.invoke(target.scheduleUuid, trimmed, updatedEpochMillis)
                                onDismiss()
                            }
                        },
                    )
                }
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
    draftBody: String,
    onDraftBodyChange: (String) -> Unit,
    selectedPreset: ReschedulePreset,
    onSelectPreset: (ReschedulePreset) -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
) {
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

        if (target.sentPartCount > 0) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text =
                        stringResource(
                            R.string.scheduler_sheet_edit_partial_warning,
                            target.sentPartCount,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        OutlinedTextField(
            value = draftBody,
            onValueChange = onDraftBodyChange,
            label = { Text(stringResource(R.string.scheduler_sheet_edit_body_label)) },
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
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.PRESET_KEEP),
            )
            FilterChip(
                selected = selectedPreset == ReschedulePreset.PLUS_15_MIN,
                onClick = { onSelectPreset(ReschedulePreset.PLUS_15_MIN) },
                label = { Text(stringResource(R.string.scheduler_sheet_edit_preset_15m)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_15M),
            )
            FilterChip(
                selected = selectedPreset == ReschedulePreset.PLUS_1_HOUR,
                onClick = { onSelectPreset(ReschedulePreset.PLUS_1_HOUR) },
                label = { Text(stringResource(R.string.scheduler_sheet_edit_preset_1h)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_1H),
            )
            FilterChip(
                selected = selectedPreset == ReschedulePreset.TOMORROW_MORNING,
                onClick = { onSelectPreset(ReschedulePreset.TOMORROW_MORNING) },
                label = { Text(stringResource(R.string.scheduler_sheet_edit_preset_tomorrow)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.PRESET_TOMORROW),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onBack,
                shape = CircleShape,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.EDIT_BACK_BUTTON),
            ) {
                Text(text = stringResource(R.string.scheduler_sheet_edit_back_cta))
            }
            Button(
                onClick = onSave,
                enabled = draftBody.isNotBlank(),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON),
            ) {
                Text(text = stringResource(R.string.scheduler_sheet_edit_save_cta))
            }
        }
    }
}

private fun resolveRescheduleEpochMillis(
    preset: ReschedulePreset,
    currentScheduledEpochMillis: Long,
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
    }
