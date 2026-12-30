package com.mysmsapp.privatesms.feature.finance

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsActionChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsBulkSelectionBar
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader

@Suppress("LongParameterList")
@Composable
internal fun PassbookActivityBulkSelectionBar(
    selectedCount: Int,
    allSelectedExcludedFromSpend: Boolean,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onRecategorizeClick: () -> Unit,
    onAddTagClick: () -> Unit,
    onToggleExcludeSpendClick: () -> Unit,
    modifier: Modifier = Modifier,
    excludeSpendEnabled: Boolean = selectedCount > 0,
    reconciliationActionsEnabled: Boolean = selectedCount > 0,
    onMarkClearedClick: (() -> Unit)? = null,
    onMarkUnclearedClick: (() -> Unit)? = null,
    mergeEnabled: Boolean = false,
    onMergeClick: (() -> Unit)? = null,
) {
    val actionsEnabled = selectedCount > 0
    PrivateSmsBulkSelectionBar(
        selectedCountText =
            pluralStringResource(
                R.plurals.passbook_bulk_selected_count,
                selectedCount,
                selectedCount,
            ),
        selectAllLabel = stringResource(R.string.passbook_bulk_select_all),
        clearSelectionLabel = stringResource(R.string.passbook_bulk_clear),
        onSelectAll = onSelectAllVisible,
        onClearSelection = onClearSelection,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        barTestTag = PassbookBulkSelectionTestTags.SELECTION_BAR,
        selectedCountTestTag = PassbookBulkSelectionTestTags.SELECTED_COUNT,
        selectAllTestTag = PassbookBulkSelectionTestTags.SELECT_ALL_BUTTON,
        clearSelectionTestTag = PassbookBulkSelectionTestTags.CLEAR_SELECTION_BUTTON,
    ) {
        Button(
            onClick = onRecategorizeClick,
            enabled = actionsEnabled,
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(PassbookBulkSelectionTestTags.RECATEGORIZE_BUTTON),
        ) {
            Icon(
                imageVector = Icons.Outlined.Category,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.passbook_bulk_action_category),
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        OutlinedButton(
            onClick = onAddTagClick,
            enabled = actionsEnabled,
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(PassbookBulkSelectionTestTags.ADD_TAG_BUTTON),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Label,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.passbook_bulk_action_tag),
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        OutlinedButton(
            onClick = onToggleExcludeSpendClick,
            enabled = actionsEnabled && excludeSpendEnabled,
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(PassbookBulkSelectionTestTags.TOGGLE_EXCLUDE_BUTTON),
        ) {
            Icon(
                imageVector =
                    if (allSelectedExcludedFromSpend) {
                        Icons.Outlined.Visibility
                    } else {
                        Icons.Outlined.VisibilityOff
                    },
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text =
                    if (allSelectedExcludedFromSpend) {
                        stringResource(R.string.passbook_bulk_action_include_spend)
                    } else {
                        stringResource(R.string.passbook_bulk_action_exclude_spend)
                    },
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        if (onMarkClearedClick != null) {
            OutlinedButton(
                onClick = onMarkClearedClick,
                enabled = actionsEnabled && reconciliationActionsEnabled,
                shape = CircleShape,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.passbook_bulk_action_mark_cleared),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        if (onMarkUnclearedClick != null) {
            OutlinedButton(
                onClick = onMarkUnclearedClick,
                enabled = actionsEnabled && reconciliationActionsEnabled,
                shape = CircleShape,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookBulkSelectionTestTags.MARK_UNCLEARED_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.passbook_bulk_action_mark_uncleared),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        if (onMergeClick != null) {
            OutlinedButton(
                onClick = onMergeClick,
                enabled = actionsEnabled && mergeEnabled,
                shape = CircleShape,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookBulkSelectionTestTags.MERGE_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.MergeType,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.passbook_bulk_action_merge),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassbookBulkCategorySheet(
    selectedCount: Int,
    customCategories: List<PassbookCustomCategory>,
    onSelectCategory: (PassbookCategoryKey?, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        contentWindowInsets = { WindowInsets.ime.union(BottomSheetDefaults.windowInsets) },
        testTag = PassbookBulkSelectionTestTags.CATEGORY_SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_bulk_category_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text =
                    pluralStringResource(
                        R.plurals.passbook_bulk_category_sheet_subtitle,
                        selectedCount,
                        selectedCount,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsActionChip(
                    onClick = { onSelectCategory(null, null) },
                    label = { Text(stringResource(R.string.passbook_bulk_category_auto_clear)) },
                    modifier = Modifier.testTag(PassbookBulkSelectionTestTags.CATEGORY_AUTO_OPTION),
                )
                PassbookExpenseCategory.entries.forEach { category ->
                    val key = PassbookCategoryKey.of(category)
                    val label = stringResource(category.labelResId)
                    PrivateSmsActionChip(
                        onClick = { onSelectCategory(key, label) },
                        label = { Text(label) },
                        leadingIcon = {
                            PassbookCategoryIconBadge(
                                iconKey = category.defaultIconKey,
                                colorToken = category.defaultColorToken,
                                badgeSize = 18.dp,
                                iconSize = 12.dp,
                            )
                        },
                        modifier = Modifier.testTag(PassbookBulkSelectionTestTags.categoryOptionTag(key)),
                    )
                }
                customCategories.forEach { custom ->
                    val key = PassbookCategoryKey.custom(custom.id)
                    PrivateSmsActionChip(
                        onClick = { onSelectCategory(key, custom.label) },
                        label = { Text(custom.label) },
                        leadingIcon = {
                            PassbookCategoryIconBadge(
                                iconKey = custom.effectiveIconKey,
                                colorToken = custom.effectiveColorToken,
                                badgeSize = 18.dp,
                                iconSize = 12.dp,
                            )
                        },
                        modifier = Modifier.testTag(PassbookBulkSelectionTestTags.categoryOptionTag(key)),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.passbook_cancel))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassbookBulkTagSheet(
    selectedCount: Int,
    availableTags: List<String>,
    onApplyTags: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var tagsInput by rememberSaveable { mutableStateOf("") }
    val parsedTags = parseTransactionTags(tagsInput)

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        contentWindowInsets = { WindowInsets.ime.union(BottomSheetDefaults.windowInsets) },
        testTag = PassbookBulkSelectionTestTags.TAG_SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_bulk_tag_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text =
                    pluralStringResource(
                        R.plurals.passbook_bulk_tag_sheet_subtitle,
                        selectedCount,
                        selectedCount,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PrivateSmsLabeledTextField(
                value = tagsInput,
                onValueChange = { tagsInput = it },
                label = stringResource(R.string.passbook_bulk_tag_input_label),
                placeholder = stringResource(R.string.passbook_bulk_tag_input_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookBulkSelectionTestTags.TAG_INPUT),
            )
            if (availableTags.isNotEmpty()) {
                SectionHeader(
                    title = stringResource(R.string.passbook_bulk_tag_quick_pick_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    availableTags.forEach { tag ->
                        val isChosen = parsedTags.any { it.equals(tag, ignoreCase = true) }
                        PrivateSmsFilterChip(
                            selected = isChosen,
                            onClick = {
                                val nextTags =
                                    if (isChosen) {
                                        parsedTags.filterNot { it.equals(tag, ignoreCase = true) }
                                    } else {
                                        parsedTags + tag
                                    }
                                tagsInput = formatTransactionTags(nextTags)
                            },
                            label = { Text("#$tag") },
                            modifier = Modifier.testTag(PassbookBulkSelectionTestTags.quickTagChipTag(tag)),
                        )
                    }
                }
            }
            AdaptiveActionRow(
                primaryAction = { actionModifier ->
                    Button(
                        onClick = { onApplyTags(parsedTags) },
                        enabled = parsedTags.isNotEmpty(),
                        shape = CircleShape,
                        modifier =
                            actionModifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookBulkSelectionTestTags.TAG_APPLY_BUTTON),
                    ) {
                        Text(stringResource(R.string.passbook_bulk_tag_apply_cta))
                    }
                },
                secondaryAction = { actionModifier ->
                    TextButton(
                        onClick = onDismiss,
                        modifier = actionModifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.passbook_cancel))
                    }
                },
            )
        }
    }
}

internal fun formatBulkActionSnackbarMessage(
    resources: Resources,
    kind: PassbookBulkActionKind,
): String =
    when (kind) {
        is PassbookBulkActionKind.Recategorized -> {
            val label = kind.categoryLabel?.trim().orEmpty()
            if (label.isEmpty()) {
                resources.getQuantityString(
                    R.plurals.passbook_bulk_snackbar_category_cleared,
                    kind.affectedCount,
                    kind.affectedCount,
                )
            } else {
                resources.getQuantityString(
                    R.plurals.passbook_bulk_snackbar_recategorized,
                    kind.affectedCount,
                    kind.affectedCount,
                    label,
                )
            }
        }
        is PassbookBulkActionKind.Tagged ->
            resources.getQuantityString(
                R.plurals.passbook_bulk_snackbar_tagged,
                kind.affectedCount,
                kind.affectedCount,
                kind.tagSummary,
            )
        is PassbookBulkActionKind.ExcludedFromSpend ->
            resources.getQuantityString(
                R.plurals.passbook_bulk_snackbar_excluded,
                kind.affectedCount,
                kind.affectedCount,
            )
        is PassbookBulkActionKind.IncludedInSpend ->
            resources.getQuantityString(
                R.plurals.passbook_bulk_snackbar_included,
                kind.affectedCount,
                kind.affectedCount,
            )
        is PassbookBulkActionKind.Merged ->
            resources.getString(R.string.passbook_bulk_snackbar_merged)
        is PassbookBulkActionKind.MarkedCleared ->
            formatBulkReconciliationSnackbarMessage(
                resources = resources,
                affectedCount = kind.affectedCount,
                skippedCount = kind.skippedReconciledCount,
                isCleared = true,
            )
        is PassbookBulkActionKind.MarkedUncleared ->
            formatBulkReconciliationSnackbarMessage(
                resources = resources,
                affectedCount = kind.affectedCount,
                skippedCount = kind.skippedReconciledCount,
                isCleared = false,
            )
    }

private fun formatBulkReconciliationSnackbarMessage(
    resources: Resources,
    affectedCount: Int,
    skippedCount: Int,
    isCleared: Boolean,
): String =
    if (skippedCount > 0) {
        val pluralRes =
            if (isCleared) {
                R.plurals.passbook_bulk_snackbar_marked_cleared_with_skipped
            } else {
                R.plurals.passbook_bulk_snackbar_marked_uncleared_with_skipped
            }
        resources.getQuantityString(pluralRes, affectedCount, affectedCount, skippedCount)
    } else {
        val pluralRes =
            if (isCleared) {
                R.plurals.passbook_bulk_snackbar_marked_cleared
            } else {
                R.plurals.passbook_bulk_snackbar_marked_uncleared
            }
        resources.getQuantityString(pluralRes, affectedCount, affectedCount)
    }
