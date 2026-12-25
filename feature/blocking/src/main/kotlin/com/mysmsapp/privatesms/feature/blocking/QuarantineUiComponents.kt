package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleListEmptyState
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsBulkSelectionBar
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField

@Composable
internal fun QuarantineSearchAndFilterBar(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedReasonFilter: QuarantineReasonFilter,
    onSelectReasonFilter: (QuarantineReasonFilter) -> Unit,
    showEmptyQuarantineAction: Boolean,
    isFilteredScope: Boolean,
    onEmptyQuarantineClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSelectionMode: Boolean = false,
    showSelectAction: Boolean = false,
    onToggleSelectionMode: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PrivateSmsSearchField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            label = stringResource(R.string.blocking_quarantine_search_label),
            placeholder = stringResource(R.string.blocking_quarantine_search_placeholder),
            clearButtonContentDescription = stringResource(R.string.blocking_quarantine_search_clear_cd),
            clearButtonTestTag = "blocking_quarantine_search_clear_btn",
            shape = MaterialTheme.shapes.large,
            colors = OutlinedTextFieldDefaults.colors(),
            leadingIcon = Icons.Filled.Search,
            clearIcon = Icons.Filled.Close,
            singleLineLabelAndPlaceholder = true,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("blocking_quarantine_search_input"),
        )

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup()
                    .testTag("blocking_quarantine_reason_filter_row"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (filter in QuarantineReasonFilter.entries) {
                val labelRes =
                    when (filter) {
                        QuarantineReasonFilter.ALL -> R.string.blocking_quarantine_filter_all
                        QuarantineReasonFilter.SPAM -> R.string.blocking_quarantine_filter_spam
                        QuarantineReasonFilter.UNKNOWN_SENDER -> R.string.blocking_quarantine_filter_unknown_sender
                        QuarantineReasonFilter.BLOCKED_RULE -> R.string.blocking_quarantine_filter_blocked_rule
                    }
                PrivateSmsFilterChip(
                    selected = filter == selectedReasonFilter,
                    onClick = { onSelectReasonFilter(filter) },
                    label = { Text(stringResource(labelRes)) },
                    modifier = Modifier.testTag("blocking_quarantine_filter_${filter.name.lowercase()}"),
                )
            }
        }

        if (showSelectAction || showEmptyQuarantineAction) {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("blocking_quarantine_action_row"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (showSelectAction) {
                    TextButton(
                        onClick = onToggleSelectionMode,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("blocking_quarantine_select_btn"),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (isSelectionMode) {
                                        R.string.blocking_cancel
                                    } else {
                                        R.string.blocking_quarantine_select_cta
                                    },
                                ),
                        )
                    }
                }
                if (showEmptyQuarantineAction) {
                    TextButton(
                        onClick = onEmptyQuarantineClick,
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("blocking_empty_quarantine_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text =
                                stringResource(
                                    if (isFilteredScope) {
                                        R.string.blocking_quarantine_empty_filtered_cta
                                    } else {
                                        R.string.blocking_quarantine_empty_cta
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun QuarantineSelectionBar(
    selectedCount: Int,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onRestoreSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    modifier: Modifier = Modifier,
    onBlockSelectedSenders: () -> Unit = {},
) {
    PrivateSmsBulkSelectionBar(
        selectedCountText =
            pluralStringResource(
                R.plurals.blocking_quarantine_selected_count,
                selectedCount,
                selectedCount,
            ),
        selectAllLabel = stringResource(R.string.blocking_quarantine_select_all_cta),
        clearSelectionLabel = stringResource(R.string.blocking_quarantine_clear_selection_cta),
        onSelectAll = onSelectAllVisible,
        onClearSelection = onClearSelection,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        barTestTag = "blocking_quarantine_selection_bar",
        selectedCountTestTag = "blocking_quarantine_selected_count",
        selectAllTestTag = "blocking_quarantine_select_all_btn",
        clearSelectionTestTag = "blocking_quarantine_clear_selection_btn",
    ) {
        Button(
            onClick = onRestoreSelected,
            enabled = selectedCount > 0,
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("blocking_quarantine_bulk_restore_btn"),
        ) {
            Text(text = stringResource(R.string.blocking_quarantine_restore_selected_cta))
        }
        PrivateSmsOutlinedButton(
            onClick = onBlockSelectedSenders,
            enabled = selectedCount > 0,
            modifier = Modifier.testTag("blocking_quarantine_bulk_block_btn"),
        ) {
            Text(text = stringResource(R.string.blocking_quarantine_block_selected_cta))
        }
        OutlinedButton(
            onClick = onDeleteSelected,
            enabled = selectedCount > 0,
            shape = CircleShape,
            colors =
                ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("blocking_quarantine_bulk_delete_btn"),
        ) {
            Text(text = stringResource(R.string.blocking_quarantine_delete_selected_cta))
        }
    }
}

@Composable
internal fun QuarantineFilteredEmptyContent(
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AccessibleListEmptyState(
        icon = Icons.Outlined.SearchOff,
        title = stringResource(R.string.blocking_quarantine_filtered_empty_title),
        message = stringResource(R.string.blocking_quarantine_filtered_empty_body),
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .testTag("blocking_quarantined_filtered_empty_state"),
    ) {
        Button(
            onClick = onClearFilters,
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("blocking_quarantine_clear_filters_btn"),
        ) {
            Text(stringResource(R.string.blocking_quarantine_clear_filters_cta))
        }
    }
}
