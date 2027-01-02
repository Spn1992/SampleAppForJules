package com.mysmsapp.privatesms.feature.search

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.CustomFolderDao
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface OfflineSearchUiEvent {
    data class PresetSaved(
        val presetName: String,
    ) : OfflineSearchUiEvent

    data class PresetDeleted(
        val preset: SavedSearchPreset,
    ) : OfflineSearchUiEvent

    data class RecentQueriesCleared(
        val clearedQueries: List<String>,
    ) : OfflineSearchUiEvent

    data class PersistenceError(
        @StringRes val messageRes: Int,
        val fallbackMessage: String,
        val canRetry: Boolean = true,
    ) : OfflineSearchUiEvent
}

data class ConversationGroupExpansionState(
    val messages: List<MessageMetaRecord> = emptyList(),
    val categoriesByMetaId: Map<Long, SmsCategory> = emptyMap(),
    val archivedMetaIds: Set<Long> = emptySet(),
    val isLoading: Boolean = false,
    val hasMore: Boolean = false,
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
    val isLoadMoreError: Boolean = false,
    val nextCursorTimestampMillis: Long? = null,
    val nextCursorMessageMetaId: Long? = null,
)

data class OfflineSearchUiState(
    val query: String = "",
    val results: List<MessageMetaRecord> = emptyList(),
    val conversationGroups: List<ConversationSearchGroup> = emptyList(),
    val expandedThreadIds: Set<Long> = emptySet(),
    val expandedThreadStates: Map<Long, ConversationGroupExpansionState> = emptyMap(),
    val selectedThreadIds: Set<Long> = emptySet(),
    val categoriesByMetaId: Map<Long, SmsCategory> = emptyMap(),
    val archivedMetaIds: Set<Long> = emptySet(),
    val filters: SearchFilterCriteria = SearchFilterCriteria(),
    val recentQueries: List<String> = emptyList(),
    val isSearchHistoryEnabled: Boolean = true,
    val savedSearches: List<SavedSearchPreset> = emptyList(),
    val availableCustomFolders: List<String> = emptyList(),
    val availableCustomFolderOptions: List<CustomFolderPresentation> = emptyList(),
    val suggestedContacts: List<SearchContactSuggestion> = emptyList(),
    val matchingContactSuggestions: List<SearchContactSuggestion> = emptyList(),
    val matchingContactSuggestionsScopeHint: ContactSuggestionScopeHint? = null,
    val filterSheetContactSuggestions: List<SearchContactSuggestion> = emptyList(),
    val filterSheetContactSuggestionsScopeHint: ContactSuggestionScopeHint? = null,
    val isDualSimAvailable: Boolean = true,
    val isContactsPermissionGranted: Boolean = false,
    val isContactsPermissionPermanentlyDenied: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
) {
    val resultGrouping: SearchResultGrouping
        get() = filters.resultGrouping

    val sortOrder: SearchSortOrder
        get() = filters.sortOrder

    val isSelectionMode: Boolean
        get() = selectedThreadIds.isNotEmpty()
}

