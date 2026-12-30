package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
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

/**
 * Remembers a Material 3 [SheetState] that intercepts downward swipes and scrim-tap
 * dismissal whenever [hasUnsavedChanges] is `true`, invoking [onRequestDiscardConfirm]
 * instead of hiding the sheet immediately.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberDiscardGuardedSheetState(
    hasUnsavedChanges: Boolean,
    onRequestDiscardConfirm: () -> Unit,
    skipPartiallyExpanded: Boolean = true,
): SheetState {
    val latestHasUnsavedChanges by rememberUpdatedState(hasUnsavedChanges)
    val latestOnRequestDiscardConfirm by rememberUpdatedState(onRequestDiscardConfirm)
    return rememberModalBottomSheetState(
        skipPartiallyExpanded = skipPartiallyExpanded,
        confirmValueChange = { targetValue ->
            if (targetValue == SheetValue.Hidden && latestHasUnsavedChanges) {
                latestOnRequestDiscardConfirm()
                false
            } else {
                true
            }
        },
    )
}
