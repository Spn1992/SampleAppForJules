package com.mysmsapp.privatesms.feature.settings

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialog
import com.mysmsapp.privatesms.core.designsystem.component.rememberDiscardGuardedSheetState as sharedRememberDiscardGuardedSheetState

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberDiscardGuardedSheetState(
    hasUnsavedChanges: Boolean,
    onRequestDiscardConfirm: () -> Unit,
): SheetState =
    sharedRememberDiscardGuardedSheetState(
        hasUnsavedChanges = hasUnsavedChanges,
        onRequestDiscardConfirm = onRequestDiscardConfirm,
    )
