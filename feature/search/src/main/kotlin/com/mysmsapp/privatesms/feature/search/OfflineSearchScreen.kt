@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSelectionTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SearchFilterBackHandler
import com.mysmsapp.privatesms.core.designsystem.component.rememberContactsPermissionState
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.collectLatest

internal sealed interface OfflineSearchResultsState {
    data object Idle : OfflineSearchResultsState

    data object Loading : OfflineSearchResultsState

    data object Error : OfflineSearchResultsState

    data object Empty : OfflineSearchResultsState

    data object Results : OfflineSearchResultsState
}

internal fun resolveOfflineSearchResultsState(
    showSearchResultsMode: Boolean,
    isLoading: Boolean,
    errorMessage: String?,
    resultsEmpty: Boolean,
): OfflineSearchResultsState =
    when {
        !showSearchResultsMode -> OfflineSearchResultsState.Idle
        isLoading && resultsEmpty -> OfflineSearchResultsState.Loading
        errorMessage != null && resultsEmpty -> OfflineSearchResultsState.Error
        !isLoading && resultsEmpty -> OfflineSearchResultsState.Empty
        else -> OfflineSearchResultsState.Results
    }

@Composable
fun OfflineSearchRoute(
    onOpenConversation: (String, Long, String?) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OfflineSearchViewModel = hiltViewModel(),
    isSmsRoleHeld: Boolean = true,
    inboxThreadsById: Map<Long, InboxThreadSummary> = emptyMap(),
    onToggleArchiveThreads: ((List<InboxThreadSummary>, Boolean) -> Unit)? = null,
    onToggleReadThreads: ((List<InboxThreadSummary>, Boolean) -> Unit)? = null,
    onMoveThreadsToTrash: ((List<InboxThreadSummary>) -> Unit)? = null,
    onToggleStarThreads: ((List<InboxThreadSummary>, Boolean) -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val accessibilityManager = LocalAccessibilityManager.current
    val launchContactsPermissionOrSettings =
        rememberContactsPermissionState(
            isPermanentlyDenied = state.isContactsPermissionPermanentlyDenied,
            onPermissionResult = viewModel::onContactsPermissionResult,
            onResumeRefresh = viewModel::refreshContactsPermission,
        )

    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.uiEvents.collectLatest { event ->
            when (event) {
                is OfflineSearchUiEvent.PresetSaved -> {
                    snackbarHostState.showSnackbar(
                        message = resources.getString(R.string.offline_search_preset_saved_snackbar, event.presetName),
                        duration = SnackbarDuration.Short,
                    )
                }
                is OfflineSearchUiEvent.PresetDeleted -> {
                    val result =
                        showAccessibleActionSnackbar(
                            snackbarHostState = snackbarHostState,
                            accessibilityManager = accessibilityManager,
                            message =
                                resources.getString(
                                    R.string.offline_search_preset_deleted_snackbar,
                                    event.preset.name,
                                ),
                            actionLabel = resources.getString(R.string.offline_search_undo_cta),
                        )
                    if (result == SnackbarResult.ActionPerformed) {
                        viewModel.restoreSavedSearch(event.preset)
                    }
                }
                is OfflineSearchUiEvent.RecentQueriesCleared -> {
                    val result =
                        showAccessibleActionSnackbar(
                            snackbarHostState = snackbarHostState,
                            accessibilityManager = accessibilityManager,
                            message = resources.getString(R.string.offline_search_recents_cleared_snackbar),
                            actionLabel = resources.getString(R.string.offline_search_undo_cta),
                        )
                    if (result == SnackbarResult.ActionPerformed) {
                        viewModel.restoreRecentQueries(event.clearedQueries)
                    }
                }
                is OfflineSearchUiEvent.PersistenceError -> {
                    val result =
                        showAccessibleActionSnackbar(
                            snackbarHostState = snackbarHostState,
                            accessibilityManager = accessibilityManager,
                            message = resources.getString(event.messageRes),
                            actionLabel =
                                if (event.canRetry) {
                                    resources.getString(R.string.offline_search_retry_cta)
                                } else {
                                    null
                                },
                        )
                    if (result == SnackbarResult.ActionPerformed && event.canRetry) {
                        viewModel.retrySearch()
                    }
                }
            }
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
        archivedMetaIds = state.archivedMetaIds,
        isDualSimAvailable = state.isDualSimAvailable,
        isContactsPermissionGranted = state.isContactsPermissionGranted,
        isContactsPermissionPermanentlyDenied = state.isContactsPermissionPermanentlyDenied,
        onRequestContactsPermission = launchContactsPermissionOrSettings,
        isLoading = state.isLoading,
        errorMessage = state.errorMessageRes?.let { stringResource(it) } ?: state.errorMessage,
        filters = state.filters,
        recentQueries = state.recentQueries,
        isSearchHistoryEnabled = state.isSearchHistoryEnabled,
        savedSearches = state.savedSearches,
        onToggleSearchHistoryEnabled = viewModel::setSearchHistoryEnabled,
        onSaveCurrentSearch = viewModel::saveCurrentSearch,
        onApplySavedSearch = viewModel::applySavedSearch,
        onDeleteSavedSearch = viewModel::deleteSavedSearch,
        onClearQuery = viewModel::clearQuery,
        onSelectRecentQuery = viewModel::selectRecentQuery,
        onDeleteRecentQuery = viewModel::deleteRecentQuery,
        onClearAllRecentQueries = viewModel::clearAllRecentQueries,
        onToggleCategoryFilter = viewModel::toggleCategoryFilter,
        onCycleDateRange = viewModel::cycleDateRange,
        onCycleSimFilter = viewModel::cycleSimFilter,
        onToggleAmountOnly = viewModel::toggleAmountOnly,
        onSetAmountRange = viewModel::setAmountRange,
        onSetAmountCurrency = viewModel::setAmountCurrency,
        onClearAmountFilter = viewModel::clearAmountFilter,
        onToggleUnreadOnly = viewModel::toggleUnreadOnly,
        onToggleDraftsOnly = viewModel::toggleDraftsOnly,
        onToggleFailedOnly = viewModel::toggleFailedOnly,
        onToggleLinksOnly = viewModel::toggleLinksOnly,
        onCycleMediaFilter = viewModel::cycleMediaFilter,
        onContactFilterChange = viewModel::setContactFilter,
        onSelectContactSuggestion = { viewModel.selectContactSuggestion(it, clearQuery = false) },
        onSelectLiveContactSuggestion = { viewModel.selectContactSuggestion(it, clearQuery = true) },
        suggestedContacts = state.suggestedContacts,
        matchingContactSuggestions = state.matchingContactSuggestions,
        matchingContactSuggestionsScopeHint = state.matchingContactSuggestionsScopeHint,
        filterSheetContactSuggestions = state.filterSheetContactSuggestions,
        filterSheetContactSuggestionsScopeHint = state.filterSheetContactSuggestionsScopeHint,
        onToggleStarredOnly = viewModel::toggleStarredOnly,
        onSetMediaFilter = viewModel::setMediaFilter,
        onSetDateRange = viewModel::setDateRange,
        onSetCustomDateRange = viewModel::setCustomDateRange,
        onSetSimFilter = viewModel::setSimFilter,
        onSetSenderTypeFilter = viewModel::setSenderTypeFilter,
        onSetDirectionFilter = viewModel::setDirectionFilter,
        onSetArchiveFilter = viewModel::setArchiveFilter,
        onSetCustomFolderFilter = viewModel::setCustomFolderFilter,
        availableCustomFolders = state.availableCustomFolders,
        availableCustomFolderOptions = state.availableCustomFolderOptions,
        onClearFilters = viewModel::clearFilters,
        onRetrySearch = viewModel::retrySearch,
        onSubmitSearch = viewModel::submitSearch,
        snackbarHostState = snackbarHostState,
        hasMore = state.hasMore,
        isLoadingMore = state.isLoadingMore,
        onLoadMore = viewModel::loadMoreResults,
        conversationGroups = state.conversationGroups,
        expandedThreadIds = state.expandedThreadIds,
        expandedThreadStates = state.expandedThreadStates,
        onSetResultGrouping = viewModel::setResultGrouping,
        onToggleSortOrder = viewModel::toggleSortOrder,
        onToggleConversationGroupExpanded = viewModel::toggleConversationGroupExpanded,
        onLoadMoreConversationGroupMatches = viewModel::loadMoreConversationGroupMatches,
        onRetryConversationGroupMatches = viewModel::retryConversationGroupMatches,
        selectedThreadIds = state.selectedThreadIds,
        onToggleThreadSelection = viewModel::toggleThreadSelection,
        onSelectAllLoadedThreads = viewModel::selectAllLoadedThreads,
        onClearSelection = viewModel::clearSelection,
        isSmsRoleHeld = isSmsRoleHeld,
        inboxThreadsById = inboxThreadsById,
        onToggleArchiveThreads = onToggleArchiveThreads,
        onToggleReadThreads = onToggleReadThreads,
        onMoveThreadsToTrash = onMoveThreadsToTrash,
        onToggleStarThreads = onToggleStarThreads,
        modifier = modifier,
    )
}

@Suppress("LongParameterList", "CyclomaticComplexMethod")
@Composable
fun OfflineSearchTab(
    results: List<MessageMetaRecord>,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenConversationThread: ((String, Long) -> Unit)? = null,
    onOpenConversationResult: ((String, Long, String?) -> Unit)? = null,
    categoriesByMetaId: Map<Long, SmsCategory> = emptyMap(),
    archivedMetaIds: Set<Long> = emptySet(),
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
    isSearchHistoryEnabled: Boolean = true,
    savedSearches: List<SavedSearchPreset> = emptyList(),
    onToggleSearchHistoryEnabled: ((Boolean) -> Unit)? = null,
    onSaveCurrentSearch: ((String?) -> Unit)? = null,
    onApplySavedSearch: ((SavedSearchPreset) -> Unit)? = null,
    onDeleteSavedSearch: ((String) -> Unit)? = null,
    snackbarHostState: SnackbarHostState? = null,
    hasMore: Boolean = false,
    isLoadingMore: Boolean = false,
    onLoadMore: (() -> Unit)? = null,
    onToggleDraftsOnly: (() -> Unit)? = null,
    onToggleFailedOnly: (() -> Unit)? = null,
    availableCustomFolders: List<String> = emptyList(),
    availableCustomFolderOptions: List<CustomFolderPresentation> = emptyList(),
    onSetDirectionFilter: ((SearchDirectionFilter) -> Unit)? = null,
    onSetArchiveFilter: ((SearchArchiveFilter) -> Unit)? = null,
    onSetCustomFolderFilter: ((String?) -> Unit)? = null,
    conversationGroups: List<ConversationSearchGroup> = emptyList(),
    expandedThreadIds: Set<Long> = emptySet(),
    expandedThreadStates: Map<Long, ConversationGroupExpansionState> = emptyMap(),
    onSetResultGrouping: ((SearchResultGrouping) -> Unit)? = null,
    onToggleSortOrder: (() -> Unit)? = null,
    onToggleConversationGroupExpanded: ((Long) -> Unit)? = null,
    onLoadMoreConversationGroupMatches: ((Long) -> Unit)? = null,
    onRetryConversationGroupMatches: ((Long) -> Unit)? = null,
    suggestedContacts: List<SearchContactSuggestion> = emptyList(),
    matchingContactSuggestions: List<SearchContactSuggestion> = emptyList(),
    matchingContactSuggestionsScopeHint: ContactSuggestionScopeHint? = null,
    filterSheetContactSuggestions: List<SearchContactSuggestion> = emptyList(),
    filterSheetContactSuggestionsScopeHint: ContactSuggestionScopeHint? = null,
    onSelectContactSuggestion: ((SearchContactSuggestion) -> Unit)? = null,
    onSelectLiveContactSuggestion: ((SearchContactSuggestion) -> Unit)? = null,
    onSetAmountRange: ((Double?, Double?) -> Unit)? = null,
    onSetAmountCurrency: ((String?) -> Unit)? = null,
    onClearAmountFilter: (() -> Unit)? = null,
    selectedThreadIds: Set<Long>? = null,
    onToggleThreadSelection: ((Long) -> Unit)? = null,
    onSelectAllLoadedThreads: (() -> Unit)? = null,
    onClearSelection: (() -> Unit)? = null,
    isSmsRoleHeld: Boolean = true,
    inboxThreadsById: Map<Long, InboxThreadSummary> = emptyMap(),
    onToggleArchiveThreads: ((List<InboxThreadSummary>, Boolean) -> Unit)? = null,
    onToggleReadThreads: ((List<InboxThreadSummary>, Boolean) -> Unit)? = null,
    onMoveThreadsToTrash: ((List<InboxThreadSummary>) -> Unit)? = null,
    onToggleStarThreads: ((List<InboxThreadSummary>, Boolean) -> Unit)? = null,
) {
    val effectiveSelectContactSuggestion: ((SearchContactSuggestion) -> Unit)? =
        onSelectContactSuggestion
            ?: onContactFilterChange?.let { setContact -> { suggestion -> setContact(suggestion.filterQueryValue) } }
    val effectiveSelectLiveContactSuggestion: ((SearchContactSuggestion) -> Unit)? =
        onSelectLiveContactSuggestion
            ?: effectiveSelectContactSuggestion?.let { selectContact ->
                { suggestion ->
                    onClearQuery()
                    selectContact(suggestion)
                }
            }
    val filterCallbacks =
        OfflineSearchFilterCallbacks(
            onToggleCategoryFilter = onToggleCategoryFilter,
            onSetDirectionFilter = onSetDirectionFilter,
            onSetArchiveFilter = onSetArchiveFilter,
            onSetCustomFolderFilter = onSetCustomFolderFilter,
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
            onToggleDraftsOnly = onToggleDraftsOnly,
            onToggleFailedOnly = onToggleFailedOnly,
            onToggleLinksOnly = onToggleLinksOnly,
            onToggleAmountOnly = onToggleAmountOnly,
            onSetAmountRange = onSetAmountRange,
            onSetAmountCurrency = onSetAmountCurrency,
            onClearAmountFilter = onClearAmountFilter,
            onContactFilterChange = onContactFilterChange,
            onSelectContactSuggestion = effectiveSelectContactSuggestion,
            onClearFilters = onClearFilters,
        )
    val showSearchResultsMode = query.isNotBlank() || filters.hasActiveFilters
    val resultsEmpty =
        if (filters.resultGrouping == SearchResultGrouping.CONVERSATIONS) {
            conversationGroups.isEmpty()
        } else {
            results.isEmpty()
        }
    val resultsState =
        resolveOfflineSearchResultsState(
            showSearchResultsMode = showSearchResultsMode,
            isLoading = isLoading,
            errorMessage = errorMessage,
            resultsEmpty = resultsEmpty,
        )
    val matchingSavedSearch = findMatchingSavedSearch(query, filters, savedSearches)
    val isCurrentSearchAlreadySaved = matchingSavedSearch != null
    var showFiltersSheet by rememberSaveable { mutableStateOf(false) }
    var showSaveSearchDialog by rememberSaveable { mutableStateOf(false) }
    var localSelectedThreadIds by remember { mutableStateOf(emptySet<Long>()) }
    var lastBulkActionAnnouncement by remember { mutableStateOf("") }
    val loadedThreadIds =
        remember(filters.resultGrouping, conversationGroups, results) {
            if (filters.resultGrouping == SearchResultGrouping.CONVERSATIONS) {
                conversationGroups.mapTo(LinkedHashSet(conversationGroups.size)) { it.threadId }
            } else {
                results.mapTo(LinkedHashSet(results.size)) { it.threadId }
            }
        }
    LaunchedEffect(query, filters, selectedThreadIds == null) {
        if (selectedThreadIds == null && localSelectedThreadIds.isNotEmpty()) {
            localSelectedThreadIds = emptySet()
        }
    }
    val supportsBulkSelection =
        onToggleThreadSelection != null ||
            onToggleArchiveThreads != null ||
            onToggleReadThreads != null ||
            onMoveThreadsToTrash != null ||
            onToggleStarThreads != null
    val effectiveSelectedThreadIds = selectedThreadIds ?: localSelectedThreadIds
    val isSelectionMode = effectiveSelectedThreadIds.isNotEmpty()
    val effectiveOnToggleThreadSelection: ((Long) -> Unit)? =
        if (!supportsBulkSelection) {
            null
        } else {
            onToggleThreadSelection ?: { threadId ->
                localSelectedThreadIds =
                    if (threadId in localSelectedThreadIds) {
                        localSelectedThreadIds - threadId
                    } else {
                        localSelectedThreadIds + threadId
                    }
            }
        }
    val effectiveOnClearSelection: () -> Unit =
        onClearSelection ?: {
            localSelectedThreadIds = emptySet()
        }
    val effectiveOnSelectAllLoadedThreads: () -> Unit =
        onSelectAllLoadedThreads ?: {
            if (loadedThreadIds.isNotEmpty()) {
                val allSelected = loadedThreadIds.all { it in localSelectedThreadIds }
                localSelectedThreadIds = if (allSelected) emptySet() else loadedThreadIds
            }
        }
    val selectedThreads =
        remember(effectiveSelectedThreadIds, conversationGroups, results, archivedMetaIds, inboxThreadsById) {
            resolveSelectedInboxThreads(
                selectedThreadIds = effectiveSelectedThreadIds,
                conversationGroups = conversationGroups,
                results = results,
                archivedMetaIds = archivedMetaIds,
                inboxThreadsById = inboxThreadsById,
            )
        }

    SearchFilterBackHandler(
        hasActiveQuery = query.isNotBlank(),
        hasActiveFilters = filters.hasActiveFilters && onClearFilters != null,
        onClearQuery = onClearQuery,
        onClearFilters = { onClearFilters?.invoke() },
    )
    BackHandler(enabled = isSelectionMode) {
        effectiveOnClearSelection()
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .imePadding(),
        ) {
            if (lastBulkActionAnnouncement.isNotEmpty()) {
                Box(
                    modifier =
                        Modifier
                            .size(0.dp)
                            .semantics {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = lastBulkActionAnnouncement
                            }.testTag("offline_search_bulk_action_announcement"),
                )
            }
            if (isSelectionMode) {
                OfflineSearchSelectionTopBar(
                    selectedCount = effectiveSelectedThreadIds.size,
                    selectedThreads = selectedThreads,
                    loadedThreadIds = loadedThreadIds,
                    selectedThreadIds = effectiveSelectedThreadIds,
                    isSmsRoleHeld = isSmsRoleHeld,
                    onCloseSelection = effectiveOnClearSelection,
                    onSelectAll = effectiveOnSelectAllLoadedThreads,
                    onToggleArchiveThreads = onToggleArchiveThreads,
                    onToggleReadThreads = onToggleReadThreads,
                    onMoveThreadsToTrash = onMoveThreadsToTrash,
                    onToggleStarThreads = onToggleStarThreads,
                    onBulkActionAnnouncement = { announcement -> lastBulkActionAnnouncement = announcement },
                )
            }
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!isSelectionMode) {
                    OfflineSearchHeader()
                }

                OfflineSearchInputField(
                    query = query,
                    isLoading = false,
                    onQueryChange = onQueryChange,
                    onClearQuery = onClearQuery,
                    onSubmitSearch = onSubmitSearch,
                )

                if (filterCallbacks.hasAnyFilterCallback || (showSearchResultsMode && onSaveCurrentSearch != null)) {
                    OfflineSearchCompactFilterBar(
                        filters = filters,
                        callbacks = filterCallbacks,
                        onOpenFiltersSheet = { showFiltersSheet = true },
                        canSaveCurrentSearch = showSearchResultsMode,
                        isCurrentSearchSaved = isCurrentSearchAlreadySaved,
                        onSaveCurrentSearch = onSaveCurrentSearch?.let { { showSaveSearchDialog = true } },
                    )
                }

                if (filters.senderTypeFilter != SearchSenderTypeFilter.ANY && !isContactsPermissionGranted) {
                    ContactsPermissionGuidanceNote(
                        isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
                        onRequestContactsPermission = onRequestContactsPermission,
                    )
                }

                val isTypingUnfilteredQuery = query.isNotBlank() && filters.contactFilter.isBlank()
                val hasSelectableLiveContacts =
                    matchingContactSuggestions.isNotEmpty() && effectiveSelectLiveContactSuggestion != null
                val showPermissionDeniedLiveHint =
                    matchingContactSuggestionsScopeHint == ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED
                val hasLiveContactStripContent = hasSelectableLiveContacts || showPermissionDeniedLiveHint
                if (resultsState != OfflineSearchResultsState.Error && isTypingUnfilteredQuery && hasLiveContactStripContent) {
                    LiveContactSuggestionsStrip(
                        suggestions = if (hasSelectableLiveContacts) matchingContactSuggestions else emptyList(),
                        onSelectContact = effectiveSelectLiveContactSuggestion ?: {},
                        scopeHint = matchingContactSuggestionsScopeHint,
                        isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
                        onRequestContactsPermission = onRequestContactsPermission,
                    )
                }

                if (errorMessage != null && resultsState != OfflineSearchResultsState.Error) {
                    OfflineSearchErrorBanner(
                        errorMessage = errorMessage,
                        onRetry = onRetrySearch,
                    )
                }

                if (resultsState == OfflineSearchResultsState.Results && (onSetResultGrouping != null || onToggleSortOrder != null)) {
                    OfflineSearchResultsControlRow(
                        resultGrouping = filters.resultGrouping,
                        sortOrder = filters.sortOrder,
                        onSetResultGrouping = onSetResultGrouping,
                        onToggleSortOrder = onToggleSortOrder,
                    )
                }

                if (isLoading && resultsState == OfflineSearchResultsState.Results) {
                    AccessibleProgressIndicator(
                        contentDescription = stringResource(R.string.offline_search_loading_cd),
                        variant = AccessibleProgressIndicatorVariant.Linear,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("offline_search_refining_indicator"),
                    )
                }

                OfflineSearchBodyContent(
                    resultsState = resultsState,
                    results = results,
                    conversationGroups = conversationGroups,
                    expandedThreadIds = expandedThreadIds,
                    expandedThreadStates = expandedThreadStates,
                    query = query,
                    errorMessage = errorMessage,
                    onRetrySearch = onRetrySearch,
                    categoriesByMetaId = categoriesByMetaId,
                    archivedMetaIds = archivedMetaIds,
                    filters = filters,
                    availableCustomFolders = availableCustomFolders,
                    availableCustomFolderOptions = availableCustomFolderOptions,
                    filterCallbacks = filterCallbacks,
                    savedSearches = savedSearches,
                    onApplySavedSearch = onApplySavedSearch,
                    onDeleteSavedSearch = onDeleteSavedSearch,
                    recentQueries = recentQueries,
                    isSearchHistoryEnabled = isSearchHistoryEnabled,
                    onToggleSearchHistoryEnabled = onToggleSearchHistoryEnabled,
                    onSelectRecentQuery = onSelectRecentQuery,
                    onDeleteRecentQuery = onDeleteRecentQuery,
                    onClearAllRecentQueries = onClearAllRecentQueries,
                    suggestedContacts = suggestedContacts,
                    onSelectContactSuggestion = effectiveSelectContactSuggestion,
                    onClearFilters = onClearFilters,
                    hasMore = hasMore,
                    isLoadingMore = isLoadingMore,
                    onLoadMore = onLoadMore,
                    onToggleConversationGroupExpanded = onToggleConversationGroupExpanded,
                    onLoadMoreConversationGroupMatches = onLoadMoreConversationGroupMatches,
                    onRetryConversationGroupMatches = onRetryConversationGroupMatches,
                    selectedThreadIds = effectiveSelectedThreadIds,
                    onToggleThreadSelection = effectiveOnToggleThreadSelection,
                    onOpenGroupThread = { group ->
                        if (onOpenConversationThread != null) {
                            onOpenConversationThread(group.representative.address, group.threadId)
                        } else {
                            onOpenConversation(group.representative.address)
                        }
                    },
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
        }

        if (snackbarHostState != null) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("offline_search_snackbar_host"),
            )
        }
    }

    OfflineSearchDialogs(
        showFiltersSheet = showFiltersSheet,
        showSaveSearchDialog = showSaveSearchDialog,
        showSearchResultsMode = showSearchResultsMode,
        query = query,
        filters = filters,
        matchingSavedSearch = matchingSavedSearch,
        isDualSimAvailable = isDualSimAvailable,
        isContactsPermissionGranted = isContactsPermissionGranted,
        isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
        onRequestContactsPermission = onRequestContactsPermission,
        availableCustomFolders = availableCustomFolders,
        availableCustomFolderOptions = availableCustomFolderOptions,
        suggestedContacts = suggestedContacts,
        filterSheetContactSuggestions = filterSheetContactSuggestions,
        filterSheetContactSuggestionsScopeHint = filterSheetContactSuggestionsScopeHint,
        filterCallbacks = filterCallbacks,
        onSaveCurrentSearch = onSaveCurrentSearch,
        onDeleteSavedSearch = onDeleteSavedSearch,
        onDismissFiltersSheet = { showFiltersSheet = false },
        onDismissSaveDialog = { showSaveSearchDialog = false },
    )
}

