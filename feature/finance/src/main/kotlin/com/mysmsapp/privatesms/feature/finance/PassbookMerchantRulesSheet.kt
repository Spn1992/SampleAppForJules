@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassbookMerchantRulesSheet(
    exactRules: Map<String, PassbookCategoryKey>,
    patternRules: List<PassbookMerchantPatternRule>,
    customCategories: List<PassbookCustomCategory>,
    allTransactions: List<FinancialTransaction>,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    initialDraftPattern: String = "",
    exactRuleLabels: Map<String, String> = emptyMap(),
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
) {
    val resources = LocalResources.current
    val customCategoriesById = remember(customCategories) { customCategories.associateBy { it.id } }

    var searchQuery by remember { mutableStateOf("") }
    var modeFilter by remember { mutableStateOf(RuleModeFilter.ALL) }
    var isEditorOpen by remember(initialDraftPattern) { mutableStateOf(initialDraftPattern.isNotBlank()) }
    var editingOriginal by remember { mutableStateOf<PassbookMerchantRuleEntry?>(null) }
    var draftPattern by remember(initialDraftPattern) { mutableStateOf(initialDraftPattern) }
    var draftMode by remember { mutableStateOf(PassbookMerchantRuleMatchMode.CONTAINS) }
    var draftCategoryKey by remember { mutableStateOf(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)) }
    var validationError by remember { mutableStateOf<PassbookMerchantRuleValidationError?>(null) }
    var pendingDeleteRule by remember { mutableStateOf<PassbookMerchantRuleEntry?>(null) }
    var pendingRetroactiveApply by remember { mutableStateOf<PendingRetroactiveApply?>(null) }
    var appliedFeedbackCount by remember { mutableStateOf<Int?>(null) }

    val previewState =
        rememberMerchantRulesAsyncPreviewState(
            exactRules = exactRules,
            exactRuleLabels = exactRuleLabels,
            patternRules = patternRules,
            customCategoriesById = customCategoriesById,
            allTransactions = allTransactions,
            categoryKeyOverrides = categoryKeyOverrides,
            draftPattern = draftPattern,
            draftMode = draftMode,
            draftCategoryKey = draftCategoryKey,
            editingOriginal = editingOriginal,
            resources = resources,
        )
    val allRows = previewState.allRows
    val filteredRows =
        remember(allRows, searchQuery, modeFilter) {
            filterMerchantRuleRows(allRows, searchQuery, modeFilter)
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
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
                        editingOriginal = null
                        draftPattern = ""
                        draftMode = PassbookMerchantRuleMatchMode.CONTAINS
                        draftCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
                        validationError = null
                        isEditorOpen = true
                    },
                )
            }

            appliedFeedbackCount?.let { clearedCount ->
                item(key = "merchant_rules_feedback_banner", contentType = "feedback_banner") {
                    MerchantRulesAppliedFeedbackBanner(clearedCount = clearedCount)
                }
            }

            if (isEditorOpen) {
                item(key = "merchant_rules_editor_card", contentType = "editor_card") {
                    MerchantRuleEditorCard(
                        isEditing = editingOriginal != null,
                        draftPattern = draftPattern,
                        draftMode = draftMode,
                        draftCategoryKey = draftCategoryKey,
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
                        onSave = {
                            val original = editingOriginal
                            when (
                                val result =
                                    onSaveRule(
                                        draftPattern,
                                        draftMode,
                                        draftCategoryKey,
                                        original?.pattern,
                                        original?.matchMode,
                                    )
                            ) {
                                is PassbookMerchantRuleSaveResult.Saved -> {
                                    validationError = null
                                    editingOriginal = null
                                    draftPattern = ""
                                    isEditorOpen = false
                                }

                                is PassbookMerchantRuleSaveResult.Invalid -> {
                                    validationError = result.error
                                }
                            }
                        },
                        onSaveAndApplyRetroactively = {
                            val original = editingOriginal
                            when (
                                val result =
                                    onSaveRule(
                                        draftPattern,
                                        draftMode,
                                        draftCategoryKey,
                                        original?.pattern,
                                        original?.matchMode,
                                    )
                            ) {
                                is PassbookMerchantRuleSaveResult.Saved -> {
                                    validationError = null
                                    editingOriginal = null
                                    draftPattern = ""
                                    isEditorOpen = false
                                    val savedEntry = result.rule
                                    val conflictCount =
                                        computeSavedRuleConflictCount(
                                            preparedTransactions = previewState.preparedTransactions,
                                            compiledRuleIndex = previewState.compiledRuleIndex,
                                            allTransactions = allTransactions,
                                            exactRules = exactRules,
                                            patternRules = patternRules,
                                            categoryKeyOverrides = categoryKeyOverrides,
                                            savedEntry = savedEntry,
                                            replacingOriginal = original,
                                        )
                                    if (conflictCount > 0) {
                                        pendingRetroactiveApply =
                                            PendingRetroactiveApply(
                                                entry = savedEntry,
                                                categoryLabel =
                                                    resolveLocalizedCategoryLabel(
                                                        savedEntry.categoryKey,
                                                        customCategoriesById,
                                                        resources,
                                                    ),
                                                conflictCount = conflictCount,
                                            )
                                    }
                                }

                                is PassbookMerchantRuleSaveResult.Invalid -> {
                                    validationError = result.error
                                }
                            }
                        },
                        onCancel = {
                            isEditorOpen = false
                            editingOriginal = null
                            validationError = null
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
                            editingOriginal = row.entry
                            draftPattern = row.entry.displayLabel
                            draftMode = row.entry.matchMode
                            draftCategoryKey = row.entry.categoryKey
                            validationError = null
                            isEditorOpen = true
                        },
                        onApplyRetroactively = {
                            pendingRetroactiveApply =
                                PendingRetroactiveApply(
                                    entry = row.entry,
                                    categoryLabel = row.categoryLabel,
                                    conflictCount = row.preview.conflictingOverrideCount,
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
                    onClick = onDismiss,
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
            val cleared =
                onApplyRuleRetroactively(
                    pending.entry.pattern,
                    pending.entry.matchMode,
                    pending.entry.categoryKey,
                )
            if (cleared > 0) {
                appliedFeedbackCount = cleared
            }
        },
        onDismissApply = { pendingRetroactiveApply = null },
    )
}

@Suppress("LongParameterList")
@Composable
private fun rememberMerchantRulesAsyncPreviewState(
    exactRules: Map<String, PassbookCategoryKey>,
    exactRuleLabels: Map<String, String>,
    patternRules: List<PassbookMerchantPatternRule>,
    customCategoriesById: Map<String, PassbookCustomCategory>,
    allTransactions: List<FinancialTransaction>,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    draftPattern: String,
    draftMode: PassbookMerchantRuleMatchMode,
    draftCategoryKey: PassbookCategoryKey,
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
        initialValue = if (exactRules.isEmpty() && patternRules.isEmpty()) CompiledMerchantRuleIndex.EMPTY else null,
        key1 = exactRules,
        key2 = patternRules,
    ) {
        value =
            if (exactRules.isEmpty() && patternRules.isEmpty()) {
                CompiledMerchantRuleIndex.EMPTY
            } else {
                withContext(Dispatchers.Default) {
                    CompiledMerchantRuleIndex.compile(
                        exactRules = exactRules,
                        patternRules = patternRules,
                    )
                }
            }
    }
    val baseRows =
        remember(exactRules, exactRuleLabels, patternRules, customCategoriesById, resources) {
            buildMerchantRuleDisplayRows(
                exactRules = exactRules,
                exactRuleLabels = exactRuleLabels,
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
                patternRules,
                customCategoriesById,
                categoryKeyOverrides,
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
                )
            }
        value =
            buildMerchantRuleDisplayRows(
                exactRules = exactRules,
                exactRuleLabels = exactRuleLabels,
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
            categoryKeyOverrides = categoryKeyOverrides,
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
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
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
                categoryKeyOverrides,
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
                )
            }
    }
    return draftPreview
}

