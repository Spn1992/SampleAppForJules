package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderOptionChip
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthOrchestrator
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object SettingsWaveAm1TestTags {
    const val MMS_AUTO_DOWNLOAD_CARD = "settings_mms_auto_download_card"
    const val MMS_AUTO_DOWNLOAD_SWITCH = "settings_mms_auto_download_switch"
    const val MMS_AUTO_DOWNLOAD_ROAMING_SWITCH = "settings_mms_auto_download_roaming_switch"
    const val GROUP_MMS_DEFAULT_SWITCH = "settings_group_mms_default_switch"
    const val ADD_KEYWORD_RULE_BUTTON = "settings_add_keyword_rule_button"
    const val KEYWORD_RULE_EDITOR_SHEET = "settings_keyword_rule_editor_sheet"
    const val KEYWORD_RULE_INPUT = "settings_keyword_rule_input"
    const val KEYWORD_RULE_VALIDATION_ERROR = "settings_keyword_rule_validation_error"
    const val KEYWORD_RULE_SAVE_BUTTON = "settings_keyword_rule_save_button"
    const val KEYWORD_RULE_CANCEL_BUTTON = "settings_keyword_rule_cancel_button"
    const val KEYWORD_RULE_DISCARD_DIALOG = "settings_keyword_rule_discard_dialog"
    const val KEYWORD_RULE_DISCARD_CONFIRM_BUTTON = "settings_keyword_rule_discard_confirm_button"
    const val KEYWORD_RULE_DISCARD_KEEP_BUTTON = "settings_keyword_rule_discard_keep_button"
    const val EDIT_MOVE_RULE_SHEET = "settings_edit_move_rule_sheet"
    const val EDIT_MOVE_RULE_SAVE_BUTTON = "settings_edit_move_rule_save_button"
    const val EDIT_MOVE_RULE_CANCEL_BUTTON = "settings_edit_move_rule_cancel_button"
    const val EDIT_MOVE_RULE_DISCARD_DIALOG = "settings_edit_move_rule_discard_dialog"
    const val EDIT_MOVE_RULE_DISCARD_CONFIRM_BUTTON = "settings_edit_move_rule_discard_confirm_button"
    const val EDIT_MOVE_RULE_DISCARD_KEEP_BUTTON = "settings_edit_move_rule_discard_keep_button"
    const val ERASE_ALL_PIN_SHEET_OVERLAY = "settings_erase_all_pin_sheet_overlay"

    fun editMoveRuleButton(ruleId: String): String = "settings_edit_move_rule_$ruleId"

    fun editKeywordRuleButton(ruleId: String): String = "settings_edit_keyword_rule_$ruleId"

    fun toggleKeywordRuleSwitch(ruleId: String): String = "settings_toggle_keyword_rule_$ruleId"

    fun deleteKeywordRuleButton(ruleId: String): String = "settings_delete_keyword_rule_$ruleId"

    fun keywordMatchModeOption(strategy: KeywordRuleMatchStrategy): String = "settings_keyword_match_mode_${strategy.name.lowercase()}"

    fun ruleDestinationOption(category: SmsCategory): String = "settings_rule_destination_${category.name.lowercase()}"

    fun ruleScopeOption(scope: RuleScope): String = "settings_rule_scope_${scope.name.lowercase()}"
}

private val EDITABLE_RULE_CATEGORIES =
    listOf(
        SmsCategory.PERSONAL,
        SmsCategory.TRANSACTIONS,
        SmsCategory.PROMOTIONS,
    )

private val EDITABLE_MOVE_RULE_SCOPES =
    listOf(
        RuleScope.SIMILAR_MESSAGES,
        RuleScope.ALL_NON_OTP,
    )

