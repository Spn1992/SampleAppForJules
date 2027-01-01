@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import androidx.lifecycle.SavedStateHandle
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory

/**
 * Persisted draft fields for the create/edit custom folder dialog.
 */
data class CustomFolderEditorDraft(
    val input: String = "",
    val selectedIconKey: String? = null,
    val selectedAccentColorKey: String? = null,
    val validationError: String? = null,
    val showDiscardConfirm: Boolean = false,
)

/**
 * Persisted draft fields for editing an existing scoped move rule.
 */
data class MoveRuleEditorDraft(
    val ruleId: String,
    val selectedCategory: SmsCategory,
    val selectedScope: RuleScope,
    val selectedCustomFolder: String? = null,
    val showDiscardConfirm: Boolean = false,
)

/**
 * Persisted draft fields for creating or editing a keyword sorting rule.
 */
data class KeywordRuleEditorDraft(
    val ruleId: String? = null,
    val keywordInput: String = "",
    val selectedStrategy: KeywordRuleMatchStrategy = KeywordRuleMatchStrategy.CONTAINS,
    val selectedCategory: SmsCategory = SmsCategory.PROMOTIONS,
    val selectedCustomFolder: String? = null,
    val showValidationError: Boolean = false,
    val showDiscardConfirm: Boolean = false,
)

/**
 * Unified SavedStateHandle-backed UI state for Smart Sorting modals, drafts, and delete prompts.
 */
data class SmartSortingEditorUiState(
    val isManagerExpanded: Boolean = false,
    val customFolderEditor: CustomFolderEditorState? = null,
    val customFolderTargetId: String? = null,
    val customFolderDraft: CustomFolderEditorDraft? = null,
    val moveRuleEditor: MoveRuleEditorDraft? = null,
    val keywordRuleEditor: KeywordRuleEditorDraft? = null,
    val pendingDeleteMoveRuleId: String? = null,
    val pendingDeleteKeywordRuleId: String? = null,
    val pendingDeleteFolderId: String? = null,
)

/**
 * Callback bundle connecting [SettingsSmartSortingCard] to [SettingsViewModel]'s
 * [SmartSortingEditorStateController].
 */
data class SmartSortingEditorActions(
    val onToggleExpanded: (Boolean) -> Unit,
    val onOpenCreateFolder: () -> Unit,
    val onOpenEditFolder: (CustomFolderSummary) -> Unit,
    val onUpdateCustomFolderDraft: (CustomFolderEditorDraft) -> Unit,
    val onDismissCustomFolderDialog: () -> Unit,
    val onClearCustomFolderError: () -> Unit,
    val onOpenEditMoveRule: (SavedMoveRuleSummary) -> Unit,
    val onUpdateMoveRuleDraft: (MoveRuleEditorDraft) -> Unit,
    val onDismissMoveRuleEditor: () -> Unit,
    val onOpenCreateKeywordRule: () -> Unit,
    val onOpenEditKeywordRule: (SavedKeywordRuleSummary) -> Unit,
    val onUpdateKeywordRuleDraft: (KeywordRuleEditorDraft) -> Unit,
    val onDismissKeywordRuleEditor: () -> Unit,
    val onRequestDeleteMoveRule: (String) -> Unit,
    val onDismissDeleteMoveRule: () -> Unit,
    val onRequestDeleteKeywordRule: (String) -> Unit,
    val onDismissDeleteKeywordRule: () -> Unit,
    val onRequestDeleteFolder: (String) -> Unit,
    val onDismissDeleteFolder: () -> Unit,
)

internal object SmartSortingSavedStateCodec {
    private const val KEY_MANAGER_EXPANDED = "smart_sorting_manager_expanded"

    private const val KEY_FOLDER_MODE = "smart_sorting_folder_mode"
    private const val KEY_FOLDER_TARGET_ID = "smart_sorting_folder_target_id"
    private const val KEY_FOLDER_INPUT = "smart_sorting_folder_input"
    private const val KEY_FOLDER_ICON_KEY = "smart_sorting_folder_icon_key"
    private const val KEY_FOLDER_ACCENT_KEY = "smart_sorting_folder_accent_key"
    private const val KEY_FOLDER_VALIDATION_ERROR = "smart_sorting_folder_validation_error"
    private const val KEY_FOLDER_ERROR_MESSAGE = "smart_sorting_folder_error_message"
    private const val KEY_FOLDER_DISCARD_CONFIRM = "smart_sorting_folder_discard_confirm"

