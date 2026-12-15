package com.mysmsapp.privatesms.feature.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CurrencyRupee
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.SmsCategory

@Composable
fun OfflineSearchRoute(
    onOpenConversation: (String, Long) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OfflineSearchViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()

    OfflineSearchTab(
        results = state.results,
        query = state.query,
        onQueryChange = viewModel::onQueryChange,
        onOpenConversation = { address -> onOpenConversation(address, -1L) },
        onOpenConversationThread = onOpenConversation,
        isLoading = state.isLoading,
        errorMessage = state.errorMessage,
        filters = state.filters,
        recentQueries = state.recentQueries,
        onClearQuery = viewModel::clearQuery,
        onSelectRecentQuery = viewModel::selectRecentQuery,
        onDeleteRecentQuery = viewModel::deleteRecentQuery,
        onClearAllRecentQueries = viewModel::clearAllRecentQueries,
        onToggleCategoryFilter = viewModel::toggleCategoryFilter,
        onCycleDateRange = viewModel::cycleDateRange,
        onCycleSimFilter = viewModel::cycleSimFilter,
        onToggleAttachmentsOnly = viewModel::toggleAttachmentsOnly,
        onToggleAmountOnly = viewModel::toggleAmountOnly,
        onClearFilters = viewModel::clearFilters,
        onRetrySearch = viewModel::retrySearch,
        modifier = modifier,
    )
}

@Composable
fun OfflineSearchTab(
    results: List<MessageMetaRecord>,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenConversationThread: ((String, Long) -> Unit)? = null,
    isLoading: Boolean = false,
    errorMessage: String? = null,
    filters: SearchFilterCriteria = SearchFilterCriteria(),
    recentQueries: List<String> = emptyList(),
    onClearQuery: () -> Unit = { onQueryChange("") },
    onSelectRecentQuery: (String) -> Unit = { onQueryChange(it) },
    onDeleteRecentQuery: (String) -> Unit = {},
    onClearAllRecentQueries: () -> Unit = {},
    onToggleCategoryFilter: (SmsCategory) -> Unit = {},
    onCycleDateRange: () -> Unit = {},
    onCycleSimFilter: () -> Unit = {},
    onToggleAttachmentsOnly: () -> Unit = {},
    onToggleAmountOnly: () -> Unit = {},
    onClearFilters: () -> Unit = {},
    onRetrySearch: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Offline Search",
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
            modifier = Modifier.semantics { heading() },
        )

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("offline_search_input"),
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Search inbox",
                )
            },
            trailingIcon = {
                if (isLoading) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        modifier =
                            Modifier
                                .size(20.dp)
                                .testTag("offline_search_loading"),
                    )
                } else if (query.isNotEmpty()) {
                    IconButton(
                        onClick = onClearQuery,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("offline_search_clear_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Clear search query",
                        )
                    }
                }
            },
            label = { Text("Offline Search (RRN, UMN, Merchant, Sender)") },
            placeholder = { Text("Search inbox messages offline…") },
        )

        if (isLoading) {
            LinearProgressIndicator(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("offline_search_loading_bar"),
            )
        }

        // Filter chips: Category, Date, SIM, Attachment, Amount
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .testTag("offline_search_filters_row"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = filters.category == SmsCategory.TRANSACTIONS,
                onClick = { onToggleCategoryFilter(SmsCategory.TRANSACTIONS) },
                label = { Text("Transactions") },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_transactions"),
            )
            FilterChip(
                selected = filters.category == SmsCategory.PROMOTIONS,
                onClick = { onToggleCategoryFilter(SmsCategory.PROMOTIONS) },
                label = { Text("Promotions") },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_promotions"),
            )
            FilterChip(
                selected = filters.category == SmsCategory.PERSONAL,
                onClick = { onToggleCategoryFilter(SmsCategory.PERSONAL) },
                label = { Text("Personal") },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_personal"),
            )
            FilterChip(
                selected = filters.dateRange != SearchDateRange.ANY,
                onClick = onCycleDateRange,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.CalendarToday,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(filters.dateRange.label) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_date"),
            )
            FilterChip(
                selected = filters.simFilter != SearchSimFilter.ANY,
                onClick = onCycleSimFilter,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.SimCard,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(filters.simFilter.label) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_sim"),
            )
            FilterChip(
                selected = filters.attachmentsOnly,
                onClick = onToggleAttachmentsOnly,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.AttachFile,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text("Attachments") },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_attachments"),
            )
            FilterChip(
                selected = filters.amountOnly,
                onClick = onToggleAmountOnly,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.CurrencyRupee,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text("Amounts") },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_amounts"),
            )
            if (filters.hasActiveFilters) {
                TextButton(
                    onClick = onClearFilters,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("search_clear_filters_button"),
                ) {
                    Text("Reset")
                }
            }
        }

        if (errorMessage != null) {
            Surface(
                color = colors.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("offline_search_error_state"),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = onRetrySearch,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Retry")
                    }
                }
            }
        }

        if (query.isBlank()) {
            if (recentQueries.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Recent searches (encrypted on device)",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = onClearAllRecentQueries,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("clear_all_recent_searches"),
                    ) {
                        Text("Clear all")
                    }
                }
                LazyColumn(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("recent_searches_list"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(recentQueries.withIndex().toList(), key = { it.value }) { (idx, recent) ->
                        Surface(
                            color = colors.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(role = Role.Button) { onSelectRecentQuery(recent) }
                                    .testTag("recent_search_item_$idx"),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.History,
                                    contentDescription = null,
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = recent,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { onDeleteRecentQuery(recent) },
                                    modifier =
                                        Modifier
                                            .size(48.dp)
                                            .testTag("delete_recent_search_$idx"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Delete recent search $recent",
                                        tint = colors.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Search inbox messages offline. Locked Vault and Trash messages are strictly excluded.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        } else if (!isLoading && results.isEmpty()) {
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("offline_search_empty_results"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "No matching inbox messages found.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("offline_search_results"),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(results, key = { it.messageMetaId }) { item ->
                    Surface(
                        color = colors.surfaceContainerLow,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(role = Role.Button) {
                                    if (onOpenConversationThread != null) {
                                        onOpenConversationThread(item.address, item.threadId)
                                    } else {
                                        onOpenConversation(item.address)
                                    }
                                }.testTag("offline_search_result_${item.messageMetaId}"),
                    ) {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = item.displayTitle.ifBlank { item.address },
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.previewSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                        }
                    }
                }
            }
        }
    }
}
