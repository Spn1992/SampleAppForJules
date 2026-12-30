package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.designsystem.R

object UnsavedChangesDiscardDialogTestTags {
    const val DIALOG = "unsaved_changes_discard_dialog"
    const val CONFIRM_BUTTON = "unsaved_changes_discard_confirm_button"
    const val DISMISS_BUTTON = "unsaved_changes_discard_dismiss_button"
}

/**
 * Shared accessible confirmation dialog shown before discarding unsaved edits.
 *
 * Delegates to [DestructiveActionConfirmDialog] so touch targets stay >= 48dp and
 * TalkBack heading and button semantics remain consistent across screens.
 */
@Composable
fun UnsavedChangesDiscardDialog(
    onConfirmDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.discard_changes_dialog_title),
    body: String = stringResource(R.string.discard_changes_dialog_body),
    confirmLabel: String = stringResource(R.string.discard_changes_dialog_confirm_cta),
    keepEditingLabel: String = stringResource(R.string.discard_changes_dialog_keep_cta),
    dialogTestTag: String = UnsavedChangesDiscardDialogTestTags.DIALOG,
    confirmTestTag: String = UnsavedChangesDiscardDialogTestTags.CONFIRM_BUTTON,
    dismissTestTag: String = UnsavedChangesDiscardDialogTestTags.DISMISS_BUTTON,
    properties: DialogProperties = DialogProperties(),
) {
    DestructiveActionConfirmDialog(
        title = title,
        impactSummary = body,
        confirmLabel = confirmLabel,
        cancelLabel = keepEditingLabel,
        dialogTestTag = dialogTestTag,
        confirmTestTag = confirmTestTag,
        dismissTestTag = dismissTestTag,
        onConfirm = onConfirmDiscard,
        onDismiss = onKeepEditing,
        modifier = modifier,
        properties = properties,
    )
}