    private const val KEY_MOVE_RULE_ID = "smart_sorting_move_rule_id"
    private const val KEY_MOVE_RULE_CATEGORY = "smart_sorting_move_rule_category"
    private const val KEY_MOVE_RULE_SCOPE = "smart_sorting_move_rule_scope"
    private const val KEY_MOVE_RULE_CUSTOM_FOLDER = "smart_sorting_move_rule_custom_folder"
    private const val KEY_MOVE_RULE_DISCARD_CONFIRM = "smart_sorting_move_rule_discard_confirm"

    private const val KEY_KEYWORD_EDITOR_OPEN = "smart_sorting_keyword_editor_open"
    private const val KEY_KEYWORD_RULE_ID = "smart_sorting_keyword_rule_id"
    private const val KEY_KEYWORD_INPUT = "smart_sorting_keyword_input"
    private const val KEY_KEYWORD_STRATEGY = "smart_sorting_keyword_strategy"
    private const val KEY_KEYWORD_CATEGORY = "smart_sorting_keyword_category"
    private const val KEY_KEYWORD_CUSTOM_FOLDER = "smart_sorting_keyword_custom_folder"
    private const val KEY_KEYWORD_VALIDATION_ERROR = "smart_sorting_keyword_validation_error"
    private const val KEY_KEYWORD_DISCARD_CONFIRM = "smart_sorting_keyword_discard_confirm"

    private const val KEY_DELETE_MOVE_RULE_ID = "smart_sorting_delete_move_rule_id"
    private const val KEY_DELETE_KEYWORD_RULE_ID = "smart_sorting_delete_keyword_rule_id"
    private const val KEY_DELETE_FOLDER_ID = "smart_sorting_delete_folder_id"

    fun restore(savedStateHandle: SavedStateHandle): SmartSortingEditorUiState {
        val (customFolderEditor, folderTargetId, customFolderDraft) = restoreFolderState(savedStateHandle)
        return SmartSortingEditorUiState(
            isManagerExpanded = savedStateHandle.get<Boolean>(KEY_MANAGER_EXPANDED) ?: false,
            customFolderEditor = customFolderEditor,
            customFolderTargetId = folderTargetId,
            customFolderDraft = customFolderDraft,
            moveRuleEditor = restoreMoveRuleDraft(savedStateHandle),
            keywordRuleEditor = restoreKeywordRuleDraft(savedStateHandle),
            pendingDeleteMoveRuleId =
                savedStateHandle.get<String>(KEY_DELETE_MOVE_RULE_ID)?.takeIf { it.isNotBlank() },
            pendingDeleteKeywordRuleId =
                savedStateHandle.get<String>(KEY_DELETE_KEYWORD_RULE_ID)?.takeIf { it.isNotBlank() },
            pendingDeleteFolderId =
                savedStateHandle.get<String>(KEY_DELETE_FOLDER_ID)?.takeIf { it.isNotBlank() },
        )
    }

    fun save(
        savedStateHandle: SavedStateHandle,
        state: SmartSortingEditorUiState,
    ) {
        savedStateHandle[KEY_MANAGER_EXPANDED] = state.isManagerExpanded
        saveFolderState(savedStateHandle, state)
        saveMoveRuleDraft(savedStateHandle, state.moveRuleEditor)
        saveKeywordRuleDraft(savedStateHandle, state.keywordRuleEditor)
        putOrRemoveString(savedStateHandle, KEY_DELETE_MOVE_RULE_ID, state.pendingDeleteMoveRuleId)
        putOrRemoveString(savedStateHandle, KEY_DELETE_KEYWORD_RULE_ID, state.pendingDeleteKeywordRuleId)
        putOrRemoveString(savedStateHandle, KEY_DELETE_FOLDER_ID, state.pendingDeleteFolderId)
    }