@Composable
internal fun SettingsMmsAutoDownloadCard(
    autoDownloadMms: Boolean,
    autoDownloadMmsWhenRoaming: Boolean,
    onToggleAutoDownloadMms: (Boolean) -> Unit,
    onToggleAutoDownloadMmsWhenRoaming: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    groupMmsDefaultEnabled: Boolean = MmsAutoDownloadPreferencesStore.DEFAULT_GROUP_MMS_ENABLED,
    onToggleGroupMmsDefault: (Boolean) -> Unit = {},
) {
    val autoDownloadSwitchCd = stringResource(R.string.settings_mms_auto_download_switch_cd)
    val roamingSwitchCd = stringResource(R.string.settings_mms_auto_download_roaming_switch_cd)
    val groupMmsSwitchCd = stringResource(R.string.settings_group_mms_default_switch_cd)
    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.settings_mms_card_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_mms_card_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SettingsToggleRow(
                title = stringResource(R.string.settings_mms_auto_download_title),
                subtitle = stringResource(R.string.settings_mms_auto_download_subtitle),
                checked = autoDownloadMms,
                onCheckedChange = onToggleAutoDownloadMms,
                modifier =
                    Modifier
                        .testTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_SWITCH)
                        .semantics { contentDescription = autoDownloadSwitchCd },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SettingsToggleRow(
                title = stringResource(R.string.settings_mms_auto_download_roaming_title),
                subtitle =
                    if (autoDownloadMms) {
                        stringResource(R.string.settings_mms_auto_download_roaming_subtitle)
                    } else {
                        stringResource(R.string.settings_mms_auto_download_roaming_disabled_hint)
                    },
                checked = autoDownloadMms && autoDownloadMmsWhenRoaming,
                onCheckedChange = onToggleAutoDownloadMmsWhenRoaming,
                enabled = autoDownloadMms,
                modifier =
                    Modifier
                        .testTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_ROAMING_SWITCH)
                        .semantics { contentDescription = roamingSwitchCd },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SettingsToggleRow(
                title = stringResource(R.string.settings_group_mms_default_title),
                subtitle =
                    if (groupMmsDefaultEnabled) {
                        stringResource(R.string.settings_group_mms_default_enabled_subtitle)
                    } else {
                        stringResource(R.string.settings_group_mms_default_disabled_subtitle)
                    },
                checked = groupMmsDefaultEnabled,
                onCheckedChange = onToggleGroupMmsDefault,
                modifier =
                    Modifier
                        .testTag(SettingsWaveAm1TestTags.GROUP_MMS_DEFAULT_SWITCH)
                        .semantics { contentDescription = groupMmsSwitchCd },
            )
        }
    }
}

