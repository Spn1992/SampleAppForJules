package com.mysmsapp.privatesms.feature.scheduler

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

internal fun formatSchedulerStatusMessage(
    resources: Resources,
    display: SchedulerStatusMessage,
): String =
    when (display) {
        is SchedulerStatusMessage.UpdatedFor ->
            resources.getString(R.string.scheduler_status_updated_format, display.formattedTime)
        is SchedulerStatusMessage.SkippedNext ->
            resources.getString(R.string.scheduler_status_skipped_next_format, display.formattedTime)
        is SchedulerStatusMessage.ResumedFor ->
            resources.getString(R.string.scheduler_status_resumed_format, display.formattedTime)
        is SchedulerStatusMessage.DuplicatedFor ->
            resources.getString(R.string.scheduler_status_duplicated_format, display.formattedTime)
        is SchedulerStatusMessage.DuplicatedWithoutAttachments ->
            resources.getString(R.string.scheduler_status_duplicated_without_attachments_format, display.formattedTime)
        is SchedulerStatusMessage.SkipRestored ->
            resources.getString(R.string.scheduler_status_skip_restored_format, display.formattedTime)
        is SchedulerStatusMessage.SnoozedFor ->
            resources.getString(R.string.scheduler_status_snoozed_format, display.formattedTime)
        else -> resources.getString(staticStatusMessageRes(display))
    }

private fun staticStatusMessageRes(display: SchedulerStatusMessage): Int =
    when (display) {
        SchedulerStatusMessage.Cancelled -> R.string.scheduler_status_cancelled
        SchedulerStatusMessage.ChooseFutureTime -> R.string.scheduler_status_choose_future_time
        SchedulerStatusMessage.RetryingFailedParts -> R.string.scheduler_status_retrying_failed_parts
        SchedulerStatusMessage.SendingNow -> R.string.scheduler_status_sending_now
        SchedulerStatusMessage.SkipBlockedByEndRule -> R.string.scheduler_status_skip_blocked_end
        SchedulerStatusMessage.Paused -> R.string.scheduler_status_paused
        SchedulerStatusMessage.CancelRestored -> R.string.scheduler_status_cancel_restored
        SchedulerStatusMessage.SkipUndoTimeElapsed -> R.string.scheduler_status_skip_undo_elapsed
        else -> R.string.scheduler_status_cancelled
    }

@Composable
internal fun resolveSchedulerStatusMessage(
    display: SchedulerStatusMessage?,
    fallback: String?,
): String? {
    if (display == null) return fallback
    val resources = LocalContext.current.resources
    return formatSchedulerStatusMessage(resources = resources, display = display)
}
