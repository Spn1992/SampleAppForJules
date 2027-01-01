package com.mysmsapp.privatesms.feature.scheduler

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog

@Composable
internal fun SchedulerPendingActionConfirmDialog(
    pendingConfirmation: SchedulerPendingActionConfirmation,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (pendingConfirmation.actionType) {
        SchedulerPendingActionType.CANCEL ->
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.scheduler_cancel_route_title),
                impactSummary = stringResource(R.string.scheduler_cancel_route_body),
                confirmLabel = stringResource(R.string.scheduler_cancel_confirm_cta),
                cancelLabel = stringResource(R.string.scheduler_cancel_route_keep),
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                dialogTestTag = SchedulerTestTags.CANCEL_CONFIRM_DIALOG,
                confirmTestTag = SchedulerTestTags.CANCEL_CONFIRM_BUTTON,
                dismissTestTag = SchedulerTestTags.CANCEL_DISMISS_BUTTON,
            )

        SchedulerPendingActionType.SEND_NOW ->
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.scheduler_send_now_confirm_title),
                impactSummary = stringResource(R.string.scheduler_send_now_confirm_body),
                confirmLabel = stringResource(R.string.scheduler_send_now_confirm_cta),
                cancelLabel = stringResource(R.string.scheduler_cancel_dismiss_cta),
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                dialogTestTag = SchedulerTestTags.SEND_NOW_CONFIRM_DIALOG,
                confirmTestTag = SchedulerTestTags.SEND_NOW_CONFIRM_BUTTON,
                dismissTestTag = SchedulerTestTags.SEND_NOW_DISMISS_BUTTON,
            )

        SchedulerPendingActionType.SKIP_NEXT ->
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.scheduler_skip_next_confirm_title),
                impactSummary = stringResource(R.string.scheduler_skip_next_confirm_body),
                confirmLabel = stringResource(R.string.scheduler_skip_next_confirm_cta),
                cancelLabel = stringResource(R.string.scheduler_cancel_dismiss_cta),
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                dialogTestTag = SchedulerTestTags.SKIP_NEXT_CONFIRM_DIALOG,
                confirmTestTag = SchedulerTestTags.SKIP_NEXT_CONFIRM_BUTTON,
                dismissTestTag = SchedulerTestTags.SKIP_NEXT_DISMISS_BUTTON,
            )
    }
}

@Composable
internal fun ActionSheetPendingActionConfirmDialog(
    actionType: SchedulerPendingActionType,
    recipientTitle: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    when (actionType) {
        SchedulerPendingActionType.CANCEL ->
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.scheduler_cancel_confirm_title),
                impactSummary = stringResource(R.string.scheduler_cancel_confirm_body_format, recipientTitle),
                confirmLabel = stringResource(R.string.scheduler_cancel_confirm_cta),
                cancelLabel = stringResource(R.string.scheduler_cancel_dismiss_cta),
                dialogTestTag = ScheduledMessageActionSheetTestTags.CANCEL_CONFIRM_DIALOG,
                confirmTestTag = ScheduledMessageActionSheetTestTags.CANCEL_CONFIRM_BUTTON,
                dismissTestTag = ScheduledMessageActionSheetTestTags.CANCEL_DISMISS_BUTTON,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
            )

        SchedulerPendingActionType.SEND_NOW ->
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.scheduler_send_now_confirm_title),
                impactSummary = stringResource(R.string.scheduler_send_now_confirm_body_format, recipientTitle),
                confirmLabel = stringResource(R.string.scheduler_send_now_confirm_cta),
                cancelLabel = stringResource(R.string.scheduler_cancel_dismiss_cta),
                dialogTestTag = ScheduledMessageActionSheetTestTags.SEND_NOW_CONFIRM_DIALOG,
                confirmTestTag = ScheduledMessageActionSheetTestTags.SEND_NOW_CONFIRM_BUTTON,
                dismissTestTag = ScheduledMessageActionSheetTestTags.SEND_NOW_DISMISS_BUTTON,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
            )

        SchedulerPendingActionType.SKIP_NEXT ->
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.scheduler_skip_next_confirm_title),
                impactSummary = stringResource(R.string.scheduler_skip_next_confirm_body_format, recipientTitle),
                confirmLabel = stringResource(R.string.scheduler_skip_next_confirm_cta),
                cancelLabel = stringResource(R.string.scheduler_cancel_dismiss_cta),
                dialogTestTag = ScheduledMessageActionSheetTestTags.SKIP_NEXT_CONFIRM_DIALOG,
                confirmTestTag = ScheduledMessageActionSheetTestTags.SKIP_NEXT_CONFIRM_BUTTON,
                dismissTestTag = ScheduledMessageActionSheetTestTags.SKIP_NEXT_DISMISS_BUTTON,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
            )
    }
}