    private fun restoreFolderState(
        savedStateHandle: SavedStateHandle,
    ): Triple<CustomFolderEditorState?, String?, CustomFolderEditorDraft?> {
        val folderMode =
            savedStateHandle
                .get<String>(KEY_FOLDER_MODE)
                ?.let { raw -> CustomFolderEditorMode.entries.firstOrNull { it.name == raw } }
        val folderTargetId = savedStateHandle.get<String>(KEY_FOLDER_TARGET_ID)?.takeIf { it.isNotBlank() }
        val validFolderMode =
            when (folderMode) {
                CustomFolderEditorMode.CREATE -> folderMode
                CustomFolderEditorMode.EDIT -> folderMode.takeIf { folderTargetId != null }
                null -> null
            } ?: return Triple(null, null, null)

        val editor =
            CustomFolderEditorState(
                mode = validFolderMode,
                targetFolder = null,
                isSaving = false,
                errorMessage = savedStateHandle.get<String>(KEY_FOLDER_ERROR_MESSAGE)?.takeIf { it.isNotBlank() },
            )
        val draft =
            CustomFolderEditorDraft(
                input = savedStateHandle.get<String>(KEY_FOLDER_INPUT).orEmpty(),
                selectedIconKey = savedStateHandle.get<String>(KEY_FOLDER_ICON_KEY)?.takeIf { it.isNotBlank() },
                selectedAccentColorKey =
                    savedStateHandle.get<String>(KEY_FOLDER_ACCENT_KEY)?.takeIf { it.isNotBlank() },
                validationError =
                    savedStateHandle.get<String>(KEY_FOLDER_VALIDATION_ERROR)?.takeIf { it.isNotBlank() },
                showDiscardConfirm = savedStateHandle.get<Boolean>(KEY_FOLDER_DISCARD_CONFIRM) ?: false,
            )
        val resolvedTargetId = if (validFolderMode == CustomFolderEditorMode.EDIT) folderTargetId else null
        return Triple(editor, resolvedTargetId, draft)
    }

    private fun restoreMoveRuleDraft(savedStateHandle: SavedStateHandle): MoveRuleEditorDraft? {
        val moveRuleId = savedStateHandle.get<String>(KEY_MOVE_RULE_ID)?.takeIf { it.isNotBlank() } ?: return null
        return MoveRuleEditorDraft(
            ruleId = moveRuleId,
            selectedCategory =
                parseEnum(
                    savedStateHandle.get<String>(KEY_MOVE_RULE_CATEGORY),
                    SmsCategory.entries,
                    SmsCategory.PERSONAL,
                ),
            selectedScope =
                parseEnum(
                    savedStateHandle.get<String>(KEY_MOVE_RULE_SCOPE),
                    RuleScope.entries,
                    RuleScope.SIMILAR_MESSAGES,
                ),
            selectedCustomFolder =
                savedStateHandle.get<String>(KEY_MOVE_RULE_CUSTOM_FOLDER)?.takeIf { it.isNotBlank() },
            showDiscardConfirm = savedStateHandle.get<Boolean>(KEY_MOVE_RULE_DISCARD_CONFIRM) ?: false,
        )
    }

    private fun restoreKeywordRuleDraft(savedStateHandle: SavedStateHandle): KeywordRuleEditorDraft? {
        val keywordEditorOpen = savedStateHandle.get<Boolean>(KEY_KEYWORD_EDITOR_OPEN) ?: false
        if (!keywordEditorOpen) return null
        return KeywordRuleEditorDraft(
            ruleId = savedStateHandle.get<String>(KEY_KEYWORD_RULE_ID)?.takeIf { it.isNotBlank() },
            keywordInput = savedStateHandle.get<String>(KEY_KEYWORD_INPUT).orEmpty(),
            selectedStrategy =
                parseEnum(
                    savedStateHandle.get<String>(KEY_KEYWORD_STRATEGY),
                    KeywordRuleMatchStrategy.entries,
                    KeywordRuleMatchStrategy.CONTAINS,
                ),
            selectedCategory =
                parseEnum(
                    savedStateHandle.get<String>(KEY_KEYWORD_CATEGORY),
                    SmsCategory.entries,
                    SmsCategory.PROMOTIONS,
                ),
            selectedCustomFolder =
                savedStateHandle.get<String>(KEY_KEYWORD_CUSTOM_FOLDER)?.takeIf { it.isNotBlank() },
            showValidationError = savedStateHandle.get<Boolean>(KEY_KEYWORD_VALIDATION_ERROR) ?: false,
            showDiscardConfirm = savedStateHandle.get<Boolean>(KEY_KEYWORD_DISCARD_CONFIRM) ?: false,
        )
    }

