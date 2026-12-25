package com.mysmsapp.privatesms.feature.settings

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
import androidx.compose.runtime.staticCompositionLocalOf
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
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

/**
 * Optional composition-local handler allowing hosts (such as [SettingsRoute] via `MainActivity`)
 * to wire quick-reply template reordering into [SettingsCustomQuickRepliesCard].
 */
val LocalSettingsQuickReplyReorderHandler =
    staticCompositionLocalOf<((fromIndex: Int, toIndex: Int) -> Unit)?> { null }

@Composable
@Suppress("LongParameterList")
internal fun SettingsCustomQuickRepliesCard(
    templates: List<String>,
    onAddQuickReply: (String) -> Unit,
    onEditQuickReply: (index: Int, newText: String) -> Unit,
    onDeleteQuickReply: (index: Int) -> Unit,
    onResetQuickRepliesToDefaults: () -> Unit,
    modifier: Modifier = Modifier,
    initialExpanded: Boolean = false,
    showCollapseToggle: Boolean = !initialExpanded,
    showTitle: Boolean = true,
    onReorderQuickReply: ((fromIndex: Int, toIndex: Int) -> Unit)? = null,
) {
    val effectiveOnReorderQuickReply = onReorderQuickReply ?: LocalSettingsQuickReplyReorderHandler.current
    var isManagerExpanded by remember(initialExpanded) { mutableStateOf(initialExpanded) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var pendingDeleteIndex by remember { mutableStateOf<Int?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }

    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveD9TestTags.QUICK_REPLIES_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showTitle) {
                    Text(
                        text = stringResource(R.string.settings_quick_replies_title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = stringResource(R.string.settings_quick_replies_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text =
                    pluralStringResource(
                        R.plurals.settings_quick_replies_count_format,
                        templates.size,
                        templates.size,
                    ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (showCollapseToggle) {
                OutlinedButton(
                    onClick = { isManagerExpanded = !isManagerExpanded },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveD9TestTags.QUICK_REPLIES_MANAGE_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text =
                            if (isManagerExpanded) {
                                stringResource(R.string.settings_quick_replies_hide_cta)
                            } else {
                                stringResource(R.string.settings_quick_replies_manage_cta)
                            },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            if (isManagerExpanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (templates.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_quick_replies_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    templates.forEachIndexed { index, template ->
                        SettingsQuickReplyTemplateRow(
                            template = template,
                            index = index,
                            lastIndex = templates.lastIndex,
                            onReorderQuickReply = effectiveOnReorderQuickReply,
                            onEdit = { editingIndex = index },
                            onDelete = { pendingDeleteIndex = index },
                        )
                    }
                }

                OutlinedButton(
                    onClick = { showAddDialog = true },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveD9TestTags.QUICK_REPLIES_ADD_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.settings_quick_replies_add_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                TextButton(
                    onClick = { showResetConfirm = true },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveD9TestTags.QUICK_REPLIES_RESET_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.settings_quick_replies_reset_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        QuickReplyEditorDialog(
            title = stringResource(R.string.settings_quick_replies_add_dialog_title),
            initialValue = "",
            existingTemplates = templates,
            editingIndex = null,
            onDismiss = { showAddDialog = false },
            onSave = { cleaned ->
                onAddQuickReply(cleaned)
                showAddDialog = false
            },
        )
    }

    val editIdx = editingIndex
    if (editIdx != null && editIdx in templates.indices) {
        QuickReplyEditorDialog(
            title = stringResource(R.string.settings_quick_replies_edit_dialog_title),
            initialValue = templates[editIdx],
            existingTemplates = templates,
            editingIndex = editIdx,
            onDismiss = { editingIndex = null },
            onSave = { cleaned ->
                onEditQuickReply(editIdx, cleaned)
                editingIndex = null
            },
        )
    }

    val deleteIdx = pendingDeleteIndex
    if (deleteIdx != null && deleteIdx in templates.indices) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_quick_replies_delete_confirm_title),
            impactSummary =
                stringResource(
                    R.string.settings_quick_replies_delete_confirm_body,
                    templates[deleteIdx],
                ),
            confirmLabel = stringResource(R.string.settings_quick_replies_delete_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            dialogTestTag = SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_CONFIRM_DIALOG,
            confirmTestTag = SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_CONFIRM_BUTTON,
            dismissTestTag = SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_DISMISS_BUTTON,
            onConfirm = {
                pendingDeleteIndex = null
                onDeleteQuickReply(deleteIdx)
            },
            onDismiss = { pendingDeleteIndex = null },
        )
    }

    if (showResetConfirm) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_quick_replies_reset_confirm_title),
            impactSummary = stringResource(R.string.settings_quick_replies_reset_confirm_body),
            confirmLabel = stringResource(R.string.settings_quick_replies_reset_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            dialogTestTag = SettingsWaveD9TestTags.QUICK_REPLIES_RESET_CONFIRM_DIALOG,
            confirmTestTag = SettingsWaveD9TestTags.QUICK_REPLIES_RESET_CONFIRM_BUTTON,
            dismissTestTag = SettingsWaveD9TestTags.QUICK_REPLIES_RESET_DISMISS_BUTTON,
            onConfirm = {
                showResetConfirm = false
                onResetQuickRepliesToDefaults()
            },
            onDismiss = { showResetConfirm = false },
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun SettingsQuickReplyTemplateRow(
    template: String,
    index: Int,
    lastIndex: Int,
    onReorderQuickReply: ((fromIndex: Int, toIndex: Int) -> Unit)?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = template,
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onReorderQuickReply != null) {
                IconButton(
                    onClick = { onReorderQuickReply(index, index - 1) },
                    enabled = index > 0,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(SettingsWaveD9TestTags.quickReplyMoveUpButton(index)),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowUp,
                        contentDescription =
                            stringResource(
                                DesignSystemR.string.quick_reply_move_up_cd,
                                template,
                            ),
                        tint =
                            if (index > 0) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            },
                    )
                }
                IconButton(
                    onClick = { onReorderQuickReply(index, index + 1) },
                    enabled = index < lastIndex,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(SettingsWaveD9TestTags.quickReplyMoveDownButton(index)),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription =
                            stringResource(
                                DesignSystemR.string.quick_reply_move_down_cd,
                                template,
                            ),
                        tint =
                            if (index < lastIndex) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            },
                    )
                }
            }
            IconButton(
                onClick = onEdit,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsWaveD9TestTags.quickReplyEditButton(index)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription =
                        stringResource(
                            R.string.settings_quick_replies_edit_cd,
                            template,
                        ),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsWaveD9TestTags.quickReplyDeleteButton(index)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription =
                        stringResource(
                            R.string.settings_quick_replies_delete_cd,
                            template,
                        ),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun QuickReplyEditorDialog(
    title: String,
    initialValue: String,
    existingTemplates: List<String>,
    editingIndex: Int?,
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
    val emptyError = stringResource(R.string.settings_quick_replies_error_empty)
    val duplicateError = stringResource(R.string.settings_quick_replies_error_duplicate)
    val tooLongError =
        stringResource(
            R.string.settings_quick_replies_error_too_long,
            CustomQuickRepliesStore.MAX_TEMPLATE_LENGTH,
        )
    val limitError =
        stringResource(
            R.string.settings_quick_replies_error_limit,
            CustomQuickRepliesStore.MAX_TEMPLATES_COUNT,
        )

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
                    label = stringResource(R.string.settings_quick_replies_input_label),
                    placeholder = stringResource(R.string.settings_quick_replies_input_placeholder),
                    errorMessage = validationError,
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val result =
                        if (editingIndex == null) {
                            CustomQuickRepliesStore.validateAndAdd(existingTemplates, inputText)
                        } else {
                            CustomQuickRepliesStore.validateAndUpdate(existingTemplates, editingIndex, inputText)
                        }
                    when (result.error) {
                        null -> onSave(inputText.trim())
                        CustomQuickReplyValidationError.EMPTY -> validationError = emptyError
                        CustomQuickReplyValidationError.DUPLICATE -> validationError = duplicateError
                        CustomQuickReplyValidationError.TOO_LONG -> validationError = tooLongError
                        CustomQuickReplyValidationError.LIMIT_REACHED -> validationError = limitError
                        CustomQuickReplyValidationError.INVALID_INDEX -> onDismiss()
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_SAVE_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_quick_replies_save_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = requestDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_dialog_cancel))
            }
        },
    )

    if (showDiscardConfirm) {
        RuleEditorDiscardDialog(
            dialogTestTag = SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_DIALOG,
            confirmTestTag = SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_CONFIRM_BUTTON,
            dismissTestTag = SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_KEEP_BUTTON,
            onConfirmDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirm = false },
        )
    }
}
