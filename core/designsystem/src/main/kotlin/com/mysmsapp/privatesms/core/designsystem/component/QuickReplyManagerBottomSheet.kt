package com.mysmsapp.privatesms.core.designsystem.component

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.designsystem.R

object QuickReplyManagerTestTags {
    const val SHEET = "quick_reply_manager_sheet"
    const val EMPTY_STATE = "quick_reply_manager_empty_state"
    const val ADD_BUTTON = "quick_reply_manager_add_button"
    const val CAPACITY_HINT = "quick_reply_manager_capacity_hint"
    const val RESET_BUTTON = "quick_reply_manager_reset_button"
    const val DONE_BUTTON = "quick_reply_manager_done_button"
    const val ERROR_BANNER = "quick_reply_manager_error_banner"
    const val ERROR_RETRY_BUTTON = "quick_reply_manager_error_retry_button"
    const val ERROR_DISMISS_BUTTON = "quick_reply_manager_error_dismiss_button"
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

@Immutable
data class QuickReplyManagerTags(
    val emptyState: String? = QuickReplyManagerTestTags.EMPTY_STATE,
    val addButton: String = QuickReplyManagerTestTags.ADD_BUTTON,
    val capacityHint: String = QuickReplyManagerTestTags.CAPACITY_HINT,
    val resetButton: String = QuickReplyManagerTestTags.RESET_BUTTON,
    val errorBanner: String = QuickReplyManagerTestTags.ERROR_BANNER,
    val errorRetryButton: String = QuickReplyManagerTestTags.ERROR_RETRY_BUTTON,
    val errorDismissButton: String = QuickReplyManagerTestTags.ERROR_DISMISS_BUTTON,
    val dialogInput: String = QuickReplyManagerTestTags.DIALOG_INPUT,
    val dialogSaveButton: String = QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON,
    val dialogCancelButton: String = QuickReplyManagerTestTags.DIALOG_CANCEL_BUTTON,
    val deleteConfirmDialog: String = QuickReplyManagerTestTags.DELETE_CONFIRM_DIALOG,
    val deleteConfirmButton: String = QuickReplyManagerTestTags.DELETE_CONFIRM_BUTTON,
    val deleteDismissButton: String = QuickReplyManagerTestTags.DELETE_DISMISS_BUTTON,
    val resetConfirmDialog: String = QuickReplyManagerTestTags.RESET_CONFIRM_DIALOG,
    val resetConfirmButton: String = QuickReplyManagerTestTags.RESET_CONFIRM_BUTTON,
    val resetDismissButton: String = QuickReplyManagerTestTags.RESET_DISMISS_BUTTON,
    val discardDialog: String = QuickReplyManagerTestTags.DISCARD_DIALOG,
    val discardConfirmButton: String = QuickReplyManagerTestTags.DISCARD_CONFIRM_BUTTON,
    val discardKeepButton: String = QuickReplyManagerTestTags.DISCARD_KEEP_BUTTON,
    val templateRow: ((Int) -> String)? = QuickReplyManagerTestTags::templateRow,
    val moveUpButton: (Int) -> String = QuickReplyManagerTestTags::moveUpButton,
    val moveDownButton: (Int) -> String = QuickReplyManagerTestTags::moveDownButton,
    val editButton: (Int) -> String = QuickReplyManagerTestTags::editButton,
    val deleteButton: (Int) -> String = QuickReplyManagerTestTags::deleteButton,
)

@Immutable
data class QuickReplyManagerCopy(
    val emptyMessage: String,
    val addCta: String,
    val resetCta: String,
    val addDialogTitle: String,
    val editDialogTitle: String,
    val inputLabel: String,
    val inputPlaceholder: String,
    val saveCta: String,
    val cancelCta: String,
    val emptyError: String,
    val duplicateError: String,
    val tooLongError: String,
    val limitError: String,
    val deleteConfirmTitle: String,
    @StringRes val deleteConfirmBodyRes: Int,
    val deleteConfirmCta: String,
    val resetConfirmTitle: String,
    val resetConfirmBody: String,
    val resetConfirmCta: String,
    @StringRes val moveUpContentDescriptionRes: Int,
    @StringRes val moveDownContentDescriptionRes: Int,
    @StringRes val editContentDescriptionRes: Int,
    @StringRes val deleteContentDescriptionRes: Int,
    val discardTitle: String,
    val discardBody: String,
    val discardConfirmCta: String,
    val discardKeepCta: String,
    val capacityHint: String = "",
    val retryCta: String = "",
    val dismissCta: String = "",
)

@Composable
fun defaultQuickReplyManagerCopy(
    maxTemplateLength: Int = QuickReplyDefaults.MAX_TEMPLATE_LENGTH,
    maxTemplatesCount: Int = QuickReplyDefaults.MAX_TEMPLATES_COUNT,
): QuickReplyManagerCopy =
    QuickReplyManagerCopy(
        emptyMessage = stringResource(R.string.quick_reply_manager_empty),
        addCta = stringResource(R.string.quick_reply_manager_add_cta),
        resetCta = stringResource(R.string.quick_reply_manager_reset_cta),
        addDialogTitle = stringResource(R.string.quick_reply_manager_add_dialog_title),
        editDialogTitle = stringResource(R.string.quick_reply_manager_edit_dialog_title),
        inputLabel = stringResource(R.string.quick_reply_manager_input_label),
        inputPlaceholder = stringResource(R.string.quick_reply_manager_input_placeholder),
        saveCta = stringResource(R.string.quick_reply_manager_save_cta),
        cancelCta = stringResource(R.string.quick_reply_manager_cancel_cta),
        emptyError = stringResource(R.string.quick_reply_error_empty),
        duplicateError = stringResource(R.string.quick_reply_error_duplicate),
        tooLongError = stringResource(R.string.quick_reply_error_too_long, maxTemplateLength),
        limitError = stringResource(R.string.quick_reply_error_limit, maxTemplatesCount),
        deleteConfirmTitle = stringResource(R.string.quick_reply_delete_confirm_title),
        deleteConfirmBodyRes = R.string.quick_reply_delete_confirm_body,
        deleteConfirmCta = stringResource(R.string.quick_reply_delete_confirm_cta),
        resetConfirmTitle = stringResource(R.string.quick_reply_reset_confirm_title),
        resetConfirmBody = stringResource(R.string.quick_reply_reset_confirm_body),
        resetConfirmCta = stringResource(R.string.quick_reply_reset_confirm_cta),
        moveUpContentDescriptionRes = R.string.quick_reply_move_up_cd,
        moveDownContentDescriptionRes = R.string.quick_reply_move_down_cd,
        editContentDescriptionRes = R.string.quick_reply_edit_cd,
        deleteContentDescriptionRes = R.string.quick_reply_delete_cd,
        discardTitle = stringResource(R.string.discard_changes_dialog_title),
        discardBody = stringResource(R.string.discard_changes_dialog_body),
        discardConfirmCta = stringResource(R.string.discard_changes_dialog_confirm_cta),
        discardKeepCta = stringResource(R.string.discard_changes_dialog_keep_cta),
        capacityHint = stringResource(R.string.quick_reply_manager_capacity_hint, maxTemplatesCount),
        retryCta = stringResource(R.string.quick_reply_manager_retry_cta),
        dismissCta = stringResource(R.string.quick_reply_manager_dismiss_cta),
    )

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
    errorMessage: String? = null,
    onRetryError: (() -> Unit)? = null,
    onDismissError: (() -> Unit)? = null,
) {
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

            QuickReplyManagerContent(
                templates = templates,
                onAddTemplate = onAddTemplate,
                onEditTemplate = onEditTemplate,
                onDeleteTemplate = onDeleteTemplate,
                onResetToDefaults = onResetToDefaults,
                onReorderTemplate = onReorderTemplate,
                maxTemplateLength = maxTemplateLength,
                maxTemplatesCount = maxTemplatesCount,
                errorMessage = errorMessage,
                onRetryError = onRetryError,
                onDismissError = onDismissError,
            )
        }
    }
}

