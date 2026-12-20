package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog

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
    PrivateSmsAlertDialog(
        modifier = Modifier.testTag(PassbookDiscardChangesTestTags.DIALOG),
        onDismissRequest = onKeepEditing,
        title = title,
        text = {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDiscard,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.passbook_discard_changes_confirm),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onKeepEditing,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_discard_changes_keep_editing))
            }
        },
    )
}
