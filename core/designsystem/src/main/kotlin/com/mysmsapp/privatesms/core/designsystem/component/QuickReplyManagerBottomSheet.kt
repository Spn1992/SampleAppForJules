package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.designsystem.R

object QuickReplyManagerTestTags {
    const val SHEET = "quick_reply_manager_sheet"
    const val EMPTY_STATE = "quick_reply_manager_empty_state"
    const val ADD_BUTTON = "quick_reply_manager_add_button"
    const val RESET_BUTTON = "quick_reply_manager_reset_button"
    const val DONE_BUTTON = "quick_reply_manager_done_button"
    const val DIALOG_INPUT = "quick_reply_manager_dialog_input"
    const val DIALOG_SAVE_BUTTON = "quick_reply_manager_dialog_save_button"
    const val DIALOG_CANCEL_BUTTON = "quick_reply_manager_dialog_cancel_button"
    const val DELETE_CONFIRM_DIALOG = "quick_reply_manager_delete_confirm_dialog"
    const val DELETE_CONFIRM_BUTTON = "quick_reply_manager_delete_confirm_button"
    const val DELETE_DISMISS_BUTTON = "quick_reply_manager_delete_dismiss_button"
    const val RESET_CONFIRM_DIALOG = "quick_reply_manager_reset_confirm_dialog"
    const val RESET_CONFIRM_BUTTON = "quick_reply_manager_reset_confirm_button"
    const val RESET_DISMISS_BUTTON = "quick_reply_manager_reset_dismiss_button"
    const val DISCARD_DIALOG = "quick_reply_manager_discard_dialog"
    const val DISCARD_CONFIRM_BUTTON = "quick_reply_manager_discard_confirm_button"
    const val DISCARD_KEEP_BUTTON = "quick_reply_manager_discard_keep_button"

    fun templateRow(index: Int): String = "quick_reply_manager_row_$index"

    fun moveUpButton(index: Int): String = "quick_reply_manager_move_up_$index"

    fun moveDownButton(index: Int): String = "quick_reply_manager_move_down_$index"

    fun editButton(index: Int): String = "quick_reply_manager_edit_$index"

    fun deleteButton(index: Int): String = "quick_reply_manager_delete_$index"
}