@Composable
@Suppress("LongParameterList", "CyclomaticComplexMethod")
internal fun KeywordRuleEditorSheet(
    editingRule: SavedKeywordRuleSummary?,
    customFolders: List<CustomFolderSummary>,
    onDismiss: () -> Unit,
    onSave: (
        ruleId: String?,
        keyword: String,
        matchStrategy: KeywordRuleMatchStrategy,
        destinationCategory: SmsCategory,
        customFolderName: String?,
    ) -> Unit,
    draft: KeywordRuleEditorDraft? = null,
    onDraftChange: ((KeywordRuleEditorDraft) -> Unit)? = null,
) {
    val resetKey = editingRule?.ruleId ?: "new_keyword_rule"
    val initialKeyword = editingRule?.keyword.orEmpty()
    val initialStrategy = editingRule?.matchStrategy ?: KeywordRuleMatchStrategy.CONTAINS
    val initialCategory = editingRule?.destinationCategory ?: SmsCategory.PROMOTIONS
    val initialCustomFolder = editingRule?.customFolderName

    var localKeywordInput by rememberSaveable(resetKey) { mutableStateOf(initialKeyword) }
    var localSelectedStrategyName by rememberSaveable(resetKey) { mutableStateOf(initialStrategy.name) }
    var localSelectedCategoryName by rememberSaveable(resetKey) { mutableStateOf(initialCategory.name) }
    var localSelectedCustomFolder by rememberSaveable(resetKey) { mutableStateOf(initialCustomFolder) }
    var localShowValidationError by rememberSaveable(resetKey) { mutableStateOf(false) }
    var localShowDiscardConfirm by rememberSaveable(resetKey) { mutableStateOf(false) }

    val keywordInput = draft?.keywordInput ?: localKeywordInput
    val selectedStrategy =
        draft?.selectedStrategy
            ?: KeywordRuleMatchStrategy.entries.firstOrNull { it.name == localSelectedStrategyName }
            ?: initialStrategy
    val selectedCategory =
        draft?.selectedCategory
            ?: SmsCategory.entries.firstOrNull { it.name == localSelectedCategoryName }
            ?: initialCategory
    val selectedCustomFolder = if (draft != null) draft.selectedCustomFolder else localSelectedCustomFolder
    val showValidationError = draft?.showValidationError ?: localShowValidationError
    val showDiscardConfirm = draft?.showDiscardConfirm ?: localShowDiscardConfirm

    fun updateDraft(
        nextKeywordInput: String = keywordInput,
        nextStrategy: KeywordRuleMatchStrategy = selectedStrategy,
        nextCategory: SmsCategory = selectedCategory,
        nextCustomFolder: String? = selectedCustomFolder,
        nextShowValidationError: Boolean = showValidationError,
        nextShowDiscardConfirm: Boolean = showDiscardConfirm,
    ) {
        if (draft != null && onDraftChange != null) {
            onDraftChange(
                KeywordRuleEditorDraft(
                    ruleId = draft.ruleId,
                    keywordInput = nextKeywordInput,
                    selectedStrategy = nextStrategy,
                    selectedCategory = nextCategory,
                    selectedCustomFolder = nextCustomFolder,
                    showValidationError = nextShowValidationError,
                    showDiscardConfirm = nextShowDiscardConfirm,
                ),
            )
        } else {
            localKeywordInput = nextKeywordInput
            localSelectedStrategyName = nextStrategy.name
            localSelectedCategoryName = nextCategory.name
            localSelectedCustomFolder = nextCustomFolder
            localShowValidationError = nextShowValidationError
            localShowDiscardConfirm = nextShowDiscardConfirm
        }
    }

    val hasUnsavedChanges =
        keywordInput != initialKeyword ||
            selectedStrategy != initialStrategy ||
            selectedCategory != initialCategory ||
            selectedCustomFolder != initialCustomFolder

    DiscardGuardedRuleEditorSheet(
        resetKey = resetKey,
        title =
            if (editingRule == null) {
                stringResource(R.string.settings_keyword_rule_create_title)
            } else {
                stringResource(R.string.settings_keyword_rule_edit_title)
            },
        hasUnsavedChanges = hasUnsavedChanges,
        testTags =
            RuleEditorSheetTestTags(
                sheet = SettingsWaveAm1TestTags.KEYWORD_RULE_EDITOR_SHEET,
                cancelButton = SettingsWaveAm1TestTags.KEYWORD_RULE_CANCEL_BUTTON,
                saveButton = SettingsWaveAm1TestTags.KEYWORD_RULE_SAVE_BUTTON,
                discardDialog = SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_DIALOG,
                discardConfirmButton = SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_CONFIRM_BUTTON,
                discardKeepButton = SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_KEEP_BUTTON,
            ),
        onDismiss = onDismiss,
        onSaveClick = {
            if (!KeywordSortingRulesStore.isValidKeyword(keywordInput)) {
                updateDraft(nextShowValidationError = true)
                return@DiscardGuardedRuleEditorSheet
            }
            onSave(
                editingRule?.ruleId,
                keywordInput.trim(),
                selectedStrategy,
                selectedCategory,
                selectedCustomFolder,
            )
        },
        showDiscardConfirmDialog = showDiscardConfirm,
        onShowDiscardConfirmDialogChange = { updateDraft(nextShowDiscardConfirm = it) },
    ) {
        PrivateSmsLabeledTextField(
            value = keywordInput,
            onValueChange = {
                updateDraft(
                    nextKeywordInput = it,
                    nextShowValidationError =
                        if (showValidationError && KeywordSortingRulesStore.isValidKeyword(it)) {
                            false
                        } else {
                            showValidationError
                        },
                )
            },
            label = stringResource(R.string.settings_keyword_rule_input_label),
            placeholder = stringResource(R.string.settings_keyword_rule_input_placeholder),
            errorMessage =
                if (showValidationError) {
                    stringResource(R.string.settings_keyword_rule_min_length_error)
                } else {
                    null
                },
            errorTestTag = SettingsWaveAm1TestTags.KEYWORD_RULE_VALIDATION_ERROR,
            singleLine = true,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT),
        )

        KeywordMatchModeSelector(
            selectedStrategy = selectedStrategy,
            onSelectStrategy = { updateDraft(nextStrategy = it) },
        )

        RuleDestinationSelector(
            selectedCategory = selectedCategory,
            selectedCustomFolder = selectedCustomFolder,
            customFolders = customFolders,
            onSelectCategory = { category ->
                updateDraft(nextCategory = category, nextCustomFolder = null)
            },
            onSelectCustomFolder = { folderName ->
                updateDraft(nextCustomFolder = folderName)
            },
        )
    }
}

