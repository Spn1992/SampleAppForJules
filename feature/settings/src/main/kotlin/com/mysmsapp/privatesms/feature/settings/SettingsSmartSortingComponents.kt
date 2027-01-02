package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory

@Suppress("LongParameterList")
internal class SmartSortingLocalModalState(
    showCreateFolderDialogState: MutableState<Boolean>,
    renamingFolderIdState: MutableState<String?>,
    editingMoveRuleIdState: MutableState<String?>,
    showKeywordRuleEditorState: MutableState<Boolean>,
    editingKeywordRuleIdState: MutableState<String?>,
    pendingDeleteMoveRuleIdState: MutableState<String?>,
    pendingDeleteKeywordRuleIdState: MutableState<String?>,
    pendingDeleteFolderIdState: MutableState<String?>,
) {
    var showCreateFolderDialog by showCreateFolderDialogState
    var renamingFolderId by renamingFolderIdState
    var editingMoveRuleId by editingMoveRuleIdState
    var showKeywordRuleEditor by showKeywordRuleEditorState
    var editingKeywordRuleId by editingKeywordRuleIdState
    var pendingDeleteMoveRuleId by pendingDeleteMoveRuleIdState
    var pendingDeleteKeywordRuleId by pendingDeleteKeywordRuleIdState
    var pendingDeleteFolderId by pendingDeleteFolderIdState
}

@Composable
internal fun rememberSmartSortingLocalModalState(): SmartSortingLocalModalState {
    val showCreateFolderDialog = rememberSaveable { mutableStateOf(false) }
    val renamingFolderId = rememberSaveable { mutableStateOf<String?>(null) }
    val editingMoveRuleId = rememberSaveable { mutableStateOf<String?>(null) }
    val showKeywordRuleEditor = rememberSaveable { mutableStateOf(false) }
    val editingKeywordRuleId = rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteMoveRuleId = rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteKeywordRuleId = rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDeleteFolderId = rememberSaveable { mutableStateOf<String?>(null) }
    return remember(
        showCreateFolderDialog,
        renamingFolderId,
        editingMoveRuleId,
        showKeywordRuleEditor,
        editingKeywordRuleId,
        pendingDeleteMoveRuleId,
        pendingDeleteKeywordRuleId,
        pendingDeleteFolderId,
    ) {
        SmartSortingLocalModalState(
            showCreateFolderDialogState = showCreateFolderDialog,
            renamingFolderIdState = renamingFolderId,
            editingMoveRuleIdState = editingMoveRuleId,
            showKeywordRuleEditorState = showKeywordRuleEditor,
            editingKeywordRuleIdState = editingKeywordRuleId,
            pendingDeleteMoveRuleIdState = pendingDeleteMoveRuleId,
            pendingDeleteKeywordRuleIdState = pendingDeleteKeywordRuleId,
            pendingDeleteFolderIdState = pendingDeleteFolderId,
        )
    }
}

