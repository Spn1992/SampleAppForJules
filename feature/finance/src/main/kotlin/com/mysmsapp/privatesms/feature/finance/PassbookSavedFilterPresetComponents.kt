package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.model.MAX_SAVED_FILTER_PRESET_NAME_LENGTH
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect

@Immutable
data class PassbookSavedFilterPresetCallbacks(
    val onSaveCurrentFilters: ((String) -> PassbookSavedFilterPresetSaveResult)? = null,
    val onRenamePreset: ((String, String) -> PassbookSavedFilterPresetSaveResult)? = null,
    val onOverwritePreset: ((String) -> PassbookSavedFilterPresetSaveResult)? = null,
    val onDeletePreset: ((String) -> Unit)? = null,
    val onApplyPreset: ((String) -> Unit)? = null,
)

val LocalPassbookSavedFilterPresetCallbacks =
    staticCompositionLocalOf { PassbookSavedFilterPresetCallbacks() }

object PassbookSavedFilterPresetTestTags {
    const val PRESET_STRIP = "passbook_saved_filter_preset_strip"
    const val PRESET_FEEDBACK_STATUS = "passbook_saved_filter_preset_feedback"
    const val SAVE_DIALOG = "passbook_save_filter_preset_dialog"
    const val SAVE_NAME_INPUT = "passbook_save_filter_preset_name_input"
    const val SAVE_FACET_SUMMARY = "passbook_save_filter_preset_facet_summary"
    const val SAVE_ERROR_TEXT = "passbook_save_filter_preset_error"
    const val SAVE_CONFIRM_BUTTON = "passbook_save_filter_preset_confirm"
    const val DELETE_CONFIRM_DIALOG = "passbook_delete_filter_preset_dialog"
    const val DELETE_CONFIRM_BUTTON = "passbook_delete_filter_preset_confirm"
    const val MENU_RENAME = "passbook_preset_menu_rename"
    const val MENU_OVERWRITE = "passbook_preset_menu_overwrite"
    const val MENU_DELETE = "passbook_preset_menu_delete"

    fun presetChip(presetId: String): String = "passbook_saved_filter_preset_chip_$presetId"

    fun presetOptionsButton(presetId: String): String = "passbook_saved_filter_preset_options_$presetId"
}

@Suppress("LongParameterList")
@Composable
internal fun PassbookSavedFilterPresetStrip(
    presets: List<PassbookSavedFilterPreset>,
    activePresetId: String?,
    hasSaveableFilters: Boolean,
    feedback: PassbookSavedFilterPresetFeedback?,
    onApplyPreset: (PassbookSavedFilterPreset) -> Unit,
    onRequestRenamePreset: (PassbookSavedFilterPreset) -> Unit,
    onOverwritePreset: (PassbookSavedFilterPreset) -> Unit,
    onRequestDeletePreset: (PassbookSavedFilterPreset) -> Unit,
) {
    if (presets.isEmpty() && feedback == null) return
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (presets.isNotEmpty()) {
            LazyRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookSavedFilterPresetTestTags.PRESET_STRIP),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(items = presets, key = { it.id }) { preset ->
                    SavedFilterPresetChipItem(
                        preset = preset,
                        selected = preset.id == activePresetId,
                        hasSaveableFilters = hasSaveableFilters,
                        onApply = { onApplyPreset(preset) },
                        onRename = { onRequestRenamePreset(preset) },
                        onOverwrite = { onOverwritePreset(preset) },
                        onDelete = { onRequestDeletePreset(preset) },
                    )
                }
            }
        }
        if (feedback != null) {
            val feedbackText = formatPresetFeedbackMessage(feedback)
            AccessibleInlineStatusText(
                text = feedbackText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(horizontal = 16.dp, vertical = 2.dp)
                        .testTag(PassbookSavedFilterPresetTestTags.PRESET_FEEDBACK_STATUS),
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SavedFilterPresetChipItem(
    preset: PassbookSavedFilterPreset,
    selected: Boolean,
    hasSaveableFilters: Boolean,
    onApply: () -> Unit,
    onRename: () -> Unit,
    onOverwrite: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember(preset.id) { mutableStateOf(false) }
    val chipDescription =
        if (selected) {
            stringResource(R.string.passbook_saved_preset_chip_selected_cd, preset.name)
        } else {
            stringResource(R.string.passbook_saved_preset_chip_cd, preset.name)
        }
    Row(verticalAlignment = Alignment.CenterVertically) {
        PrivateSmsFilterChip(
            selected = selected,
            onClick = onApply,
            label = {
                Text(
                    text = preset.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = chipDescription }
                    .testTag(PassbookSavedFilterPresetTestTags.presetChip(preset.id)),
        )
        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag(PassbookSavedFilterPresetTestTags.presetOptionsButton(preset.id)),
            ) {
                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = stringResource(R.string.passbook_saved_preset_options_cd, preset.name),
                    modifier = Modifier.size(18.dp),
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.passbook_saved_preset_menu_rename)) },
                    onClick = {
                        menuExpanded = false
                        onRename()
                    },
                    modifier = Modifier.testTag(PassbookSavedFilterPresetTestTags.MENU_RENAME),
                )
                if (hasSaveableFilters) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.passbook_saved_preset_menu_overwrite)) },
                        onClick = {
                            menuExpanded = false
                            onOverwrite()
                        },
                        modifier = Modifier.testTag(PassbookSavedFilterPresetTestTags.MENU_OVERWRITE),
                    )
                }
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.passbook_saved_preset_menu_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                    modifier = Modifier.testTag(PassbookSavedFilterPresetTestTags.MENU_DELETE),
                )
            }
        }
    }
}