@Composable
private fun KeywordMatchModeSelector(
    selectedStrategy: KeywordRuleMatchStrategy,
    onSelectStrategy: (KeywordRuleMatchStrategy) -> Unit,
) {
    Text(
        text = stringResource(R.string.settings_keyword_rule_match_mode_label),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurface,
    )
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        KeywordRuleMatchStrategy.entries.forEach { strategy ->
            val label =
                when (strategy) {
                    KeywordRuleMatchStrategy.CONTAINS ->
                        stringResource(R.string.settings_keyword_match_contains)
                    KeywordRuleMatchStrategy.WHOLE_WORD ->
                        stringResource(R.string.settings_keyword_match_whole_word)
                }
            RuleEditorPill(
                label = label,
                isSelected = selectedStrategy == strategy,
                onClick = { onSelectStrategy(strategy) },
                testTag = SettingsWaveAm1TestTags.keywordMatchModeOption(strategy),
            )
        }
    }
}

@Suppress("LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun EditMoveRuleSheet(
    rule: SavedMoveRuleSummary,
    customFolders: List<CustomFolderSummary>,
    onDismiss: () -> Unit,
    onSave: (
        ruleId: String,
        destinationCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String?,
    ) -> Unit,
    draft: MoveRuleEditorDraft? = null,
    onDraftChange: ((MoveRuleEditorDraft) -> Unit)? = null,
) {
    val resetKey = rule.ruleId
    var localSelectedCategoryName by rememberSaveable(resetKey) { mutableStateOf(rule.destinationCategory.name) }
    var localSelectedScopeName by rememberSaveable(resetKey) { mutableStateOf(rule.scope.name) }
    var localSelectedCustomFolder by rememberSaveable(resetKey) { mutableStateOf(rule.customFolderName) }
    var localShowDiscardConfirm by rememberSaveable(resetKey) { mutableStateOf(false) }

    val selectedCategory =
        draft?.selectedCategory
            ?: SmsCategory.entries.firstOrNull { it.name == localSelectedCategoryName }
            ?: rule.destinationCategory
    val selectedScope =
        draft?.selectedScope
            ?: RuleScope.entries.firstOrNull { it.name == localSelectedScopeName }
            ?: rule.scope
    val selectedCustomFolder = if (draft != null) draft.selectedCustomFolder else localSelectedCustomFolder
    val showDiscardConfirm = draft?.showDiscardConfirm ?: localShowDiscardConfirm

    fun updateDraft(
        nextCategory: SmsCategory = selectedCategory,
        nextScope: RuleScope = selectedScope,
        nextCustomFolder: String? = selectedCustomFolder,
        nextShowDiscardConfirm: Boolean = showDiscardConfirm,
    ) {
        if (draft != null && onDraftChange != null) {
            onDraftChange(
                MoveRuleEditorDraft(
                    ruleId = rule.ruleId,
                    selectedCategory = nextCategory,
                    selectedScope = nextScope,
                    selectedCustomFolder = nextCustomFolder,
                    showDiscardConfirm = nextShowDiscardConfirm,
                ),
            )
        } else {
            localSelectedCategoryName = nextCategory.name
            localSelectedScopeName = nextScope.name
            localSelectedCustomFolder = nextCustomFolder
            localShowDiscardConfirm = nextShowDiscardConfirm
        }
    }

    val hasUnsavedChanges =
        selectedCategory != rule.destinationCategory ||
            selectedScope != rule.scope ||
            selectedCustomFolder != rule.customFolderName

    DiscardGuardedRuleEditorSheet(
        resetKey = resetKey,
        title = stringResource(R.string.settings_move_rule_edit_title, rule.sender),
        hasUnsavedChanges = hasUnsavedChanges,
        testTags =
            RuleEditorSheetTestTags(
                sheet = SettingsWaveAm1TestTags.EDIT_MOVE_RULE_SHEET,
                cancelButton = SettingsWaveAm1TestTags.EDIT_MOVE_RULE_CANCEL_BUTTON,
                saveButton = SettingsWaveAm1TestTags.EDIT_MOVE_RULE_SAVE_BUTTON,
                discardDialog = SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_DIALOG,
                discardConfirmButton = SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_CONFIRM_BUTTON,
                discardKeepButton = SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_KEEP_BUTTON,
            ),
        onDismiss = onDismiss,
        onSaveClick = {
            onSave(rule.ruleId, selectedCategory, selectedScope, selectedCustomFolder)
        },
        showDiscardConfirmDialog = showDiscardConfirm,
        onShowDiscardConfirmDialogChange = { updateDraft(nextShowDiscardConfirm = it) },
    ) {
        RuleDestinationSelector(
            selectedCategory = selectedCategory,
            selectedCustomFolder = selectedCustomFolder,
            customFolders = customFolders,
            onSelectCategory = { category ->
                updateDraft(nextCategory = category, nextCustomFolder = null)
            },
            onSelectCustomFolder = { folderName ->
                updateDraft(nextCustomFolder = folderName)
            },
        )

        Text(
            text = stringResource(R.string.settings_move_rule_scope_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EDITABLE_MOVE_RULE_SCOPES.forEach { scope ->
                val label =
                    when (scope) {
                        RuleScope.SIMILAR_MESSAGES -> stringResource(R.string.settings_rule_scope_similar)
                        RuleScope.ALL_NON_OTP -> stringResource(R.string.settings_rule_scope_all_non_otp)
                        RuleScope.JUST_THIS_MESSAGE -> stringResource(R.string.settings_rule_scope_just_this)
                    }
                RuleEditorPill(
                    label = label,
                    isSelected = selectedScope == scope,
                    onClick = { updateDraft(nextScope = scope) },
                    testTag = SettingsWaveAm1TestTags.ruleScopeOption(scope),
                )
            }
        }
    }
}

private data class RuleEditorSheetTestTags(
    val sheet: String,
    val cancelButton: String,
    val saveButton: String,
    val discardDialog: String,
    val discardConfirmButton: String,
    val discardKeepButton: String,
)

@Composable
@Suppress("LongParameterList")
private fun DiscardGuardedRuleEditorSheet(
    resetKey: String,
    title: String,
    hasUnsavedChanges: Boolean,
    testTags: RuleEditorSheetTestTags,
    onDismiss: () -> Unit,
    onSaveClick: () -> Unit,
    showDiscardConfirmDialog: Boolean? = null,
    onShowDiscardConfirmDialogChange: ((Boolean) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var localShowDiscardConfirmDialog by rememberSaveable(resetKey) { mutableStateOf(false) }
    val effectiveShowDiscardConfirmDialog = showDiscardConfirmDialog ?: localShowDiscardConfirmDialog
    val setShowDiscardConfirmDialog: (Boolean) -> Unit = { next ->
        if (onShowDiscardConfirmDialogChange != null) {
            onShowDiscardConfirmDialogChange(next)
        } else {
            localShowDiscardConfirmDialog = next
        }
    }

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            setShowDiscardConfirmDialog(true)
        } else {
            onDismiss()
        }
    }
    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        confirmDismiss = {
            if (hasUnsavedChanges) {
                setShowDiscardConfirmDialog(true)
                false
            } else {
                true
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .testTag(testTags.sheet),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = title,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )

            content()

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = requestDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(testTags.cancelButton),
                ) {
                    Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
                }
                PrivateSmsPrimaryButton(
                    onClick = onSaveClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(testTags.saveButton),
                    shape = CircleShape,
                ) {
                    Text(text = stringResource(R.string.settings_rule_save_cta))
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    if (effectiveShowDiscardConfirmDialog) {
        RuleEditorDiscardDialog(
            dialogTestTag = testTags.discardDialog,
            confirmTestTag = testTags.discardConfirmButton,
            dismissTestTag = testTags.discardKeepButton,
            onConfirmDiscard = {
                setShowDiscardConfirmDialog(false)
                onDismiss()
            },
            onKeepEditing = { setShowDiscardConfirmDialog(false) },
        )
    }
}

@Composable
private fun RuleDestinationSelector(
    selectedCategory: SmsCategory,
    selectedCustomFolder: String?,
    customFolders: List<CustomFolderSummary>,
    onSelectCategory: (SmsCategory) -> Unit,
    onSelectCustomFolder: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.settings_rule_destination_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EDITABLE_RULE_CATEGORIES.forEach { category ->
                val isSelected = selectedCustomFolder == null && selectedCategory == category
                RuleEditorPill(
                    label = category.displayName,
                    isSelected = isSelected,
                    onClick = { onSelectCategory(category) },
                    testTag = SettingsWaveAm1TestTags.ruleDestinationOption(category),
                )
            }
            customFolders.forEach { folder ->
                val isSelected = selectedCustomFolder.equals(folder.displayName, ignoreCase = true)
                CustomFolderOptionChip(
                    folder =
                        CustomFolderPresentation(
                            displayName = folder.displayName,
                            iconKey = folder.iconKey,
                            accentColorKey = folder.accentColorKey,
                        ),
                    selected = isSelected,
                    onClick = { onSelectCustomFolder(folder.displayName) },
                    modifier = Modifier.testTag("settings_rule_folder_${folder.folderId}"),
                )
            }
        }
    }
}