    private fun saveFolderState(
        savedStateHandle: SavedStateHandle,
        state: SmartSortingEditorUiState,
    ) {
        val folderEditor = state.customFolderEditor
        val folderDraft = state.customFolderDraft
        if (folderEditor == null) {
            savedStateHandle.remove<String>(KEY_FOLDER_MODE)
            savedStateHandle.remove<String>(KEY_FOLDER_TARGET_ID)
            savedStateHandle.remove<String>(KEY_FOLDER_INPUT)
            savedStateHandle.remove<String>(KEY_FOLDER_ICON_KEY)
            savedStateHandle.remove<String>(KEY_FOLDER_ACCENT_KEY)
            savedStateHandle.remove<String>(KEY_FOLDER_VALIDATION_ERROR)
            savedStateHandle.remove<String>(KEY_FOLDER_ERROR_MESSAGE)
            savedStateHandle.remove<Boolean>(KEY_FOLDER_DISCARD_CONFIRM)
        } else {
            savedStateHandle[KEY_FOLDER_MODE] = folderEditor.mode.name
            putOrRemoveString(
                savedStateHandle,
                KEY_FOLDER_TARGET_ID,
                if (folderEditor.mode == CustomFolderEditorMode.EDIT) {
                    state.customFolderTargetId ?: folderEditor.targetFolder?.folderId
                } else {
                    null
                },
            )
            savedStateHandle[KEY_FOLDER_INPUT] = folderDraft?.input.orEmpty()
            putOrRemoveString(savedStateHandle, KEY_FOLDER_ICON_KEY, folderDraft?.selectedIconKey)
            putOrRemoveString(savedStateHandle, KEY_FOLDER_ACCENT_KEY, folderDraft?.selectedAccentColorKey)
            putOrRemoveString(savedStateHandle, KEY_FOLDER_VALIDATION_ERROR, folderDraft?.validationError)
            putOrRemoveString(savedStateHandle, KEY_FOLDER_ERROR_MESSAGE, folderEditor.errorMessage)
            savedStateHandle[KEY_FOLDER_DISCARD_CONFIRM] = folderDraft?.showDiscardConfirm ?: false
        }
    }

    private fun saveMoveRuleDraft(
        savedStateHandle: SavedStateHandle,
        moveDraft: MoveRuleEditorDraft?,
    ) {
        if (moveDraft == null) {
            savedStateHandle.remove<String>(KEY_MOVE_RULE_ID)
            savedStateHandle.remove<String>(KEY_MOVE_RULE_CATEGORY)
            savedStateHandle.remove<String>(KEY_MOVE_RULE_SCOPE)
            savedStateHandle.remove<String>(KEY_MOVE_RULE_CUSTOM_FOLDER)
            savedStateHandle.remove<Boolean>(KEY_MOVE_RULE_DISCARD_CONFIRM)
        } else {
            savedStateHandle[KEY_MOVE_RULE_ID] = moveDraft.ruleId
            savedStateHandle[KEY_MOVE_RULE_CATEGORY] = moveDraft.selectedCategory.name
            savedStateHandle[KEY_MOVE_RULE_SCOPE] = moveDraft.selectedScope.name
            putOrRemoveString(savedStateHandle, KEY_MOVE_RULE_CUSTOM_FOLDER, moveDraft.selectedCustomFolder)
            savedStateHandle[KEY_MOVE_RULE_DISCARD_CONFIRM] = moveDraft.showDiscardConfirm
        }
    }

