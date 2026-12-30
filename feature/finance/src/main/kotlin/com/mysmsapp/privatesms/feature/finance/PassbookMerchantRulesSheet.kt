@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal object PassbookMerchantRulesTestTags {
    const val OPEN_BUTTON = "passbook_open_merchant_rules_button"
    const val MANAGE_SHORTCUT_BUTTON = "category_manage_merchant_rules_button"
    const val SHEET = "merchant_rules_manager_sheet"
    const val SEARCH_INPUT = "merchant_rules_search_input"
    const val SEARCH_CLEAR_BUTTON = "merchant_rules_search_clear_button"
    const val FILTER_ALL = "merchant_rules_filter_all"
    const val FILTER_EXACT = "merchant_rules_filter_exact"
    const val FILTER_CONTAINS = "merchant_rules_filter_contains"
    const val ADD_RULE_BUTTON = "merchant_rules_add_button"
    const val EDITOR_CARD = "merchant_rules_editor_card"
    const val PATTERN_INPUT = "merchant_rules_pattern_input"
    const val PATTERN_ERROR = "merchant_rules_pattern_error"
    const val FORM_ERROR = "merchant_rules_form_error"
    const val MODE_EXACT_CHIP = "merchant_rules_mode_exact_chip"
    const val MODE_CONTAINS_CHIP = "merchant_rules_mode_contains_chip"
    const val PREVIEW_CARD = "merchant_rules_preview_card"
    const val PREVIEW_MATCHES = "merchant_rules_preview_matches"
    const val PREVIEW_CONFLICTS = "merchant_rules_preview_conflicts"
    const val SAVE_BUTTON = "merchant_rules_save_button"
    const val CANCEL_EDIT_BUTTON = "merchant_rules_cancel_edit_button"
    const val EDITOR_APPLY_RETROACTIVE_BUTTON = "merchant_rules_editor_apply_retroactive_button"
    const val FEEDBACK_BANNER = "merchant_rules_feedback_banner"
    const val EMPTY_STATE = "merchant_rules_empty_state"
    const val DONE_BUTTON = "merchant_rules_done_button"
    const val DELETE_DIALOG = "merchant_rules_delete_confirm_dialog"
    const val DELETE_CONFIRM_BUTTON = "merchant_rules_delete_confirm_button"
    const val DELETE_CANCEL_BUTTON = "merchant_rules_delete_cancel_button"
    const val APPLY_DIALOG = "merchant_rules_apply_confirm_dialog"
    const val APPLY_CONFIRM_BUTTON = "merchant_rules_apply_confirm_button"
    const val APPLY_CANCEL_BUTTON = "merchant_rules_apply_cancel_button"
    const val KEEP_CURRENT_CATEGORY_CHIP = "merchant_rules_keep_current_category_chip"
    const val RENAME_INPUT = "merchant_rules_rename_input"
    const val TAGS_INPUT = "merchant_rules_tags_input"
    const val EXCLUDE_FROM_SPEND_SWITCH = "merchant_rules_exclude_from_spend_switch"
    const val ACTION_SUMMARY = "merchant_rules_action_summary"

    fun renameSuggestionChip(merchantName: String): String = "merchant_rules_rename_suggestion_$merchantName"

    fun ruleRow(
        matchMode: PassbookMerchantRuleMatchMode,
        pattern: String,
    ): String = "merchant_rule_row_${matchMode.name.lowercase(Locale.ROOT)}_$pattern"

    fun editButton(
        matchMode: PassbookMerchantRuleMatchMode,
        pattern: String,
    ): String = "merchant_rule_edit_${matchMode.name.lowercase(Locale.ROOT)}_$pattern"

    fun deleteButton(
        matchMode: PassbookMerchantRuleMatchMode,
        pattern: String,
    ): String = "merchant_rule_delete_${matchMode.name.lowercase(Locale.ROOT)}_$pattern"

    fun applyButton(
        matchMode: PassbookMerchantRuleMatchMode,
        pattern: String,
    ): String = "merchant_rule_apply_${matchMode.name.lowercase(Locale.ROOT)}_$pattern"

    fun categoryChip(rawKey: String): String = "merchant_rule_category_chip_$rawKey"

    const val MORE_ACTIONS_TOGGLE = "merchant_rule_more_actions_toggle"
}

private const val DRAFT_PREVIEW_DEBOUNCE_MS: Long = 100L

private enum class RuleModeFilter {
    ALL,
    EXACT,
    CONTAINS,
}

private data class MerchantRuleDisplayRow(
    val entry: PassbookMerchantRuleEntry,
    val categoryLabel: String,
    val preview: PassbookMerchantRuleMatchPreview,
)

private data class PendingRetroactiveApply(
    val entry: PassbookMerchantRuleEntry,
    val categoryLabel: String,
    val conflictCount: Int,
)

private data class MerchantRulesAsyncPreviewState(
    val preparedTransactions: PreparedMerchantRuleTransactions?,
    val compiledRuleIndex: CompiledMerchantRuleIndex?,
    val allRows: List<MerchantRuleDisplayRow>,
    val draftPreview: PassbookMerchantRuleMatchPreview,
)

internal data class MerchantRuleDraftState(
    val pattern: String = "",
    val matchMode: PassbookMerchantRuleMatchMode = PassbookMerchantRuleMatchMode.CONTAINS,
    val categoryKey: PassbookCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
    val renameTo: String = "",
    val tagsInput: String = "",
    val excludeFromSpend: Boolean = false,
)

private fun MerchantRuleDraftState.normalizedForComparison(): MerchantRuleDraftState =
    copy(
        pattern = pattern.trim(),
        renameTo = renameTo.trim(),
        tagsInput = tagsInput.trim(),
    )

internal fun hasUnsavedMerchantRuleChanges(
    isEditorOpen: Boolean,
    draft: MerchantRuleDraftState,
    editingOriginal: PassbookMerchantRuleEntry?,
): Boolean {
    if (!isEditorOpen) return false
    val baseline =
        if (editingOriginal == null) {
            MerchantRuleDraftState()
        } else {
            MerchantRuleDraftState(
                pattern = editingOriginal.displayLabel,
                matchMode = editingOriginal.matchMode,
                categoryKey = editingOriginal.categoryKey,
                renameTo = editingOriginal.renameMerchantTo.orEmpty(),
                tagsInput = formatTransactionTags(editingOriginal.tagsToAdd),
                excludeFromSpend = editingOriginal.excludeFromSpend,
            )
        }
    return draft.normalizedForComparison() != baseline.normalizedForComparison()
}

private sealed interface MerchantRulePendingDiscardAction {
    data object DismissSheet : MerchantRulePendingDiscardAction

    data object CancelEditor : MerchantRulePendingDiscardAction

    data object OpenNewEditor : MerchantRulePendingDiscardAction

    data class EditRule(
        val entry: PassbookMerchantRuleEntry,
    ) : MerchantRulePendingDiscardAction

