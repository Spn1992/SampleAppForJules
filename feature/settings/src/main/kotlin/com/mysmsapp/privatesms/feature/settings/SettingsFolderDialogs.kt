package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField

@Composable
internal fun CreateCustomFolderDialog(
    customFolders: List<CustomFolderSummary>,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    val emptyError = stringResource(R.string.settings_smart_sorting_create_folder_empty_error)
    val duplicateError = stringResource(R.string.settings_smart_sorting_create_folder_duplicate_error)
    val hasUnsavedChanges = input.isNotEmpty()
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    PrivateSmsAlertDialog(
        onDismissRequest = requestDismiss,
        title = stringResource(R.string.settings_smart_sorting_create_folder_dialog_title),
        modifier = Modifier.padding(horizontal = 24.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        text = {
            Column(modifier = Modifier.imePadding()) {
                PrivateSmsLabeledTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        validationError = null
                    },
                    label = stringResource(R.string.settings_smart_sorting_create_folder_input_label),
                    placeholder = stringResource(R.string.settings_smart_sorting_create_folder_input_placeholder),
                    errorMessage = validationError,
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = input.trim()
                    when {
                        trimmed.isEmpty() -> validationError = emptyError
                        customFolders.any { it.displayName.trim().equals(trimmed, ignoreCase = true) } ->
                            validationError = duplicateError
                        else -> onCreate(trimmed)
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_smart_sorting_create_folder_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = requestDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
            }
        },
    )

    if (showDiscardConfirm) {
        RuleEditorDiscardDialog(
            dialogTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_KEEP_BUTTON,
            onConfirmDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirm = false },
        )
    }
}

@Composable
internal fun RenameCustomFolderDialog(
    folder: CustomFolderSummary,
    customFolders: List<CustomFolderSummary>,
    onDismiss: () -> Unit,
    onRename: (oldName: String, newName: String) -> Unit,
) {
    var input by remember(folder.folderId, folder.displayName) { mutableStateOf(folder.displayName) }
    var validationError by remember(folder.folderId) { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember(folder.folderId) { mutableStateOf(false) }
    val renameEmptyError = stringResource(R.string.settings_smart_sorting_rename_empty_error)
    val duplicateError = stringResource(R.string.settings_smart_sorting_create_folder_duplicate_error)
    val hasUnsavedChanges = input != folder.displayName
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    PrivateSmsAlertDialog(
        onDismissRequest = requestDismiss,
        title = stringResource(R.string.settings_smart_sorting_rename_dialog_title),
        modifier = Modifier.padding(horizontal = 24.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        text = {
            Column(modifier = Modifier.imePadding()) {
                PrivateSmsLabeledTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        validationError = null
                    },
                    label = stringResource(R.string.settings_smart_sorting_rename_dialog_title),
                    errorMessage = validationError,
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = input.trim()
                    if (trimmed.isEmpty()) {
                        validationError = renameEmptyError
                        return@TextButton
                    }
                    val hasDuplicate =
                        customFolders.any { existing ->
                            existing.folderId != folder.folderId &&
                                existing.displayName.trim().equals(trimmed, ignoreCase = true)
                        }
                    if (hasDuplicate) {
                        validationError = duplicateError
                        return@TextButton
                    }
                    if (trimmed != folder.displayName) {
                        onRename(folder.displayName, trimmed)
                    }
                    onDismiss()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_smart_sorting_rename_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = requestDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
            }
        },
    )

    if (showDiscardConfirm) {
        RuleEditorDiscardDialog(
            dialogTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_KEEP_BUTTON,
            onConfirmDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirm = false },
        )
    }
}
