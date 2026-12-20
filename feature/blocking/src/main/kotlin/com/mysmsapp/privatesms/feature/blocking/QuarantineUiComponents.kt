package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip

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
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("blocking_quarantine_search_input"),
            singleLine = true,
            label = {
                Text(
                    text = stringResource(R.string.blocking_quarantine_search_label),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            placeholder = {
                Text(
                    text = stringResource(R.string.blocking_quarantine_search_placeholder),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                )
            },
            trailingIcon =
                if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = { onSearchQueryChange("") },
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("blocking_quarantine_search_clear_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.blocking_quarantine_search_clear_cd),
                            )
                        }
                    }
                } else {
                    null
                },
            shape = MaterialTheme.shapes.large,
        )

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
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

@Composable
internal fun QuarantineSelectionBar(
    selectedCount: Int,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onRestoreSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag("blocking_quarantine_selection_bar"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.blocking_quarantine_selected_count,
                            selectedCount,
                            selectedCount,
                        ),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("blocking_quarantine_selected_count"),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = onSelectAllVisible,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("blocking_quarantine_select_all_btn"),
                    ) {
                        Text(text = stringResource(R.string.blocking_quarantine_select_all_cta))
                    }
                    TextButton(
                        onClick = onClearSelection,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("blocking_quarantine_clear_selection_btn"),
                    ) {
                        Text(text = stringResource(R.string.blocking_quarantine_clear_selection_cta))
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
    }
}

@Composable
internal fun QuarantineFilteredEmptyContent(
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp)
                .testTag("blocking_quarantined_filtered_empty_state"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier =
                    Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
            ) {
                Icon(
                    imageVector = Icons.Outlined.SearchOff,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(42.dp),
                )
                Text(
                    text = stringResource(R.string.blocking_quarantine_filtered_empty_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.blocking_quarantine_filtered_empty_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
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
}