@Suppress("LongParameterList")
@Composable
private fun OfflineSearchDialogs(
    showFiltersSheet: Boolean,
    showSaveSearchDialog: Boolean,
    showSearchResultsMode: Boolean,
    query: String,
    filters: SearchFilterCriteria,
    matchingSavedSearch: SavedSearchPreset?,
    isDualSimAvailable: Boolean,
    isContactsPermissionGranted: Boolean,
    isContactsPermissionPermanentlyDenied: Boolean,
    onRequestContactsPermission: (() -> Unit)?,
    availableCustomFolders: List<String>,
    availableCustomFolderOptions: List<CustomFolderPresentation>,
    suggestedContacts: List<SearchContactSuggestion>,
    filterSheetContactSuggestions: List<SearchContactSuggestion>,
    filterSheetContactSuggestionsScopeHint: ContactSuggestionScopeHint?,
    filterCallbacks: OfflineSearchFilterCallbacks,
    onSaveCurrentSearch: ((String?) -> Unit)?,
    onDeleteSavedSearch: ((String) -> Unit)?,
    onDismissFiltersSheet: () -> Unit,
    onDismissSaveDialog: () -> Unit,
) {
    if (showFiltersSheet && filterCallbacks.hasAnyFilterCallback) {
        OfflineSearchFiltersBottomSheet(
            filters = filters,
            isDualSimAvailable = isDualSimAvailable,
            isContactsPermissionGranted = isContactsPermissionGranted,
            isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
            onRequestContactsPermission = onRequestContactsPermission,
            availableCustomFolders = availableCustomFolders,
            availableCustomFolderOptions = availableCustomFolderOptions,
            suggestedContacts = suggestedContacts,
            filterSheetContactSuggestions = filterSheetContactSuggestions,
            filterSheetContactSuggestionsScopeHint = filterSheetContactSuggestionsScopeHint,
            callbacks = filterCallbacks,
            onDismissRequest = onDismissFiltersSheet,
        )
    }

    if (showSaveSearchDialog && onSaveCurrentSearch != null && showSearchResultsMode) {
        val resources = LocalResources.current
        val initialName = matchingSavedSearch?.name ?: buildDefaultSavedSearchName(resources, query, filters)
        val previewPreset =
            matchingSavedSearch ?: SavedSearchPreset(
                id = "",
                name = initialName,
                query = query.trim(),
                filters = filters,
            )
        SaveSearchPresetDialog(
            initialName = initialName,
            summaryText = formatSavedSearchSubtitle(resources, previewPreset),
            isEditingExisting = matchingSavedSearch != null,
            onConfirm = { chosenName ->
                onSaveCurrentSearch(chosenName)
                onDismissSaveDialog()
            },
            onUnsave =
                if (matchingSavedSearch != null && onDeleteSavedSearch != null) {
                    {
                        onDeleteSavedSearch(matchingSavedSearch.id)
                        onDismissSaveDialog()
                    }
                } else {
                    null
                },
            onDismissRequest = onDismissSaveDialog,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun OfflineSearchBodyContent(
    resultsState: OfflineSearchResultsState,
    results: List<MessageMetaRecord>,
    conversationGroups: List<ConversationSearchGroup>,
    expandedThreadIds: Set<Long>,
    expandedThreadStates: Map<Long, ConversationGroupExpansionState>,
    query: String,
    errorMessage: String?,
    onRetrySearch: () -> Unit,
    categoriesByMetaId: Map<Long, SmsCategory>,
    archivedMetaIds: Set<Long>,
    filters: SearchFilterCriteria,
    availableCustomFolders: List<String>,
    availableCustomFolderOptions: List<CustomFolderPresentation>,
    filterCallbacks: OfflineSearchFilterCallbacks,
    savedSearches: List<SavedSearchPreset>,
    onApplySavedSearch: ((SavedSearchPreset) -> Unit)?,
    onDeleteSavedSearch: ((String) -> Unit)?,
    recentQueries: List<String>,
    isSearchHistoryEnabled: Boolean,
    onToggleSearchHistoryEnabled: ((Boolean) -> Unit)?,
    onSelectRecentQuery: (String) -> Unit,
    onDeleteRecentQuery: (String) -> Unit,
    onClearAllRecentQueries: () -> Unit,
    suggestedContacts: List<SearchContactSuggestion>,
    onSelectContactSuggestion: ((SearchContactSuggestion) -> Unit)?,
    onClearFilters: (() -> Unit)?,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: (() -> Unit)?,
    onToggleConversationGroupExpanded: ((Long) -> Unit)?,
    onLoadMoreConversationGroupMatches: ((Long) -> Unit)?,
    onRetryConversationGroupMatches: ((Long) -> Unit)?,
    selectedThreadIds: Set<Long>,
    onToggleThreadSelection: ((Long) -> Unit)?,
    onOpenGroupThread: (ConversationSearchGroup) -> Unit,
    onResultClick: (MessageMetaRecord) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (resultsState) {
        OfflineSearchResultsState.Idle ->
            OfflineSearchEmptyAndHistoryContent(
                filterCallbacks = filterCallbacks,
                savedSearches = savedSearches,
                onApplySavedSearch = onApplySavedSearch,
                onDeleteSavedSearch = onDeleteSavedSearch,
                recentQueries = recentQueries,
                isSearchHistoryEnabled = isSearchHistoryEnabled,
                onToggleSearchHistoryEnabled = onToggleSearchHistoryEnabled,
                onSelectRecentQuery = onSelectRecentQuery,
                onDeleteRecentQuery = onDeleteRecentQuery,
                onClearAllRecentQueries = onClearAllRecentQueries,
                suggestedContacts = suggestedContacts,
                onSelectContactSuggestion = onSelectContactSuggestion,
                modifier = modifier,
            )
        OfflineSearchResultsState.Loading ->
            OfflineSearchLoadingState(modifier = modifier)
        OfflineSearchResultsState.Error ->
            OfflineSearchErrorPlaceholder(
                errorMessage = errorMessage ?: stringResource(R.string.offline_search_error_search),
                hasActiveFilters = filters.hasActiveFilters && onClearFilters != null,
                onRetry = onRetrySearch,
                onClearFilters = { onClearFilters?.invoke() },
                modifier = modifier,
            )
        OfflineSearchResultsState.Empty -> {
            val missingCustomFolderName =
                filters.customFolderName
                    ?.trim()
                    ?.takeIf { folder ->
                        folder.isNotEmpty() &&
                            availableCustomFolders.none { it.equals(folder, ignoreCase = true) } &&
                            availableCustomFolderOptions.none { it.displayName.equals(folder, ignoreCase = true) }
                    }
            OfflineSearchEmptyResults(
                hasActiveFilters = filters.hasActiveFilters && onClearFilters != null,
                onClearFilters = { onClearFilters?.invoke() },
                missingCustomFolderName = missingCustomFolderName,
                hasMore = hasMore && onLoadMore != null,
                isLoadingMore = isLoadingMore,
                onLoadMore = { onLoadMore?.invoke() },
                resultGrouping = filters.resultGrouping,
                sortOrder = filters.sortOrder,
                modifier = modifier,
            )
        }
        OfflineSearchResultsState.Results ->
            OfflineSearchResultsList(
                results = results,
                conversationGroups = conversationGroups,
                expandedThreadIds = expandedThreadIds,
                expandedThreadStates = expandedThreadStates,
                resultGrouping = filters.resultGrouping,
                sortOrder = filters.sortOrder,
                query = query,
                categoriesByMetaId = categoriesByMetaId,
                archivedMetaIds = archivedMetaIds,
                hasMore = hasMore,
                isLoadingMore = isLoadingMore,
                onLoadMore = onLoadMore,
                onToggleConversationGroupExpanded = onToggleConversationGroupExpanded,
                onLoadMoreConversationGroupMatches = onLoadMoreConversationGroupMatches,
                onRetryConversationGroupMatches = onRetryConversationGroupMatches,
                selectedThreadIds = selectedThreadIds,
                onToggleThreadSelection = onToggleThreadSelection,
                onOpenGroupThread = onOpenGroupThread,
                onResultClick = onResultClick,
                modifier = modifier,
            )
    }
}

@Composable
private fun OfflineSearchLoadingState(modifier: Modifier = Modifier) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp)
                .testTag("offline_search_loading_state"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.offline_search_loading_cd),
            variant = AccessibleProgressIndicatorVariant.Linear,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("offline_search_loading_indicator"),
        )
        repeat(3) {
            OfflineSearchLoadingSkeletonCard()
        }
    }
}

