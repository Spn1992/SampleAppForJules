package com.mysmsapp.privatesms.feature.search

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.SmsCategory

@Composable
fun OfflineSearchRoute(
    onOpenConversation: (String, Long, String?) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OfflineSearchViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasRequestedContactsOnce by rememberSaveable { mutableStateOf(false) }

    val contactsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            val activity = context.findActivity()
            val permanentlyDenied =
                !granted &&
                    hasRequestedContactsOnce &&
                    activity != null &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(
                        activity,
                        Manifest.permission.READ_CONTACTS,
                    )
            viewModel.onContactsPermissionResult(
                granted = granted,
                permanentlyDenied = permanentlyDenied,
            )
        }

    val launchContactsPermissionOrSettings: () -> Unit = {
        val activity = context.findActivity()
        val shouldOpenSettings =
            state.isContactsPermissionPermanentlyDenied ||
                (
                    hasRequestedContactsOnce &&
                        activity != null &&
                        !ActivityCompat.shouldShowRequestPermissionRationale(
                            activity,
                            Manifest.permission.READ_CONTACTS,
                        )
                )
        if (shouldOpenSettings) {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        } else {
            hasRequestedContactsOnce = true
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    viewModel.refreshContactsPermission()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    OfflineSearchTab(
        results = state.results,
        query = state.query,
        onQueryChange = viewModel::onQueryChange,
        onOpenConversation = { address ->
            viewModel.recordCurrentQueryAsRecent()
            onOpenConversation(address, -1L, null)
        },
        onOpenConversationThread = { address, threadId ->
            viewModel.recordCurrentQueryAsRecent()
            onOpenConversation(address, threadId, null)
        },
        onOpenConversationResult = { address, threadId, messageId ->
            viewModel.recordCurrentQueryAsRecent()
            onOpenConversation(address, threadId, messageId)
        },
        categoriesByMetaId = state.categoriesByMetaId,
        isDualSimAvailable = state.isDualSimAvailable,
        isContactsPermissionGranted = state.isContactsPermissionGranted,
        isContactsPermissionPermanentlyDenied = state.isContactsPermissionPermanentlyDenied,
        onRequestContactsPermission = launchContactsPermissionOrSettings,
        isLoading = state.isLoading,
        errorMessage = state.errorMessageRes?.let { stringResource(it) } ?: state.errorMessage,
        filters = state.filters,
        recentQueries = state.recentQueries,
        onClearQuery = viewModel::clearQuery,
        onSelectRecentQuery = viewModel::selectRecentQuery,
        onDeleteRecentQuery = viewModel::deleteRecentQuery,
        onClearAllRecentQueries = viewModel::clearAllRecentQueries,
        onToggleCategoryFilter = viewModel::toggleCategoryFilter,
        onCycleDateRange = viewModel::cycleDateRange,
        onCycleSimFilter = viewModel::cycleSimFilter,
        onToggleAmountOnly = viewModel::toggleAmountOnly,
        onToggleUnreadOnly = viewModel::toggleUnreadOnly,
        onToggleLinksOnly = viewModel::toggleLinksOnly,
        onCycleMediaFilter = viewModel::cycleMediaFilter,
        onContactFilterChange = viewModel::setContactFilter,
        onToggleStarredOnly = viewModel::toggleStarredOnly,
        onSetMediaFilter = viewModel::setMediaFilter,
        onSetDateRange = viewModel::setDateRange,
        onSetCustomDateRange = viewModel::setCustomDateRange,
        onSetSimFilter = viewModel::setSimFilter,
        onSetSenderTypeFilter = viewModel::setSenderTypeFilter,
        onClearFilters = viewModel::clearFilters,
        onRetrySearch = viewModel::retrySearch,
        onSubmitSearch = viewModel::submitSearch,
        modifier = modifier,
    )
}

@Suppress("LongParameterList")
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
    onToggleCategoryFilter: ((SmsCategory) -> Unit)? = null,
    onCycleDateRange: (() -> Unit)? = null,
    onCycleSimFilter: (() -> Unit)? = null,
    onToggleAmountOnly: (() -> Unit)? = null,
    onClearFilters: (() -> Unit)? = null,
    onRetrySearch: () -> Unit = {},
    modifier: Modifier = Modifier,
    onToggleUnreadOnly: (() -> Unit)? = null,
    onToggleLinksOnly: (() -> Unit)? = null,
    onCycleMediaFilter: (() -> Unit)? = null,
    onContactFilterChange: ((String) -> Unit)? = null,
    onToggleStarredOnly: (() -> Unit)? = null,
    onSubmitSearch: () -> Unit = {},
    isContactsPermissionGranted: Boolean = false,
    isContactsPermissionPermanentlyDenied: Boolean = false,
    onRequestContactsPermission: (() -> Unit)? = null,
    onSetMediaFilter: ((SearchMediaFilter) -> Unit)? = null,
    onSetDateRange: ((SearchDateRange) -> Unit)? = null,
    onSetCustomDateRange: ((Long?, Long?) -> Unit)? = null,
    onSetSimFilter: ((SearchSimFilter) -> Unit)? = null,
    onSetSenderTypeFilter: ((SearchSenderTypeFilter) -> Unit)? = null,
) {
    val filterCallbacks =
        OfflineSearchFilterCallbacks(
            onToggleCategoryFilter = onToggleCategoryFilter,
            onSetMediaFilter = onSetMediaFilter,
            onCycleMediaFilter = onCycleMediaFilter,
            onSetSenderTypeFilter = onSetSenderTypeFilter,
            onSetDateRange = onSetDateRange,
            onCycleDateRange = onCycleDateRange,
            onSetCustomDateRange = onSetCustomDateRange,
            onSetSimFilter = onSetSimFilter,
            onCycleSimFilter = onCycleSimFilter,
            onToggleStarredOnly = onToggleStarredOnly,
            onToggleUnreadOnly = onToggleUnreadOnly,
            onToggleLinksOnly = onToggleLinksOnly,
            onToggleAmountOnly = onToggleAmountOnly,
            onContactFilterChange = onContactFilterChange,
            onClearFilters = onClearFilters,
        )
    val showSearchResultsMode = query.isNotBlank() || filters.hasActiveFilters
    var showFiltersSheet by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OfflineSearchHeader()

        OfflineSearchInputField(
            query = query,
            isLoading = isLoading,
            onQueryChange = onQueryChange,
            onClearQuery = onClearQuery,
            onSubmitSearch = onSubmitSearch,
        )

        if (filterCallbacks.hasAnyFilterCallback) {
            OfflineSearchCompactFilterBar(
                filters = filters,
                callbacks = filterCallbacks,
                onOpenFiltersSheet = { showFiltersSheet = true },
            )
        }

        if (filters.senderTypeFilter != SearchSenderTypeFilter.ANY && !isContactsPermissionGranted) {
            ContactsPermissionGuidanceNote(
                isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
                onRequestContactsPermission = onRequestContactsPermission,
            )
        }

        if (errorMessage != null) {
            OfflineSearchErrorBanner(
                errorMessage = errorMessage,
                onRetry = onRetrySearch,
            )
        }

        OfflineSearchBodyContent(
            showSearchResultsMode = showSearchResultsMode,
            isLoading = isLoading,
            errorMessage = errorMessage,
            results = results,
            query = query,
            categoriesByMetaId = categoriesByMetaId,
            filters = filters,
            recentQueries = recentQueries,
            onSelectRecentQuery = onSelectRecentQuery,
            onDeleteRecentQuery = onDeleteRecentQuery,
            onClearAllRecentQueries = onClearAllRecentQueries,
            onClearFilters = onClearFilters,
            onResultClick = { item ->
                dispatchOpenResult(
                    item = item,
                    onOpenConversation = onOpenConversation,
                    onOpenConversationThread = onOpenConversationThread,
                    onOpenConversationResult = onOpenConversationResult,
                )
            },
            modifier = Modifier.weight(1f),
        )
    }

    if (showFiltersSheet && filterCallbacks.hasAnyFilterCallback) {
        OfflineSearchFiltersBottomSheet(
            filters = filters,
            isDualSimAvailable = isDualSimAvailable,
            isContactsPermissionGranted = isContactsPermissionGranted,
            isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
            onRequestContactsPermission = onRequestContactsPermission,
            callbacks = filterCallbacks,
            onDismissRequest = { showFiltersSheet = false },
        )
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

@Suppress("LongParameterList")
@Composable
private fun OfflineSearchBodyContent(
    showSearchResultsMode: Boolean,
    isLoading: Boolean,
    errorMessage: String?,
    results: List<MessageMetaRecord>,
    query: String,
    categoriesByMetaId: Map<Long, SmsCategory>,
    filters: SearchFilterCriteria,
    recentQueries: List<String>,
    onSelectRecentQuery: (String) -> Unit,
    onDeleteRecentQuery: (String) -> Unit,
    onClearAllRecentQueries: () -> Unit,
    onClearFilters: (() -> Unit)?,
    onResultClick: (MessageMetaRecord) -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        !showSearchResultsMode ->
            OfflineSearchRecentSection(
                recentQueries = recentQueries,
                onSelectRecentQuery = onSelectRecentQuery,
                onDeleteRecentQuery = onDeleteRecentQuery,
                onClearAllRecentQueries = onClearAllRecentQueries,
                modifier = modifier,
            )
        errorMessage != null && results.isEmpty() ->
            Spacer(modifier = modifier)
        !isLoading && results.isEmpty() ->
            OfflineSearchEmptyResults(
                hasActiveFilters = filters.hasActiveFilters && onClearFilters != null,
                onClearFilters = { onClearFilters?.invoke() },
                modifier = modifier,
            )
        else ->
            OfflineSearchResultsList(
                results = results,
                query = query,
                categoriesByMetaId = categoriesByMetaId,
                onResultClick = onResultClick,
                modifier = modifier,
            )
    }
}

