package com.mysmsapp.privatesms.feature.settings

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog

@Composable
internal fun RuleEditorDiscardDialog(
    dialogTestTag: String,
    confirmTestTag: String,
    dismissTestTag: String,
    onConfirmDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
) {
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.settings_discard_changes_title),
        impactSummary = stringResource(R.string.settings_discard_changes_body),
        confirmLabel = stringResource(R.string.settings_discard_changes_confirm_cta),
        cancelLabel = stringResource(R.string.settings_discard_changes_keep_cta),
        dialogTestTag = dialogTestTag,
        confirmTestTag = confirmTestTag,
        dismissTestTag = dismissTestTag,
        onConfirm = onConfirmDiscard,
        onDismiss = onKeepEditing,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberDiscardGuardedSheetState(
    hasUnsavedChanges: Boolean,
    onRequestDiscardConfirm: () -> Unit,
): SheetState {
    val latestHasUnsavedChanges by rememberUpdatedState(hasUnsavedChanges)
    val latestOnRequestDiscardConfirm by rememberUpdatedState(onRequestDiscardConfirm)
    return rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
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