    data object OpenCustomSmsRules : MerchantRulePendingDiscardAction
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun PassbookMerchantRulesSheet(
    exactRules: Map<String, PassbookCategoryKey>,
    patternRules: List<PassbookMerchantPatternRule>,
    customCategories: List<PassbookCustomCategory>,
    allTransactions: List<FinancialTransaction>,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    initialDraftPattern: String = "",
    exactRuleLabels: Map<String, String> = emptyMap(),
    exactRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    onSaveRule: (
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        categoryKey: PassbookCategoryKey,
        replacingPattern: String?,
        replacingMatchMode: PassbookMerchantRuleMatchMode?,
    ) -> PassbookMerchantRuleSaveResult,
    onDeleteRule: (pattern: String, matchMode: PassbookMerchantRuleMatchMode) -> Boolean,
    onApplyRuleRetroactively: (
        pattern: String,
        matchMode: PassbookMerchantRuleMatchMode,
        categoryKey: PassbookCategoryKey,
    ) -> Int,
    onDismiss: () -> Unit,
    onSaveMultiActionRule: (
        (
            pattern: String,
            matchMode: PassbookMerchantRuleMatchMode,
            actions: PassbookMerchantRuleActions,
            replacingPattern: String?,
            replacingMatchMode: PassbookMerchantRuleMatchMode?,
        ) -> PassbookMerchantRuleSaveResult
    )? = null,
    onApplyMultiActionRuleRetroactively: (
        (
            pattern: String,
            matchMode: PassbookMerchantRuleMatchMode,
            actions: PassbookMerchantRuleActions,
        ) -> Int
    )? = null,
    onOpenCustomSmsParserRules: (() -> Unit)? = null,
) {
    val resources = LocalResources.current
    val customCategoriesById = remember(customCategories) { customCategories.associateBy { it.id } }
    val knownMerchantNames =
        remember(allTransactions, exactRuleActions, patternRules) {
            collectKnownMerchantNames(
                allTransactions = allTransactions,
                exactRuleActions = exactRuleActions,
                patternRules = patternRules,
            )
        }

    var searchQuery by remember { mutableStateOf("") }
    var modeFilter by remember { mutableStateOf(RuleModeFilter.ALL) }
    var isEditorOpen by remember(initialDraftPattern) { mutableStateOf(initialDraftPattern.isNotBlank()) }
    var editingOriginal by remember { mutableStateOf<PassbookMerchantRuleEntry?>(null) }
    var draftPattern by remember(initialDraftPattern) { mutableStateOf(initialDraftPattern) }
    var draftMode by remember { mutableStateOf(PassbookMerchantRuleMatchMode.CONTAINS) }
    var draftCategoryKey by remember { mutableStateOf(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)) }
    var draftRenameTo by remember { mutableStateOf("") }
    var draftTagsInput by remember { mutableStateOf("") }
    var draftExcludeFromSpend by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<PassbookMerchantRuleValidationError?>(null) }
    var pendingDeleteRule by remember { mutableStateOf<PassbookMerchantRuleEntry?>(null) }
    var pendingRetroactiveApply by remember { mutableStateOf<PendingRetroactiveApply?>(null) }
    var pendingDiscardAction by remember { mutableStateOf<MerchantRulePendingDiscardAction?>(null) }
    var appliedFeedbackCount by remember { mutableStateOf<Int?>(null) }
    val coroutineScope = rememberCoroutineScope()
    val asyncJobs = remember { MerchantRuleAsyncJobController() }

    DisposableEffect(asyncJobs) {
        onDispose {
            asyncJobs.markDismissedAndCancelAll()
        }
    }

    val hasUnsavedChanges =
        hasUnsavedMerchantRuleChanges(
            isEditorOpen = isEditorOpen,
            draft =
                MerchantRuleDraftState(
                    pattern = draftPattern,
                    matchMode = draftMode,
                    categoryKey = draftCategoryKey,
                    renameTo = draftRenameTo,
                    tagsInput = draftTagsInput,
                    excludeFromSpend = draftExcludeFromSpend,
                ),
            editingOriginal = editingOriginal,
        )

    fun resetEditorDraftToDefaults() {
        editingOriginal = null
        draftPattern = ""
        draftMode = PassbookMerchantRuleMatchMode.CONTAINS
        draftCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        draftRenameTo = ""
        draftTagsInput = ""
        draftExcludeFromSpend = false
        validationError = null
    }

    fun executeDiscardAction(action: MerchantRulePendingDiscardAction) {
        when (action) {
            MerchantRulePendingDiscardAction.DismissSheet -> {
                asyncJobs.markDismissedAndCancelAll()
                onDismiss()
            }
            MerchantRulePendingDiscardAction.CancelEditor -> {
                resetEditorDraftToDefaults()
                isEditorOpen = false
            }
            MerchantRulePendingDiscardAction.OpenNewEditor -> {
                resetEditorDraftToDefaults()
                isEditorOpen = true
            }
            is MerchantRulePendingDiscardAction.EditRule -> {
                val entry = action.entry
                editingOriginal = entry
                draftPattern = entry.displayLabel
                draftMode = entry.matchMode
                draftCategoryKey = entry.categoryKey
                draftRenameTo = entry.renameMerchantTo.orEmpty()
                draftTagsInput = formatTransactionTags(entry.tagsToAdd)
                draftExcludeFromSpend = entry.excludeFromSpend
                validationError = null
                isEditorOpen = true
            }
            MerchantRulePendingDiscardAction.OpenCustomSmsRules -> {
                onOpenCustomSmsParserRules?.invoke()
            }
        }
    }

    fun requestGuardedAction(action: MerchantRulePendingDiscardAction) {
        if (hasUnsavedChanges) {
            pendingDiscardAction = action
        } else {
            executeDiscardAction(action)
        }
    }

    BackHandler(enabled = hasUnsavedChanges) {
        requestGuardedAction(MerchantRulePendingDiscardAction.DismissSheet)
    }

    val draftActions =
        remember(draftCategoryKey, draftRenameTo, draftTagsInput, draftExcludeFromSpend) {
            PassbookMerchantRuleActions(
                categoryKey = draftCategoryKey.targetOrNull,
                renameMerchantTo = normalizeMerchantRenameTarget(draftRenameTo),
                tagsToAdd = parseTransactionTags(draftTagsInput),
                excludeFromSpend = draftExcludeFromSpend,
            )
        }

    fun dispatchSaveDraft(): PassbookMerchantRuleSaveResult {
        val original = editingOriginal
        if (!draftActions.hasAnyAction) {
            return PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.NO_ACTIONS_CONFIGURED)
        }
        return if (onSaveMultiActionRule != null) {
            onSaveMultiActionRule(
                draftPattern,
                draftMode,
                draftActions,
                original?.pattern,
                original?.matchMode,
            )
        } else {
            val targetCategory = draftActions.effectiveCategoryKey
            if (targetCategory == null) {
                PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.NO_ACTIONS_CONFIGURED)
            } else {
                onSaveRule(
                    draftPattern,
                    draftMode,
                    targetCategory,
                    original?.pattern,
                    original?.matchMode,
                )
            }
        }
    }

    val previewState =
        rememberMerchantRulesAsyncPreviewState(
            exactRules = exactRules,
            exactRuleLabels = exactRuleLabels,
            exactRuleActions = exactRuleActions,
            patternRules = patternRules,
            customCategoriesById = customCategoriesById,
            allTransactions = allTransactions,
            categoryKeyOverrides = categoryKeyOverrides,
            transactionAnnotations = transactionAnnotations,
            draftPattern = draftPattern,
            draftMode = draftMode,
            draftCategoryKey = draftCategoryKey,
            draftActions = draftActions,
            editingOriginal = editingOriginal,
            resources = resources,
        )
    val allRows = previewState.allRows
    val filteredRows =
        remember(allRows, searchQuery, modeFilter) {
            filterMerchantRuleRows(allRows, searchQuery, modeFilter)
        }

    MySmsModalBottomSheet(
        onDismissRequest = { requestGuardedAction(MerchantRulePendingDiscardAction.DismissSheet) },
        testTag = PassbookMerchantRulesTestTags.SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "merchant_rules_header", contentType = "header") {
                MerchantRulesSheetHeader(
                    totalCount = allRows.size,
                    isEditorOpen = isEditorOpen,
                    onOpenNewEditor = {
                        requestGuardedAction(MerchantRulePendingDiscardAction.OpenNewEditor)
                    },
                )
            }

            if (onOpenCustomSmsParserRules != null) {
                item(key = "custom_sms_parser_rules_entry", contentType = "custom_sms_rules_entry") {
                    OutlinedButton(
                        onClick = {
                            requestGuardedAction(MerchantRulePendingDiscardAction.OpenCustomSmsRules)
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(PassbookCustomSmsRulesTestTags.OPEN_FROM_MERCHANT_RULES_BUTTON),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.passbook_custom_sms_rules_open_button),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(R.string.passbook_custom_sms_rules_open_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            appliedFeedbackCount?.let { clearedCount ->
                item(key = "merchant_rules_feedback_banner", contentType = "feedback_banner") {
                    MerchantRulesAppliedFeedbackBanner(clearedCount = clearedCount)
                }
            }

            if (isEditorOpen) {
                item(key = "merchant_rules_editor_card", contentType = "editor_card") {
                    MerchantRuleEditorCard(
                        editorKey = editingOriginal?.let { "${it.matchMode.name}:${it.pattern}" } ?: "new",
                        isEditing = editingOriginal != null,
                        draftPattern = draftPattern,
                        draftMode = draftMode,
                        draftCategoryKey = draftCategoryKey,
                        draftRenameTo = draftRenameTo,
                        draftTagsInput = draftTagsInput,
                        draftExcludeFromSpend = draftExcludeFromSpend,
                        knownMerchantNames = knownMerchantNames,
                        customCategories = customCategories,
                        validationError = validationError,
                        preview = previewState.draftPreview,
                        onPatternChange = {
                            draftPattern = it
                            validationError = null
                        },
                        onModeChange = {
                            draftMode = it
                            validationError = null
                        },
                        onCategoryChange = {
                            draftCategoryKey = it
                            validationError = null
                        },
                        onRenameToChange = {
                            draftRenameTo = it
                            validationError = null
                        },
                        onTagsInputChange = {
                            draftTagsInput = it
                            validationError = null
                        },
                        onExcludeFromSpendChange = {
                            draftExcludeFromSpend = it
                            validationError = null
                        },
                        onSave = {
                            when (val result = dispatchSaveDraft()) {
                                is PassbookMerchantRuleSaveResult.Saved -> {
                                    resetEditorDraftToDefaults()
                                    isEditorOpen = false
                                    pendingDiscardAction = null
                                }

                                is PassbookMerchantRuleSaveResult.Invalid -> {
                                    validationError = result.error
                                }
                            }
                        },
                        onSaveAndApplyRetroactively = {
                            val original = editingOriginal
                            when (val result = dispatchSaveDraft()) {
                                is PassbookMerchantRuleSaveResult.Saved -> {
                                    resetEditorDraftToDefaults()
                                    isEditorOpen = false
                                    pendingDiscardAction = null
                                    val savedEntry = result.rule
                                    val preparedSnapshot = previewState.preparedTransactions
                                    val compiledSnapshot = previewState.compiledRuleIndex
                                    val transactionsSnapshot = allTransactions
                                    val exactRulesSnapshot = exactRules
                                    val exactRuleActionsSnapshot = exactRuleActions
                                    val patternRulesSnapshot = patternRules
                                    val overridesSnapshot = categoryKeyOverrides
                                    val annotationsSnapshot = transactionAnnotations
                                    val categoryLabel =
                                        resolveLocalizedCategoryLabel(
                                            savedEntry.categoryKey,
                                            customCategoriesById,
                                            resources,
                                        )
                                    asyncJobs.launchConflictPreview(
                                        scope = coroutineScope,
                                        compute = {
                                            computeSavedRuleConflictCount(
                                                preparedTransactions = preparedSnapshot,
                                                compiledRuleIndex = compiledSnapshot,
                                                allTransactions = transactionsSnapshot,
                                                exactRules = exactRulesSnapshot,
                                                exactRuleActions = exactRuleActionsSnapshot,
                                                patternRules = patternRulesSnapshot,
                                                categoryKeyOverrides = overridesSnapshot,
                                                transactionAnnotations = annotationsSnapshot,
                                                savedEntry = savedEntry,
                                                replacingOriginal = original,
                                            )
                                        },
                                        onResult = { conflictCount ->
                                            if (conflictCount > 0) {
                                                pendingRetroactiveApply =
                                                    PendingRetroactiveApply(
                                                        entry = savedEntry,
                                                        categoryLabel = categoryLabel,
                                                        conflictCount = conflictCount,
                                                    )
                                            }
                                        },
                                    )
                                }

                                is PassbookMerchantRuleSaveResult.Invalid -> {
                                    validationError = result.error
                                }
                            }
                        },
                        onCancel = {
                            requestGuardedAction(MerchantRulePendingDiscardAction.CancelEditor)
                        },
                    )
                }
            }

            item(key = "merchant_rules_filter_bar", contentType = "filter_bar") {
                MerchantRulesFilterBar(
                    searchQuery = searchQuery,
                    modeFilter = modeFilter,
                    onSearchQueryChange = { searchQuery = it },
                    onSelectModeFilter = { modeFilter = it },
                )
            }

            item(key = "merchant_rules_divider", contentType = "divider") {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            if (filteredRows.isEmpty()) {
                item(key = "merchant_rules_empty_state", contentType = "empty_state") {
                    MerchantRulesEmptyState(hasSavedRules = allRows.isNotEmpty())
                }
            } else {
                items(
                    items = filteredRows,
                    key = { row -> "${row.entry.matchMode.name}:${row.entry.pattern}" },
                    contentType = { "merchant_rule_card" },
                ) { row ->
                    MerchantRuleListItemCard(
                        row = row,
                        onEdit = {
                            requestGuardedAction(MerchantRulePendingDiscardAction.EditRule(row.entry))
                        },
                        onApplyRetroactively = {
                            pendingRetroactiveApply =
                                PendingRetroactiveApply(
                                    entry = row.entry,
                                    categoryLabel = row.categoryLabel,
                                    conflictCount = row.preview.allConflictingTransactionIds.size,
                                )
                        },
                        onDelete = {
                            pendingDeleteRule = row.entry
                        },
                    )
                }
            }

            item(key = "merchant_rules_done_button", contentType = "done_button") {
                Button(
                    onClick = { requestGuardedAction(MerchantRulePendingDiscardAction.DismissSheet) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PassbookMerchantRulesTestTags.DONE_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_merchant_rules_done_action))
                }
            }
        }
    }

    pendingDiscardAction?.let { action ->
        PassbookDiscardChangesDialog(
            onKeepEditing = { pendingDiscardAction = null },
            onDiscard = {
                pendingDiscardAction = null
                executeDiscardAction(action)
            },
        )
    }

    MerchantRulesConfirmDialogs(
        pendingDeleteRule = pendingDeleteRule,
        pendingRetroactiveApply = pendingRetroactiveApply,
        onConfirmDelete = { target ->
            pendingDeleteRule = null
            onDeleteRule(target.pattern, target.matchMode)
        },
        onDismissDelete = { pendingDeleteRule = null },
        onConfirmApply = { pending ->
            pendingRetroactiveApply = null
            val multiActionCallback = onApplyMultiActionRuleRetroactively
            val singleActionCallback = onApplyRuleRetroactively
            asyncJobs.launchRetroactiveApply(
                scope = coroutineScope,
                compute = {
                    if (multiActionCallback != null) {
                        multiActionCallback(
                            pending.entry.pattern,
                            pending.entry.matchMode,
                            pending.entry.actions,
                        )
                    } else {
                        singleActionCallback(
                            pending.entry.pattern,
                            pending.entry.matchMode,
                            pending.entry.categoryKey,
                        )
                    }
                },
                onResult = { cleared ->
                    if (cleared > 0) {
                        appliedFeedbackCount = cleared
                    }
                },
            )
        },
        onDismissApply = { pendingRetroactiveApply = null },
    )
}

@Suppress("LongParameterList")
@Composable
private fun rememberMerchantRulesAsyncPreviewState(
    exactRules: Map<String, PassbookCategoryKey>,
    exactRuleLabels: Map<String, String>,
    exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    patternRules: List<PassbookMerchantPatternRule>,
    customCategoriesById: Map<String, PassbookCustomCategory>,
    allTransactions: List<FinancialTransaction>,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    transactionAnnotations: Map<String, TransactionAnnotation>,
    draftPattern: String,
    draftMode: PassbookMerchantRuleMatchMode,
    draftCategoryKey: PassbookCategoryKey,
    draftActions: PassbookMerchantRuleActions,
    editingOriginal: PassbookMerchantRuleEntry?,
    resources: android.content.res.Resources,
): MerchantRulesAsyncPreviewState {
    val preparedTransactions by produceState<PreparedMerchantRuleTransactions?>(
        initialValue = if (allTransactions.isEmpty()) PreparedMerchantRuleTransactions.EMPTY else null,
        key1 = allTransactions,
    ) {
        value =
            if (allTransactions.isEmpty()) {
                PreparedMerchantRuleTransactions.EMPTY
            } else {
                withContext(Dispatchers.Default) {
                    PreparedMerchantRuleTransactions.from(allTransactions)
                }
            }
    }
    val compiledRuleIndex by produceState<CompiledMerchantRuleIndex?>(
        initialValue =
            if (exactRules.isEmpty() && exactRuleActions.isEmpty() && patternRules.isEmpty()) {
                CompiledMerchantRuleIndex.EMPTY
            } else {
                null
            },
        key1 = exactRules,
        key2 = exactRuleActions,
        key3 = patternRules,
    ) {
        value =
            if (exactRules.isEmpty() && exactRuleActions.isEmpty() && patternRules.isEmpty()) {
                CompiledMerchantRuleIndex.EMPTY
            } else {
                withContext(Dispatchers.Default) {
                    CompiledMerchantRuleIndex.compile(
                        exactRules = exactRules,
                        patternRules = patternRules,
                        exactRuleActions = exactRuleActions,
                    )
                }
            }
    }
    val baseRows =
        remember(exactRules, exactRuleLabels, exactRuleActions, patternRules, customCategoriesById, resources) {
            buildMerchantRuleDisplayRows(
                exactRules = exactRules,
                exactRuleLabels = exactRuleLabels,
                exactRuleActions = exactRuleActions,
                patternRules = patternRules,
                merchantDisplayByCanonicalKey = emptyMap(),
                batchPreviews = PassbookMerchantRuleBatchPreviews.EMPTY,
                resolveCategoryLabel = { key -> resolveLocalizedCategoryLabel(key, customCategoriesById, resources) },
            )
        }
    val allRows by produceState(
        initialValue = baseRows,
        keys =
            arrayOf(
                exactRules,
                exactRuleLabels,
                exactRuleActions,
                patternRules,
                customCategoriesById,
                categoryKeyOverrides,
                transactionAnnotations,
                resources,
                preparedTransactions,
                compiledRuleIndex,
            ),
    ) {
        val prepared = preparedTransactions
        val compiled = compiledRuleIndex
        if (prepared == null || compiled == null) {
            value = baseRows
            return@produceState
        }
        if (prepared.isEmpty() || compiled.isEmpty()) {
            value = baseRows
            return@produceState
        }
        val batchPreviews =
            withContext(Dispatchers.Default) {
                PassbookMerchantRuleEngine.computeBatchPreviews(
                    preparedTransactions = prepared,
                    categoryKeyOverrides = categoryKeyOverrides,
                    compiledRuleIndex = compiled,
                    annotations = transactionAnnotations,
                )
            }
        value =
            buildMerchantRuleDisplayRows(
                exactRules = exactRules,
                exactRuleLabels = exactRuleLabels,
                exactRuleActions = exactRuleActions,
                patternRules = patternRules,
                merchantDisplayByCanonicalKey = prepared.merchantDisplayByCanonicalKey,
                batchPreviews = batchPreviews,
                resolveCategoryLabel = { key -> resolveLocalizedCategoryLabel(key, customCategoriesById, resources) },
            )
    }
    val draftPreview =
        rememberDraftRuleMatchPreview(
            draftPattern = draftPattern,
            draftMode = draftMode,
            draftCategoryKey = draftCategoryKey,
            draftActions = draftActions,
            categoryKeyOverrides = categoryKeyOverrides,
            transactionAnnotations = transactionAnnotations,
            editingOriginal = editingOriginal,
            preparedTransactions = preparedTransactions,
            compiledRuleIndex = compiledRuleIndex,
        )
    return MerchantRulesAsyncPreviewState(
        preparedTransactions = preparedTransactions,
        compiledRuleIndex = compiledRuleIndex,
        allRows = allRows,
        draftPreview = draftPreview,
    )
}

@Suppress("LongParameterList")
@Composable
private fun rememberDraftRuleMatchPreview(
    draftPattern: String,
    draftMode: PassbookMerchantRuleMatchMode,
    draftCategoryKey: PassbookCategoryKey,
    draftActions: PassbookMerchantRuleActions,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    transactionAnnotations: Map<String, TransactionAnnotation>,
    editingOriginal: PassbookMerchantRuleEntry?,
    preparedTransactions: PreparedMerchantRuleTransactions?,
    compiledRuleIndex: CompiledMerchantRuleIndex?,
): PassbookMerchantRuleMatchPreview {
    val debouncedDraftPattern by produceState(initialValue = draftPattern, key1 = draftPattern) {
        if (value == draftPattern) return@produceState
        if (draftPattern.isNotBlank()) {
            delay(DRAFT_PREVIEW_DEBOUNCE_MS)
        }
        value = draftPattern
    }
    val draftPreview by produceState(
        initialValue = PassbookMerchantRuleMatchPreview(),
        keys =
            arrayOf(
                debouncedDraftPattern,
                draftMode,
                draftCategoryKey,
                draftActions,
                categoryKeyOverrides,
                transactionAnnotations,
                editingOriginal,
                preparedTransactions,
                compiledRuleIndex,
            ),
    ) {
        if (debouncedDraftPattern.isBlank()) {
            value = PassbookMerchantRuleMatchPreview()
            return@produceState
        }
        val prepared = preparedTransactions ?: return@produceState
        val compiled = compiledRuleIndex ?: return@produceState
        if (prepared.isEmpty()) {
            value = PassbookMerchantRuleMatchPreview()
            return@produceState
        }
        value =
            withContext(Dispatchers.Default) {
                PassbookMerchantRuleEngine.computeMatchPreview(
                    preparedTransactions = prepared,
                    categoryKeyOverrides = categoryKeyOverrides,
                    compiledRuleIndex = compiled,
                    pattern = debouncedDraftPattern,
                    matchMode = draftMode,
                    targetCategoryKey = draftCategoryKey,
                    replacingPattern = editingOriginal?.pattern,
                    replacingMatchMode = editingOriginal?.matchMode,
                    annotations = transactionAnnotations,
                    targetActions = draftActions,
                )
            }
    }
    return draftPreview
}

private class MerchantRuleAsyncJobController {
    private var conflictPreviewJob: Job? = null
    private var retroactiveApplyJob: Job? = null
    private var isDismissed: Boolean = false

    fun <T> launchConflictPreview(
        scope: CoroutineScope,
        compute: () -> T,
        onResult: (T) -> Unit,
    ) {
        if (isDismissed) return
        conflictPreviewJob?.cancel()
        conflictPreviewJob =
            scope.launch {
                val result = withContext(Dispatchers.Default) { compute() }
                if (isActive && !isDismissed) {
                    onResult(result)
                }
            }
    }

    fun <T> launchRetroactiveApply(
        scope: CoroutineScope,
        compute: () -> T,
        onResult: (T) -> Unit,
    ) {
        if (isDismissed) return
        retroactiveApplyJob?.cancel()
        retroactiveApplyJob =
            scope.launch {
                val result = withContext(Dispatchers.Default) { compute() }
                if (isActive && !isDismissed) {
                    onResult(result)
                }
            }
    }

    fun markDismissedAndCancelAll() {
        isDismissed = true
        conflictPreviewJob?.cancel()
        conflictPreviewJob = null
        retroactiveApplyJob?.cancel()
        retroactiveApplyJob = null
    }
}

@Suppress("LongParameterList")
private fun computeSavedRuleConflictCount(
    preparedTransactions: PreparedMerchantRuleTransactions?,
    compiledRuleIndex: CompiledMerchantRuleIndex?,
    allTransactions: List<FinancialTransaction>,
    exactRules: Map<String, PassbookCategoryKey>,
    exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    patternRules: List<PassbookMerchantPatternRule>,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    transactionAnnotations: Map<String, TransactionAnnotation>,
    savedEntry: PassbookMerchantRuleEntry,
    replacingOriginal: PassbookMerchantRuleEntry?,
): Int {
    val prepared = preparedTransactions ?: PreparedMerchantRuleTransactions.from(allTransactions)
    val compiled =
        compiledRuleIndex ?: CompiledMerchantRuleIndex.compile(
            exactRules = exactRules,
            patternRules = patternRules,
            exactRuleActions = exactRuleActions,
        )
    return PassbookMerchantRuleEngine
        .computeMatchPreview(
            preparedTransactions = prepared,
            categoryKeyOverrides = categoryKeyOverrides,
            compiledRuleIndex = compiled,
            pattern = savedEntry.pattern,
            matchMode = savedEntry.matchMode,
            targetCategoryKey = savedEntry.categoryKey,
            replacingPattern = replacingOriginal?.pattern,
            replacingMatchMode = replacingOriginal?.matchMode,
            annotations = transactionAnnotations,
            targetActions = savedEntry.actions,
        ).allConflictingTransactionIds
        .size
}

@Composable
private fun MerchantRulesAppliedFeedbackBanner(clearedCount: Int) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                .testTag(PassbookMerchantRulesTestTags.FEEDBACK_BANNER),
    ) {
        Text(
            text = stringResource(R.string.passbook_merchant_rules_applied_feedback, clearedCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun MerchantRulesEmptyState(hasSavedRules: Boolean) {
    Text(
        text =
            stringResource(
                if (!hasSavedRules) {
                    R.string.passbook_merchant_rules_empty_state
                } else {
                    R.string.passbook_merchant_rules_empty_filtered
                },
            ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(PassbookMerchantRulesTestTags.EMPTY_STATE),
    )
}

@Composable
private fun MerchantRulesConfirmDialogs(
    pendingDeleteRule: PassbookMerchantRuleEntry?,
    pendingRetroactiveApply: PendingRetroactiveApply?,
    onConfirmDelete: (PassbookMerchantRuleEntry) -> Unit,
    onDismissDelete: () -> Unit,
    onConfirmApply: (PendingRetroactiveApply) -> Unit,
    onDismissApply: () -> Unit,
) {
    pendingDeleteRule?.let { target ->
        val modeLabel =
            stringResource(
                if (target.matchMode == PassbookMerchantRuleMatchMode.EXACT) {
                    R.string.passbook_merchant_rules_mode_exact
                } else {
                    R.string.passbook_merchant_rules_mode_contains
                },
            )
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_merchant_rules_delete_confirm_title),
            impactSummary =
                stringResource(
                    R.string.passbook_merchant_rules_delete_confirm_body,
                    modeLabel,
                    target.displayLabel,
                ),
            confirmLabel = stringResource(R.string.passbook_merchant_rules_delete_confirm_action),
            cancelLabel = stringResource(R.string.passbook_cancel),
            onConfirm = { onConfirmDelete(target) },
            onDismiss = onDismissDelete,
            dialogTestTag = PassbookMerchantRulesTestTags.DELETE_DIALOG,
            confirmTestTag = PassbookMerchantRulesTestTags.DELETE_CONFIRM_BUTTON,
            dismissTestTag = PassbookMerchantRulesTestTags.DELETE_CANCEL_BUTTON,
        )
    }

    pendingRetroactiveApply?.let { pending ->
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_merchant_rules_apply_confirm_title),
            impactSummary =
                stringResource(
                    R.string.passbook_merchant_rules_apply_confirm_body,
                    pending.conflictCount,
                    pending.entry.displayLabel,
                    pending.categoryLabel,
                ),
            confirmLabel = stringResource(R.string.passbook_merchant_rules_apply_confirm_action),
            cancelLabel = stringResource(R.string.passbook_cancel),
            onConfirm = { onConfirmApply(pending) },
            onDismiss = onDismissApply,
            dialogTestTag = PassbookMerchantRulesTestTags.APPLY_DIALOG,
            confirmTestTag = PassbookMerchantRulesTestTags.APPLY_CONFIRM_BUTTON,
            dismissTestTag = PassbookMerchantRulesTestTags.APPLY_CANCEL_BUTTON,
        )
    }
}