@Composable
private fun formatPresetFeedbackMessage(feedback: PassbookSavedFilterPresetFeedback): String =
    when {
        feedback.skippedAccount && feedback.skippedCategory ->
            stringResource(R.string.passbook_saved_preset_skipped_account_and_category, feedback.presetName)
        feedback.skippedAccount ->
            stringResource(R.string.passbook_saved_preset_skipped_account, feedback.presetName)
        else ->
            stringResource(R.string.passbook_saved_preset_skipped_category, feedback.presetName)
    }

@Suppress("LongParameterList")
@Composable
internal fun PassbookSaveOrRenameFilterPresetDialog(
    isRename: Boolean,
    initialName: String,
    facetSummaryVisual: String?,
    facetSummarySpoken: String?,
    error: PassbookSavedFilterPresetSaveError?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    var nameInput by remember(initialName, isRename) { mutableStateOf(initialName) }
    val errorText = presetErrorMessage(error)
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title =
            stringResource(
                if (isRename) {
                    R.string.passbook_saved_preset_rename_title
                } else {
                    R.string.passbook_saved_preset_save_title
                },
            ),
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                securePolicy = SecureFlagPolicy.SecureOn,
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .testTag(PassbookSavedFilterPresetTestTags.SAVE_DIALOG),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PrivateSmsLabeledTextField(
                    value = nameInput,
                    onValueChange = { updated ->
                        nameInput = updated.take(MAX_SAVED_FILTER_PRESET_NAME_LENGTH)
                    },
                    label = stringResource(R.string.passbook_saved_preset_name_label),
                    placeholder = stringResource(R.string.passbook_saved_preset_name_placeholder),
                    singleLine = true,
                    isError = errorText != null,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookSavedFilterPresetTestTags.SAVE_NAME_INPUT),
                )
                if (!facetSummaryVisual.isNullOrBlank()) {
                    Text(
                        text = facetSummaryVisual,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .semantics {
                                    if (!facetSummarySpoken.isNullOrBlank()) {
                                        contentDescription = facetSummarySpoken
                                    }
                                }.testTag(PassbookSavedFilterPresetTestTags.SAVE_FACET_SUMMARY),
                    )
                }
                if (errorText != null) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag(PassbookSavedFilterPresetTestTags.SAVE_ERROR_TEXT),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(nameInput) },
                modifier = Modifier.testTag(PassbookSavedFilterPresetTestTags.SAVE_CONFIRM_BUTTON),
            ) {
                Text(
                    text =
                        stringResource(
                            if (isRename) {
                                R.string.passbook_saved_preset_rename_confirm
                            } else {
                                R.string.passbook_saved_preset_save_confirm
                            },
                        ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    )
}

@Composable
internal fun PassbookDeleteFilterPresetDialog(
    presetName: String,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.passbook_saved_preset_delete_title),
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.testTag(PassbookSavedFilterPresetTestTags.DELETE_CONFIRM_DIALOG),
        text = { Text(stringResource(R.string.passbook_saved_preset_delete_body, presetName)) },
        confirmButton = {
            Button(
                onClick = onConfirmDelete,
                modifier = Modifier.testTag(PassbookSavedFilterPresetTestTags.DELETE_CONFIRM_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_saved_preset_menu_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    )
}

@Composable
private fun presetErrorMessage(error: PassbookSavedFilterPresetSaveError?): String? =
    when (error) {
        null -> null
        PassbookSavedFilterPresetSaveError.BLANK_NAME ->
            stringResource(R.string.passbook_saved_preset_error_blank)
        PassbookSavedFilterPresetSaveError.DUPLICATE_NAME ->
            stringResource(R.string.passbook_saved_preset_error_duplicate)
        PassbookSavedFilterPresetSaveError.NO_SAVEABLE_FILTERS ->
            stringResource(R.string.passbook_saved_preset_error_empty_filters)
        PassbookSavedFilterPresetSaveError.LIMIT_REACHED ->
            stringResource(R.string.passbook_saved_preset_error_limit)
        PassbookSavedFilterPresetSaveError.LOCKED ->
            stringResource(R.string.passbook_saved_preset_error_locked)
    }

@Suppress("LongParameterList")
@Composable
internal fun buildSavedFilterFacetSummary(
    selectedAccountLabel: String?,
    selectedCategoryKey: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory>,
    searchQuery: String,
    directionFilter: PassbookDirectionFilter,
    reconciliationFilter: PassbookReconciliationFilter,
    selectedCurrencyCode: String?,
    availableCurrencyCodes: List<String>,
    selectedTag: String?,
    minAmountPaise: Long?,
    maxAmountPaise: Long?,
    hideBalances: Boolean,
): Pair<String, String>? {
    val visualParts = ArrayList<String>()
    val spokenParts = ArrayList<String>()
    selectedAccountLabel?.takeIf { it.isNotBlank() }?.let {
        visualParts.add(it)
        spokenParts.add(it)
    }
    if (selectedCategoryKey != null) {
        val resolved = resolvePassbookCategory(selectedCategoryKey, customCategories)
        val label = resolved.builtIn?.let { stringResource(it.labelResId) } ?: resolved.label
        visualParts.add(label)
        spokenParts.add(label)
    }
    if (searchQuery.isNotBlank()) {
        val label = stringResource(R.string.passbook_active_filter_search, searchQuery.trim())
        visualParts.add(label)
        spokenParts.add(label)
    }
    if (directionFilter != PassbookDirectionFilter.ALL) {
        val label = stringResource(directionFilter.labelResId)
        visualParts.add(label)
        spokenParts.add(label)
    }
    if (reconciliationFilter != PassbookReconciliationFilter.ALL) {
        val label = stringResource(reconciliationFilter.labelResId)
        visualParts.add(label)
        spokenParts.add(label)
    }
    if (selectedCurrencyCode != null) {
        val label = stringResource(R.string.passbook_active_filter_currency, selectedCurrencyCode)
        visualParts.add(label)
        spokenParts.add(label)
    }
    if (selectedTag != null) {
        val label = stringResource(R.string.passbook_active_filter_tag, selectedTag)
        visualParts.add(label)
        spokenParts.add(label)
    }
    if (minAmountPaise != null || maxAmountPaise != null) {
        val currencyCode =
            resolvePassbookAmountFilterCurrencyCode(
                selectedCurrencyCode = selectedCurrencyCode,
                availableCurrencyCodes = availableCurrencyCodes,
            )
        val labels =
            passbookAmountFilterChipLabels(
                minAmountPaise = minAmountPaise,
                maxAmountPaise = maxAmountPaise,
                hideBalances = hideBalances,
                currencyCode = currencyCode,
            )
        visualParts.add(labels.visualLabel)
        spokenParts.add(labels.spokenLabel)
    }
    if (visualParts.isEmpty()) return null
    val visual = stringResource(R.string.passbook_saved_preset_summary_prefix, visualParts.joinToString(" · "))
    val spoken = stringResource(R.string.passbook_saved_preset_summary_prefix, spokenParts.joinToString(", "))
    return visual to spoken
}

@Stable
internal class PassbookSavedFilterPresetUiController(
    val callbacks: PassbookSavedFilterPresetCallbacks,
) {
    var showSaveDialog by mutableStateOf(false)
        private set
    var renamingPreset by mutableStateOf<PassbookSavedFilterPreset?>(null)
        private set
    var deletingPreset by mutableStateOf<PassbookSavedFilterPreset?>(null)
        private set
    var dialogError by mutableStateOf<PassbookSavedFilterPresetSaveError?>(null)
        private set

    fun openSaveDialog() {
        dialogError = null
        renamingPreset = null
        showSaveDialog = true
    }

    fun openRenameDialog(preset: PassbookSavedFilterPreset) {
        dialogError = null
        showSaveDialog = false
        renamingPreset = preset
    }

    fun openDeleteDialog(preset: PassbookSavedFilterPreset) {
        deletingPreset = preset
    }

    fun dismissSaveOrRename() {
        showSaveDialog = false
        renamingPreset = null
        dialogError = null
    }

    fun reportDialogError(error: PassbookSavedFilterPresetSaveError) {
        dialogError = error
    }

    fun dismissDelete() {
        deletingPreset = null
    }

    fun clearAll() {
        showSaveDialog = false
        renamingPreset = null
        deletingPreset = null
        dialogError = null
    }
}

@Composable
internal fun rememberPassbookSavedFilterPresetUiController(isFinanceLocked: Boolean): PassbookSavedFilterPresetUiController {
    val callbacks = LocalPassbookSavedFilterPresetCallbacks.current
    val controller = remember(callbacks) { PassbookSavedFilterPresetUiController(callbacks) }
    LaunchedEffect(isFinanceLocked) {
        if (isFinanceLocked) controller.clearAll()
    }
    return controller
}

@Suppress("LongParameterList")
@Composable
internal fun PassbookSavedFilterPresetDialogsHost(
    isFinanceLocked: Boolean,
    controller: PassbookSavedFilterPresetUiController,
    selectedAccountLabel: String?,
    effectiveState: PassbookUiState,
    rawState: PassbookUiState,
    hideBalances: Boolean,
) {
    if (isFinanceLocked) return
    val renamingPreset = controller.renamingPreset
    if (controller.showSaveDialog || renamingPreset != null) {
        val facetSummary =
            if (renamingPreset == null) {
                buildSavedFilterFacetSummary(
                    selectedAccountLabel = selectedAccountLabel,
                    selectedCategoryKey = effectiveState.effectiveSelectedCategoryKey,
                    customCategories = rawState.customCategories,
                    searchQuery = rawState.searchQuery,
                    directionFilter = rawState.directionFilter,
                    reconciliationFilter = effectiveState.reconciliationFilter,
                    selectedCurrencyCode = effectiveState.selectedCurrencyCode,
                    availableCurrencyCodes = effectiveState.availableCurrencyCodes,
                    selectedTag = effectiveState.selectedTag,
                    minAmountPaise = effectiveState.minAmountPaise,
                    maxAmountPaise = effectiveState.maxAmountPaise,
                    hideBalances = hideBalances,
                )
            } else {
                null
            }
        PassbookSaveOrRenameFilterPresetDialog(
            isRename = renamingPreset != null,
            initialName = renamingPreset?.name.orEmpty(),
            facetSummaryVisual = facetSummary?.first,
            facetSummarySpoken = facetSummary?.second,
            error = controller.dialogError,
            onDismiss = controller::dismissSaveOrRename,
            onConfirm = { rawName ->
                val result =
                    if (renamingPreset != null) {
                        controller.callbacks.onRenamePreset?.invoke(renamingPreset.id, rawName)
                    } else {
                        controller.callbacks.onSaveCurrentFilters?.invoke(rawName)
                    }
                when (result) {
                    is PassbookSavedFilterPresetSaveResult.Saved,
                    null,
                    -> controller.dismissSaveOrRename()
                    is PassbookSavedFilterPresetSaveResult.Error -> controller.reportDialogError(result.reason)
                }
            },
        )
    }
    val deletingPreset = controller.deletingPreset
    if (deletingPreset != null) {
        PassbookDeleteFilterPresetDialog(
            presetName = deletingPreset.name,
            onDismiss = controller::dismissDelete,
            onConfirmDelete = {
                controller.callbacks.onDeletePreset?.invoke(deletingPreset.id)
                controller.dismissDelete()
            },
        )
    }
}

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun PassbookManualEntryAndPresetDialogsHost(
    state: PassbookUiState,
    effectiveState: PassbookUiState,
    summary: com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary,
    hideBalances: Boolean,
    selectedAccountDisplayName: String?,
    savedFilterPresetController: PassbookSavedFilterPresetUiController,
    showManualCashEditor: Boolean,
    editingManualCashExpense: ManualCashExpense?,
    duplicateManualCashDraft: ManualCashExpense?,
    duplicateManualCashCategoryKey: PassbookCategoryKey?,
    showManualRecurringSheet: Boolean,
    editingManualRecurringTemplate: ManualRecurringTemplate?,
    onDismissManualCashEditor: () -> Unit,
    onSaveManualCashExpense: (ManualCashExpense) -> Unit,
    onSaveManualCashWithCategoryKey: (ManualCashExpense, PassbookCategoryKey?) -> Unit,
    onSaveManualRecurringTemplate: (ManualRecurringTemplate) -> Unit,
    onDeleteManualCashExpense: (String) -> Unit,
    onDismissManualRecurringSheet: () -> Unit,
    onDeleteManualRecurringTemplate: (String) -> Unit,
) {
    PassbookSavedFilterPresetDialogsHost(
        isFinanceLocked = state.isFinanceLocked,
        controller = savedFilterPresetController,
        selectedAccountLabel = selectedAccountDisplayName,
        effectiveState = effectiveState,
        rawState = state,
        hideBalances = hideBalances,
    )

    if (showManualCashEditor && !state.isFinanceLocked) {
        val editingInitialCategoryKey =
            editingManualCashExpense?.let { expense ->
                state.effectiveCategoryKeyOverrides[expense.id]
                    ?: expense.category?.let(PassbookCategoryKey::of)
            }
        PassbookManualCashEditorSheet(
            existingExpense = editingManualCashExpense,
            prefillDraft = if (editingManualCashExpense == null) duplicateManualCashDraft else null,
            defaultEpochMillis = state.referenceTimeMillis,
            hideBalances = hideBalances,
            customCategories = state.customCategories,
            initialCategoryKey = editingInitialCategoryKey ?: duplicateManualCashCategoryKey,
            availableAccounts = summary.accounts,
            manualAccounts = state.manualAccounts,
            accountNicknames = state.accountNicknames,
            onDismiss = onDismissManualCashEditor,
            onSave = onSaveManualCashExpense,
            onSaveWithCategoryKey = onSaveManualCashWithCategoryKey,
            onSaveRecurringTemplate = onSaveManualRecurringTemplate,
            onDelete = editingManualCashExpense?.let { onDeleteManualCashExpense },
        )
    }

    if (showManualRecurringSheet && !state.isFinanceLocked) {
        PassbookManualRecurringTemplateSheet(
            existingTemplate = editingManualRecurringTemplate,
            defaultEpochMillis = state.referenceTimeMillis,
            hideBalances = hideBalances,
            customCategories = state.customCategories,
            onDismiss = onDismissManualRecurringSheet,
            onSave = onSaveManualRecurringTemplate,
            onDelete = editingManualRecurringTemplate?.let { onDeleteManualRecurringTemplate },
        )
    }
}