    private fun saveKeywordRuleDraft(
        savedStateHandle: SavedStateHandle,
        keywordDraft: KeywordRuleEditorDraft?,
    ) {
        if (keywordDraft == null) {
            savedStateHandle.remove<Boolean>(KEY_KEYWORD_EDITOR_OPEN)
            savedStateHandle.remove<String>(KEY_KEYWORD_RULE_ID)
            savedStateHandle.remove<String>(KEY_KEYWORD_INPUT)
            savedStateHandle.remove<String>(KEY_KEYWORD_STRATEGY)
            savedStateHandle.remove<String>(KEY_KEYWORD_CATEGORY)
            savedStateHandle.remove<String>(KEY_KEYWORD_CUSTOM_FOLDER)
            savedStateHandle.remove<Boolean>(KEY_KEYWORD_VALIDATION_ERROR)
            savedStateHandle.remove<Boolean>(KEY_KEYWORD_DISCARD_CONFIRM)
        } else {
            savedStateHandle[KEY_KEYWORD_EDITOR_OPEN] = true
            putOrRemoveString(savedStateHandle, KEY_KEYWORD_RULE_ID, keywordDraft.ruleId)
            savedStateHandle[KEY_KEYWORD_INPUT] = keywordDraft.keywordInput
            savedStateHandle[KEY_KEYWORD_STRATEGY] = keywordDraft.selectedStrategy.name
            savedStateHandle[KEY_KEYWORD_CATEGORY] = keywordDraft.selectedCategory.name
            putOrRemoveString(savedStateHandle, KEY_KEYWORD_CUSTOM_FOLDER, keywordDraft.selectedCustomFolder)
            savedStateHandle[KEY_KEYWORD_VALIDATION_ERROR] = keywordDraft.showValidationError
            savedStateHandle[KEY_KEYWORD_DISCARD_CONFIRM] = keywordDraft.showDiscardConfirm
        }
    }

    private fun <T : Enum<T>> parseEnum(
        raw: String?,
        entries: List<T>,
        fallback: T,
    ): T = raw?.let { value -> entries.firstOrNull { it.name == value } } ?: fallback

    private fun putOrRemoveString(
        savedStateHandle: SavedStateHandle,
        key: String,
        value: String?,
    ) {
        if (value.isNullOrBlank()) {
            savedStateHandle.remove<String>(key)
        } else {
            savedStateHandle[key] = value
        }
    }
}

