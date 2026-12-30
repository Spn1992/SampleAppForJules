package com.mysmsapp.privatesms.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialog

@Composable
internal fun RuleEditorDiscardDialog(
    dialogTestTag: String,
    confirmTestTag: String,
    dismissTestTag: String,
    onConfirmDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
) {
    UnsavedChangesDiscardDialog(
        title = stringResource(R.string.settings_discard_changes_title),
        body = stringResource(R.string.settings_discard_changes_body),
        confirmLabel = stringResource(R.string.settings_discard_changes_confirm_cta),
        keepEditingLabel = stringResource(R.string.settings_discard_changes_keep_cta),
        dialogTestTag = dialogTestTag,
        confirmTestTag = confirmTestTag,
        dismissTestTag = dismissTestTag,
        onConfirmDiscard = onConfirmDiscard,
        onKeepEditing = onKeepEditing,
    )
}