@Composable
private fun MerchantRulesSheetHeader(
    totalCount: Int,
    isEditorOpen: Boolean,
    onOpenNewEditor: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.passbook_merchant_rules_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.passbook_merchant_rules_count_header, totalCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!isEditorOpen) {
                OutlinedButton(
                    onClick = onOpenNewEditor,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_merchant_rules_add_button))
                }
            }
        }
        Text(
            text = stringResource(R.string.passbook_merchant_rules_sheet_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MerchantRulesFilterBar(
    searchQuery: String,
    modeFilter: RuleModeFilter,
    onSearchQueryChange: (String) -> Unit,
    onSelectModeFilter: (RuleModeFilter) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PrivateSmsSearchField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            label = stringResource(R.string.passbook_merchant_rules_search_label),
            placeholder = stringResource(R.string.passbook_merchant_rules_search_placeholder),
            clearButtonContentDescription = stringResource(R.string.passbook_merchant_rules_search_clear_cd),
            clearButtonTestTag = PassbookMerchantRulesTestTags.SEARCH_CLEAR_BUTTON,
            shape = MaterialTheme.shapes.large,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookMerchantRulesTestTags.SEARCH_INPUT),
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
        ) {
            RadioChip(
                selected = modeFilter == RuleModeFilter.ALL,
                onClick = { onSelectModeFilter(RuleModeFilter.ALL) },
                label = { Text(stringResource(R.string.passbook_merchant_rules_filter_all)) },
                modifier = Modifier.testTag(PassbookMerchantRulesTestTags.FILTER_ALL),
            )
            RadioChip(
                selected = modeFilter == RuleModeFilter.EXACT,
                onClick = { onSelectModeFilter(RuleModeFilter.EXACT) },
                label = { Text(stringResource(R.string.passbook_merchant_rules_mode_exact)) },
                modifier = Modifier.testTag(PassbookMerchantRulesTestTags.FILTER_EXACT),
            )
            RadioChip(
                selected = modeFilter == RuleModeFilter.CONTAINS,
                onClick = { onSelectModeFilter(RuleModeFilter.CONTAINS) },
                label = { Text(stringResource(R.string.passbook_merchant_rules_mode_contains)) },
                modifier = Modifier.testTag(PassbookMerchantRulesTestTags.FILTER_CONTAINS),
            )
        }
    }
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun MerchantRuleEditorCard(
    editorKey: String,
    isEditing: Boolean,
    draftPattern: String,
    draftMode: PassbookMerchantRuleMatchMode,
    draftCategoryKey: PassbookCategoryKey,
    draftRenameTo: String,
    draftTagsInput: String,
    draftExcludeFromSpend: Boolean,
    knownMerchantNames: List<String>,
    customCategories: List<PassbookCustomCategory>,
    validationError: PassbookMerchantRuleValidationError?,
    preview: PassbookMerchantRuleMatchPreview,
    onPatternChange: (String) -> Unit,
    onModeChange: (PassbookMerchantRuleMatchMode) -> Unit,
    onCategoryChange: (PassbookCategoryKey) -> Unit,
    onRenameToChange: (String) -> Unit,
    onTagsInputChange: (String) -> Unit,
    onExcludeFromSpendChange: (Boolean) -> Unit,
    onSave: () -> Unit,
    onSaveAndApplyRetroactively: () -> Unit,
    onCancel: () -> Unit,
) {
    val isContainsPatternTooShort = isContainsRulePatternTooShort(draftPattern, draftMode)
    val effectiveValidationError =
        validationError ?: if (isContainsPatternTooShort) PassbookMerchantRuleValidationError.PATTERN_TOO_SHORT else null
    val isFormValidationError =
        effectiveValidationError == PassbookMerchantRuleValidationError.NO_ACTIONS_CONFIGURED ||
            effectiveValidationError == PassbookMerchantRuleValidationError.INVALID_CATEGORY
    val patternErrorText =
        if (isFormValidationError) {
            null
        } else {
            merchantRuleValidationErrorText(effectiveValidationError)
        }
    val formErrorText =
        if (isFormValidationError) {
            merchantRuleValidationErrorText(effectiveValidationError)
        } else {
            null
        }
    var isExtraActionsExpanded by remember(editorKey) {
        mutableStateOf(
            draftRenameTo.isNotBlank() ||
                draftTagsInput.isNotBlank() ||
                draftExcludeFromSpend ||
                draftCategoryKey.isKeepCurrent,
        )
    }
    val extraActionsCount =
        (if (draftRenameTo.isNotBlank()) 1 else 0) +
            (if (parseTransactionTags(draftTagsInput).isNotEmpty()) 1 else 0) +
            (if (draftExcludeFromSpend) 1 else 0)
    val renameSuggestions =
        remember(draftRenameTo, knownMerchantNames) {
            val query = draftRenameTo.trim()
            if (query.isEmpty()) {
                emptyList()
            } else {
                knownMerchantNames
                    .filter { name ->
                        name.contains(query, ignoreCase = true) && !name.equals(query, ignoreCase = true)
                    }.take(5)
            }
        }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookMerchantRulesTestTags.EDITOR_CARD),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (isEditing) {
                            R.string.passbook_merchant_rules_editor_edit_title
                        } else {
                            R.string.passbook_merchant_rules_editor_create_title
                        },
                    ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            PrivateSmsLabeledTextField(
                value = draftPattern,
                onValueChange = onPatternChange,
                label = stringResource(R.string.passbook_merchant_rules_pattern_label),
                placeholder = stringResource(R.string.passbook_merchant_rules_pattern_placeholder),
                errorMessage = patternErrorText,
                errorTestTag = PassbookMerchantRulesTestTags.PATTERN_ERROR,
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookMerchantRulesTestTags.PATTERN_INPUT),
            )
            Text(
                text = stringResource(R.string.passbook_merchant_rules_match_mode_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp,
            ) {
                RadioChip(
                    selected = draftMode == PassbookMerchantRuleMatchMode.EXACT,
                    onClick = { onModeChange(PassbookMerchantRuleMatchMode.EXACT) },
                    label = { Text(stringResource(R.string.passbook_merchant_rules_mode_exact)) },
                    modifier = Modifier.testTag(PassbookMerchantRulesTestTags.MODE_EXACT_CHIP),
                )
                RadioChip(
                    selected = draftMode == PassbookMerchantRuleMatchMode.CONTAINS,
                    onClick = { onModeChange(PassbookMerchantRuleMatchMode.CONTAINS) },
                    label = { Text(stringResource(R.string.passbook_merchant_rules_mode_contains)) },
                    modifier = Modifier.testTag(PassbookMerchantRulesTestTags.MODE_CONTAINS_CHIP),
                )
            }
            Text(
                text = stringResource(R.string.passbook_merchant_rules_target_category_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MerchantRuleCategorySelector(
                selectedCategoryKey = draftCategoryKey,
                customCategories = customCategories,
                onSelectCategoryKey = { key ->
                    onCategoryChange(key)
                    if (key.isKeepCurrent) {
                        isExtraActionsExpanded = true
                    }
                },
            )
            TextButton(
                onClick = { isExtraActionsExpanded = !isExtraActionsExpanded },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .disclosureState(isExtraActionsExpanded)
                        .testTag(PassbookMerchantRulesTestTags.MORE_ACTIONS_TOGGLE),
            ) {
                val toggleLabel =
                    if (isExtraActionsExpanded) {
                        stringResource(R.string.passbook_merchant_rules_more_actions_hide)
                    } else if (extraActionsCount > 0) {
                        stringResource(R.string.passbook_merchant_rules_more_actions_active, extraActionsCount)
                    } else {
                        stringResource(R.string.passbook_merchant_rules_more_actions_show)
                    }
                Text(toggleLabel, style = MaterialTheme.typography.labelLarge)
            }
            if (isExtraActionsExpanded) {
                PrivateSmsLabeledTextField(
                    value = draftRenameTo,
                    onValueChange = onRenameToChange,
                    label = stringResource(R.string.passbook_merchant_rules_rename_label),
                    placeholder = stringResource(R.string.passbook_merchant_rules_rename_placeholder),
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookMerchantRulesTestTags.RENAME_INPUT),
                )
                if (renameSuggestions.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        renameSuggestions.forEach { suggestion ->
                            PrivateSmsOutlinedButton(
                                onClick = { onRenameToChange(suggestion) },
                                modifier =
                                    Modifier.testTag(
                                        PassbookMerchantRulesTestTags.renameSuggestionChip(suggestion),
                                    ),
                            ) {
                                Text(suggestion, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                PrivateSmsLabeledTextField(
                    value = draftTagsInput,
                    onValueChange = onTagsInputChange,
                    label = stringResource(R.string.passbook_merchant_rules_tags_label),
                    placeholder = stringResource(R.string.passbook_merchant_rules_tags_placeholder),
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookMerchantRulesTestTags.TAGS_INPUT),
                )
                PrivateSmsToggleRow(
                    title = stringResource(R.string.passbook_merchant_rules_exclude_from_spend_title),
                    subtitle = stringResource(R.string.passbook_merchant_rules_exclude_from_spend_subtitle),
                    checked = draftExcludeFromSpend,
                    onCheckedChange = onExcludeFromSpendChange,
                    modifier = Modifier.testTag(PassbookMerchantRulesTestTags.EXCLUDE_FROM_SPEND_SWITCH),
                )
            }
            val hasPreviewablePattern = hasPreviewableMerchantRulePattern(draftPattern, draftMode, isContainsPatternTooShort)
            if (hasPreviewablePattern) {
                MerchantRuleLivePreviewCard(preview = preview)
            }
            if (formErrorText != null) {
                AccessibleInlineStatusText(
                    text = formErrorText,
                    tone = AccessibleInlineStatusTone.Error,
                    liveRegionMode = LiveRegionMode.Polite,
                    modifier = Modifier.testTag(PassbookMerchantRulesTestTags.FORM_ERROR),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Button(
                    onClick = onSave,
                    enabled = !isContainsPatternTooShort,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookMerchantRulesTestTags.SAVE_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_merchant_rules_save_action))
                }
                if (hasPreviewablePattern && preview.allConflictingTransactionIds.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onSaveAndApplyRetroactively,
                        enabled = !isContainsPatternTooShort,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookMerchantRulesTestTags.EDITOR_APPLY_RETROACTIVE_BUTTON),
                    ) {
                        Text(stringResource(R.string.passbook_merchant_rules_apply_retroactive_action))
                    }
                }
                TextButton(
                    onClick = onCancel,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookMerchantRulesTestTags.CANCEL_EDIT_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_merchant_rules_cancel_edit_action))
                }
            }
        }
    }
}

