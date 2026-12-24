package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.ZoneId

@Suppress("LongParameterList")
data class CustomDateTimePickerModalTestTags(
    val dateDialog: String? = null,
    val dateConfirm: String? = null,
    val dateDismiss: String? = null,
    val timeModal: String? = null,
    val timeConfirm: String? = null,
    val timeDismiss: String? = null,
) {
    companion object {
        val Default = CustomDateTimePickerModalTestTags()
    }
}

data class CustomDateTimePickerSectionTestTags(
    val deltaAdjuster: DateTimeDeltaAdjusterTestTags = DateTimeDeltaAdjusterTestTags.Default,
    val modals: CustomDateTimePickerModalTestTags = CustomDateTimePickerModalTestTags.Default,
    val previewText: String = "custom_date_time_preview",
    val pastTimeErrorText: String = "custom_date_time_past_error",
    val confirmButton: String = "custom_date_time_confirm_button",
) {
    companion object {
        val Default = CustomDateTimePickerSectionTestTags()
    }
}

/**
 * Shared modal host rendering [MySmsDatePickerModal] and [MySmsTimePickerModal]
 * driven by [CustomDateTimePickerState] with optional caller-provided test tags.
 */
@Composable
fun CustomDateTimePickerModals(
    state: CustomDateTimePickerState,
    testTags: CustomDateTimePickerModalTestTags = CustomDateTimePickerModalTestTags.Default,
) {
    if (state.showDatePicker) {
        MySmsDatePickerModal(
            initialEpochDay = state.epochDay,
            onDismiss = { state.showDatePicker = false },
            onConfirmEpochDay = { newDay ->
                state.epochDay = newDay
                state.showDatePicker = false
            },
            dialogTestTag = testTags.dateDialog,
            confirmTestTag = testTags.dateConfirm,
            dismissTestTag = testTags.dateDismiss,
        )
    }

    if (state.showTimePicker) {
        MySmsTimePickerModal(
            initialHour = state.hour,
            initialMinute = state.minute,
            onDismiss = { state.showTimePicker = false },
            onConfirmTime = { hour, minute ->
                state.hour = hour
                state.minute = minute
                state.showTimePicker = false
            },
            modalTestTag = testTags.timeModal,
            confirmTestTag = testTags.timeConfirm,
            dismissTestTag = testTags.timeDismiss,
        )
    }
}

/**
 * Shared custom date/time picker section rendering [DateTimeDeltaAdjusterControls],
 * formatted preview text, assertive past-time error text, a 48dp [CircleShape] confirm button
 * with fresh `nowProvider()` re-validation, and [CustomDateTimePickerModals].
 */
@Composable
fun CustomDateTimePickerSection(
    formatTargetTime: (epochMillis: Long, zone: ZoneId) -> String,
    previewText: @Composable (formattedTarget: String) -> String,
    pastTimeErrorText: String,
    confirmButtonLabel: String,
    onConfirm: (targetEpochMillis: Long, confirmNowMillis: Long) -> Unit,
    modifier: Modifier = Modifier,
    nowProvider: () -> Long = System::currentTimeMillis,
    externalValidationNowMillis: Long = 0L,
    zone: ZoneId = remember { ZoneId.systemDefault() },
    state: CustomDateTimePickerState = rememberCustomDateTimePickerState(nowProvider = nowProvider, zone = zone),
    verticalSpacing: Dp = 8.dp,
    deltaAdjusterLabels: DateTimeDeltaAdjusterLabels = defaultDateTimeDeltaAdjusterLabels(),
    testTags: CustomDateTimePickerSectionTestTags = CustomDateTimePickerSectionTestTags.Default,
) {
    val targetEpochMillis = state.targetEpochMillis(zone)
    val isCustomValid =
        state.isValid(
            nowProvider = nowProvider,
            zone = zone,
            externalValidationNowMillis = externalValidationNowMillis,
        )
    val formattedCustom =
        remember(targetEpochMillis, zone, formatTargetTime) {
            formatTargetTime(targetEpochMillis, zone)
        }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
    ) {
        DateTimeDeltaAdjusterControls(
            onOpenDatePicker = { state.showDatePicker = true },
            onOpenTimePicker = { state.showTimePicker = true },
            onAdjustDelta = { deltaDays, deltaMinutes ->
                state.adjustDelta(deltaDays = deltaDays, deltaMinutes = deltaMinutes, zone = zone)
            },
            labels = deltaAdjusterLabels,
            testTags = testTags.deltaAdjuster,
        )
        AccessibleInlineStatusText(
            text = previewText(formattedCustom),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(testTags.previewText),
        )
        if (!isCustomValid) {
            Text(
                text = pastTimeErrorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                        .testTag(testTags.pastTimeErrorText),
            )
        }
        Button(
            onClick = {
                state.confirmIfValid(
                    zone = zone,
                    nowProvider = nowProvider,
                    externalValidationNowMillis = externalValidationNowMillis,
                ) { targetMillis, confirmNowMillis ->
                    onConfirm(targetMillis, confirmNowMillis)
                }
            },
            enabled = isCustomValid,
            shape = CircleShape,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(testTags.confirmButton),
        ) {
            Text(text = confirmButtonLabel)
        }
    }

    CustomDateTimePickerModals(
        state = state,
        testTags = testTags.modals,
    )
}
