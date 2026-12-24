package com.mysmsapp.privatesms.feature.finance

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog

internal object PassbookDiscardChangesTestTags {
    const val DIALOG = "passbook_discard_changes_dialog"
    const val KEEP_EDITING_BUTTON = "passbook_discard_keep_editing_button"
    const val DISCARD_BUTTON = "passbook_discard_confirm_button"
}

/**
 * Local confirmation dialog guarding modal sheets and editors against silent loss of unsaved edits
 * on scrim tap, Back/Escape, or Cancel/Close.
 */
@Composable
internal fun PassbookDiscardChangesDialog(
    onKeepEditing: () -> Unit,
    onDiscard: () -> Unit,
    title: String = stringResource(R.string.passbook_discard_changes_title),
    body: String = stringResource(R.string.passbook_discard_changes_body),
) {
    DestructiveActionConfirmDialog(
        title = title,
        impactSummary = body,
        confirmLabel = stringResource(R.string.passbook_discard_changes_confirm),
        cancelLabel = stringResource(R.string.passbook_discard_changes_keep_editing),
        onConfirm = onDiscard,
        onDismiss = onKeepEditing,
        dialogTestTag = PassbookDiscardChangesTestTags.DIALOG,
        confirmTestTag = PassbookDiscardChangesTestTags.DISCARD_BUTTON,
        dismissTestTag = PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON,
    )
}