/**
 * Shared accessible bottom sheet for inline management of quick-reply templates from
 * Conversation and Compose screens.
 *
 * Supports adding, editing, deleting, reordering (move-up / move-down), and resetting
 * templates to defaults while enforcing the same validation limits as Settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongParameterList")
fun QuickReplyManagerBottomSheet(
    templates: List<String>,
    onDismissRequest: () -> Unit,
    onAddTemplate: (String) -> Unit,
    onEditTemplate: (index: Int, newText: String) -> Unit,
    onDeleteTemplate: (index: Int) -> Unit,
    onReorderTemplate: (fromIndex: Int, toIndex: Int) -> Unit,
    onResetToDefaults: () -> Unit,
    modifier: Modifier = Modifier,
    maxTemplateLength: Int = QuickReplyDefaults.MAX_TEMPLATE_LENGTH,
    maxTemplatesCount: Int = QuickReplyDefaults.MAX_TEMPLATES_COUNT,
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var pendingDeleteIndex by remember { mutableStateOf<Int?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }

    MySmsModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        testTag = QuickReplyManagerTestTags.SHEET,
        scrollable = true,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            QuickReplyManagerHeader(
                templatesCount = templates.size,
                maxTemplatesCount = maxTemplatesCount,
                onDoneClick = onDismissRequest,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (templates.isEmpty()) {
                Text(
                    text = stringResource(R.string.quick_reply_manager_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(QuickReplyManagerTestTags.EMPTY_STATE),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    templates.forEachIndexed { index, template ->
                        QuickReplyManagerTemplateRow(
                            template = template,
                            index = index,
                            lastIndex = templates.lastIndex,
                            onMoveUp = { onReorderTemplate(index, index - 1) },
                            onMoveDown = { onReorderTemplate(index, index + 1) },
                            onEdit = { editingIndex = index },
                            onDelete = { pendingDeleteIndex = index },
                        )
                        if (index < templates.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = { showAddDialog = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(QuickReplyManagerTestTags.ADD_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.quick_reply_manager_add_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            TextButton(
                onClick = { showResetConfirm = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(QuickReplyManagerTestTags.RESET_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.quick_reply_manager_reset_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }

    if (showAddDialog) {
        QuickReplyManagerEditorDialog(
            title = stringResource(R.string.quick_reply_manager_add_dialog_title),
            initialValue = "",
            existingTemplates = templates,
            editingIndex = null,
            maxTemplateLength = maxTemplateLength,
            maxTemplatesCount = maxTemplatesCount,
            onDismiss = { showAddDialog = false },
            onSave = { cleaned ->
                onAddTemplate(cleaned)
                showAddDialog = false
            },
        )
    }

    val editIdx = editingIndex
    if (editIdx != null && editIdx in templates.indices) {
        QuickReplyManagerEditorDialog(
            title = stringResource(R.string.quick_reply_manager_edit_dialog_title),
            initialValue = templates[editIdx],
            existingTemplates = templates,
            editingIndex = editIdx,
            maxTemplateLength = maxTemplateLength,
            maxTemplatesCount = maxTemplatesCount,
            onDismiss = { editingIndex = null },
            onSave = { cleaned ->
                onEditTemplate(editIdx, cleaned)
                editingIndex = null
            },
        )
    }

    val deleteIdx = pendingDeleteIndex
    if (deleteIdx != null && deleteIdx in templates.indices) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.quick_reply_delete_confirm_title),
            impactSummary =
                stringResource(
                    R.string.quick_reply_delete_confirm_body,
                    templates[deleteIdx],
                ),
            confirmLabel = stringResource(R.string.quick_reply_delete_confirm_cta),
            cancelLabel = stringResource(R.string.quick_reply_manager_cancel_cta),
            dialogTestTag = QuickReplyManagerTestTags.DELETE_CONFIRM_DIALOG,
            confirmTestTag = QuickReplyManagerTestTags.DELETE_CONFIRM_BUTTON,
            dismissTestTag = QuickReplyManagerTestTags.DELETE_DISMISS_BUTTON,
            onConfirm = {
                pendingDeleteIndex = null
                onDeleteTemplate(deleteIdx)
            },
            onDismiss = { pendingDeleteIndex = null },
        )
    }

    if (showResetConfirm) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.quick_reply_reset_confirm_title),
            impactSummary = stringResource(R.string.quick_reply_reset_confirm_body),
            confirmLabel = stringResource(R.string.quick_reply_reset_confirm_cta),
            cancelLabel = stringResource(R.string.quick_reply_manager_cancel_cta),
            dialogTestTag = QuickReplyManagerTestTags.RESET_CONFIRM_DIALOG,
            confirmTestTag = QuickReplyManagerTestTags.RESET_CONFIRM_BUTTON,
            dismissTestTag = QuickReplyManagerTestTags.RESET_DISMISS_BUTTON,
            onConfirm = {
                showResetConfirm = false
                onResetToDefaults()
            },
            onDismiss = { showResetConfirm = false },
        )
    }
}

@Composable
private fun QuickReplyManagerHeader(
    templatesCount: Int,
    maxTemplatesCount: Int,
    onDoneClick: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.quick_reply_manager_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { heading() },
            )
            TextButton(
                onClick = onDoneClick,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(QuickReplyManagerTestTags.DONE_BUTTON),
            ) {
                Text(text = stringResource(R.string.quick_reply_manager_done_cta))
            }
        }
        Text(
            text = stringResource(R.string.quick_reply_manager_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text =
                pluralStringResource(
                    R.plurals.quick_reply_manager_count_format,
                    templatesCount,
                    templatesCount,
                    maxTemplatesCount,
                ),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun QuickReplyManagerTemplateRow(
    template: String,
    index: Int,
    lastIndex: Int,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(QuickReplyManagerTestTags.templateRow(index)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = template,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onMoveUp,
                enabled = index > 0,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(QuickReplyManagerTestTags.moveUpButton(index)),
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.quick_reply_move_up_cd, template),
                    tint =
                        if (index > 0) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        },
                )
            }
            IconButton(
                onClick = onMoveDown,
                enabled = index < lastIndex,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(QuickReplyManagerTestTags.moveDownButton(index)),
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.quick_reply_move_down_cd, template),
                    tint =
                        if (index < lastIndex) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        },
                )
            }
            IconButton(
                onClick = onEdit,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(QuickReplyManagerTestTags.editButton(index)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = stringResource(R.string.quick_reply_edit_cd, template),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(QuickReplyManagerTestTags.deleteButton(index)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.quick_reply_delete_cd, template),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun QuickReplyManagerEditorDialog(
    title: String,
    initialValue: String,
    existingTemplates: List<String>,
    editingIndex: Int?,
    maxTemplateLength: Int,
    maxTemplatesCount: Int,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var inputText by remember(initialValue, editingIndex) { mutableStateOf(initialValue) }
    var validationError by remember(initialValue, editingIndex) { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember(initialValue, editingIndex) { mutableStateOf(false) }
    val hasUnsavedChanges = inputText != initialValue
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }
    val emptyError = stringResource(R.string.quick_reply_error_empty)
    val duplicateError = stringResource(R.string.quick_reply_error_duplicate)
    val tooLongError = stringResource(R.string.quick_reply_error_too_long, maxTemplateLength)
    val limitError = stringResource(R.string.quick_reply_error_limit, maxTemplatesCount)

    PrivateSmsAlertDialog(
        onDismissRequest = requestDismiss,
        title = title,
        modifier = Modifier.padding(horizontal = 24.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        text = {
            Column(modifier = Modifier.imePadding()) {
                PrivateSmsLabeledTextField(
                    value = inputText,
                    onValueChange = {
                        inputText = it
                        validationError = null
                    },
                    label = stringResource(R.string.quick_reply_manager_input_label),
                    placeholder = stringResource(R.string.quick_reply_manager_input_placeholder),
                    errorMessage = validationError,
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(QuickReplyManagerTestTags.DIALOG_INPUT),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = inputText.trim()
                    val errorMessage =
                        validateQuickReplyEditorInput(
                            trimmed = trimmed,
                            existingTemplates = existingTemplates,
                            editingIndex = editingIndex,
                            maxTemplateLength = maxTemplateLength,
                            maxTemplatesCount = maxTemplatesCount,
                            emptyError = emptyError,
                            duplicateError = duplicateError,
                            tooLongError = tooLongError,
                            limitError = limitError,
                        )
                    if (errorMessage != null) {
                        validationError = errorMessage
                    } else if (editingIndex != null && editingIndex !in existingTemplates.indices) {
                        onDismiss()
                    } else {
                        onSave(trimmed)
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON),
            ) {
                Text(text = stringResource(R.string.quick_reply_manager_save_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = requestDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(QuickReplyManagerTestTags.DIALOG_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.quick_reply_manager_cancel_cta))
            }
        },
    )

    if (showDiscardConfirm) {
        UnsavedChangesDiscardDialog(
            dialogTestTag = QuickReplyManagerTestTags.DISCARD_DIALOG,
            confirmTestTag = QuickReplyManagerTestTags.DISCARD_CONFIRM_BUTTON,
            dismissTestTag = QuickReplyManagerTestTags.DISCARD_KEEP_BUTTON,
            onConfirmDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirm = false },
        )
    }
}

@Suppress("LongParameterList")
private fun validateQuickReplyEditorInput(
    trimmed: String,
    existingTemplates: List<String>,
    editingIndex: Int?,
    maxTemplateLength: Int,
    maxTemplatesCount: Int,
    emptyError: String,
    duplicateError: String,
    tooLongError: String,
    limitError: String,
): String? {
    if (trimmed.isEmpty()) return emptyError
    if (trimmed.length > maxTemplateLength) return tooLongError
    if (editingIndex == null && existingTemplates.size >= maxTemplatesCount) return limitError
    val duplicateExists =
        existingTemplates.withIndex().any { (index, existing) ->
            index != editingIndex && existing.equals(trimmed, ignoreCase = true)
        }
    if (duplicateExists) return duplicateError
    return null
}
