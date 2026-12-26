package com.mysmsapp.privatesms.feature.scheduler

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

internal fun resolveEffectiveFilterCounts(state: SchedulerUiState): SchedulerFilterCounts {
    if (state.filterCounts.all > 0 || state.hasActiveSearchOrFilter || state.isFilteredEmpty) {
        return state.filterCounts
    }
    val visibleTotal = state.needsAttentionItems.size + state.scheduledItems.size + state.sentItems.size
    if (visibleTotal == 0) {
        return state.filterCounts
    }
    return SchedulerFilterCounts(
        all = visibleTotal,
        needsAttention = state.needsAttentionItems.size,
        upcoming = state.scheduledItems.count { !it.isPaused },
        paused = state.scheduledItems.count { it.isPaused },
        recurring = state.scheduledItems.count { !it.recurrenceBadgeLabel.isNullOrBlank() },
        sent = state.sentItems.size,
    )
}

@Composable
internal fun SchedulerSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    PrivateSmsSearchField(
        value = query,
        onValueChange = onQueryChange,
        label = stringResource(R.string.scheduler_search_label),
        placeholder = stringResource(R.string.scheduler_search_placeholder),
        clearButtonContentDescription = stringResource(R.string.scheduler_search_clear_cd),
        clearButtonTestTag = SchedulerTestTags.SEARCH_CLEAR_BUTTON,
        onClear = onClearQuery,
        shape = CircleShape,
        colors =
            OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                unfocusedBorderColor = extendedColors.controlBorder,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
            ),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag(SchedulerTestTags.SEARCH_INPUT),
    )
}

@Composable
internal fun SchedulerStatusFilterRow(
    selectedFilter: SchedulerStatusFilter,
    counts: SchedulerFilterCounts,
    onSelectFilter: (SchedulerStatusFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup()
                .testTag(SchedulerTestTags.FILTER_ROW),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (filter in SchedulerStatusFilter.entries) {
            val isSelected = selectedFilter == filter
            val label = stringResource(schedulerStatusFilterLabelRes(filter))
            val count = counts.countFor(filter)
            val chipLabel = stringResource(R.string.scheduler_filter_chip_count_format, label, count)
            val chipCd = pluralStringResource(R.plurals.scheduler_filter_chip_cd, count, label, count)
            PrivateSmsFilterChip(
                selected = isSelected,
                onClick = { onSelectFilter(filter) },
                role = Role.RadioButton,
                label = {
                    Text(
                        text = chipLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier =
                    Modifier
                        .testTag(SchedulerTestTags.filterChip(filter))
                        .semantics { contentDescription = chipCd },
            )
        }
    }
}

@StringRes
private fun schedulerStatusFilterLabelRes(filter: SchedulerStatusFilter): Int =
    when (filter) {
        SchedulerStatusFilter.ALL -> R.string.scheduler_filter_all
        SchedulerStatusFilter.NEEDS_ATTENTION -> R.string.scheduler_filter_needs_attention
        SchedulerStatusFilter.UPCOMING -> R.string.scheduler_filter_upcoming
        SchedulerStatusFilter.PAUSED -> R.string.scheduler_filter_paused
        SchedulerStatusFilter.RECURRING -> R.string.scheduler_filter_recurring
        SchedulerStatusFilter.SENT -> R.string.scheduler_filter_sent
    }

@Composable
internal fun SchedulerFilteredEmptyState(
    onResetClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AccessibleStatePlaceholder(
        kind = AccessibleStatePlaceholderKind.Empty,
        title = stringResource(R.string.scheduler_filtered_empty_title),
        message = stringResource(R.string.scheduler_filtered_empty_body),
        icon = Icons.Outlined.SearchOff,
        titleIsHeading = true,
        actionLabel = stringResource(R.string.scheduler_filtered_empty_reset_cta),
        onActionClick = onResetClick,
        actionTestTag = SchedulerTestTags.FILTERED_EMPTY_RESET_BUTTON,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp)
                .testTag(SchedulerTestTags.FILTERED_EMPTY_STATE),
    )
}