@HiltViewModel
@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
class OfflineSearchViewModel(
    private val repository: MessageSearchRepository,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val savedSearchStore: SearchPreferencesAndSavedSearchStore = SearchPreferencesAndSavedSearchStore(),
    private val invalidationDebounceMillis: Long = DEFAULT_INVALIDATION_DEBOUNCE_MILLIS,
    private val customFolderDao: CustomFolderDao? = null,
) : ViewModel() {
    @Inject
    constructor(
        repository: MessageSearchRepository,
        activeSimProvider: ActiveSimProvider,
        contactsResolver: ContactsResolver,
        savedSearchStore: SearchPreferencesAndSavedSearchStore,
        customFolderDao: CustomFolderDao,
    ) : this(
        repository = repository,
        activeSimProvider = activeSimProvider,
        ioDispatcher = Dispatchers.IO,
        debounceMillis = DEFAULT_DEBOUNCE_MILLIS,
        contactsResolver = contactsResolver,
        savedSearchStore = savedSearchStore,
        invalidationDebounceMillis = DEFAULT_INVALIDATION_DEBOUNCE_MILLIS,
        customFolderDao = customFolderDao,
    )

    private val _uiState =
        MutableStateFlow(
            OfflineSearchUiState(
                isContactsPermissionGranted = contactsResolver.hasReadContactsPermission(),
            ),
        )
    val uiState: StateFlow<OfflineSearchUiState> = _uiState.asStateFlow()

    private val _uiEvents = Channel<OfflineSearchUiEvent>(Channel.BUFFERED)
    val uiEvents: Flow<OfflineSearchUiEvent> = _uiEvents.receiveAsFlow()

    private var searchJob: Job? = null
    private var silentRefreshJob: Job? = null
    private var suggestedContactsJob: Job? = null
    private var matchingContactsJob: Job? = null
    private var filterSheetContactsJob: Job? = null
    private val expansionJobs = mutableMapOf<Long, Job>()
    private var pendingRetryAction: (() -> Unit)? = null
    private var nextCursorTimestampMillis: Long? = null
    private var nextCursorMessageMetaId: Long? = null
    private var nextCursorThreadId: Long? = null

    init {
        viewModelScope.launch {
            val isDualSim =
                runCatching {
                    withContext(ioDispatcher) {
                        computeDualSimAvailability()
                    }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                }.getOrDefault(true)
            var clearedSimFilter = false
            _uiState.update { current ->
                clearedSimFilter = !isDualSim && current.filters.simFilter != SearchSimFilter.ANY
                if (clearedSimFilter) {
                    current.copy(
                        isDualSimAvailable = false,
                        filters = current.filters.copy(simFilter = SearchSimFilter.ANY),
                    )
                } else {
                    current.copy(isDualSimAvailable = isDualSim)
                }
            }
            if (clearedSimFilter) {
                scheduleSearch(debounce = false, recordRecent = false)
            }
        }
        viewModelScope.launch {
            repository.observeRecentQueries().collect { recents ->
                _uiState.update { it.copy(recentQueries = recents) }
            }
        }
        viewModelScope.launch {
            savedSearchStore.observeSearchHistoryEnabled().collect { enabled ->
                _uiState.update { it.copy(isSearchHistoryEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            savedSearchStore.observeSavedSearches().collect { presets ->
                _uiState.update { it.copy(savedSearches = presets) }
            }
        }
        customFolderDao?.let { folderDao ->
            viewModelScope.launch {
                folderDao.observeAllFolders().collect { folders ->
                    val folderOptions =
                        folders
                            .filter { it.displayName.isNotBlank() }
                            .map {
                                CustomFolderPresentation(
                                    displayName = it.displayName,
                                    iconKey = it.iconKey,
                                    accentColorKey = it.accentColorKey,
                                )
                            }
                    _uiState.update { state ->
                        state.copy(
                            availableCustomFolders = folderOptions.map { it.displayName },
                            availableCustomFolderOptions = folderOptions,
                        )
                    }
                }
            }
        }
        observeSearchInvalidations()
        refreshSuggestedContacts()
        observeContactSuggestionInvalidations()
    }

    private fun observeContactSuggestionInvalidations() {
        viewModelScope.launch {
            repository
                .observeSearchInvalidations(includeDrafts = false)
                .conflate()
                .collectLatest {
                    if (invalidationDebounceMillis > 0L) {
                        delay(invalidationDebounceMillis)
                    }
                    refreshAllContactSuggestions()
                }
        }
    }

    private fun refreshAllContactSuggestions() {
        refreshSuggestedContacts()
        val state = _uiState.value
        if (state.query.isNotBlank() && state.filters.contactFilter.isBlank()) {
            scheduleMatchingContactSuggestions(state.query, debounce = false)
        }
        if (state.filters.contactFilter.isNotBlank()) {
            scheduleFilterSheetContactSuggestions(state.filters.contactFilter, debounce = false)
        }
    }

    private fun refreshSuggestedContacts() {
        suggestedContactsJob?.cancel()
        suggestedContactsJob =
            viewModelScope.launch {
                val contacts =
                    runCatching {
                        withContext(ioDispatcher) {
                            repository.loadSuggestedContacts(limit = MAX_SUGGESTED_CONTACTS)
                        }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                    }.getOrDefault(emptyList())
                _uiState.update { it.copy(suggestedContacts = contacts) }
            }
    }

    private fun scheduleMatchingContactSuggestions(
        rawQuery: String,
        debounce: Boolean,
    ) {
        matchingContactsJob?.cancel()
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty() ||
            _uiState.value.filters.contactFilter
                .isNotBlank()
        ) {
            _uiState.update {
                it.copy(
                    matchingContactSuggestions = emptyList(),
                    matchingContactSuggestionsScopeHint = null,
                )
            }
            return
        }
        matchingContactsJob =
            viewModelScope.launch {
                if (debounce && debounceMillis > 0L) {
                    delay(debounceMillis)
                }
                val latest = _uiState.value
                if (latest.query.trim() != trimmed || latest.filters.contactFilter.isNotBlank()) {
                    return@launch
                }
                val matchResult =
                    runCatching {
                        withContext(ioDispatcher) {
                            repository.loadMatchingContactSuggestionsWithScope(
                                rawQuery = trimmed,
                                limit = MAX_LIVE_MATCHING_CONTACTS,
                            )
                        }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                    }.getOrDefault(ContactSuggestionMatchResult.Empty)
                _uiState.update { state ->
                    if (state.query.trim() == trimmed && state.filters.contactFilter.isBlank()) {
                        state.copy(
                            matchingContactSuggestions = matchResult.suggestions,
                            matchingContactSuggestionsScopeHint = matchResult.scopeHint,
                        )
                    } else {
                        state
                    }
                }
            }
    }

    private fun scheduleFilterSheetContactSuggestions(
        rawContactFilter: String,
        debounce: Boolean,
    ) {
        filterSheetContactsJob?.cancel()
        val trimmed = rawContactFilter.trim()
        if (trimmed.isEmpty()) {
            _uiState.update {
                it.copy(
                    filterSheetContactSuggestions = emptyList(),
                    filterSheetContactSuggestionsScopeHint = null,
                )
            }
            return
        }
        filterSheetContactsJob =
            viewModelScope.launch {
                if (debounce && debounceMillis > 0L) {
                    delay(debounceMillis)
                }
                if (_uiState.value.filters.contactFilter
                        .trim() != trimmed
                ) {
                    return@launch
                }
                val matchResult =
                    runCatching {
                        withContext(ioDispatcher) {
                            repository.loadMatchingContactSuggestionsWithScope(
                                rawQuery = trimmed,
                                limit = MAX_FILTER_SHEET_CONTACT_SUGGESTIONS,
                            )
                        }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                    }.getOrDefault(ContactSuggestionMatchResult.Empty)
                _uiState.update { state ->
                    if (state.filters.contactFilter.trim() == trimmed) {
                        state.copy(
                            filterSheetContactSuggestions = matchResult.suggestions,
                            filterSheetContactSuggestionsScopeHint = matchResult.scopeHint,
                        )
                    } else {
                        state
                    }
                }
            }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeSearchInvalidations() {
        viewModelScope.launch {
            _uiState
                .map { state ->
                    val isActive = state.query.trim().isNotEmpty() || state.filters.hasActiveFilters
                    Triple(
                        isActive,
                        isActive && state.filters.draftsOnly,
                        isActive && state.filters.failedOnly,
                    )
                }.distinctUntilChanged()
                .flatMapLatest { (isActive, includeDrafts, includeFailed) ->
                    if (isActive) {
                        repository.observeSearchInvalidations(
                            includeDrafts = includeDrafts,
                            includeFailed = includeFailed,
                        )
                    } else {
                        emptyFlow()
                    }
                }.conflate()
                .collectLatest {
                    if (invalidationDebounceMillis > 0L) {
                        delay(invalidationDebounceMillis)
                    }
                    val refreshJob = launchSilentRefresh() ?: return@collectLatest
                    try {
                        refreshJob.join()
                    } finally {
                        if (refreshJob.isActive) {
                            refreshJob.cancel()
                        }
                    }
                }
        }
    }

    private fun computeDualSimAvailability(): Boolean {
        if (!activeSimProvider.hasReadPhoneStatePermission()) return true
        return activeSimProvider.getActiveSims().size > 1
    }

    fun toggleThreadSelection(threadId: Long) {
        _uiState.update { current ->
            val updated =
                if (threadId in current.selectedThreadIds) {
                    current.selectedThreadIds - threadId
                } else {
                    current.selectedThreadIds + threadId
                }
            current.copy(selectedThreadIds = updated)
        }
    }

    fun selectAllLoadedThreads() {
        _uiState.update { current ->
            val loadedThreadIds = loadedThreadIdsForState(current)
            if (loadedThreadIds.isEmpty()) {
                return@update current
            }
            val allSelected = loadedThreadIds.all { it in current.selectedThreadIds }
            current.copy(
                selectedThreadIds = if (allSelected) emptySet() else loadedThreadIds,
            )
        }
    }

    fun clearSelection() {
        _uiState.update { current ->
            if (current.selectedThreadIds.isEmpty()) {
                current
            } else {
                current.copy(selectedThreadIds = emptySet())
            }
        }
    }

    private fun loadedThreadIdsForState(state: OfflineSearchUiState): Set<Long> =
        if (state.filters.resultGrouping == SearchResultGrouping.CONVERSATIONS) {
            state.conversationGroups.mapTo(LinkedHashSet(state.conversationGroups.size)) { it.threadId }
        } else {
            state.results.mapTo(LinkedHashSet(state.results.size)) { it.threadId }
        }

    fun onQueryChange(newQuery: String) {
        pendingRetryAction = null
        _uiState.update {
            it.copy(
                query = newQuery,
                selectedThreadIds = emptySet(),
                errorMessage = null,
                errorMessageRes = null,
            )
        }
        scheduleSearch(debounce = true, recordRecent = false)
        scheduleMatchingContactSuggestions(newQuery, debounce = true)
    }

    fun submitSearch() {
        pendingRetryAction = null
        scheduleSearch(debounce = false, recordRecent = true)
    }

    fun recordCurrentQueryAsRecent() {
        val state = _uiState.value
        if (!state.isSearchHistoryEnabled) return
        val trimmed = state.query.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.recordRecentQuery(trimmed)
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        }
    }

    fun setSearchHistoryEnabled(enabled: Boolean) {
        val previousEnabled = _uiState.value.isSearchHistoryEnabled
        _uiState.update { it.copy(isSearchHistoryEnabled = enabled) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    savedSearchStore.setSearchHistoryEnabled(enabled)
                }
            }.onSuccess {
                pendingRetryAction = null
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update { it.copy(isSearchHistoryEnabled = previousEnabled) }
                emitPersistenceError(
                    messageRes = R.string.offline_search_error_history_toggle,
                    fallbackMessage = HISTORY_TOGGLE_ERROR_MESSAGE,
                    retryAction = { setSearchHistoryEnabled(enabled) },
                )
            }
        }
    }

    fun saveCurrentSearch(name: String? = null) {
        val snapshot = _uiState.value
        val trimmed = snapshot.query.trim()
        if (trimmed.isEmpty() && !snapshot.filters.hasActiveFilters) return
        persistSavedSearch(name = name, trimmedQuery = trimmed, filters = snapshot.filters)
    }

    private fun persistSavedSearch(
        name: String?,
        trimmedQuery: String,
        filters: SearchFilterCriteria,
    ) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    savedSearchStore.saveSearch(
                        name = name,
                        query = trimmedQuery,
                        filters = filters,
                    )
                }
            }.onSuccess { savedPreset ->
                pendingRetryAction = null
                if (savedPreset != null) {
                    _uiEvents.send(OfflineSearchUiEvent.PresetSaved(savedPreset.name))
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                emitPersistenceError(
                    messageRes = R.string.offline_search_error_save_preset,
                    fallbackMessage = SAVE_PRESET_ERROR_MESSAGE,
                    retryAction = { persistSavedSearch(name, trimmedQuery, filters) },
                )
            }
        }
    }

    fun applySavedSearch(preset: SavedSearchPreset) {
        pendingRetryAction = null
        val granted = contactsResolver.hasReadContactsPermission()
        val normalizedFilters = preset.filters.normalizedDestination()
        _uiState.update { current ->
            current.copy(
                query = preset.query,
                filters = normalizedFilters,
                selectedThreadIds = emptySet(),
                isContactsPermissionGranted = granted,
                isContactsPermissionPermanentlyDenied = if (granted) false else current.isContactsPermissionPermanentlyDenied,
                errorMessage = null,
                errorMessageRes = null,
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun deleteSavedSearch(presetId: String) {
        val deletedPreset = _uiState.value.savedSearches.firstOrNull { it.id == presetId }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    savedSearchStore.deleteSavedSearch(presetId)
                }
            }.onSuccess {
                pendingRetryAction = null
                if (deletedPreset != null) {
                    _uiEvents.send(OfflineSearchUiEvent.PresetDeleted(deletedPreset))
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                emitPersistenceError(
                    messageRes = R.string.offline_search_error_delete_preset,
                    fallbackMessage = DELETE_PRESET_ERROR_MESSAGE,
                    retryAction = { deleteSavedSearch(presetId) },
                )
            }
        }
    }

    fun restoreSavedSearch(preset: SavedSearchPreset) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    savedSearchStore.restoreSavedSearch(preset)
                }
            }.onSuccess {
                pendingRetryAction = null
            }.onFailure { error ->
                if (error is CancellationException) throw error
                emitPersistenceError(
                    messageRes = R.string.offline_search_error_restore_preset,
                    fallbackMessage = RESTORE_PRESET_ERROR_MESSAGE,
                    retryAction = { restoreSavedSearch(preset) },
                )
            }
        }
    }

    fun clearQuery() {
        searchJob?.cancel()
        silentRefreshJob?.cancel()
        matchingContactsJob?.cancel()
        pendingRetryAction = null
        val hasFilters = _uiState.value.filters.hasActiveFilters
        if (hasFilters) {
            _uiState.update {
                it.copy(
                    query = "",
                    selectedThreadIds = emptySet(),
                    matchingContactSuggestions = emptyList(),
                    matchingContactSuggestionsScopeHint = null,
                    errorMessage = null,
                    errorMessageRes = null,
                )
            }
            scheduleSearch(debounce = false, recordRecent = false)
        } else {
            cancelAndClearExpansions()
            nextCursorTimestampMillis = null
            nextCursorMessageMetaId = null
            nextCursorThreadId = null
            _uiState.update {
                it.copy(
                    query = "",
                    results = emptyList(),
                    conversationGroups = emptyList(),
                    expandedThreadIds = emptySet(),
                    expandedThreadStates = emptyMap(),
                    selectedThreadIds = emptySet(),
                    categoriesByMetaId = emptyMap(),
                    archivedMetaIds = emptySet(),
                    matchingContactSuggestions = emptyList(),
                    matchingContactSuggestionsScopeHint = null,
                    isLoading = false,
                    isLoadingMore = false,
                    hasMore = false,
                    errorMessage = null,
                    errorMessageRes = null,
                )
            }
        }
    }

    fun selectRecentQuery(recentQuery: String) {
        pendingRetryAction = null
        _uiState.update {
            it.copy(
                query = recentQuery,
                selectedThreadIds = emptySet(),
                errorMessage = null,
                errorMessageRes = null,
            )
        }
        scheduleSearch(debounce = false, recordRecent = true)
    }

    fun deleteRecentQuery(recentQuery: String) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.deleteRecentQuery(recentQuery)
                }
            }.onSuccess {
                pendingRetryAction = null
            }.onFailure { error ->
                if (error is CancellationException) throw error
                emitPersistenceError(
                    messageRes = R.string.offline_search_error_delete_recent,
                    fallbackMessage = DELETE_RECENT_ERROR_MESSAGE,
                    retryAction = { deleteRecentQuery(recentQuery) },
                )
            }
        }
    }

    fun clearAllRecentQueries() {
        val clearedSnapshot = _uiState.value.recentQueries
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.clearRecentQueries()
                }
            }.onSuccess {
                pendingRetryAction = null
                if (clearedSnapshot.isNotEmpty()) {
                    _uiEvents.send(OfflineSearchUiEvent.RecentQueriesCleared(clearedSnapshot))
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                emitPersistenceError(
                    messageRes = R.string.offline_search_error_clear_recents,
                    fallbackMessage = CLEAR_RECENTS_ERROR_MESSAGE,
                    retryAction = { clearAllRecentQueries() },
                )
            }
        }
    }

    fun restoreRecentQueries(queries: List<String>) {
        if (queries.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.restoreRecentQueries(queries)
                }
            }.onSuccess {
                pendingRetryAction = null
            }.onFailure { error ->
                if (error is CancellationException) throw error
                emitPersistenceError(
                    messageRes = R.string.offline_search_error_restore_recents,
                    fallbackMessage = RESTORE_RECENTS_ERROR_MESSAGE,
                    retryAction = { restoreRecentQueries(queries) },
                )
            }
        }
    }

    private suspend fun emitPersistenceError(
        @StringRes messageRes: Int,
        fallbackMessage: String,
        retryAction: () -> Unit,
    ) {
        pendingRetryAction = retryAction
        _uiEvents.send(
            OfflineSearchUiEvent.PersistenceError(
                messageRes = messageRes,
                fallbackMessage = fallbackMessage,
            ),
        )
    }

    fun toggleCategoryFilter(category: SmsCategory) {
        pendingRetryAction = null
        _uiState.update { current ->
            val next = if (current.filters.category == category) null else category
            current.copy(
                filters =
                    current.filters.copy(
                        category = next,
                        customFolderName = if (next != null) null else current.filters.customFolderName,
                    ),
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun setDirectionFilter(directionFilter: SearchDirectionFilter) {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(directionFilter = directionFilter))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun setArchiveFilter(archiveFilter: SearchArchiveFilter) {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(archiveFilter = archiveFilter))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun setCustomFolderFilter(customFolderName: String?) {
        pendingRetryAction = null
        val normalized = customFolderName?.trim()?.takeIf { it.isNotEmpty() }
        _uiState.update { current ->
            current.copy(
                filters =
                    current.filters.copy(
                        category = if (normalized != null) null else current.filters.category,
                        customFolderName = normalized,
                    ),
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun setDateRange(dateRange: SearchDateRange) {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(
                filters =
                    current.filters.copy(
                        dateRange = dateRange,
                        customStartMillis = null,
                        customEndMillis = null,
                    ),
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun setCustomDateRange(
        startMillis: Long?,
        endMillis: Long?,
    ) {
        pendingRetryAction = null
        val (normalizedStart, normalizedEnd) = normalizeDateBounds(startMillis, endMillis)
        _uiState.update { current ->
            val hasCustom = normalizedStart != null || normalizedEnd != null
            current.copy(
                filters =
                    current.filters.copy(
                        dateRange = if (hasCustom) SearchDateRange.ANY else current.filters.dateRange,
                        customStartMillis = normalizedStart,
                        customEndMillis = normalizedEnd,
                    ),
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun cycleDateRange() {
        val entries = SearchDateRange.entries
        val nextIdx = (entries.indexOf(_uiState.value.filters.dateRange) + 1) % entries.size
        setDateRange(entries[nextIdx])
    }

    fun setSimFilter(simFilter: SearchSimFilter) {
        if (!_uiState.value.isDualSimAvailable) return
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(simFilter = simFilter))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun cycleSimFilter() {
        if (!_uiState.value.isDualSimAvailable) return
        val entries = SearchSimFilter.entries
        val nextIdx = (entries.indexOf(_uiState.value.filters.simFilter) + 1) % entries.size
        setSimFilter(entries[nextIdx])
    }

    fun toggleAmountOnly() {
        pendingRetryAction = null
        _uiState.update { current ->
            val disableAmount = current.filters.hasAmountFilter
            current.copy(
                filters =
                    if (disableAmount) {
                        current.filters.copy(
                            amountOnly = false,
                            minAmount = null,
                            maxAmount = null,
                            currencyCode = null,
                        )
                    } else {
                        current.filters.copy(amountOnly = true)
                    },
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun setAmountRange(
        minAmount: Double?,
        maxAmount: Double?,
    ) {
        pendingRetryAction = null
        val (normalizedMin, normalizedMax) = normalizeAmountBounds(minAmount, maxAmount)
        _uiState.update { current ->
            current.copy(
                filters =
                    current.filters.copy(
                        minAmount = normalizedMin,
                        maxAmount = normalizedMax,
                    ),
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun setAmountCurrency(currencyCode: String?) {
        pendingRetryAction = null
        val normalized = normalizeAmountCurrencyCode(currencyCode)
        _uiState.update { current ->
            current.copy(
                filters =
                    current.filters.copy(
                        currencyCode = normalized,
                    ),
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun clearAmountFilter() {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(
                filters =
                    current.filters.copy(
                        amountOnly = false,
                        minAmount = null,
                        maxAmount = null,
                        currencyCode = null,
                    ),
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun toggleStarredOnly() {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(starredOnly = !current.filters.starredOnly))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun toggleUnreadOnly() {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(unreadOnly = !current.filters.unreadOnly))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun toggleDraftsOnly() {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(draftsOnly = !current.filters.draftsOnly))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun toggleFailedOnly() {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(failedOnly = !current.filters.failedOnly))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun toggleLinksOnly() {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(linksOnly = !current.filters.linksOnly))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun setMediaFilter(mediaFilter: SearchMediaFilter) {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(mediaFilter = mediaFilter))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun cycleMediaFilter() {
        val entries = SearchMediaFilter.entries
        val nextIdx = (entries.indexOf(_uiState.value.filters.mediaFilter) + 1) % entries.size
        setMediaFilter(entries[nextIdx])
    }

    fun setSenderTypeFilter(senderTypeFilter: SearchSenderTypeFilter) {
        pendingRetryAction = null
        val granted = contactsResolver.hasReadContactsPermission()
        _uiState.update { current ->
            current.copy(
                isContactsPermissionGranted = granted,
                isContactsPermissionPermanentlyDenied = if (granted) false else current.isContactsPermissionPermanentlyDenied,
                filters = current.filters.copy(senderTypeFilter = senderTypeFilter),
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun onContactsPermissionResult(
        granted: Boolean,
        permanentlyDenied: Boolean = false,
    ) {
        val effectiveGranted = granted || contactsResolver.hasReadContactsPermission()
        val current = _uiState.value
        val permissionChanged = effectiveGranted != current.isContactsPermissionGranted
        _uiState.update { state ->
            state.copy(
                isContactsPermissionGranted = effectiveGranted,
                isContactsPermissionPermanentlyDenied =
                    if (effectiveGranted) {
                        false
                    } else {
                        permanentlyDenied || state.isContactsPermissionPermanentlyDenied
                    },
            )
        }
        if (permissionChanged) {
            refreshAllContactSuggestions()
            if (current.filters.senderTypeFilter != SearchSenderTypeFilter.ANY) {
                scheduleSearch(debounce = false, recordRecent = false)
            }
        }
    }

    fun refreshContactsPermission() {
        val granted = contactsResolver.hasReadContactsPermission()
        val current = _uiState.value
        val permissionChanged = granted != current.isContactsPermissionGranted
        _uiState.update { state ->
            state.copy(
                isContactsPermissionGranted = granted,
                isContactsPermissionPermanentlyDenied =
                    if (granted) {
                        false
                    } else {
                        state.isContactsPermissionPermanentlyDenied
                    },
            )
        }
        if (permissionChanged) {
            refreshAllContactSuggestions()
            if (current.filters.senderTypeFilter != SearchSenderTypeFilter.ANY) {
                scheduleSearch(debounce = false, recordRecent = false)
            }
        }
    }

    fun setContactFilter(contact: String) {
        pendingRetryAction = null
        val hasContact = contact.isNotBlank()
        if (hasContact) {
            matchingContactsJob?.cancel()
        }
        _uiState.update { current ->
            current.copy(
                filters = current.filters.copy(contactFilter = contact),
                matchingContactSuggestions = if (hasContact) emptyList() else current.matchingContactSuggestions,
                matchingContactSuggestionsScopeHint =
                    if (hasContact) null else current.matchingContactSuggestionsScopeHint,
                filterSheetContactSuggestions = if (hasContact) current.filterSheetContactSuggestions else emptyList(),
                filterSheetContactSuggestionsScopeHint =
                    if (hasContact) current.filterSheetContactSuggestionsScopeHint else null,
            )
        }
        scheduleSearch(debounce = true, recordRecent = false)
        if (hasContact) {
            scheduleFilterSheetContactSuggestions(contact, debounce = true)
        } else {
            filterSheetContactsJob?.cancel()
            val activeQuery = _uiState.value.query
            if (activeQuery.isNotBlank()) {
                scheduleMatchingContactSuggestions(activeQuery, debounce = false)
            }
        }
    }

    fun selectContactSuggestion(
        suggestion: SearchContactSuggestion,
        clearQuery: Boolean = false,
    ) {
        pendingRetryAction = null
        matchingContactsJob?.cancel()
        filterSheetContactsJob?.cancel()
        val contactToken = suggestion.filterQueryValue.trim()
        if (contactToken.isEmpty()) return
        _uiState.update { current ->
            current.copy(
                query = if (clearQuery) "" else current.query,
                filters = current.filters.copy(contactFilter = contactToken),
                matchingContactSuggestions = emptyList(),
                matchingContactSuggestionsScopeHint = null,
                filterSheetContactSuggestions = emptyList(),
                filterSheetContactSuggestionsScopeHint = null,
                errorMessage = null,
                errorMessageRes = null,
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun setResultGrouping(resultGrouping: SearchResultGrouping) {
        if (_uiState.value.filters.resultGrouping == resultGrouping) return
        pendingRetryAction = null
        cancelAndClearExpansions()
        _uiState.update { current ->
            current.copy(
                filters = current.filters.copy(resultGrouping = resultGrouping),
                expandedThreadIds = emptySet(),
                expandedThreadStates = emptyMap(),
                selectedThreadIds = emptySet(),
            )
        }
        if (hasActiveSearchCriteria(_uiState.value)) {
            scheduleSearch(debounce = false, recordRecent = false)
        } else {
            nextCursorTimestampMillis = null
            nextCursorMessageMetaId = null
            nextCursorThreadId = null
        }
    }

    fun setSortOrder(sortOrder: SearchSortOrder) {
        if (_uiState.value.filters.sortOrder == sortOrder) return
        pendingRetryAction = null
        cancelAndClearExpansions()
        _uiState.update { current ->
            current.copy(
                filters = current.filters.copy(sortOrder = sortOrder),
                expandedThreadIds = emptySet(),
                expandedThreadStates = emptyMap(),
                selectedThreadIds = emptySet(),
            )
        }
        if (hasActiveSearchCriteria(_uiState.value)) {
            scheduleSearch(debounce = false, recordRecent = false)
        } else {
            nextCursorTimestampMillis = null
            nextCursorMessageMetaId = null
            nextCursorThreadId = null
        }
    }

    fun toggleSortOrder() {
        val next =
            if (_uiState.value.filters.sortOrder == SearchSortOrder.NEWEST_FIRST) {
                SearchSortOrder.OLDEST_FIRST
            } else {
                SearchSortOrder.NEWEST_FIRST
            }
        setSortOrder(next)
    }

    fun toggleConversationGroupExpanded(threadId: Long) {
        val current = _uiState.value
        if (threadId in current.expandedThreadIds) {
            expansionJobs.remove(threadId)?.cancel()
            _uiState.update { state ->
                state.copy(expandedThreadIds = state.expandedThreadIds - threadId)
            }
            return
        }
        val existingState = current.expandedThreadStates[threadId]
        _uiState.update { state ->
            state.copy(expandedThreadIds = state.expandedThreadIds + threadId)
        }
        if (existingState.hasValidCachedMatches()) {
            return
        }
        loadExpandedThreadMatches(threadId = threadId, append = false)
    }

    private fun ConversationGroupExpansionState?.hasValidCachedMatches(): Boolean =
        this != null && messages.isNotEmpty() && !isLoading && errorMessage == null && errorMessageRes == null

    fun loadMoreConversationGroupMatches(threadId: Long) {
        val existingState = _uiState.value.expandedThreadStates[threadId] ?: return
        if (existingState.isLoading || !existingState.hasMore || existingState.nextCursorTimestampMillis == null) return
        loadExpandedThreadMatches(threadId = threadId, append = true)
    }

    fun retryConversationGroupMatches(threadId: Long) {
        val current = _uiState.value
        if (threadId !in current.expandedThreadIds) return
        val existingState = current.expandedThreadStates[threadId]
        if (existingState?.isLoading == true) return
        val shouldAppend =
            existingState != null &&
                existingState.messages.isNotEmpty() &&
                (existingState.isLoadMoreError || existingState.hasMore) &&
                existingState.nextCursorTimestampMillis != null
        loadExpandedThreadMatches(threadId = threadId, append = shouldAppend)
    }

    private fun loadExpandedThreadMatches(
        threadId: Long,
        append: Boolean,
    ) {
        val snapshot = _uiState.value
        val trimmed = snapshot.query.trim()
        val activeFilters = snapshot.filters
        if (trimmed.isEmpty() && !activeFilters.hasActiveFilters) return
        val priorState = snapshot.expandedThreadStates[threadId]
        val cursorTs = if (append) priorState?.nextCursorTimestampMillis else null
        val cursorMetaId =
            if (append) {
                priorState?.nextCursorMessageMetaId ?: defaultCursorIdForSortOrder(activeFilters.sortOrder)
            } else {
                defaultCursorIdForSortOrder(activeFilters.sortOrder)
            }
        expansionJobs.remove(threadId)?.cancel()
        markExpandedThreadLoading(threadId)
        expansionJobs[threadId] =
            viewModelScope.launch {
                val outcome =
                    runCatching {
                        withContext(ioDispatcher) {
                            repository.searchMatchedMessagesInThread(
                                threadId = threadId,
                                rawQuery = trimmed,
                                filters = activeFilters,
                                cursorTimestampMillis = cursorTs,
                                cursorMessageMetaId = cursorMetaId,
                            )
                        }
                    }.onFailure { error -> if (error is CancellationException) throw error }
                outcome
                    .onSuccess { found -> applyExpandedThreadSuccess(threadId, trimmed, activeFilters, append, found) }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        applyExpandedThreadFailure(threadId, trimmed, activeFilters, append)
                    }
            }
    }

    private fun markExpandedThreadLoading(threadId: Long) {
        _uiState.update { state ->
            val currentThreadState = state.expandedThreadStates[threadId] ?: ConversationGroupExpansionState()
            state.copy(
                expandedThreadStates =
                    state.expandedThreadStates + (
                        threadId to
                            currentThreadState.copy(
                                isLoading = true,
                                errorMessage = null,
                                errorMessageRes = null,
                                isLoadMoreError = false,
                            )
                    ),
            )
        }
    }

    private fun applyExpandedThreadSuccess(
        threadId: Long,
        trimmed: String,
        activeFilters: SearchFilterCriteria,
        append: Boolean,
        found: SearchQueryResults,
    ) {
        val latest = _uiState.value
        if (latest.query.trim() != trimmed || latest.filters != activeFilters) return
        val canLoadMore = found.hasMore && found.nextCursorTimestampMillis != null
        _uiState.update { state ->
            val existing = state.expandedThreadStates[threadId] ?: ConversationGroupExpansionState()
            val mergedMessages =
                if (append) {
                    val existingIds = existing.messages.mapTo(HashSet(existing.messages.size)) { it.messageMetaId }
                    existing.messages + found.records.filter { it.messageMetaId !in existingIds }
                } else {
                    found.records
                }
            val mergedCategories =
                if (append) {
                    existing.categoriesByMetaId + found.categoriesByMetaId
                } else {
                    found.categoriesByMetaId
                }
            val mergedArchivedMetaIds =
                if (append) {
                    existing.archivedMetaIds + found.archivedMetaIds
                } else {
                    found.archivedMetaIds
                }
            val updatedState =
                ConversationGroupExpansionState(
                    messages = mergedMessages,
                    categoriesByMetaId = mergedCategories,
                    archivedMetaIds = mergedArchivedMetaIds,
                    isLoading = false,
                    hasMore = canLoadMore,
                    errorMessage = null,
                    errorMessageRes = null,
                    isLoadMoreError = false,
                    nextCursorTimestampMillis = found.nextCursorTimestampMillis,
                    nextCursorMessageMetaId = found.nextCursorMessageMetaId,
                )
            state.copy(expandedThreadStates = state.expandedThreadStates + (threadId to updatedState))
        }
    }

    private fun applyExpandedThreadFailure(
        threadId: Long,
        trimmed: String,
        activeFilters: SearchFilterCriteria,
        append: Boolean,
    ) {
        val latest = _uiState.value
        if (latest.query.trim() != trimmed || latest.filters != activeFilters) return
        if (threadId !in latest.expandedThreadIds) return
        _uiState.update { state ->
            if (state.query.trim() != trimmed || state.filters != activeFilters) return@update state
            if (threadId !in state.expandedThreadIds) return@update state
            val existing = state.expandedThreadStates[threadId] ?: ConversationGroupExpansionState()
            val isLoadMoreFailure = append && existing.messages.isNotEmpty()
            val fallbackMessage =
                if (isLoadMoreFailure) {
                    GROUP_LOAD_MORE_ERROR_MESSAGE
                } else {
                    GROUP_LOAD_ERROR_MESSAGE
                }
            val messageRes =
                if (isLoadMoreFailure) {
                    R.string.offline_search_group_load_more_error
                } else {
                    R.string.offline_search_group_load_error
                }
            state.copy(
                expandedThreadStates =
                    state.expandedThreadStates + (
                        threadId to
                            existing.copy(
                                isLoading = false,
                                errorMessage = fallbackMessage,
                                errorMessageRes = messageRes,
                                isLoadMoreError = isLoadMoreFailure,
                            )
                    ),
            )
        }
    }

    fun clearFilters() {
        pendingRetryAction = null
        filterSheetContactsJob?.cancel()
        _uiState.update { current ->
            current.copy(
                filters =
                    SearchFilterCriteria(
                        sortOrder = current.filters.sortOrder,
                        resultGrouping = current.filters.resultGrouping,
                    ),
                selectedThreadIds = emptySet(),
                filterSheetContactSuggestions = emptyList(),
                filterSheetContactSuggestionsScopeHint = null,
            )
        }
        scheduleSearch(debounce = false, recordRecent = false)
        val activeQuery = _uiState.value.query
        if (activeQuery.isNotBlank()) {
            scheduleMatchingContactSuggestions(activeQuery, debounce = false)
        }
    }

    fun retrySearch() {
        val action = pendingRetryAction
        if (action != null) {
            pendingRetryAction = null
            action()
        } else {
            scheduleSearch(debounce = false, recordRecent = false)
        }
    }

    fun loadMoreResults() {
        val snapshot = _uiState.value
        if (snapshot.isLoading || snapshot.isLoadingMore || !snapshot.hasMore) return
        val cursorTs = nextCursorTimestampMillis ?: return
        val defaultCursorId = defaultCursorIdForSortOrder(snapshot.filters.sortOrder)
        val cursorMetaId = nextCursorMessageMetaId ?: defaultCursorId
        val cursorThreadId = nextCursorThreadId ?: defaultCursorId
        val trimmed = snapshot.query.trim()
        if (trimmed.isEmpty() && !snapshot.filters.hasActiveFilters) return

        pendingRetryAction = null
        silentRefreshJob?.cancel()
        _uiState.update { it.copy(isLoadingMore = true, errorMessage = null, errorMessageRes = null) }
        searchJob?.cancel()
        searchJob =
            viewModelScope.launch {
                val activeFilters = _uiState.value.filters
                val outcome =
                    runCatching {
                        withContext(ioDispatcher) {
                            repository.searchFilteredInboxMessagesWithMetadata(
                                rawQuery = trimmed,
                                filters = activeFilters,
                                cursorTimestampMillis = cursorTs,
                                cursorMessageMetaId = cursorMetaId,
                                cursorThreadId = cursorThreadId,
                            )
                        }
                    }.onFailure { error -> if (error is CancellationException) throw error }
                outcome
                    .onSuccess { found -> applyLoadMoreSuccess(found) }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        pendingRetryAction = { loadMoreResults() }
                        _uiState.update {
                            it.copy(
                                isLoadingMore = false,
                                errorMessage = SEARCH_ERROR_MESSAGE,
                                errorMessageRes = R.string.offline_search_error_search,
                            )
                        }
                    }
            }
    }

    private fun applyLoadMoreSuccess(found: SearchQueryResults) {
        pendingRetryAction = null
        nextCursorTimestampMillis = found.nextCursorTimestampMillis
        nextCursorMessageMetaId = found.nextCursorMessageMetaId
        nextCursorThreadId = found.nextCursorThreadId
        val canLoadMore = found.hasMore && found.nextCursorTimestampMillis != null
        _uiState.update { current ->
            val existingIds = current.results.mapTo(HashSet(current.results.size)) { it.messageMetaId }
            val appended = found.records.filter { it.messageMetaId !in existingIds }
            val existingThreads =
                current.conversationGroups.mapTo(HashSet(current.conversationGroups.size)) { it.threadId }
            val appendedGroups = found.conversationGroups.filter { it.threadId !in existingThreads }
            current.copy(
                results = current.results + appended,
                conversationGroups = current.conversationGroups + appendedGroups,
                categoriesByMetaId = current.categoriesByMetaId + found.categoriesByMetaId,
                archivedMetaIds = current.archivedMetaIds + found.archivedMetaIds,
                isLoadingMore = false,
                hasMore = canLoadMore,
                errorMessage = null,
                errorMessageRes = null,
            )
        }
    }

    private fun scheduleSearch(
        debounce: Boolean,
        recordRecent: Boolean,
    ) {
        searchJob?.cancel()
        silentRefreshJob?.cancel()
        cancelAndClearExpansions()
        nextCursorTimestampMillis = null
        nextCursorMessageMetaId = null
        nextCursorThreadId = null
        val snapshot = _uiState.value
        val trimmed = snapshot.query.trim()
        if (trimmed.isEmpty() && !snapshot.filters.hasActiveFilters) {
            clearSearchResults()
            return
        }

        _uiState.update {
            it.copy(
                expandedThreadIds = emptySet(),
                expandedThreadStates = emptyMap(),
                selectedThreadIds = emptySet(),
                isLoading = true,
                isLoadingMore = false,
                hasMore = false,
                errorMessage = null,
                errorMessageRes = null,
            )
        }
        searchJob =
            viewModelScope.launch {
                if (debounce && debounceMillis > 0L) delay(debounceMillis)
                val activeFilters = _uiState.value.filters
                val outcome =
                    runCatching {
                        withContext(ioDispatcher) {
                            val found = repository.searchFilteredInboxMessagesWithMetadata(trimmed, activeFilters)
                            if (recordRecent && trimmed.isNotEmpty() && _uiState.value.isSearchHistoryEnabled) {
                                repository.recordRecentQuery(trimmed)
                            }
                            found
                        }
                    }.onFailure { error -> if (error is CancellationException) throw error }
                outcome
                    .onSuccess { applyInitialSearchSuccess(it) }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        applyInitialSearchFailure()
                    }
            }
    }

    private fun applyInitialSearchFailure() {
        pendingRetryAction = null
        cancelAndClearExpansions()
        nextCursorTimestampMillis = null
        nextCursorMessageMetaId = null
        nextCursorThreadId = null
        _uiState.update {
            it.copy(
                results = emptyList(),
                conversationGroups = emptyList(),
                expandedThreadIds = emptySet(),
                expandedThreadStates = emptyMap(),
                selectedThreadIds = emptySet(),
                categoriesByMetaId = emptyMap(),
                archivedMetaIds = emptySet(),
                isLoading = false,
                isLoadingMore = false,
                hasMore = false,
                errorMessage = SEARCH_ERROR_MESSAGE,
                errorMessageRes = R.string.offline_search_error_search,
            )
        }
    }

    private fun launchSilentRefresh(): Job? {
        if (!hasActiveSearchCriteria(_uiState.value)) {
            return null
        }
        silentRefreshJob?.cancel()
        val job = viewModelScope.launch { executeSilentRefresh() }
        silentRefreshJob = job
        return job
    }

    private suspend fun executeSilentRefresh() {
        val activeSearchJob = searchJob
        if (activeSearchJob?.isActive == true) {
            if (_uiState.value.isLoadingMore) {
                activeSearchJob.cancel()
                _uiState.update { it.copy(isLoadingMore = false) }
            } else {
                activeSearchJob.join()
            }
        }
        val snapshot = _uiState.value
        if (!hasActiveSearchCriteria(snapshot) || searchJob?.isActive == true) return

        val trimmed = snapshot.query.trim()
        val activeFilters = snapshot.filters
        val loadedCount =
            if (activeFilters.resultGrouping == SearchResultGrouping.CONVERSATIONS) {
                snapshot.conversationGroups.size
            } else {
                snapshot.results.size
            }
        val refreshPageSize =
            loadedCount.coerceIn(
                MessageSearchRepository.DEFAULT_SEARCH_PAGE_LIMIT,
                MAX_SILENT_REFRESH_PAGE_LIMIT,
            )
        val defaultCursorId = defaultCursorIdForSortOrder(activeFilters.sortOrder)
        val outcome =
            runCatching {
                withContext(ioDispatcher) {
                    repository.searchFilteredInboxMessagesWithMetadata(
                        rawQuery = trimmed,
                        filters = activeFilters,
                        pageSize = refreshPageSize,
                        cursorTimestampMillis = null,
                        cursorMessageMetaId = defaultCursorId,
                        cursorThreadId = defaultCursorId,
                    )
                }
            }.onFailure { error -> if (error is CancellationException) throw error }

        outcome
            .onSuccess { found ->
                val latest = _uiState.value
                if (latest.query.trim() == trimmed && latest.filters == activeFilters) {
                    applyInitialSearchSuccess(found)
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update { it.copy(isLoadingMore = false) }
            }
    }

    private fun hasActiveSearchCriteria(state: OfflineSearchUiState): Boolean =
        state.query.trim().isNotEmpty() || state.filters.hasActiveFilters

    private fun cancelAndClearExpansions() {
        expansionJobs.values.forEach { it.cancel() }
        expansionJobs.clear()
    }

    private fun defaultCursorIdForSortOrder(sortOrder: SearchSortOrder): Long =
        when (sortOrder) {
            SearchSortOrder.NEWEST_FIRST -> Long.MAX_VALUE
            SearchSortOrder.OLDEST_FIRST -> Long.MIN_VALUE
        }

    private fun applyInitialSearchSuccess(found: SearchQueryResults) {
        pendingRetryAction = null
        cancelAndClearExpansions()
        nextCursorTimestampMillis = found.nextCursorTimestampMillis
        nextCursorMessageMetaId = found.nextCursorMessageMetaId
        nextCursorThreadId = found.nextCursorThreadId
        val canLoadMore = found.hasMore && found.nextCursorTimestampMillis != null
        val granted = contactsResolver.hasReadContactsPermission()
        _uiState.update {
            val loadedIds =
                if (it.filters.resultGrouping == SearchResultGrouping.CONVERSATIONS) {
                    found.conversationGroups.mapTo(HashSet(found.conversationGroups.size)) { group -> group.threadId }
                } else {
                    found.records.mapTo(HashSet(found.records.size)) { record -> record.threadId }
                }
            val retainedSelection =
                if (it.selectedThreadIds.isEmpty()) {
                    emptySet()
                } else {
                    it.selectedThreadIds.filterTo(LinkedHashSet()) { id -> id in loadedIds }
                }
            it.copy(
                results = found.records,
                conversationGroups = found.conversationGroups,
                expandedThreadIds = emptySet(),
                expandedThreadStates = emptyMap(),
                selectedThreadIds = retainedSelection,
                categoriesByMetaId = found.categoriesByMetaId,
                archivedMetaIds = found.archivedMetaIds,
                isContactsPermissionGranted = granted,
                isContactsPermissionPermanentlyDenied = !granted && it.isContactsPermissionPermanentlyDenied,
                isLoading = false,
                isLoadingMore = false,
                hasMore = canLoadMore,
                errorMessage = null,
                errorMessageRes = null,
            )
        }
    }

    private fun clearSearchResults() {
        cancelAndClearExpansions()
        nextCursorTimestampMillis = null
        nextCursorMessageMetaId = null
        nextCursorThreadId = null
        _uiState.update {
            it.copy(
                results = emptyList(),
                conversationGroups = emptyList(),
                expandedThreadIds = emptySet(),
                expandedThreadStates = emptyMap(),
                selectedThreadIds = emptySet(),
                categoriesByMetaId = emptyMap(),
                archivedMetaIds = emptySet(),
                isLoading = false,
                isLoadingMore = false,
                hasMore = false,
                errorMessage = null,
                errorMessageRes = null,
            )
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MILLIS = 250L
        const val DEFAULT_INVALIDATION_DEBOUNCE_MILLIS = 150L
        const val MAX_SUGGESTED_CONTACTS = MessageSearchRepository.DEFAULT_SUGGESTED_CONTACTS_LIMIT
        const val MAX_LIVE_MATCHING_CONTACTS = MessageSearchRepository.DEFAULT_MATCHING_CONTACTS_LIMIT
        const val MAX_FILTER_SHEET_CONTACT_SUGGESTIONS = 5
        private const val MAX_SILENT_REFRESH_PAGE_LIMIT = 1000
        const val SEARCH_ERROR_MESSAGE = "Could not complete offline search. Tap Retry to try again."
        const val GROUP_LOAD_ERROR_MESSAGE = "Could not load matching messages for this conversation."
        const val GROUP_LOAD_MORE_ERROR_MESSAGE = "Could not load more matching messages for this conversation."
        const val DELETE_RECENT_ERROR_MESSAGE = "Could not delete recent search. Tap Retry to try again."
        const val CLEAR_RECENTS_ERROR_MESSAGE = "Could not clear recent searches. Tap Retry to try again."
        const val RESTORE_RECENTS_ERROR_MESSAGE = "Could not restore recent searches. Tap Retry to try again."
        const val HISTORY_TOGGLE_ERROR_MESSAGE = "Could not update search history preference. Tap Retry to try again."
        const val SAVE_PRESET_ERROR_MESSAGE = "Could not save search preset. Tap Retry to try again."
        const val DELETE_PRESET_ERROR_MESSAGE = "Could not delete saved search. Tap Retry to try again."
        const val RESTORE_PRESET_ERROR_MESSAGE = "Could not restore saved search. Tap Retry to try again."
    }
}