@Composable
private fun MerchantRuleCategorySelector(
    selectedCategoryKey: PassbookCategoryKey,
    customCategories: List<PassbookCustomCategory>,
    onSelectCategoryKey: (PassbookCategoryKey) -> Unit,
) {
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        horizontalSpacing = 6.dp,
        verticalSpacing = 6.dp,
    ) {
        RadioChip(
            selected = selectedCategoryKey.isKeepCurrent,
            onClick = { onSelectCategoryKey(PassbookCategoryKey.KEEP_CURRENT) },
            label = { Text("Keep current") },
            modifier = Modifier.testTag(PassbookMerchantRulesTestTags.KEEP_CURRENT_CATEGORY_CHIP),
        )
        PassbookExpenseCategory.entries.forEach { category ->
            val key = PassbookCategoryKey.of(category)
            RadioChip(
                selected = selectedCategoryKey == key,
                onClick = { onSelectCategoryKey(key) },
                label = { Text(stringResource(category.labelResId)) },
                leadingIcon = {
                    PassbookCategoryIconBadge(
                        iconKey = category.defaultIconKey,
                        colorToken = category.defaultColorToken,
                        badgeSize = 18.dp,
                        iconSize = 12.dp,
                    )
                },
                modifier = Modifier.testTag(PassbookMerchantRulesTestTags.categoryChip(key.rawKey)),
            )
        }
        customCategories.forEach { custom ->
            RadioChip(
                selected = selectedCategoryKey == custom.key,
                onClick = { onSelectCategoryKey(custom.key) },
                label = { Text(custom.label) },
                leadingIcon = {
                    PassbookCategoryIconBadge(
                        iconKey = custom.effectiveIconKey,
                        colorToken = custom.effectiveColorToken,
                        badgeSize = 18.dp,
                        iconSize = 12.dp,
                    )
                },
                modifier = Modifier.testTag(PassbookMerchantRulesTestTags.categoryChip(custom.key.rawKey)),
            )
        }
    }
}