private fun dispatchOpenResult(
    item: MessageMetaRecord,
    onOpenConversation: (String) -> Unit,
    onOpenConversationThread: ((String, Long) -> Unit)?,
    onOpenConversationResult: ((String, Long, String?) -> Unit)?,
) {
    when {
        onOpenConversationResult != null ->
            onOpenConversationResult(item.address, item.threadId, item.canonicalMessageId())
        onOpenConversationThread != null ->
            onOpenConversationThread(item.address, item.threadId)
        else -> onOpenConversation(item.address)
    }
}

@Composable
private fun OfflineSearchEmptyResults(
    hasActiveFilters: Boolean,
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 24.dp, horizontal = 16.dp)
                .semantics(mergeDescendants = !hasActiveFilters) {
                    liveRegion = LiveRegionMode.Polite
                }.testTag("offline_search_empty_results"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.SearchOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = stringResource(R.string.offline_search_empty_results_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.offline_search_empty_results_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (hasActiveFilters) {
                TextButton(
                    onClick = onClearFilters,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("offline_search_empty_clear_filters"),
                ) {
                    Text(stringResource(R.string.offline_search_empty_results_clear_filters))
                }
            }
        }
    }
}

@Composable
private fun OfflineSearchInputField(
    query: String,
    isLoading: Boolean,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onSubmitSearch: () -> Unit,
) {
    PrivateSmsSearchField(
        value = query,
        onValueChange = onQueryChange,
        label = stringResource(R.string.offline_search_input_label),
        placeholder = stringResource(R.string.offline_search_input_placeholder),
        isLoading = isLoading,
        loadingContentDescription = stringResource(R.string.offline_search_loading_cd),
        clearButtonContentDescription = stringResource(R.string.offline_search_clear_cd),
        clearButtonTestTag = "offline_search_clear_button",
        onClear = onClearQuery,
        keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
        shape = RoundedCornerShape(24.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("offline_search_input"),
    )
}

@Composable
private fun OfflineSearchErrorBanner(
    errorMessage: String,
    onRetry: () -> Unit,
) {
    val stackActions = LocalDensity.current.fontScale >= 1.3f
    val retryButton: @Composable () -> Unit = {
        Button(
            onClick = onRetry,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("offline_search_retry_button"),
        ) {
            Text(stringResource(R.string.offline_search_retry_cta))
        }
    }
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Error,
        modifier = Modifier.testTag("offline_search_error_state"),
        trailingContent = if (stackActions) null else retryButton,
        actionsContent = if (stackActions) ({ retryButton() }) else null,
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
            modifier =
                modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 24.dp, horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(36.dp),
                )
                Text(
                    text = stringResource(R.string.offline_search_empty_recent_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.offline_search_empty_recent_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.offline_search_recent_header),
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )
            TextButton(
                onClick = onClearAllRecentQueries,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("clear_all_recent_searches"),
            ) {
                Text(stringResource(R.string.offline_search_recent_clear_all))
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
                    border = BorderStroke(1.dp, controlBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clickable(role = Role.Button) { onSelectRecentQuery(recent) }
                                    .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
                                    .testTag("recent_search_item_$idx"),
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
                        }
                        IconButton(
                            onClick = { onDeleteRecentQuery(recent) },
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag("delete_recent_search_$idx"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.offline_search_delete_recent_cd, recent),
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
            text = pluralStringResource(R.plurals.offline_search_match_summary, results.size, results.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("offline_search_match_summary"),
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