@Composable
private fun OfflineSearchLoadingSkeletonCard() {
    val barColor = MaterialTheme.colorScheme.surfaceContainerHighest
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            Modifier
                .fillMaxWidth()
                .clearAndSetSemantics {},
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .width(120.dp)
                            .height(14.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(barColor),
                )
                Box(
                    modifier =
                        Modifier
                            .width(56.dp)
                            .height(12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(barColor),
                )
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(0.92f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(barColor),
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(0.68f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(barColor),
            )
        }
    }
}

@Composable
private fun OfflineSearchErrorPlaceholder(
    errorMessage: String,
    hasActiveFilters: Boolean,
    onRetry: () -> Unit,
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AccessibleStatePlaceholder(
        kind = AccessibleStatePlaceholderKind.Error,
        title = stringResource(R.string.offline_search_error_title),
        titleIsHeading = true,
        message = errorMessage,
        icon = Icons.Outlined.ErrorOutline,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("offline_search_error_state"),
        actionContent = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsPrimaryButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag("offline_search_retry_button"),
                ) {
                    Text(
                        text = stringResource(R.string.offline_search_retry_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                if (hasActiveFilters) {
                    TextButton(
                        onClick = onClearFilters,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("offline_search_error_clear_filters"),
                    ) {
                        Text(stringResource(R.string.offline_search_empty_results_clear_filters))
                    }
                }
            }
        },
    )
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
internal fun OfflineSearchEmptyResults(
    hasActiveFilters: Boolean,
    onClearFilters: () -> Unit,
    missingCustomFolderName: String? = null,
    hasMore: Boolean = false,
    isLoadingMore: Boolean = false,
    onLoadMore: () -> Unit = {},
    resultGrouping: SearchResultGrouping = SearchResultGrouping.MESSAGES,
    sortOrder: SearchSortOrder = SearchSortOrder.NEWEST_FIRST,
    modifier: Modifier = Modifier,
) {
    val titleText =
        if (missingCustomFolderName != null) {
            stringResource(R.string.offline_search_empty_deleted_folder_title)
        } else {
            stringResource(R.string.offline_search_empty_results_title)
        }
    val bodyText =
        if (missingCustomFolderName != null) {
            stringResource(R.string.offline_search_empty_deleted_folder_body, missingCustomFolderName)
        } else {
            stringResource(R.string.offline_search_empty_results_body)
        }
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 24.dp, horizontal = 16.dp)
                .testTag("offline_search_empty_results"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        }.testTag("offline_search_empty_results_status"),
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
                    text = titleText,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = bodyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (hasMore) {
                OfflineSearchLoadMoreButton(
                    isLoadingMore = isLoadingMore,
                    onLoadMore = onLoadMore,
                    resultGrouping = resultGrouping,
                    sortOrder = sortOrder,
                )
            }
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
        shape = MaterialTheme.shapes.extraLarge,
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
        hasInteractiveTrailingContent = !stackActions,
        trailingContent = if (stackActions) null else retryButton,
        actionsContent = if (stackActions) ({ retryButton() }) else null,
    )
}