internal class SmartSortingEditorStateController(
    private val savedStateHandle: SavedStateHandle,
) {
    private var currentState: SmartSortingEditorUiState = SmartSortingSavedStateCodec.restore(savedStateHandle)

    val state: SmartSortingEditorUiState
        get() = currentState

    fun setManagerExpanded(expanded: Boolean): SmartSortingEditorUiState = updateState { it.copy(isManagerExpanded = expanded) }

    fun openCreateCustomFolder(): SmartSortingEditorUiState =
        updateState {
            it.copy(
                customFolderEditor = CustomFolderEditorState(mode = CustomFolderEditorMode.CREATE),
                customFolderTargetId = null,
                customFolderDraft = CustomFolderEditorDraft(),
            )
        }

    fun openEditCustomFolder(folder: CustomFolderSummary): SmartSortingEditorUiState =
        updateState { current ->
            val resolvedIcon = CustomFolderPalette.resolveIcon(folder.iconKey)?.key
            val resolvedAccent = CustomFolderPalette.resolveAccentColor(folder.accentColorKey)?.key
            val isSameTarget =
                current.customFolderEditor?.mode == CustomFolderEditorMode.EDIT &&
                    current.customFolderTargetId == folder.folderId &&
                    current.customFolderDraft != null
            val nextDraft =
                if (isSameTarget) {
                    current.customFolderDraft
                } else {
                    CustomFolderEditorDraft(
                        input = folder.displayName,
                        selectedIconKey = resolvedIcon,
                        selectedAccentColorKey = resolvedAccent,
                    )
                }
            current.copy(
                customFolderEditor =
                    CustomFolderEditorState(
                        mode = CustomFolderEditorMode.EDIT,
                        targetFolder = folder,
                        isSaving = false,
                        errorMessage = if (isSameTarget) current.customFolderEditor.errorMessage else null,
                    ),
                customFolderTargetId = folder.folderId,
                customFolderDraft = nextDraft,
            )
        }

    fun updateCustomFolderDraft(draft: CustomFolderEditorDraft): SmartSortingEditorUiState =
        updateState { current ->
            if (current.customFolderEditor == null) {
                current
            } else {
                current.copy(customFolderDraft = draft)
            }
        }

    fun markCustomFolderSaving(): SmartSortingEditorUiState =
        updateState { current ->
            val editor = current.customFolderEditor ?: return@updateState current
            current.copy(customFolderEditor = editor.copy(isSaving = true, errorMessage = null))
        }

    fun setCustomFolderSaveResultError(errorMessage: String?): SmartSortingEditorUiState =
        updateState { current ->
            val editor = current.customFolderEditor ?: return@updateState current
            current.copy(customFolderEditor = editor.copy(isSaving = false, errorMessage = errorMessage))
        }

    fun clearCustomFolderError(): SmartSortingEditorUiState =
        updateState { current ->
            val editor = current.customFolderEditor ?: return@updateState current
            val nextDraft = current.customFolderDraft?.copy(validationError = null)
            if (editor.errorMessage == null && current.customFolderDraft?.validationError == null) {
                current
            } else {
                current.copy(
                    customFolderEditor = editor.copy(errorMessage = null),
                    customFolderDraft = nextDraft,
                )
            }
        }

    fun dismissCustomFolderDialog(force: Boolean = false): SmartSortingEditorUiState =
        updateState { current ->
            if (!force && current.customFolderEditor?.isSaving == true) {
                current
            } else {
                current.copy(
                    customFolderEditor = null,
                    customFolderTargetId = null,
                    customFolderDraft = null,
                )
            }
        }

    fun openEditMoveRule(rule: SavedMoveRuleSummary): SmartSortingEditorUiState =
        updateState { current ->
            if (current.moveRuleEditor?.ruleId == rule.ruleId) {
                current
            } else {
                current.copy(
                    moveRuleEditor =
                        MoveRuleEditorDraft(
                            ruleId = rule.ruleId,
                            selectedCategory = rule.destinationCategory,
                            selectedScope = rule.scope,
                            selectedCustomFolder = rule.customFolderName,
                            showDiscardConfirm = false,
                        ),
                )
            }
        }

    fun updateMoveRuleDraft(draft: MoveRuleEditorDraft): SmartSortingEditorUiState =
        updateState { current ->
            if (current.moveRuleEditor?.ruleId != draft.ruleId) {
                current
            } else {
                current.copy(moveRuleEditor = draft)
            }
        }

    fun dismissMoveRuleEditor(): SmartSortingEditorUiState = updateState { it.copy(moveRuleEditor = null) }

    fun openCreateKeywordRule(): SmartSortingEditorUiState =
        updateState {
            it.copy(keywordRuleEditor = KeywordRuleEditorDraft())
        }

    fun openEditKeywordRule(rule: SavedKeywordRuleSummary): SmartSortingEditorUiState =
        updateState { current ->
            if (current.keywordRuleEditor?.ruleId == rule.ruleId) {
                current
            } else {
                current.copy(
                    keywordRuleEditor =
                        KeywordRuleEditorDraft(
                            ruleId = rule.ruleId,
                            keywordInput = rule.keyword,
                            selectedStrategy = rule.matchStrategy,
                            selectedCategory = rule.destinationCategory,
                            selectedCustomFolder = rule.customFolderName,
                            showValidationError = false,
                            showDiscardConfirm = false,
                        ),
                )
            }
        }

    fun updateKeywordRuleDraft(draft: KeywordRuleEditorDraft): SmartSortingEditorUiState =
        updateState { current ->
            if (current.keywordRuleEditor == null) {
                current
            } else {
                current.copy(keywordRuleEditor = draft)
            }
        }

    fun dismissKeywordRuleEditor(): SmartSortingEditorUiState = updateState { it.copy(keywordRuleEditor = null) }

    fun requestDeleteMoveRule(ruleId: String): SmartSortingEditorUiState = updateState { it.copy(pendingDeleteMoveRuleId = ruleId) }

    fun dismissDeleteMoveRule(): SmartSortingEditorUiState = updateState { it.copy(pendingDeleteMoveRuleId = null) }

    fun requestDeleteKeywordRule(ruleId: String): SmartSortingEditorUiState = updateState { it.copy(pendingDeleteKeywordRuleId = ruleId) }

    fun dismissDeleteKeywordRule(): SmartSortingEditorUiState = updateState { it.copy(pendingDeleteKeywordRuleId = null) }

    fun requestDeleteFolder(folderId: String): SmartSortingEditorUiState = updateState { it.copy(pendingDeleteFolderId = folderId) }

    fun dismissDeleteFolder(): SmartSortingEditorUiState = updateState { it.copy(pendingDeleteFolderId = null) }

    fun reconcileMoveRules(rules: List<SavedMoveRuleSummary>): SmartSortingEditorUiState =
        updateState { current ->
            val ruleIds = rules.mapTo(HashSet(rules.size)) { it.ruleId }
            val nextMoveEditor = current.moveRuleEditor?.takeIf { it.ruleId in ruleIds }
            val nextPendingDelete = current.pendingDeleteMoveRuleId?.takeIf { it in ruleIds }
            if (nextMoveEditor == current.moveRuleEditor && nextPendingDelete == current.pendingDeleteMoveRuleId) {
                current
            } else {
                current.copy(
                    moveRuleEditor = nextMoveEditor,
                    pendingDeleteMoveRuleId = nextPendingDelete,
                )
            }
        }

    fun reconcileKeywordRules(rules: List<SavedKeywordRuleSummary>): SmartSortingEditorUiState =
        updateState { current ->
            val ruleIds = rules.mapTo(HashSet(rules.size)) { it.ruleId }
            val nextKeywordEditor =
                current.keywordRuleEditor?.takeIf { draft ->
                    draft.ruleId == null || draft.ruleId in ruleIds
                }
            val nextPendingDelete = current.pendingDeleteKeywordRuleId?.takeIf { it in ruleIds }
            if (nextKeywordEditor == current.keywordRuleEditor &&
                nextPendingDelete == current.pendingDeleteKeywordRuleId
            ) {
                current
            } else {
                current.copy(
                    keywordRuleEditor = nextKeywordEditor,
                    pendingDeleteKeywordRuleId = nextPendingDelete,
                )
            }
        }

    fun reconcileCustomFolders(folders: List<CustomFolderSummary>): SmartSortingEditorUiState =
        updateState { current ->
            val foldersById = folders.associateBy { it.folderId }
            val nextPendingDelete = current.pendingDeleteFolderId?.takeIf { it in foldersById }
            val currentEditor = current.customFolderEditor
            val (nextEditor, nextTargetId, nextDraft) =
                if (currentEditor?.mode == CustomFolderEditorMode.EDIT) {
                    val targetId = current.customFolderTargetId ?: currentEditor.targetFolder?.folderId
                    val resolvedFolder = targetId?.let { foldersById[it] }
                    if (resolvedFolder == null) {
                        Triple(null, null, null)
                    } else {
                        Triple(
                            currentEditor.copy(targetFolder = resolvedFolder),
                            resolvedFolder.folderId,
                            current.customFolderDraft,
                        )
                    }
                } else {
                    Triple(currentEditor, current.customFolderTargetId, current.customFolderDraft)
                }
            val editorUnchanged =
                nextEditor == current.customFolderEditor &&
                    nextTargetId == current.customFolderTargetId &&
                    nextDraft == current.customFolderDraft
            if (editorUnchanged && nextPendingDelete == current.pendingDeleteFolderId) {
                current
            } else {
                current.copy(
                    customFolderEditor = nextEditor,
                    customFolderTargetId = nextTargetId,
                    customFolderDraft = nextDraft,
                    pendingDeleteFolderId = nextPendingDelete,
                )
            }
        }

    private fun updateState(transform: (SmartSortingEditorUiState) -> SmartSortingEditorUiState): SmartSortingEditorUiState {
        val next = transform(currentState)
        if (next != currentState) {
            currentState = next
            SmartSortingSavedStateCodec.save(savedStateHandle, next)
        }
        return currentState
    }
}
