package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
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

internal data class PassbookUnsavedChangesDialogTestTags(
    val dialog: String,
    val validationIssues: String,
    val keepEditingButton: String,
    val saveButton: String,
    val discardButton: String,
)

/**
 * Shared three-button unsaved-changes confirmation dialog for Passbook editors that support
 * keeping edits, saving valid changes, or discarding changes, with caller-supplied validation
 * details when saving is blocked.
 */
@Composable
internal fun PassbookUnsavedChangesDialog(
    canSave: Boolean,
    hasValidationIssues: Boolean,
    validBodyText: String,
    invalidBodyText: String,
    testTags: PassbookUnsavedChangesDialogTestTags,
    onKeepEditing: () -> Unit,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
    validationContent: @Composable ColumnScope.() -> Unit,
) {
    PrivateSmsAlertDialog(
        modifier = Modifier.testTag(testTags.dialog),
        onDismissRequest = onKeepEditing,
        title = stringResource(R.string.passbook_detail_unsaved_title),
        text = {
            if (canSave || !hasValidationIssues) {
                Text(
                    text = validBodyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(testTags.validationIssues),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = invalidBodyText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    validationContent()
                }
            }
        },
        neutralButton = {
            TextButton(
                onClick = onKeepEditing,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.keepEditingButton),
            ) {
                Text(stringResource(R.string.passbook_detail_unsaved_keep_editing))
            }
        },
        confirmButton = {
            TextButton(
                onClick = onSave,
                enabled = canSave,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.saveButton),
            ) {
                Text(stringResource(R.string.passbook_detail_unsaved_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDiscard,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.discardButton),
            ) {
                Text(
                    text = stringResource(R.string.passbook_detail_unsaved_discard),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
    )
}