@Composable
internal fun MoveRuleRow(
    rule: SavedMoveRuleSummary,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text =
                    stringResource(
                        R.string.settings_rule_mapping_format,
                        rule.sender,
                        rule.destinationLabel,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text =
                    when (rule.scope) {
                        RuleScope.SIMILAR_MESSAGES ->
                            stringResource(R.string.settings_rule_scope_similar)
                        RuleScope.ALL_NON_OTP ->
                            stringResource(R.string.settings_rule_scope_all_non_otp)
                        RuleScope.JUST_THIS_MESSAGE ->
                            stringResource(R.string.settings_rule_scope_just_this)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onEdit,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsWaveAm1TestTags.editMoveRuleButton(rule.ruleId)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription =
                        stringResource(
                            R.string.settings_smart_sorting_edit_rule_cd,
                            rule.sender,
                        ),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsTestTags.deleteMoveRuleButton(rule.ruleId)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription =
                        stringResource(
                            R.string.settings_smart_sorting_delete_rule_cd,
                            rule.sender,
                        ),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
internal fun KeywordRuleRow(
    rule: SavedKeywordRuleSummary,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val toggleCd =
        stringResource(
            R.string.settings_smart_sorting_toggle_keyword_rule_cd,
            rule.keyword,
        )
    val matchLabel =
        when (rule.matchStrategy) {
            KeywordRuleMatchStrategy.CONTAINS ->
                stringResource(R.string.settings_keyword_match_contains)
            KeywordRuleMatchStrategy.WHOLE_WORD ->
                stringResource(R.string.settings_keyword_match_whole_word)
        }
    val subtitleText =
        if (rule.isEnabled) {
            matchLabel
        } else {
            stringResource(
                R.string.settings_selector_header_format,
                matchLabel,
                stringResource(R.string.settings_keyword_rule_paused_badge),
            )
        }
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text =
                    stringResource(
                        R.string.settings_keyword_rule_mapping_format,
                        rule.keyword,
                        rule.destinationLabel,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color =
                    if (rule.isEnabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitleText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(
                checked = rule.isEnabled,
                onCheckedChange = onToggleEnabled,
                colors =
                    SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                        checkedTrackColor = MaterialTheme.colorScheme.primary,
                        uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ),
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsWaveAm1TestTags.toggleKeywordRuleSwitch(rule.ruleId))
                        .semantics { contentDescription = toggleCd },
            )
            IconButton(
                onClick = onEdit,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsWaveAm1TestTags.editKeywordRuleButton(rule.ruleId)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription =
                        stringResource(
                            R.string.settings_smart_sorting_edit_keyword_rule_cd,
                            rule.keyword,
                        ),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsWaveAm1TestTags.deleteKeywordRuleButton(rule.ruleId)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription =
                        stringResource(
                            R.string.settings_smart_sorting_delete_keyword_rule_cd,
                            rule.keyword,
                        ),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
@Suppress("LongParameterList", "CyclomaticComplexMethod")
internal fun SmartSortingEditorModals(
    savedMoveRules: List<SavedMoveRuleSummary>,
    savedKeywordRules: List<SavedKeywordRuleSummary>,
    customFolders: List<CustomFolderSummary>,
    localModalState: SmartSortingLocalModalState,
    onDeleteMoveRule: (String) -> Unit,
    onDeleteCustomFolder: (folderId: String, folderName: String) -> Unit,
    onRenameCustomFolder: (oldName: String, newName: String) -> Unit,
    onCreateCustomFolder: (String) -> Unit = {},
    onCreateCustomFolderWithStyle: ((name: String, iconKey: String?, accentColorKey: String?) -> Unit)? = null,
    onUpdateCustomFolder: (
        (
            folderId: String,
            oldName: String,
            newName: String,
            iconKey: String?,
            accentColorKey: String?,
        ) -> Unit
    )? = null,
    onUpdateMoveRule: (
        ruleId: String,
        destinationCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String?,
    ) -> Unit = { _, _, _, _ -> },
    onSaveKeywordRule: (
        ruleId: String?,
        keyword: String,
        matchStrategy: KeywordRuleMatchStrategy,
        destinationCategory: SmsCategory,
        customFolderName: String?,
    ) -> Unit = { _, _, _, _, _ -> },
    onDeleteKeywordRule: (String) -> Unit = {},
    customFolderEditorState: CustomFolderEditorState? = null,
    onOpenCreateCustomFolderDialog: (() -> Unit)? = null,
    onOpenEditCustomFolderDialog: ((CustomFolderSummary) -> Unit)? = null,
    onDismissCustomFolderDialog: (() -> Unit)? = null,
    onClearCustomFolderEditorError: (() -> Unit)? = null,
    smartSortingEditorState: SmartSortingEditorUiState? = null,
    smartSortingEditorActions: SmartSortingEditorActions? = null,
) {
    val isSmartSortingManagedExternally =
        smartSortingEditorState != null && smartSortingEditorActions != null
    val effectiveCustomFolderEditorState =
        if (isSmartSortingManagedExternally) {
            smartSortingEditorState.customFolderEditor
        } else {
            customFolderEditorState
        }
    val isFolderEditorManagedExternally =
        isSmartSortingManagedExternally ||
            customFolderEditorState != null ||
            onOpenCreateCustomFolderDialog != null ||
            onOpenEditCustomFolderDialog != null ||
            onDismissCustomFolderDialog != null

    val moveRuleToEdit =
        if (isSmartSortingManagedExternally) {
            smartSortingEditorState.moveRuleEditor?.ruleId?.let { targetId ->
                savedMoveRules.firstOrNull { it.ruleId == targetId }
            }
        } else {
            localModalState.editingMoveRuleId?.let { targetId ->
                savedMoveRules.firstOrNull { it.ruleId == targetId }
            }
        }
    val showKeywordRuleEditor =
        if (isSmartSortingManagedExternally) {
            val draft = smartSortingEditorState.keywordRuleEditor
            draft != null && (draft.ruleId == null || savedKeywordRules.any { it.ruleId == draft.ruleId })
        } else {
            localModalState.showKeywordRuleEditor &&
                (
                    localModalState.editingKeywordRuleId == null ||
                        savedKeywordRules.any { it.ruleId == localModalState.editingKeywordRuleId }
                )
        }
    val editingKeywordRule =
        if (isSmartSortingManagedExternally) {
            smartSortingEditorState.keywordRuleEditor?.ruleId?.let { targetId ->
                savedKeywordRules.firstOrNull { it.ruleId == targetId }
            }
        } else {
            localModalState.editingKeywordRuleId?.let { targetId ->
                savedKeywordRules.firstOrNull { it.ruleId == targetId }
            }
        }
    val pendingDeleteMoveRule =
        (
            if (isSmartSortingManagedExternally) {
                smartSortingEditorState.pendingDeleteMoveRuleId
            } else {
                localModalState.pendingDeleteMoveRuleId
            }
        )?.let { targetId -> savedMoveRules.firstOrNull { it.ruleId == targetId } }
    val pendingDeleteKeywordRule =
        (
            if (isSmartSortingManagedExternally) {
                smartSortingEditorState.pendingDeleteKeywordRuleId
            } else {
                localModalState.pendingDeleteKeywordRuleId
            }
        )?.let { targetId -> savedKeywordRules.firstOrNull { it.ruleId == targetId } }
    val pendingDeleteFolder =
        (
            if (isSmartSortingManagedExternally) {
                smartSortingEditorState.pendingDeleteFolderId
            } else {
                localModalState.pendingDeleteFolderId
            }
        )?.let { targetId -> customFolders.firstOrNull { it.folderId == targetId } }

    if (isFolderEditorManagedExternally) {
        when (effectiveCustomFolderEditorState?.mode) {
            CustomFolderEditorMode.CREATE ->
                CreateCustomFolderDialog(
                    customFolders = customFolders,
                    onCreate = onCreateCustomFolder,
                    onCreateWithStyle = onCreateCustomFolderWithStyle,
                    onDismiss = {
                        if (isSmartSortingManagedExternally) {
                            smartSortingEditorActions.onDismissCustomFolderDialog()
                        } else {
                            onDismissCustomFolderDialog?.invoke()
                        }
                    },
                    isSaving = effectiveCustomFolderEditorState.isSaving,
                    errorMessage = effectiveCustomFolderEditorState.errorMessage,
                    onClearError = {
                        if (isSmartSortingManagedExternally) {
                            smartSortingEditorActions.onClearCustomFolderError()
                        } else {
                            onClearCustomFolderEditorError?.invoke()
                        }
                    },
                    draft = smartSortingEditorState?.customFolderDraft,
                    onDraftChange = smartSortingEditorActions?.onUpdateCustomFolderDraft,
                )
            CustomFolderEditorMode.EDIT -> {
                val targetFolder =
                    effectiveCustomFolderEditorState.targetFolder
                        ?: smartSortingEditorState?.customFolderTargetId?.let { targetId ->
                            customFolders.firstOrNull { it.folderId == targetId }
                        }
                if (targetFolder != null) {
                    RenameCustomFolderDialog(
                        folder = targetFolder,
                        customFolders = customFolders,
                        onRename = onRenameCustomFolder,
                        onUpdateFolder = onUpdateCustomFolder,
                        onDismiss = {
                            if (isSmartSortingManagedExternally) {
                                smartSortingEditorActions.onDismissCustomFolderDialog()
                            } else {
                                onDismissCustomFolderDialog?.invoke()
                            }
                        },
                        isSaving = effectiveCustomFolderEditorState.isSaving,
                        errorMessage = effectiveCustomFolderEditorState.errorMessage,
                        onClearError = {
                            if (isSmartSortingManagedExternally) {
                                smartSortingEditorActions.onClearCustomFolderError()
                            } else {
                                onClearCustomFolderEditorError?.invoke()
                            }
                        },
                        draft = smartSortingEditorState?.customFolderDraft,
                        onDraftChange = smartSortingEditorActions?.onUpdateCustomFolderDraft,
                    )
                }
            }
            null -> Unit
        }
    } else {
        if (localModalState.showCreateFolderDialog) {
            CreateCustomFolderDialog(
                customFolders = customFolders,
                onCreate = { trimmed ->
                    onCreateCustomFolder(trimmed)
                    localModalState.showCreateFolderDialog = false
                },
                onCreateWithStyle =
                    onCreateCustomFolderWithStyle?.let { handler ->
                        { trimmed, iconKey, accentColorKey ->
                            handler(trimmed, iconKey, accentColorKey)
                            localModalState.showCreateFolderDialog = false
                        }
                    },
                onDismiss = { localModalState.showCreateFolderDialog = false },
            )
        }

        val folderToRename =
            localModalState.renamingFolderId?.let { id -> customFolders.firstOrNull { it.folderId == id } }
        if (folderToRename != null) {
            RenameCustomFolderDialog(
                folder = folderToRename,
                customFolders = customFolders,
                onRename = { oldName, newName ->
                    onRenameCustomFolder(oldName, newName)
                    localModalState.renamingFolderId = null
                },
                onUpdateFolder =
                    onUpdateCustomFolder?.let { handler ->
                        { folderId, oldName, newName, iconKey, accentColorKey ->
                            handler(folderId, oldName, newName, iconKey, accentColorKey)
                            localModalState.renamingFolderId = null
                        }
                    },
                onDismiss = { localModalState.renamingFolderId = null },
            )
        }
    }

    if (moveRuleToEdit != null) {
        EditMoveRuleSheet(
            rule = moveRuleToEdit,
            customFolders = customFolders,
            onDismiss = {
                if (isSmartSortingManagedExternally) {
                    smartSortingEditorActions.onDismissMoveRuleEditor()
                } else {
                    localModalState.editingMoveRuleId = null
                }
            },
            onSave = { ruleId, category, scope, customFolder ->
                if (isSmartSortingManagedExternally) {
                    smartSortingEditorActions.onDismissMoveRuleEditor()
                } else {
                    localModalState.editingMoveRuleId = null
                }
                onUpdateMoveRule(ruleId, category, scope, customFolder)
            },
            draft = smartSortingEditorState?.moveRuleEditor,
            onDraftChange = smartSortingEditorActions?.onUpdateMoveRuleDraft,
        )
    }

    if (showKeywordRuleEditor) {
        KeywordRuleEditorSheet(
            editingRule = editingKeywordRule,
            customFolders = customFolders,
            onDismiss = {
                if (isSmartSortingManagedExternally) {
                    smartSortingEditorActions.onDismissKeywordRuleEditor()
                } else {
                    localModalState.showKeywordRuleEditor = false
                    localModalState.editingKeywordRuleId = null
                }
            },
            onSave = { ruleId, keyword, strategy, category, customFolder ->
                if (isSmartSortingManagedExternally) {
                    smartSortingEditorActions.onDismissKeywordRuleEditor()
                } else {
                    localModalState.showKeywordRuleEditor = false
                    localModalState.editingKeywordRuleId = null
                }
                onSaveKeywordRule(ruleId, keyword, strategy, category, customFolder)
            },
            draft = smartSortingEditorState?.keywordRuleEditor,
            onDraftChange = smartSortingEditorActions?.onUpdateKeywordRuleDraft,
        )
    }

    SmartSortingDeleteConfirmDialogs(
        pendingDeleteMoveRule = pendingDeleteMoveRule,
        pendingDeleteKeywordRule = pendingDeleteKeywordRule,
        pendingDeleteFolder = pendingDeleteFolder,
        onDismissMoveRule = {
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteMoveRule()
            } else {
                localModalState.pendingDeleteMoveRuleId = null
            }
        },
        onConfirmDeleteMoveRule = { rule ->
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteMoveRule()
            } else {
                localModalState.pendingDeleteMoveRuleId = null
            }
            onDeleteMoveRule(rule.ruleId)
        },
        onDismissKeywordRule = {
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteKeywordRule()
            } else {
                localModalState.pendingDeleteKeywordRuleId = null
            }
        },
        onConfirmDeleteKeywordRule = { kwRule ->
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteKeywordRule()
            } else {
                localModalState.pendingDeleteKeywordRuleId = null
            }
            onDeleteKeywordRule(kwRule.ruleId)
        },
        onDismissFolder = {
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteFolder()
            } else {
                localModalState.pendingDeleteFolderId = null
            }
        },
        onConfirmDeleteFolder = { folder ->
            if (isSmartSortingManagedExternally) {
                smartSortingEditorActions.onDismissDeleteFolder()
            } else {
                localModalState.pendingDeleteFolderId = null
            }
            onDeleteCustomFolder(folder.folderId, folder.displayName)
        },
    )
}