@Suppress("LongParameterList")
@Composable
private fun OfflineSearchResultsList(
    results: List<MessageMetaRecord>,
    conversationGroups: List<ConversationSearchGroup>,
    expandedThreadIds: Set<Long>,
    expandedThreadStates: Map<Long, ConversationGroupExpansionState>,
    resultGrouping: SearchResultGrouping,
    sortOrder: SearchSortOrder,
    query: String,
    categoriesByMetaId: Map<Long, SmsCategory>,
    archivedMetaIds: Set<Long>,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: (() -> Unit)?,
    onToggleConversationGroupExpanded: ((Long) -> Unit)?,
    onLoadMoreConversationGroupMatches: ((Long) -> Unit)?,
    onRetryConversationGroupMatches: ((Long) -> Unit)?,
    selectedThreadIds: Set<Long>,
    onToggleThreadSelection: ((Long) -> Unit)?,
    onOpenGroupThread: (ConversationSearchGroup) -> Unit,
    onResultClick: (MessageMetaRecord) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isConversationsMode = resultGrouping == SearchResultGrouping.CONVERSATIONS
    val isSelectionMode = selectedThreadIds.isNotEmpty()
    val summaryCount = if (isConversationsMode) conversationGroups.size else results.size
    val matchSummaryRes =
        when {
            isConversationsMode && hasMore -> R.plurals.offline_search_conversation_summary_partial
            isConversationsMode -> R.plurals.offline_search_conversation_summary
            hasMore -> R.plurals.offline_search_match_summary_partial
            else -> R.plurals.offline_search_match_summary
        }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = pluralStringResource(matchSummaryRes, summaryCount, summaryCount),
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
            if (isConversationsMode) {
                conversationGroupItems(
                    conversationGroups = conversationGroups,
                    expandedThreadIds = expandedThreadIds,
                    expandedThreadStates = expandedThreadStates,
                    query = query,
                    selectedThreadIds = selectedThreadIds,
                    onToggleThreadSelection = onToggleThreadSelection,
                    onToggleConversationGroupExpanded = onToggleConversationGroupExpanded,
                    onLoadMoreConversationGroupMatches = onLoadMoreConversationGroupMatches,
                    onRetryConversationGroupMatches = onRetryConversationGroupMatches,
                    onOpenGroupThread = onOpenGroupThread,
                    onResultClick = onResultClick,
                )
            } else {
                items(
                    items = results,
                    key = { it.messageMetaId },
                    contentType = { OfflineSearchResultsContentType.RESULT_CARD },
                ) { item ->
                    val isItemSelected = item.threadId in selectedThreadIds
                    OfflineSearchResultCard(
                        item = item,
                        query = query,
                        category = categoriesByMetaId[item.messageMetaId],
                        isArchived = item.messageMetaId in archivedMetaIds,
                        onClick = {
                            if (isSelectionMode && onToggleThreadSelection != null) {
                                onToggleThreadSelection(item.threadId)
                            } else {
                                onResultClick(item)
                            }
                        },
                        selectionState =
                            SearchCardSelectionState(
                                isSelected = isItemSelected,
                                isSelectionMode = isSelectionMode,
                                onLongClick = onToggleThreadSelection?.let { toggle -> { toggle(item.threadId) } },
                            ),
                    )
                }
            }
            if (hasMore && onLoadMore != null) {
                item(
                    key = "offline_search_load_more",
                    contentType = OfflineSearchResultsContentType.LOAD_MORE_FOOTER,
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        OfflineSearchLoadMoreButton(
                            isLoadingMore = isLoadingMore,
                            onLoadMore = onLoadMore,
                            resultGrouping = resultGrouping,
                            sortOrder = sortOrder,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
private fun LazyListScope.conversationGroupItems(
    conversationGroups: List<ConversationSearchGroup>,
    expandedThreadIds: Set<Long>,
    expandedThreadStates: Map<Long, ConversationGroupExpansionState>,
    query: String,
    selectedThreadIds: Set<Long>,
    onToggleThreadSelection: ((Long) -> Unit)?,
    onToggleConversationGroupExpanded: ((Long) -> Unit)?,
    onLoadMoreConversationGroupMatches: ((Long) -> Unit)?,
    onRetryConversationGroupMatches: ((Long) -> Unit)?,
    onOpenGroupThread: (ConversationSearchGroup) -> Unit,
    onResultClick: (MessageMetaRecord) -> Unit,
) {
    val isSelectionMode = selectedThreadIds.isNotEmpty()
    conversationGroups.forEach { group ->
        val isExpanded = group.threadId in expandedThreadIds
        val isGroupSelected = group.threadId in selectedThreadIds
        val toggleThisGroup: (() -> Unit)? =
            onToggleThreadSelection?.let { toggle -> { toggle(group.threadId) } }
        item(
            key = "thread_${group.threadId}",
            contentType = OfflineSearchResultsContentType.CONVERSATION_GROUP_CARD,
        ) {
            OfflineSearchConversationGroupCard(
                group = group,
                query = query,
                isExpanded = isExpanded,
                onToggleExpand = {
                    if (onToggleConversationGroupExpanded != null) {
                        onToggleConversationGroupExpanded(group.threadId)
                    } else {
                        onOpenGroupThread(group)
                    }
                },
                onOpenThread = { onOpenGroupThread(group) },
                selectionState =
                    SearchCardSelectionState(
                        isSelected = isGroupSelected,
                        isSelectionMode = isSelectionMode,
                        onLongClick = toggleThisGroup,
                    ),
                onToggleSelect = toggleThisGroup,
            )
        }
        if (isExpanded) {
            expandedConversationGroupItems(
                group = group,
                expansionState = expandedThreadStates[group.threadId],
                query = query,
                isSelected = isGroupSelected,
                isSelectionMode = isSelectionMode,
                onToggleThreadSelection = toggleThisGroup,
                onResultClick = onResultClick,
                onLoadMoreMatches =
                    onLoadMoreConversationGroupMatches?.let { loadMore ->
                        { loadMore(group.threadId) }
                    },
                onRetryMatches =
                    onRetryConversationGroupMatches?.let { retry ->
                        { retry(group.threadId) }
                    },
            )
        }
    }
}

@Suppress("LongParameterList")
private fun LazyListScope.expandedConversationGroupItems(
    group: ConversationSearchGroup,
    expansionState: ConversationGroupExpansionState?,
    query: String,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    onToggleThreadSelection: (() -> Unit)?,
    onResultClick: (MessageMetaRecord) -> Unit,
    onLoadMoreMatches: (() -> Unit)?,
    onRetryMatches: (() -> Unit)?,
) {
    if (expansionState == null) return
    val threadId = group.threadId
    val expandedContainerTag = "offline_search_group_expanded_$threadId"
    val showInitialLoader = expansionState.isLoading && expansionState.messages.isEmpty()
    val messages = expansionState.messages

    if (showInitialLoader) {
        item(
            key = "thread_${threadId}_loading",
            contentType = OfflineSearchResultsContentType.EXPANDED_GROUP_LOADING,
        ) {
            OfflineSearchExpandedGroupLoadingIndicator(
                threadId = threadId,
                containerTestTag = expandedContainerTag,
            )
        }
    }
    if (messages.isNotEmpty()) {
        itemsIndexed(
            items = messages,
            key = { _, matchedMessage -> "thread_${threadId}_msg_${matchedMessage.messageMetaId}" },
            contentType = { _, _ -> OfflineSearchResultsContentType.EXPANDED_GROUP_MATCH },
        ) { index, matchedMessage ->
            OfflineSearchExpandedGroupMatchItem(
                item = matchedMessage,
                query = query,
                category = expansionState.categoriesByMetaId[matchedMessage.messageMetaId],
                isArchived = group.isArchived || matchedMessage.messageMetaId in expansionState.archivedMetaIds,
                onClick = {
                    if (isSelectionMode && onToggleThreadSelection != null) {
                        onToggleThreadSelection()
                    } else {
                        onResultClick(matchedMessage)
                    }
                },
                containerTestTag = if (index == 0 && !showInitialLoader) expandedContainerTag else null,
                selectionState =
                    SearchCardSelectionState(
                        isSelected = isSelected,
                        isSelectionMode = isSelectionMode,
                        onLongClick = onToggleThreadSelection,
                    ),
            )
        }
    }
    expandedConversationGroupFooterItem(
        threadId = threadId,
        expansionState = expansionState,
        onLoadMoreMatches = onLoadMoreMatches,
        onRetryMatches = onRetryMatches,
        containerTestTag = if (!showInitialLoader && messages.isEmpty()) expandedContainerTag else null,
    )
}

private fun LazyListScope.expandedConversationGroupFooterItem(
    threadId: Long,
    expansionState: ConversationGroupExpansionState,
    onLoadMoreMatches: (() -> Unit)?,
    onRetryMatches: (() -> Unit)?,
    containerTestTag: String?,
) {
    val hasError =
        (expansionState.errorMessageRes != null || expansionState.errorMessage != null) &&
            !expansionState.isLoading
    if (hasError) {
        item(
            key = "thread_${threadId}_error",
            contentType = OfflineSearchResultsContentType.EXPANDED_GROUP_ERROR,
        ) {
            OfflineSearchExpandedGroupErrorItem(
                threadId = threadId,
                errorMessageRes = expansionState.errorMessageRes,
                errorMessage = expansionState.errorMessage,
                onRetry = onRetryMatches,
                containerTestTag = containerTestTag,
            )
        }
    } else if (expansionState.hasMore && onLoadMoreMatches != null) {
        item(
            key = "thread_${threadId}_load_more",
            contentType = OfflineSearchResultsContentType.EXPANDED_GROUP_LOAD_MORE,
        ) {
            OfflineSearchExpandedGroupLoadMoreFooter(
                threadId = threadId,
                isLoading = expansionState.isLoading,
                onLoadMore = onLoadMoreMatches,
                containerTestTag = containerTestTag,
            )
        }
    }
}

internal enum class OfflineSearchResultsContentType {
    RESULT_CARD,
    CONVERSATION_GROUP_CARD,
    EXPANDED_GROUP_LOADING,
    EXPANDED_GROUP_MATCH,
    EXPANDED_GROUP_ERROR,
    EXPANDED_GROUP_LOAD_MORE,
    LOAD_MORE_FOOTER,
}

@Composable
private fun OfflineSearchLoadMoreButton(
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit,
    resultGrouping: SearchResultGrouping = SearchResultGrouping.MESSAGES,
    sortOrder: SearchSortOrder = SearchSortOrder.NEWEST_FIRST,
) {
    val (ctaRes, loadingCdRes) =
        when {
            resultGrouping == SearchResultGrouping.CONVERSATIONS ->
                R.string.offline_search_load_more_conversations_cta to R.string.offline_search_loading_more_conversations_cd
            sortOrder == SearchSortOrder.OLDEST_FIRST ->
                R.string.offline_search_load_more_newer_cta to R.string.offline_search_loading_more_newer_cd
            else ->
                R.string.offline_search_load_more_cta to R.string.offline_search_loading_more_cd
        }
    if (isLoadingMore) {
        AccessibleProgressIndicator(
            contentDescription = stringResource(loadingCdRes),
            variant = AccessibleProgressIndicatorVariant.Circular,
            modifier = Modifier.padding(vertical = 8.dp).testTag("offline_search_load_more_loading"),
        )
    } else {
        TextButton(
            onClick = onLoadMore,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("offline_search_load_more_button"),
        ) {
            Text(stringResource(ctaRes))
        }
    }
}

@Composable
private fun OfflineSearchSelectionTopBar(
    selectedCount: Int,
    selectedThreads: List<InboxThreadSummary>,
    loadedThreadIds: Set<Long>,
    selectedThreadIds: Set<Long>,
    isSmsRoleHeld: Boolean,
    onCloseSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onToggleArchiveThreads: ((List<InboxThreadSummary>, Boolean) -> Unit)?,
    onToggleReadThreads: ((List<InboxThreadSummary>, Boolean) -> Unit)?,
    onMoveThreadsToTrash: ((List<InboxThreadSummary>) -> Unit)?,
    onToggleStarThreads: ((List<InboxThreadSummary>, Boolean) -> Unit)?,
    onBulkActionAnnouncement: (String) -> Unit,
) {
    val resources = LocalResources.current
    val selectionContentColor = LocalPrivateSmsExtendedColors.current.prominentContainer.content
    val selectionIconButtonColors =
        IconButtonDefaults.iconButtonColors(
            contentColor = selectionContentColor,
            disabledContentColor = selectionContentColor.copy(alpha = 0.45f),
        )
    val allSelected = loadedThreadIds.isNotEmpty() && loadedThreadIds.all { it in selectedThreadIds }
    val allArchived = selectedThreads.isNotEmpty() && selectedThreads.all { it.isArchived }
    val anyUnread = selectedThreads.any { it.isUnread }
    val allStarred = selectedThreads.isNotEmpty() && selectedThreads.all { it.isStarred }
    val actionCount =
        listOf(
            onToggleArchiveThreads,
            onToggleReadThreads,
            onMoveThreadsToTrash,
            onToggleStarThreads,
        ).count { it != null }

    PrivateSmsSelectionTopBar(
        selectedCount = selectedCount,
        onCloseSelection = onCloseSelection,
        modifier = Modifier.testTag("offline_search_selection_top_bar"),
        closeButtonModifier = Modifier.testTag("offline_search_selection_close"),
        countTextModifier =
            Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("offline_search_selection_count"),
        onSelectAll = if (loadedThreadIds.isNotEmpty()) onSelectAll else null,
        allSelected = allSelected,
        selectAllButtonModifier = Modifier.testTag("offline_search_selection_select_all"),
        actionCount = actionCount,
    ) {
        onToggleArchiveThreads?.let { toggleArchive ->
            val archive = !allArchived
            OfflineSearchSelectionToggleActionButton(
                testTag = "offline_search_selection_archive",
                isActiveState = allArchived,
                activeIcon = Icons.Outlined.Unarchive,
                inactiveIcon = Icons.Outlined.Archive,
                activeCdRes = R.string.offline_search_action_unarchive,
                inactiveCdRes = R.string.offline_search_action_archive,
                activePluralsRes = R.plurals.offline_search_bulk_unarchived,
                inactivePluralsRes = R.plurals.offline_search_bulk_archived,
                colors = selectionIconButtonColors,
                targets = selectedThreads,
                resources = resources,
                onCloseSelection = onCloseSelection,
                onAction = { toggleArchive(it, archive) },
                onBulkActionAnnouncement = onBulkActionAnnouncement,
            )
        }
        onToggleReadThreads?.let { toggleRead ->
            val markRead = anyUnread
            OfflineSearchSelectionToggleActionButton(
                testTag = "offline_search_selection_mark_read",
                isActiveState = !anyUnread,
                activeIcon = Icons.Outlined.MarkEmailUnread,
                inactiveIcon = Icons.Outlined.MarkEmailRead,
                activeCdRes = R.string.offline_search_action_mark_unread,
                inactiveCdRes = R.string.offline_search_action_mark_read,
                activePluralsRes = R.plurals.offline_search_bulk_marked_unread,
                inactivePluralsRes = R.plurals.offline_search_bulk_marked_read,
                colors = selectionIconButtonColors,
                enabled = isSmsRoleHeld,
                targets = selectedThreads,
                resources = resources,
                onCloseSelection = onCloseSelection,
                onAction = { toggleRead(it, markRead) },
                onBulkActionAnnouncement = onBulkActionAnnouncement,
            )
        }
        onMoveThreadsToTrash?.let { moveToTrash ->
            OfflineSearchSelectionActionButton(
                testTag = "offline_search_selection_move_to_trash",
                icon = Icons.Outlined.Delete,
                contentDescription = stringResource(R.string.offline_search_action_move_to_trash),
                colors = selectionIconButtonColors,
                onClick = {
                    val targets = selectedThreads
                    dispatchBulkSearchAction(
                        targets = targets,
                        onCloseSelection = onCloseSelection,
                        onAction = moveToTrash,
                        announcement =
                            resources.getQuantityString(
                                R.plurals.offline_search_bulk_moved_to_trash,
                                targets.size,
                                targets.size,
                            ),
                        onBulkActionAnnouncement = onBulkActionAnnouncement,
                    )
                },
            )
        }
        onToggleStarThreads?.let { toggleStar ->
            val star = !allStarred
            OfflineSearchSelectionToggleActionButton(
                testTag = "offline_search_selection_star",
                isActiveState = allStarred,
                activeIcon = Icons.Outlined.StarOutline,
                inactiveIcon = Icons.Filled.Star,
                activeCdRes = R.string.offline_search_action_unstar,
                inactiveCdRes = R.string.offline_search_action_star,
                activePluralsRes = R.plurals.offline_search_bulk_unstarred,
                inactivePluralsRes = R.plurals.offline_search_bulk_starred,
                colors = selectionIconButtonColors,
                targets = selectedThreads,
                resources = resources,
                onCloseSelection = onCloseSelection,
                onAction = { toggleStar(it, star) },
                onBulkActionAnnouncement = onBulkActionAnnouncement,
            )
        }
    }
}

@Composable
private fun OfflineSearchSelectionToggleActionButton(
    testTag: String,
    isActiveState: Boolean,
    activeIcon: androidx.compose.ui.graphics.vector.ImageVector,
    inactiveIcon: androidx.compose.ui.graphics.vector.ImageVector,
    activeCdRes: Int,
    inactiveCdRes: Int,
    activePluralsRes: Int,
    inactivePluralsRes: Int,
    colors: androidx.compose.material3.IconButtonColors,
    targets: List<InboxThreadSummary>,
    resources: android.content.res.Resources,
    onCloseSelection: () -> Unit,
    onAction: (List<InboxThreadSummary>) -> Unit,
    onBulkActionAnnouncement: (String) -> Unit,
    enabled: Boolean = true,
) {
    val pluralsRes = if (isActiveState) activePluralsRes else inactivePluralsRes
    OfflineSearchSelectionActionButton(
        testTag = testTag,
        icon = if (isActiveState) activeIcon else inactiveIcon,
        contentDescription = stringResource(if (isActiveState) activeCdRes else inactiveCdRes),
        colors = colors,
        enabled = enabled,
        onClick = {
            dispatchBulkSearchAction(
                targets = targets,
                onCloseSelection = onCloseSelection,
                onAction = onAction,
                announcement = resources.getQuantityString(pluralsRes, targets.size, targets.size),
                onBulkActionAnnouncement = onBulkActionAnnouncement,
            )
        },
    )
}

@Composable
private fun OfflineSearchSelectionActionButton(
    testTag: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    colors: androidx.compose.material3.IconButtonColors,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    IconButton(
        enabled = enabled,
        onClick = onClick,
        colors = colors,
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .testTag(testTag),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
        )
    }
}

private fun dispatchBulkSearchAction(
    targets: List<InboxThreadSummary>,
    onCloseSelection: () -> Unit,
    onAction: (List<InboxThreadSummary>) -> Unit,
    announcement: String,
    onBulkActionAnnouncement: (String) -> Unit,
) {
    if (targets.isEmpty()) return
    onCloseSelection()
    onAction(targets)
    onBulkActionAnnouncement(announcement)
}

internal fun resolveSelectedInboxThreads(
    selectedThreadIds: Set<Long>,
    conversationGroups: List<ConversationSearchGroup>,
    results: List<MessageMetaRecord>,
    archivedMetaIds: Set<Long>,
    inboxThreadsById: Map<Long, InboxThreadSummary>,
): List<InboxThreadSummary> {
    if (selectedThreadIds.isEmpty()) return emptyList()
    val groupsByThreadId = conversationGroups.associateBy { it.threadId }
    val recordsByThreadId = results.groupBy { it.threadId }
    return selectedThreadIds.mapNotNull { threadId ->
        inboxThreadsById[threadId]
            ?: buildFallbackInboxThreadSummary(
                threadId = threadId,
                group = groupsByThreadId[threadId],
                records = recordsByThreadId[threadId].orEmpty(),
                archivedMetaIds = archivedMetaIds,
            )
    }
}

private fun buildFallbackInboxThreadSummary(
    threadId: Long,
    group: ConversationSearchGroup?,
    records: List<MessageMetaRecord>,
    archivedMetaIds: Set<Long>,
): InboxThreadSummary? {
    val representative =
        group?.representative
            ?: records.maxByOrNull { it.timestampMillis }
            ?: return null
    val threadKey =
        if (threadId > 0L) {
            "thread:$threadId"
        } else {
            "sender:${representative.address.trim()}"
        }
    val hasUnread = !representative.isRead || records.any { !it.isRead }
    val isArchived = group?.isArchived ?: records.any { it.messageMetaId in archivedMetaIds }
    return InboxThreadSummary(
        threadKey = threadKey,
        threadId = threadId,
        senderAddress = representative.address,
        displayTitle = representative.displayTitle.ifBlank { representative.address },
        avatarInitials = "",
        snippet = representative.previewSummary,
        isMms = representative.protocol == MessageProtocol.MMS,
        timestampEpochMs = representative.timestampMillis,
        formattedTimestamp = "",
        unreadCount = if (hasUnread) 1 else 0,
        isArchived = isArchived,
    )
}