@Suppress("LongParameterList")
private fun computeSavedRuleConflictCount(
    preparedTransactions: PreparedMerchantRuleTransactions?,
    compiledRuleIndex: CompiledMerchantRuleIndex?,
    allTransactions: List<FinancialTransaction>,
    exactRules: Map<String, PassbookCategoryKey>,
    patternRules: List<PassbookMerchantPatternRule>,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    savedEntry: PassbookMerchantRuleEntry,
    replacingOriginal: PassbookMerchantRuleEntry?,
): Int {
    val prepared = preparedTransactions ?: PreparedMerchantRuleTransactions.from(allTransactions)
    val compiled =
        compiledRuleIndex ?: CompiledMerchantRuleIndex.compile(
            exactRules = exactRules,
            patternRules = patternRules,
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
        ).conflictingOverrideCount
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MerchantRuleEditorCard(
    isEditing: Boolean,
    draftPattern: String,
    draftMode: PassbookMerchantRuleMatchMode,
    draftCategoryKey: PassbookCategoryKey,
    customCategories: List<PassbookCustomCategory>,
    validationError: PassbookMerchantRuleValidationError?,
    preview: PassbookMerchantRuleMatchPreview,
    onPatternChange: (String) -> Unit,
    onModeChange: (PassbookMerchantRuleMatchMode) -> Unit,
    onCategoryChange: (PassbookCategoryKey) -> Unit,
    onSave: () -> Unit,
    onSaveAndApplyRetroactively: () -> Unit,
    onCancel: () -> Unit,
) {
    val isContainsPatternTooShort = isContainsRulePatternTooShort(draftPattern, draftMode)
    val effectiveValidationError =
        validationError ?: if (isContainsPatternTooShort) PassbookMerchantRuleValidationError.PATTERN_TOO_SHORT else null
    val errorText = merchantRuleValidationErrorText(effectiveValidationError)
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
                errorMessage = errorText,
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
                onSelectCategoryKey = onCategoryChange,
            )
            val hasPreviewablePattern = hasPreviewableMerchantRulePattern(draftPattern, draftMode, isContainsPatternTooShort)
            if (hasPreviewablePattern) {
                MerchantRuleLivePreviewCard(preview = preview)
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
                if (hasPreviewablePattern && preview.conflictingOverrideCount > 0) {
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
        PassbookExpenseCategory.entries.forEach { category ->
            val key = PassbookCategoryKey.of(category)
            RadioChip(
                selected = selectedCategoryKey == key,
                onClick = { onSelectCategoryKey(key) },
                label = { Text(stringResource(category.labelResId)) },
                modifier = Modifier.testTag(PassbookMerchantRulesTestTags.categoryChip(key.rawKey)),
            )
        }
        customCategories.forEach { custom ->
            RadioChip(
                selected = selectedCategoryKey == custom.key,
                onClick = { onSelectCategoryKey(custom.key) },
                label = { Text(custom.label) },
                modifier = Modifier.testTag(PassbookMerchantRulesTestTags.categoryChip(custom.key.rawKey)),
            )
        }
    }
}

@Composable
private fun MerchantRuleLivePreviewCard(preview: PassbookMerchantRuleMatchPreview) {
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
            Text(
                text =
                    if (preview.conflictingOverrideCount > 0) {
                        stringResource(
                            R.string.passbook_merchant_rules_preview_conflicts,
                            preview.conflictingOverrideCount,
                        )
                    } else {
                        stringResource(R.string.passbook_merchant_rules_preview_no_conflicts)
                    },
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (preview.conflictingOverrideCount > 0) {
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

@OptIn(ExperimentalLayoutApi::class)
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
                if (row.preview.conflictingOverrideCount > 0) {
                    Text(
                        text =
                            stringResource(
                                R.string.passbook_merchant_rules_row_conflicts,
                                row.preview.conflictingOverrideCount,
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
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
                if (row.preview.conflictingOverrideCount > 0) {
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
        null -> null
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
    patternRules: List<PassbookMerchantPatternRule>,
    merchantDisplayByCanonicalKey: Map<String, String>,
    batchPreviews: PassbookMerchantRuleBatchPreviews,
    resolveCategoryLabel: (PassbookCategoryKey) -> String,
): List<MerchantRuleDisplayRow> {
    val entries =
        buildList(exactRules.size + patternRules.size) {
            exactRules.entries
                .sortedBy { it.key }
                .forEach { (pattern, key) ->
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
                row.categoryLabel.contains(trimmed, ignoreCase = true)
        matchesMode && matchesQuery
    }
}