@Composable
private fun MerchantRuleLivePreviewCard(preview: PassbookMerchantRuleMatchPreview) {
    val totalConflicts = preview.allConflictingTransactionIds.size
    val actionImpactParts =
        buildList {
            if (preview.renameAffectedCount > 0) add("Renames ${preview.renameAffectedCount}")
            if (preview.tagAffectedCount > 0) add("Tags ${preview.tagAffectedCount}")
            if (preview.exclusionAffectedCount > 0) add("Excludes ${preview.exclusionAffectedCount}")
        }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookMerchantRulesTestTags.PREVIEW_CARD),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_merchant_rules_preview_title),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.passbook_merchant_rules_preview_matches, preview.totalMatchedCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(PassbookMerchantRulesTestTags.PREVIEW_MATCHES),
            )
            if (actionImpactParts.isNotEmpty()) {
                Text(
                    text = actionImpactParts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Text(
                text =
                    if (totalConflicts > 0) {
                        stringResource(
                            R.string.passbook_merchant_rules_preview_conflicts,
                            totalConflicts,
                        )
                    } else {
                        stringResource(R.string.passbook_merchant_rules_preview_no_conflicts)
                    },
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (totalConflicts > 0) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(PassbookMerchantRulesTestTags.PREVIEW_CONFLICTS),
            )
        }
    }
}