/**
 * Shared accessible content for managing quick-reply templates across bottom sheets
 * and Settings cards.
 *
 * Encapsulates the empty state, template list rows, Add and Reset actions, validation,
 * and all four modal dialogs (Add, Edit, Delete confirmation, Reset confirmation).
 */
@Composable
@Suppress("LongParameterList")
fun QuickReplyManagerContent(
    templates: List<String>,
    onAddTemplate: (String) -> Unit,
    onEditTemplate: (index: Int, newText: String) -> Unit,
    onDeleteTemplate: (index: Int) -> Unit,
    onResetToDefaults: () -> Unit,
    modifier: Modifier = Modifier,
    onReorderTemplate: ((fromIndex: Int, toIndex: Int) -> Unit)? = null,
    maxTemplateLength: Int = QuickReplyDefaults.MAX_TEMPLATE_LENGTH,
    maxTemplatesCount: Int = QuickReplyDefaults.MAX_TEMPLATES_COUNT,
    tags: QuickReplyManagerTags = QuickReplyManagerTags(),
    copy: QuickReplyManagerCopy =
        defaultQuickReplyManagerCopy(
            maxTemplateLength = maxTemplateLength,
            maxTemplatesCount = maxTemplatesCount,
        ),
    templateMaxLines: Int = Int.MAX_VALUE,
    showRowDividers: Boolean = true,
    rowContentSpacing: Dp = 4.dp,
    templateListSpacing: Dp = 8.dp,
    emptyStateTextStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    errorMessage: String? = null,
    onRetryError: (() -> Unit)? = null,
    onDismissError: (() -> Unit)? = null,
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var pendingDeleteIndex by remember { mutableStateOf<Int?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }
    val isAtCapacity = templates.size >= maxTemplatesCount
    val isAtDefaults = templates == QuickReplyDefaults.DEFAULT_TEMPLATES
    val resolvedCapacityHint =
        copy.capacityHint.ifBlank {
            stringResource(R.string.quick_reply_manager_capacity_hint, maxTemplatesCount)
        }
    val resolvedRetryCta = copy.retryCta.ifBlank { stringResource(R.string.quick_reply_manager_retry_cta) }
    val resolvedDismissCta = copy.dismissCta.ifBlank { stringResource(R.string.quick_reply_manager_dismiss_cta) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!errorMessage.isNullOrBlank()) {
            QuickReplyManagerErrorBanner(
                errorMessage = errorMessage,
                retryCta = resolvedRetryCta,
                dismissCta = resolvedDismissCta,
                tags = tags,
                onRetryError = onRetryError,
                onDismissError = onDismissError,
            )
        }

        if (templates.isEmpty()) {
            val emptyModifier =
                if (tags.emptyState != null) {
                    Modifier.testTag(tags.emptyState)
                } else {
                    Modifier
                }
            Text(
                text = copy.emptyMessage,
                style = emptyStateTextStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = emptyModifier,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(templateListSpacing)) {
                templates.forEachIndexed { index, template ->
                    QuickReplyManagerTemplateRow(
                        template = template,
                        index = index,
                        lastIndex = templates.lastIndex,
                        onReorderTemplate = onReorderTemplate,
                        onEdit = { editingIndex = index },
                        onDelete = { pendingDeleteIndex = index },
                        tags = tags,
                        copy = copy,
                        templateMaxLines = templateMaxLines,
                        rowContentSpacing = rowContentSpacing,
                    )
                    if (showRowDividers && index < templates.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            }
        }

        OutlinedButton(
            onClick = { showAddDialog = true },
            enabled = !isAtCapacity,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(tags.addButton),
            shape = CircleShape,
        ) {
            Text(
                text = copy.addCta,
                style = MaterialTheme.typography.labelLarge,
            )
        }

        if (isAtCapacity) {
            Text(
                text = resolvedCapacityHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(tags.capacityHint),
            )
        }

        TextButton(
            onClick = { showResetConfirm = true },
            enabled = !isAtDefaults,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(tags.resetButton),
            shape = CircleShape,
        ) {
            Text(
                text = copy.resetCta,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }

    if (showAddDialog) {
        QuickReplyManagerEditorDialog(
            title = copy.addDialogTitle,
            initialValue = "",
            existingTemplates = templates,
            editingIndex = null,
            maxTemplateLength = maxTemplateLength,
            maxTemplatesCount = maxTemplatesCount,
            tags = tags,
            copy = copy,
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
            title = copy.editDialogTitle,
            initialValue = templates[editIdx],
            existingTemplates = templates,
            editingIndex = editIdx,
            maxTemplateLength = maxTemplateLength,
            maxTemplatesCount = maxTemplatesCount,
            tags = tags,
            copy = copy,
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
            title = copy.deleteConfirmTitle,
            impactSummary = stringResource(copy.deleteConfirmBodyRes, templates[deleteIdx]),
            confirmLabel = copy.deleteConfirmCta,
            cancelLabel = copy.cancelCta,
            dialogTestTag = tags.deleteConfirmDialog,
            confirmTestTag = tags.deleteConfirmButton,
            dismissTestTag = tags.deleteDismissButton,
            onConfirm = {
                pendingDeleteIndex = null
                onDeleteTemplate(deleteIdx)
            },
            onDismiss = { pendingDeleteIndex = null },
        )
    }

    if (showResetConfirm) {
        DestructiveActionConfirmDialog(
            title = copy.resetConfirmTitle,
            impactSummary = copy.resetConfirmBody,
            confirmLabel = copy.resetConfirmCta,
            cancelLabel = copy.cancelCta,
            dialogTestTag = tags.resetConfirmDialog,
            confirmTestTag = tags.resetConfirmButton,
            dismissTestTag = tags.resetDismissButton,
            onConfirm = {
                showResetConfirm = false
                onResetToDefaults()
            },
            onDismiss = { showResetConfirm = false },
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun QuickReplyManagerErrorBanner(
    errorMessage: String,
    retryCta: String,
    dismissCta: String,
    tags: QuickReplyManagerTags,
    onRetryError: (() -> Unit)?,
    onDismissError: (() -> Unit)?,
) {
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Error,
        modifier = Modifier.testTag(tags.errorBanner),
        actionsContent =
            if (onRetryError != null || onDismissError != null) {
                {
                    if (onRetryError != null) {
                        OutlinedButton(
                            onClick = onRetryError,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(tags.errorRetryButton),
                        ) {
                            Text(text = retryCta)
                        }
                    }
                    if (onDismissError != null) {
                        TextButton(
                            onClick = onDismissError,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(tags.errorDismissButton),
                        ) {
                            Text(text = dismissCta)
                        }
                    }
                }
            } else {
                null
            },
    )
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
    onReorderTemplate: ((fromIndex: Int, toIndex: Int) -> Unit)?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    tags: QuickReplyManagerTags,
    copy: QuickReplyManagerCopy,
    templateMaxLines: Int,
    rowContentSpacing: Dp,
) {
    val rowModifier =
        if (tags.templateRow != null) {
            Modifier
                .fillMaxWidth()
                .testTag(tags.templateRow.invoke(index))
        } else {
            Modifier.fillMaxWidth()
        }
    Column(
        modifier = rowModifier,
        verticalArrangement = Arrangement.spacedBy(rowContentSpacing),
    ) {
        Text(
            text = template,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = templateMaxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onReorderTemplate != null) {
                IconButton(
                    onClick = { onReorderTemplate(index, index - 1) },
                    enabled = index > 0,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(tags.moveUpButton(index)),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowUp,
                        contentDescription = stringResource(copy.moveUpContentDescriptionRes, template),
                        tint =
                            if (index > 0) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            },
                    )
                }
                IconButton(
                    onClick = { onReorderTemplate(index, index + 1) },
                    enabled = index < lastIndex,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(tags.moveDownButton(index)),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(copy.moveDownContentDescriptionRes, template),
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
                        .testTag(tags.editButton(index)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = stringResource(copy.editContentDescriptionRes, template),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(tags.deleteButton(index)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(copy.deleteContentDescriptionRes, template),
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
    tags: QuickReplyManagerTags,
    copy: QuickReplyManagerCopy,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var inputText by remember(initialValue, editingIndex) { mutableStateOf(initialValue) }
    var validationError by remember(initialValue, editingIndex) { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember(initialValue, editingIndex) { mutableStateOf(false) }
    val trimmedLength = inputText.trim().length
    val isOverLengthLimit = trimmedLength > maxTemplateLength
    val characterCounterText = "$trimmedLength / $maxTemplateLength"
    val hasUnsavedChanges = inputText != initialValue
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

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
                    label = copy.inputLabel,
                    placeholder = copy.inputPlaceholder,
                    supportingText = characterCounterText,
                    isError = isOverLengthLimit || validationError != null,
                    errorMessage = validationError,
                    errorSpokenMessage =
                        if (isOverLengthLimit && validationError == null) {
                            "${copy.tooLongError} $characterCounterText"
                        } else {
                            null
                        },
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(tags.dialogInput),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (editingIndex != null && editingIndex !in existingTemplates.indices) {
                        onDismiss()
                        return@TextButton
                    }
                    val trimmed = inputText.trim()
                    val errorMessage =
                        validateQuickReplyEditorInput(
                            trimmed = trimmed,
                            existingTemplates = existingTemplates,
                            editingIndex = editingIndex,
                            maxTemplateLength = maxTemplateLength,
                            maxTemplatesCount = maxTemplatesCount,
                            copy = copy,
                        )
                    if (errorMessage != null) {
                        validationError = errorMessage
                    } else {
                        onSave(trimmed)
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(tags.dialogSaveButton),
            ) {
                Text(text = copy.saveCta)
            }
        },
        dismissButton = {
            TextButton(
                onClick = requestDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(tags.dialogCancelButton),
            ) {
                Text(text = copy.cancelCta)
            }
        },
    )

    if (showDiscardConfirm) {
        UnsavedChangesDiscardDialog(
            title = copy.discardTitle,
            body = copy.discardBody,
            confirmLabel = copy.discardConfirmCta,
            keepEditingLabel = copy.discardKeepCta,
            dialogTestTag = tags.discardDialog,
            confirmTestTag = tags.discardConfirmButton,
            dismissTestTag = tags.discardKeepButton,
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
    copy: QuickReplyManagerCopy,
): String? {
    if (trimmed.isEmpty()) return copy.emptyError
    if (trimmed.length > maxTemplateLength) return copy.tooLongError
    if (editingIndex == null && existingTemplates.size >= maxTemplatesCount) return copy.limitError
    val duplicateExists =
        existingTemplates.withIndex().any { (index, existing) ->
            index != editingIndex && existing.equals(trimmed, ignoreCase = true)
        }
    if (duplicateExists) return copy.duplicateError
    return null
}