@Composable
@Suppress("LongParameterList")
private fun SmartSortingDeleteConfirmDialogs(
    pendingDeleteMoveRule: SavedMoveRuleSummary?,
    pendingDeleteKeywordRule: SavedKeywordRuleSummary?,
    pendingDeleteFolder: CustomFolderSummary?,
    onDismissMoveRule: () -> Unit,
    onConfirmDeleteMoveRule: (SavedMoveRuleSummary) -> Unit,
    onDismissKeywordRule: () -> Unit,
    onConfirmDeleteKeywordRule: (SavedKeywordRuleSummary) -> Unit,
    onDismissFolder: () -> Unit,
    onConfirmDeleteFolder: (CustomFolderSummary) -> Unit,
) {
    if (pendingDeleteMoveRule != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_smart_sorting_delete_rule_confirm_title),
            impactSummary =
                stringResource(
                    R.string.settings_smart_sorting_delete_rule_confirm_body,
                    pendingDeleteMoveRule.sender,
                ),
            confirmLabel = stringResource(R.string.settings_smart_sorting_delete_rule_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            dialogTestTag = SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_DISMISS_BUTTON,
            onConfirm = { onConfirmDeleteMoveRule(pendingDeleteMoveRule) },
            onDismiss = onDismissMoveRule,
        )
    }

    if (pendingDeleteKeywordRule != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_smart_sorting_delete_keyword_confirm_title),
            impactSummary =
                stringResource(
                    R.string.settings_smart_sorting_delete_keyword_confirm_body,
                    pendingDeleteKeywordRule.keyword,
                ),
            confirmLabel = stringResource(R.string.settings_smart_sorting_delete_keyword_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            dialogTestTag = SettingsTestTags.SETTINGS_DELETE_KEYWORD_RULE_CONFIRM_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_DELETE_KEYWORD_RULE_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_DELETE_KEYWORD_RULE_DISMISS_BUTTON,
            onConfirm = { onConfirmDeleteKeywordRule(pendingDeleteKeywordRule) },
            onDismiss = onDismissKeywordRule,
        )
    }

    if (pendingDeleteFolder != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_smart_sorting_delete_folder_confirm_title),
            impactSummary =
                stringResource(
                    R.string.settings_smart_sorting_delete_folder_confirm_body,
                    pendingDeleteFolder.displayName,
                ),
            confirmLabel = stringResource(R.string.settings_smart_sorting_delete_folder_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            dialogTestTag = SettingsTestTags.SETTINGS_DELETE_FOLDER_CONFIRM_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_DELETE_FOLDER_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_DELETE_FOLDER_DISMISS_BUTTON,
            onConfirm = { onConfirmDeleteFolder(pendingDeleteFolder) },
            onDismiss = onDismissFolder,
        )
    }
}
