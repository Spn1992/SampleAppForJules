package com.mysmsapp.privatesms.feature.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.SmsCategory

@Composable
fun OfflineSearchRoute(
    onOpenConversation: (String, Long, String?) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OfflineSearchViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()

    OfflineSearchTab(
        results = state.results,
        query = state.query,
        onQueryChange = viewModel::onQueryChange,
        onOpenConversation = { address -> onOpenConversation(address, -1L, null) },
        onOpenConversationThread = { address, threadId -> onOpenConversation(address, threadId, null) },
        onOpenConversationResult = onOpenConversation,
        categoriesByMetaId = state.categoriesByMetaId,
        isDualSimAvailable = state.isDualSimAvailable,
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
        onToggleUnreadOnly = viewModel::toggleUnreadOnly,
        onToggleLinksOnly = viewModel::toggleLinksOnly,
        onCycleMediaFilter = viewModel::cycleMediaFilter,
        onContactFilterChange = viewModel::setContactFilter,
        onToggleStarredOnly = viewModel::toggleStarredOnly,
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
    onOpenConversationResult: ((String, Long, String?) -> Unit)? = null,
    categoriesByMetaId: Map<Long, SmsCategory> = emptyMap(),
    isDualSimAvailable: Boolean = true,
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
    onToggleUnreadOnly: () -> Unit = {},
    onToggleLinksOnly: () -> Unit = {},
    onCycleMediaFilter: () -> Unit = {},
    onContactFilterChange: (String) -> Unit = {},
    onToggleStarredOnly: () -> Unit = {},
) {
    val showSearchResultsMode = query.isNotBlank() || filters.hasActiveFilters
    var showContactFilterField by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OfflineSearchHeader()

        OfflineSearchInputField(
            query = query,
            isLoading = isLoading,
            onQueryChange = onQueryChange,
            onClearQuery = onClearQuery,
        )

        if (isLoading) {
            LinearProgressIndicator(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("offline_search_loading_bar"),
            )
        }

        OfflineSearchFilterRow(
            filters = filters,
            isDualSimAvailable = isDualSimAvailable,
            onToggleCategoryFilter = onToggleCategoryFilter,
            onCycleDateRange = onCycleDateRange,
            onCycleSimFilter = onCycleSimFilter,
            onToggleAttachmentsOnly = onToggleAttachmentsOnly,
            onToggleAmountOnly = onToggleAmountOnly,
            onClearFilters = {
                showContactFilterField = false
                onClearFilters()
            },
            onToggleUnreadOnly = onToggleUnreadOnly,
            onToggleLinksOnly = onToggleLinksOnly,
            onCycleMediaFilter = onCycleMediaFilter,
            isContactFilterExpanded = showContactFilterField,
            onToggleContactFilterExpanded = { showContactFilterField = !showContactFilterField },
            onToggleStarredOnly = onToggleStarredOnly,
        )

        if (showContactFilterField || filters.contactFilter.isNotBlank()) {
            OfflineSearchContactFilterField(
                contactFilter = filters.contactFilter,
                onContactFilterChange = onContactFilterChange,
                onClose = { showContactFilterField = false },
            )
        }

        if (errorMessage != null) {
            OfflineSearchErrorBanner(
                errorMessage = errorMessage,
                onRetry = onRetrySearch,
            )
        }

        if (!showSearchResultsMode) {
            OfflineSearchRecentSection(
                recentQueries = recentQueries,
                onSelectRecentQuery = onSelectRecentQuery,
                onDeleteRecentQuery = onDeleteRecentQuery,
                onClearAllRecentQueries = onClearAllRecentQueries,
                modifier = Modifier.weight(1f),
            )
        } else if (!isLoading && results.isEmpty()) {
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        }.testTag("offline_search_empty_results"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "No matching inbox messages found.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            OfflineSearchResultsList(
                results = results,
                query = query,
                categoriesByMetaId = categoriesByMetaId,
                onResultClick = { item ->
                    when {
                        onOpenConversationResult != null ->
                            onOpenConversationResult(item.address, item.threadId, item.canonicalMessageId())
                        onOpenConversationThread != null ->
                            onOpenConversationThread(item.address, item.threadId)
                        else -> onOpenConversation(item.address)
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun OfflineSearchInputField(
    query: String,
    isLoading: Boolean,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("offline_search_input"),
        singleLine = true,
        shape = RoundedCornerShape(24.dp),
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
        placeholder = { Text("Search inbox messages offline…") },
    )
}

@Composable
private fun OfflineSearchErrorBanner(
    errorMessage: String,
    onRetry: () -> Unit,
) {
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Warning,
        modifier = Modifier.testTag("offline_search_error_state"),
        trailingContent = {
            Button(
                onClick = onRetry,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("offline_search_retry_button"),
            ) {
                Text("Retry")
            }
        },
    )
}

@Composable
private fun OfflineSearchRecentSection(
    recentQueries: List<String>,
    onSelectRecentQuery: (String) -> Unit,
    onDeleteRecentQuery: (String) -> Unit,
    onClearAllRecentQueries: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    if (recentQueries.isEmpty()) {
        Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Search inbox messages offline. Locked Vault and Trash messages are strictly excluded.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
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
    }
}

@Composable
private fun OfflineSearchResultsList(
    results: List<MessageMetaRecord>,
    query: String,
    categoriesByMetaId: Map<Long, SmsCategory>,
    onResultClick: (MessageMetaRecord) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = buildMatchSummaryText(results.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("offline_search_match_summary"),
        )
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
                OfflineSearchResultCard(
                    item = item,
                    query = query,
                    category = categoriesByMetaId[item.messageMetaId],
                    onClick = { onResultClick(item) },
                )
            }
        }
    }
}
