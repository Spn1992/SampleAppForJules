@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveChipLabel
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.currentChipAvailableWidth
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.component.shouldWrapChipLabel
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.model.MAX_SAVED_FILTER_PRESET_NAME_LENGTH
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Immutable
data class PassbookSavedFilterPresetCallbacks(
    val onSaveCurrentFilters: ((String) -> PassbookSavedFilterPresetSaveResult)? = null,
    val onRenamePreset: ((String, String) -> PassbookSavedFilterPresetSaveResult)? = null,
    val onOverwritePreset: ((String) -> PassbookSavedFilterPresetSaveResult)? = null,
    val onRestorePreset: ((PassbookSavedFilterPreset) -> Unit)? = null,
    val onDeletePreset: ((String) -> Unit)? = null,
    val onApplyPreset: ((String) -> Unit)? = null,
    val onDismissFeedback: (() -> Unit)? = null,
)

val LocalPassbookSavedFilterPresetCallbacks =
    staticCompositionLocalOf { PassbookSavedFilterPresetCallbacks() }

object PassbookSavedFilterPresetTestTags {
    const val PRESET_STRIP = "passbook_saved_filter_preset_strip"
    const val PRESET_FEEDBACK_STATUS = "passbook_saved_filter_preset_feedback"
    const val PRESET_FEEDBACK_DISMISS_BUTTON = "passbook_saved_filter_preset_feedback_dismiss"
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
    onDismissFeedback: (() -> Unit)? = null,
) {
    if (presets.isEmpty() && feedback == null) return
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (presets.isNotEmpty()) {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag(PassbookSavedFilterPresetTestTags.PRESET_STRIP),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                presets.forEach { preset ->
                    key(preset.id) {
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
        }
        if (feedback != null) {
            val feedbackText = formatPresetFeedbackMessage(feedback)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 16.dp,
                            end = if (onDismissFeedback != null) 4.dp else 16.dp,
                            top = 2.dp,
                            bottom = 2.dp,
                        ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AccessibleInlineStatusText(
                    text = feedbackText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag(PassbookSavedFilterPresetTestTags.PRESET_FEEDBACK_STATUS),
                )
                if (onDismissFeedback != null) {
                    IconButton(
                        onClick = onDismissFeedback,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag(PassbookSavedFilterPresetTestTags.PRESET_FEEDBACK_DISMISS_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.passbook_saved_preset_feedback_dismiss_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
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
    val availableWidth = currentChipAvailableWidth()
    val shouldWrap = shouldWrapChipLabel(availableWidth = availableWidth)
    val maxChipWidth = (availableWidth - 32.dp - 48.dp).coerceAtLeast(120.dp)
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
                AdaptiveChipLabel(
                    text = preset.name,
                    availableWidth = availableWidth,
                )
            },
            modifier =
                Modifier
                    .then(if (shouldWrap) Modifier.widthIn(max = maxChipWidth) else Modifier)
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
                        .disclosureState(menuExpanded)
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
    onClearError: () -> Unit = {},
) {
    FlagSecureScreenEffect(enabled = true)
    var nameInput by rememberSaveable(initialName, isRename) { mutableStateOf(initialName) }
    val errorText = error?.let { stringResource(presetErrorMessageResId(it)) }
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
                        onClearError()
                    },
                    label = stringResource(R.string.passbook_saved_preset_name_label),
                    placeholder = stringResource(R.string.passbook_saved_preset_name_placeholder),
                    singleLine = true,
                    isError = errorText != null,
                    errorMessage = errorText,
                    errorTestTag = PassbookSavedFilterPresetTestTags.SAVE_ERROR_TEXT,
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
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.passbook_saved_preset_delete_title),
        impactSummary = stringResource(R.string.passbook_saved_preset_delete_body, presetName),
        confirmLabel = stringResource(R.string.passbook_saved_preset_menu_delete),
        cancelLabel = stringResource(R.string.passbook_cancel),
        onConfirm = onConfirmDelete,
        onDismiss = onDismiss,
        dialogTestTag = PassbookSavedFilterPresetTestTags.DELETE_CONFIRM_DIALOG,
        confirmTestTag = PassbookSavedFilterPresetTestTags.DELETE_CONFIRM_BUTTON,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
}

internal fun presetErrorMessageResId(error: PassbookSavedFilterPresetSaveError): Int =
    when (error) {
        PassbookSavedFilterPresetSaveError.BLANK_NAME ->
            R.string.passbook_saved_preset_error_blank
        PassbookSavedFilterPresetSaveError.DUPLICATE_NAME ->
            R.string.passbook_saved_preset_error_duplicate
        PassbookSavedFilterPresetSaveError.NO_SAVEABLE_FILTERS ->
            R.string.passbook_saved_preset_error_empty_filters
        PassbookSavedFilterPresetSaveError.LIMIT_REACHED ->
            R.string.passbook_saved_preset_error_limit
        PassbookSavedFilterPresetSaveError.LOCKED ->
            R.string.passbook_saved_preset_error_locked
    }

@Suppress("LongParameterList")
internal fun handleOverwriteSavedFilterPreset(
    preset: PassbookSavedFilterPreset,
    callbacks: PassbookSavedFilterPresetCallbacks,
    coroutineScope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    accessibilityManager: AccessibilityManager?,
    resources: Resources,
) {
    val overwriteCallback = callbacks.onOverwritePreset ?: return
    val previousSnapshot = preset
    when (val result = overwriteCallback.invoke(preset.id)) {
        is PassbookSavedFilterPresetSaveResult.Saved -> {
            val restoreCallback = callbacks.onRestorePreset
            val updatedMessage =
                resources.getString(
                    R.string.passbook_saved_preset_updated_snackbar,
                    result.preset.name,
                )
            val actionLabel =
                if (restoreCallback != null) {
                    resources.getString(R.string.passbook_bulk_undo_action)
                } else {
                    null
                }
            coroutineScope.launch {
                val snackbarResult =
                    showAccessibleActionSnackbar(
                        snackbarHostState = snackbarHostState,
                        accessibilityManager = accessibilityManager,
                        message = updatedMessage,
                        actionLabel = actionLabel,
                    )
                if (snackbarResult == SnackbarResult.ActionPerformed) {
                    restoreCallback?.invoke(previousSnapshot)
                }
            }
        }
        is PassbookSavedFilterPresetSaveResult.Error -> {
            val errorMessage = resources.getString(presetErrorMessageResId(result.reason))
            coroutineScope.launch {
                snackbarHostState.showSnackbar(message = errorMessage)
            }
        }
    }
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
    callbacks: PassbookSavedFilterPresetCallbacks,
    private val showSaveDialogState: MutableState<Boolean>,
    private val renamingPresetIdState: MutableState<String?>,
    private val deletingPresetIdState: MutableState<String?>,
    private val dialogErrorNameState: MutableState<String?>,
) {
    var callbacks: PassbookSavedFilterPresetCallbacks = callbacks
        internal set

    var showSaveDialog: Boolean
        get() = showSaveDialogState.value
        private set(value) {
            showSaveDialogState.value = value
        }

    var renamingPresetId: String?
        get() = renamingPresetIdState.value
        private set(value) {
            renamingPresetIdState.value = value
        }

    var deletingPresetId: String?
        get() = deletingPresetIdState.value
        private set(value) {
            deletingPresetIdState.value = value
        }

    var dialogError: PassbookSavedFilterPresetSaveError?
        get() =
            dialogErrorNameState.value?.let { name ->
                PassbookSavedFilterPresetSaveError.entries.firstOrNull { it.name == name }
            }
        private set(value) {
            dialogErrorNameState.value = value?.name
        }

    fun openSaveDialog() {
        dialogError = null
        renamingPresetId = null
        showSaveDialog = true
    }

    fun openRenameDialog(preset: PassbookSavedFilterPreset) {
        dialogError = null
        showSaveDialog = false
        renamingPresetId = preset.id
    }

    fun openDeleteDialog(preset: PassbookSavedFilterPreset) {
        deletingPresetId = preset.id
    }

    fun dismissSaveOrRename() {
        showSaveDialog = false
        renamingPresetId = null
        dialogError = null
    }

    fun reportDialogError(error: PassbookSavedFilterPresetSaveError) {
        dialogError = error
    }

    fun clearDialogError() {
        if (dialogErrorNameState.value != null) {
            dialogError = null
        }
    }

    fun dismissDelete() {
        deletingPresetId = null
    }

    fun reconcileWithPresets(presets: List<PassbookSavedFilterPreset>) {
        val pendingRenameId = renamingPresetId
        if (pendingRenameId != null && presets.none { it.id == pendingRenameId }) {
            renamingPresetId = null
            dialogError = null
        }
        val pendingDeleteId = deletingPresetId
        if (pendingDeleteId != null && presets.none { it.id == pendingDeleteId }) {
            deletingPresetId = null
        }
    }

    fun clearAll() {
        showSaveDialog = false
        renamingPresetId = null
        deletingPresetId = null
        dialogError = null
    }
}

@Composable
internal fun rememberPassbookSavedFilterPresetUiController(isFinanceLocked: Boolean): PassbookSavedFilterPresetUiController {
    val callbacks = LocalPassbookSavedFilterPresetCallbacks.current
    val showSaveDialogState = rememberSaveable { mutableStateOf(false) }
    val renamingPresetIdState = rememberSaveable { mutableStateOf<String?>(null) }
    val deletingPresetIdState = rememberSaveable { mutableStateOf<String?>(null) }
    val dialogErrorNameState = rememberSaveable { mutableStateOf<String?>(null) }
    val controller =
        remember(showSaveDialogState, renamingPresetIdState, deletingPresetIdState, dialogErrorNameState) {
            PassbookSavedFilterPresetUiController(
                callbacks = callbacks,
                showSaveDialogState = showSaveDialogState,
                renamingPresetIdState = renamingPresetIdState,
                deletingPresetIdState = deletingPresetIdState,
                dialogErrorNameState = dialogErrorNameState,
            )
        }
    controller.callbacks = callbacks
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
    val presets = effectiveState.savedFilterPresets
    val renamingPresetId = controller.renamingPresetId
    val deletingPresetId = controller.deletingPresetId
    LaunchedEffect(presets, renamingPresetId, deletingPresetId) {
        controller.reconcileWithPresets(presets)
    }
    val renamingPreset = renamingPresetId?.let { id -> presets.firstOrNull { it.id == id } }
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
            onClearError = controller::clearDialogError,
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
    val deletingPreset = deletingPresetId?.let { id -> presets.firstOrNull { it.id == id } }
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

    if ((showManualCashEditor || showManualRecurringSheet) && !state.isFinanceLocked) {
        val knownMerchantNames =
            remember(
                summary.allTransactions,
                state.exactMerchantRuleActions,
                state.merchantPatternRules,
            ) {
                collectKnownMerchantNames(
                    allTransactions = summary.allTransactions,
                    exactRuleActions = state.exactMerchantRuleActions,
                    patternRules = state.merchantPatternRules,
                )
            }

        if (showManualCashEditor) {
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
                knownMerchantNames = knownMerchantNames,
                onDismiss = onDismissManualCashEditor,
                onSave = onSaveManualCashExpense,
                onSaveWithCategoryKey = onSaveManualCashWithCategoryKey,
                onSaveRecurringTemplate = onSaveManualRecurringTemplate,
                onDelete = editingManualCashExpense?.let { onDeleteManualCashExpense },
            )
        }

        if (showManualRecurringSheet) {
            PassbookManualRecurringTemplateSheet(
                existingTemplate = editingManualRecurringTemplate,
                defaultEpochMillis = state.referenceTimeMillis,
                hideBalances = hideBalances,
                customCategories = state.customCategories,
                knownMerchantNames = knownMerchantNames,
                onDismiss = onDismissManualRecurringSheet,
                onSave = onSaveManualRecurringTemplate,
                onDelete = editingManualRecurringTemplate?.let { onDeleteManualRecurringTemplate },
            )
        }
    }
}