@Composable
private fun RuleEditorPill(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    SettingsSelectablePill(
        label = label,
        selected = isSelected,
        onClick = onClick,
        testTag = testTag,
    )
}

@Suppress("LongParameterList")
internal fun handleEraseAllBiometricResult(
    result: VaultBiometricAuthResult,
    isPinConfigured: Boolean,
    unavailableMessage: String,
    failedMessage: String,
    onOpenPinSheet: (String?) -> Unit,
    onAuthenticated: () -> Unit,
    onCancelled: () -> Unit,
    onFailed: (String?) -> Unit,
) {
    when (result) {
        VaultBiometricAuthResult.Succeeded -> onAuthenticated()
        VaultBiometricAuthResult.Cancelled -> onCancelled()
        VaultBiometricAuthResult.Unavailable -> {
            if (isPinConfigured) {
                onOpenPinSheet(unavailableMessage)
            } else {
                onFailed(failedMessage)
            }
        }
        is VaultBiometricAuthResult.Failed -> {
            if (isPinConfigured) {
                onOpenPinSheet(result.message.ifBlank { failedMessage })
            } else {
                onFailed(result.message.ifBlank { failedMessage })
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
internal fun SettingsEraseAllPinOverlay(
    authSessionManager: VaultAuthSessionManager? = null,
    authOrchestrator: VaultAuthOrchestrator? = null,
    isBiometricAvailable: Boolean,
    errorMessage: String?,
    failedMessage: String,
    onDismiss: () -> Unit,
    onRetryBiometric: () -> Unit,
    onAuthenticated: () -> Unit,
    onPinError: (String) -> Unit,
    remainingThrottleSeconds: Long = authOrchestrator?.remainingThrottleSeconds ?: 0L,
    verifyPin: (CharArray) -> Boolean = { candidate -> authSessionManager?.verifyPinForAction(candidate) ?: false },
) {
    val coroutineScope = rememberCoroutineScope()
    var localIsBusy by remember { mutableStateOf(false) }
    val effectiveIsBusy = authOrchestrator?.isBusy ?: localIsBusy

    FlagSecureScreenEffect(enabled = true)
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        securePolicy = SecureFlagPolicy.SecureOn,
        containerColor = MaterialTheme.colorScheme.surface,
        testTag = SettingsWaveAm1TestTags.ERASE_ALL_PIN_SHEET_OVERLAY,
        scrollable = false,
    ) {
        VaultPinSheet(
            isPinConfigured = true,
            remainingThrottleSeconds = remainingThrottleSeconds,
            errorMessage = errorMessage,
            isBusy = effectiveIsBusy,
            isBiometricAvailable = isBiometricAvailable,
            onClose = onDismiss,
            onRequestBiometricUnlock = onRetryBiometric,
            onRequestDeviceLockRecovery = onRetryBiometric,
            onSubmitPinForUnlock = { pin ->
                if (authOrchestrator != null) {
                    authOrchestrator.submitPin(
                        pin = pin,
                        verify = verifyPin,
                        onSuccess = onAuthenticated,
                        onFailure = { onPinError(failedMessage) },
                    )
                } else {
                    if (localIsBusy) {
                        SecretMemory.zeroize(pin)
                        return@VaultPinSheet
                    }
                    localIsBusy = true
                    coroutineScope.launch(Dispatchers.Main.immediate) {
                        try {
                            val matched =
                                withContext(Dispatchers.Default) {
                                    verifyPin(pin)
                                }
                            if (matched) {
                                onAuthenticated()
                            } else {
                                onPinError(failedMessage)
                            }
                        } finally {
                            SecretMemory.zeroize(pin)
                            localIsBusy = false
                        }
                    }
                }
            },
            onConfigureNewPin = { /* Only existing PIN verification is allowed for erasure */ },
        )
    }
}
