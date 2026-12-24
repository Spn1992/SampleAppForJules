package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateTimePickerModalTestTags
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateTimePickerSection
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateTimePickerSectionTestTags
import com.mysmsapp.privatesms.core.designsystem.component.DateTimeDeltaAdjusterTestTags
import java.time.ZoneId

internal const val REMIND_ME_NOTE_MAX_LENGTH = 120

data class RemindMeScheduleRequest(
    val preset: RemindMePreset? = null,
    val customTargetEpochMillis: Long? = null,
    val customNote: String? = null,
) {
    init {
        require((preset != null) != (customTargetEpochMillis != null)) {
            "Provide either preset or customTargetEpochMillis"
        }
    }

    companion object {
        fun forPreset(
            preset: RemindMePreset,
            customNote: String? = null,
        ): RemindMeScheduleRequest =
            RemindMeScheduleRequest(
                preset = preset,
                customTargetEpochMillis = null,
                customNote = customNote,
            )

        fun forCustomTime(
            targetEpochMillis: Long,
            customNote: String? = null,
        ): RemindMeScheduleRequest =
            RemindMeScheduleRequest(
                preset = null,
                customTargetEpochMillis = targetEpochMillis,
                customNote = customNote,
            )
    }
}

internal fun sanitizeRemindMeNote(rawNote: String?): String? =
    rawNote
        ?.replace('\r', ' ')
        ?.replace('\n', ' ')
        ?.trim()
        ?.take(REMIND_ME_NOTE_MAX_LENGTH)
        ?.trimEnd()
        ?.takeIf { it.isNotEmpty() }

internal fun resolveRemindMeTargetEpochMillis(
    request: RemindMeScheduleRequest,
    nowMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): Long? =
    when {
        request.customTargetEpochMillis != null -> request.customTargetEpochMillis
        request.preset != null -> computeRemindMeEpochMillis(request.preset, nowMillis, zoneId)
        else -> null
    }

internal val RemindMeDateTimeDeltaAdjusterTestTags =
    DateTimeDeltaAdjusterTestTags(
        pickDateButton = "remind_me_pick_date_button",
        pickTimeButton = "remind_me_pick_time_button",
        minusDayButton = "remind_me_custom_minus_1d",
        plusDayButton = "remind_me_custom_plus_1d",
        minusHourButton = "remind_me_custom_minus_1h",
        plusHourButton = "remind_me_custom_plus_1h",
        minus15MinButton = "remind_me_custom_minus_15m",
        plus15MinButton = "remind_me_custom_plus_15m",
        minus1MinButton = "remind_me_custom_minus_1m",
        plus1MinButton = "remind_me_custom_plus_1m",
    )

private val RemindMeCustomDateTimePickerSectionTestTags =
    CustomDateTimePickerSectionTestTags(
        deltaAdjuster = RemindMeDateTimeDeltaAdjusterTestTags,
        modals =
            CustomDateTimePickerModalTestTags(
                dateDialog = "remind_me_date_picker_dialog",
                dateConfirm = "remind_me_date_picker_confirm",
                timeModal = "remind_me_time_picker_modal",
                timeConfirm = "remind_me_time_picker_confirm",
            ),
        previewText = "remind_me_custom_preview",
        pastTimeErrorText = "remind_me_custom_past_error",
        confirmButton = "remind_me_custom_confirm_button",
    )

@Composable
internal fun RemindMeCustomPickerSection(
    nowProvider: () -> Long,
    onConfirmEpochMillis: (Long) -> Unit,
    modifier: Modifier = Modifier,
    externalValidationNowMillis: Long = 0L,
) {
    CustomDateTimePickerSection(
        formatTargetTime = ::formatScheduleTargetTime,
        previewText = { formattedCustom ->
            stringResource(R.string.inbox_remind_me_custom_preview_format, formattedCustom)
        },
        pastTimeErrorText = stringResource(R.string.inbox_remind_me_past_time_error),
        confirmButtonLabel = stringResource(R.string.inbox_remind_me_custom_confirm),
        onConfirm = { targetEpochMillis, _ -> onConfirmEpochMillis(targetEpochMillis) },
        modifier = modifier,
        nowProvider = nowProvider,
        externalValidationNowMillis = externalValidationNowMillis,
        verticalSpacing = 8.dp,
        testTags = RemindMeCustomDateTimePickerSectionTestTags,
    )
}