@Composable
private fun MerchantRuleListItemCard(
    row: MerchantRuleDisplayRow,
    onEdit: () -> Unit,
    onApplyRetroactively: () -> Unit,
    onDelete: () -> Unit,
) {
    val modeLabel =
        stringResource(
            if (row.entry.matchMode == PassbookMerchantRuleMatchMode.EXACT) {
                R.string.passbook_merchant_rules_mode_exact
            } else {
                R.string.passbook_merchant_rules_mode_contains
            },
        )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookMerchantRulesTestTags.ruleRow(row.entry.matchMode, row.entry.pattern)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = row.entry.displayLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = modeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            val totalConflicts = row.preview.allConflictingTransactionIds.size
            val extraActionSummary = formatExtraRuleActionsSummary(row.entry)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = row.categoryLabel,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.passbook_merchant_rules_row_matches, row.preview.totalMatchedCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (totalConflicts > 0) {
                    Text(
                        text =
                            stringResource(
                                R.string.passbook_merchant_rules_row_conflicts,
                                totalConflicts,
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (extraActionSummary.isNotEmpty()) {
                Text(
                    text = extraActionSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(PassbookMerchantRulesTestTags.ACTION_SUMMARY),
                )
            }
            val editCd = stringResource(R.string.passbook_merchant_rules_edit_cd, row.entry.pattern)
            val deleteCd = stringResource(R.string.passbook_merchant_rules_delete_cd, row.entry.pattern)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = onEdit,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = editCd }
                            .testTag(PassbookMerchantRulesTestTags.editButton(row.entry.matchMode, row.entry.pattern)),
                ) {
                    Text(stringResource(R.string.passbook_merchant_rules_edit_action))
                }
                if (totalConflicts > 0) {
                    val applyRetroactiveCd =
                        stringResource(
                            R.string.passbook_merchant_rules_apply_retroactive_cd,
                            row.entry.pattern,
                        )
                    TextButton(
                        onClick = onApplyRetroactively,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = applyRetroactiveCd }
                                .testTag(
                                    PassbookMerchantRulesTestTags.applyButton(
                                        row.entry.matchMode,
                                        row.entry.pattern,
                                    ),
                                ),
                    ) {
                        Text(stringResource(R.string.passbook_merchant_rules_apply_retroactive_action))
                    }
                }
                TextButton(
                    onClick = onDelete,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = deleteCd }
                            .testTag(
                                PassbookMerchantRulesTestTags.deleteButton(
                                    row.entry.matchMode,
                                    row.entry.pattern,
                                ),
                            ),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_merchant_rules_delete_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

private fun resolveLocalizedCategoryLabel(
    key: PassbookCategoryKey,
    customCategoriesById: Map<String, PassbookCustomCategory>,
    resources: android.content.res.Resources,
): String {
    if (key.isKeepCurrent) return "Keep current category"
    val resolved = resolvePassbookCategory(key, customCategoriesById)
    return resolved.builtIn?.let { resources.getString(it.labelResId) } ?: resolved.label
}

@Composable
private fun merchantRuleValidationErrorText(error: PassbookMerchantRuleValidationError?): String? =
    when (error) {
        PassbookMerchantRuleValidationError.EMPTY_PATTERN ->
            stringResource(R.string.passbook_merchant_rules_error_empty)
        PassbookMerchantRuleValidationError.PATTERN_TOO_SHORT ->
            stringResource(R.string.passbook_merchant_rules_error_too_short)
        PassbookMerchantRuleValidationError.DUPLICATE_RULE ->
            stringResource(R.string.passbook_merchant_rules_error_duplicate)
        PassbookMerchantRuleValidationError.LIMIT_REACHED ->
            stringResource(R.string.passbook_merchant_rules_error_limit, MAX_MERCHANT_CATEGORY_RULES)
        PassbookMerchantRuleValidationError.INVALID_CATEGORY ->
            stringResource(R.string.passbook_merchant_rules_error_invalid_category)
        PassbookMerchantRuleValidationError.NO_ACTIONS_CONFIGURED ->
            "Configure at least one action (category, rename, tag, or exclude)."
        null -> null
    }

private fun formatExtraRuleActionsSummary(entry: PassbookMerchantRuleEntry): String =
    buildList {
        entry.renameMerchantTo?.let { add("Rename to $it") }
        if (entry.tagsToAdd.isNotEmpty()) add("Tags: ${entry.tagsToAdd.joinToString(", ")}")
        if (entry.excludeFromSpend) add("Exclude from spend")
    }.joinToString(" · ")

private fun collectKnownMerchantNames(
    allTransactions: List<FinancialTransaction>,
    exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    patternRules: List<PassbookMerchantPatternRule>,
): List<String> {
    val byLower = LinkedHashMap<String, String>()
    allTransactions.forEach { txn ->
        val candidate = normalizeMerchantRenameTarget(txn.merchantDisplayName) ?: return@forEach
        byLower.putIfAbsent(candidate.lowercase(Locale.ROOT), candidate)
    }
    exactRuleActions.values.forEach { action ->
        val candidate = action.normalizedRenameMerchantTo ?: return@forEach
        byLower.putIfAbsent(candidate.lowercase(Locale.ROOT), candidate)
    }
    patternRules.forEach { rule ->
        val candidate = normalizeMerchantRenameTarget(rule.renameMerchantTo) ?: return@forEach
        byLower.putIfAbsent(candidate.lowercase(Locale.ROOT), candidate)
    }
    return byLower.values.sortedBy { it.lowercase(Locale.ROOT) }
}

private fun isContainsRulePatternTooShort(
    draftPattern: String,
    draftMode: PassbookMerchantRuleMatchMode,
): Boolean =
    draftMode == PassbookMerchantRuleMatchMode.CONTAINS &&
        normalizeMerchantRuleKey(draftPattern).isNotEmpty() &&
        countMerchantRuleAlphanumericChars(draftPattern) < MIN_CONTAINS_RULE_ALPHANUMERIC_LENGTH

private fun hasPreviewableMerchantRulePattern(
    draftPattern: String,
    draftMode: PassbookMerchantRuleMatchMode,
    isContainsPatternTooShort: Boolean,
): Boolean =
    !isContainsPatternTooShort &&
        when (draftMode) {
            PassbookMerchantRuleMatchMode.EXACT -> normalizeExactMerchantRuleKey(draftPattern).isNotEmpty()
            PassbookMerchantRuleMatchMode.CONTAINS -> normalizeMerchantRuleKey(draftPattern).isNotEmpty()
        }

@Suppress("LongParameterList")
private fun buildMerchantRuleDisplayRows(
    exactRules: Map<String, PassbookCategoryKey>,
    exactRuleLabels: Map<String, String>,
    exactRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    patternRules: List<PassbookMerchantPatternRule>,
    merchantDisplayByCanonicalKey: Map<String, String>,
    batchPreviews: PassbookMerchantRuleBatchPreviews,
    resolveCategoryLabel: (PassbookCategoryKey) -> String,
): List<MerchantRuleDisplayRow> {
    val exactKeys = LinkedHashSet<String>(exactRules.size + exactRuleActions.size)
    exactKeys.addAll(exactRules.keys)
    exactKeys.addAll(exactRuleActions.keys)
    val entries =
        buildList(exactKeys.size + patternRules.size) {
            exactKeys
                .sorted()
                .forEach { pattern ->
                    val action = exactRuleActions[pattern]
                    val key = action?.effectiveCategoryKey ?: exactRules[pattern] ?: PassbookCategoryKey.KEEP_CURRENT
                    val label =
                        exactRuleLabels[pattern]?.takeIf { it.isNotBlank() }
                            ?: merchantDisplayByCanonicalKey[pattern]
                            ?: pattern
                    add(
                        PassbookMerchantRuleEntry(
                            pattern = pattern,
                            matchMode = PassbookMerchantRuleMatchMode.EXACT,
                            categoryKey = key,
                            displayLabel = label,
                            renameMerchantTo = action?.normalizedRenameMerchantTo,
                            tagsToAdd = action?.normalizedTagsToAdd.orEmpty(),
                            excludeFromSpend = action?.excludeFromSpend == true,
                        ),
                    )
                }
            patternRules
                .sortedBy { it.pattern }
                .forEach { rule ->
                    add(
                        PassbookMerchantRuleEntry(
                            pattern = rule.pattern,
                            matchMode = rule.matchMode,
                            categoryKey = rule.categoryKey,
                            renameMerchantTo = normalizeMerchantRenameTarget(rule.renameMerchantTo),
                            tagsToAdd = normalizeMerchantRuleTags(rule.tagsToAdd),
                            excludeFromSpend = rule.excludeFromSpend,
                        ),
                    )
                }
        }
    return entries.map { entry ->
        MerchantRuleDisplayRow(
            entry = entry,
            categoryLabel = resolveCategoryLabel(entry.categoryKey),
            preview = batchPreviews.previewFor(entry.matchMode, entry.pattern),
        )
    }
}

private fun filterMerchantRuleRows(
    rows: List<MerchantRuleDisplayRow>,
    searchQuery: String,
    modeFilter: RuleModeFilter,
): List<MerchantRuleDisplayRow> {
    val trimmed = searchQuery.trim()
    return rows.filter { row ->
        val matchesMode =
            when (modeFilter) {
                RuleModeFilter.ALL -> true
                RuleModeFilter.EXACT -> row.entry.matchMode == PassbookMerchantRuleMatchMode.EXACT
                RuleModeFilter.CONTAINS -> row.entry.matchMode == PassbookMerchantRuleMatchMode.CONTAINS
            }
        val matchesQuery =
            trimmed.isEmpty() ||
                row.entry.displayLabel.contains(trimmed, ignoreCase = true) ||
                row.entry.pattern.contains(trimmed, ignoreCase = true) ||
                row.categoryLabel.contains(trimmed, ignoreCase = true) ||
                row.entry.renameMerchantTo?.contains(trimmed, ignoreCase = true) == true ||
                row.entry.tagsToAdd.any { it.contains(trimmed, ignoreCase = true) }
        matchesMode && matchesQuery
    }
}
