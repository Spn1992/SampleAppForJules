package com.mysmsapp.privatesms.feature.search

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.CustomFolderDao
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

data class OfflineSearchUiState(
    val query: String = "",
    val results: List<MessageMetaRecord> = emptyList(),
    val categoriesByMetaId: Map<Long, SmsCategory> = emptyMap(),
    val filters: SearchFilterCriteria = SearchFilterCriteria(),
    val recentQueries: List<String> = emptyList(),
    val isSearchHistoryEnabled: Boolean = true,
    val savedSearches: List<SavedSearchPreset> = emptyList(),
    val availableCustomFolders: List<String> = emptyList(),
    val isDualSimAvailable: Boolean = true,
    val isContactsPermissionGranted: Boolean = false,
    val isContactsPermissionPermanentlyDenied: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
)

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
    private var pendingRetryAction: (() -> Unit)? = null
    private var nextCursorTimestampMillis: Long? = null
    private var nextCursorMessageMetaId: Long? = null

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
                    _uiState.update { state ->
                        state.copy(
                            availableCustomFolders = folders.map { it.displayName }.filter { it.isNotBlank() },
                        )
                    }
                }
            }
        }
        observeSearchInvalidations()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeSearchInvalidations() {
        viewModelScope.launch {
            _uiState
                .map { state ->
                    val isActive = state.query.trim().isNotEmpty() || state.filters.hasActiveFilters
                    isActive to (isActive && state.filters.draftsOnly)
                }.distinctUntilChanged()
                .flatMapLatest { (isActive, includeDrafts) ->
                    if (isActive) {
                        repository.observeSearchInvalidations(includeDrafts = includeDrafts)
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

    fun onQueryChange(newQuery: String) {
        pendingRetryAction = null
        _uiState.update { it.copy(query = newQuery, errorMessage = null, errorMessageRes = null) }
        scheduleSearch(debounce = true, recordRecent = false)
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
        _uiState.update { it.copy(isSearchHistoryEnabled = enabled, errorMessage = null, errorMessageRes = null) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    savedSearchStore.setSearchHistoryEnabled(enabled)
                }
            }.onSuccess {
                pendingRetryAction = null
                _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                pendingRetryAction = { setSearchHistoryEnabled(enabled) }
                _uiState.update {
                    it.copy(
                        isSearchHistoryEnabled = previousEnabled,
                        errorMessage = HISTORY_TOGGLE_ERROR_MESSAGE,
                        errorMessageRes = R.string.offline_search_error_history_toggle,
                    )
                }
                _uiEvents.send(
                    OfflineSearchUiEvent.PersistenceError(
                        messageRes = R.string.offline_search_error_history_toggle,
                        fallbackMessage = HISTORY_TOGGLE_ERROR_MESSAGE,
                    ),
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
                _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
                if (savedPreset != null) {
                    _uiEvents.send(OfflineSearchUiEvent.PresetSaved(savedPreset.name))
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                pendingRetryAction = { persistSavedSearch(name, trimmedQuery, filters) }
                _uiState.update {
                    it.copy(
                        errorMessage = SAVE_PRESET_ERROR_MESSAGE,
                        errorMessageRes = R.string.offline_search_error_save_preset,
                    )
                }
                _uiEvents.send(
                    OfflineSearchUiEvent.PersistenceError(
                        messageRes = R.string.offline_search_error_save_preset,
                        fallbackMessage = SAVE_PRESET_ERROR_MESSAGE,
                    ),
                )
            }
        }
    }

    fun applySavedSearch(preset: SavedSearchPreset) {
        pendingRetryAction = null
        val granted = contactsResolver.hasReadContactsPermission()
        _uiState.update { current ->
            current.copy(
                query = preset.query,
                filters = preset.filters,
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
                _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
                if (deletedPreset != null) {
                    _uiEvents.send(OfflineSearchUiEvent.PresetDeleted(deletedPreset))
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                pendingRetryAction = { deleteSavedSearch(presetId) }
                _uiState.update {
                    it.copy(
                        errorMessage = DELETE_PRESET_ERROR_MESSAGE,
                        errorMessageRes = R.string.offline_search_error_delete_preset,
                    )
                }
                _uiEvents.send(
                    OfflineSearchUiEvent.PersistenceError(
                        messageRes = R.string.offline_search_error_delete_preset,
                        fallbackMessage = DELETE_PRESET_ERROR_MESSAGE,
                    ),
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
                _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                pendingRetryAction = { restoreSavedSearch(preset) }
                _uiState.update {
                    it.copy(
                        errorMessage = RESTORE_PRESET_ERROR_MESSAGE,
                        errorMessageRes = R.string.offline_search_error_restore_preset,
                    )
                }
                _uiEvents.send(
                    OfflineSearchUiEvent.PersistenceError(
                        messageRes = R.string.offline_search_error_restore_preset,
                        fallbackMessage = RESTORE_PRESET_ERROR_MESSAGE,
                    ),
                )
            }
        }
    }

    fun clearQuery() {
        searchJob?.cancel()
        silentRefreshJob?.cancel()
        pendingRetryAction = null
        val hasFilters = _uiState.value.filters.hasActiveFilters
        if (hasFilters) {
            _uiState.update { it.copy(query = "", errorMessage = null, errorMessageRes = null) }
            scheduleSearch(debounce = false, recordRecent = false)
        } else {
            nextCursorTimestampMillis = null
            nextCursorMessageMetaId = null
            _uiState.update {
                it.copy(
                    query = "",
                    results = emptyList(),
                    categoriesByMetaId = emptyMap(),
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
        _uiState.update { it.copy(query = recentQuery, errorMessage = null, errorMessageRes = null) }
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
                _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                pendingRetryAction = { deleteRecentQuery(recentQuery) }
                _uiState.update {
                    it.copy(
                        errorMessage = DELETE_RECENT_ERROR_MESSAGE,
                        errorMessageRes = R.string.offline_search_error_delete_recent,
                    )
                }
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
                _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
                if (clearedSnapshot.isNotEmpty()) {
                    _uiEvents.send(OfflineSearchUiEvent.RecentQueriesCleared(clearedSnapshot))
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                pendingRetryAction = { clearAllRecentQueries() }
                _uiState.update {
                    it.copy(
                        errorMessage = CLEAR_RECENTS_ERROR_MESSAGE,
                        errorMessageRes = R.string.offline_search_error_clear_recents,
                    )
                }
                _uiEvents.send(
                    OfflineSearchUiEvent.PersistenceError(
                        messageRes = R.string.offline_search_error_clear_recents,
                        fallbackMessage = CLEAR_RECENTS_ERROR_MESSAGE,
                    ),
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
                _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                pendingRetryAction = { restoreRecentQueries(queries) }
                _uiState.update {
                    it.copy(
                        errorMessage = RESTORE_RECENTS_ERROR_MESSAGE,
                        errorMessageRes = R.string.offline_search_error_restore_recents,
                    )
                }
                _uiEvents.send(
                    OfflineSearchUiEvent.PersistenceError(
                        messageRes = R.string.offline_search_error_restore_recents,
                        fallbackMessage = RESTORE_RECENTS_ERROR_MESSAGE,
                    ),
                )
            }
        }
    }

    fun toggleCategoryFilter(category: SmsCategory) {
        pendingRetryAction = null
        _uiState.update { current ->
            val next = if (current.filters.category == category) null else category
            current.copy(filters = current.filters.copy(category = next))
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

    fun setCustomFolderFilter(customFolderName: String?) {
        pendingRetryAction = null
        val normalized = customFolderName?.trim()?.takeIf { it.isNotEmpty() }
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(customFolderName = normalized))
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
            current.copy(filters = current.filters.copy(amountOnly = !current.filters.amountOnly))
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
        if (permissionChanged && current.filters.senderTypeFilter != SearchSenderTypeFilter.ANY) {
            scheduleSearch(debounce = false, recordRecent = false)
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
        if (permissionChanged && current.filters.senderTypeFilter != SearchSenderTypeFilter.ANY) {
            scheduleSearch(debounce = false, recordRecent = false)
        }
    }

    fun setContactFilter(contact: String) {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(contactFilter = contact))
        }
        scheduleSearch(debounce = true, recordRecent = false)
    }

    fun clearFilters() {
        pendingRetryAction = null
        _uiState.update { it.copy(filters = SearchFilterCriteria()) }
        scheduleSearch(debounce = false, recordRecent = false)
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
        val cursorMetaId = nextCursorMessageMetaId ?: Long.MAX_VALUE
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
                            )
                        }
                    }.onFailure { error -> if (error is CancellationException) throw error }
                outcome
                    .onSuccess { found ->
                        pendingRetryAction = null
                        nextCursorTimestampMillis = found.nextCursorTimestampMillis
                        nextCursorMessageMetaId = found.nextCursorMessageMetaId
                        val canLoadMore = found.hasMore && found.nextCursorTimestampMillis != null
                        _uiState.update { current ->
                            val existingIds = current.results.mapTo(HashSet(current.results.size)) { it.messageMetaId }
                            val appended = found.records.filter { it.messageMetaId !in existingIds }
                            current.copy(
                                results = current.results + appended,
                                categoriesByMetaId = current.categoriesByMetaId + found.categoriesByMetaId,
                                isLoadingMore = false,
                                hasMore = canLoadMore,
                                errorMessage = null,
                                errorMessageRes = null,
                            )
                        }
                    }.onFailure { error ->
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

    private fun scheduleSearch(
        debounce: Boolean,
        recordRecent: Boolean,
    ) {
        searchJob?.cancel()
        silentRefreshJob?.cancel()
        nextCursorTimestampMillis = null
        nextCursorMessageMetaId = null
        val snapshot = _uiState.value
        val trimmed = snapshot.query.trim()
        if (trimmed.isEmpty() && !snapshot.filters.hasActiveFilters) {
            clearSearchResults()
            return
        }

        _uiState.update {
            it.copy(isLoading = true, isLoadingMore = false, hasMore = false, errorMessage = null, errorMessageRes = null)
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
                        pendingRetryAction = null
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isLoadingMore = false,
                                hasMore = false,
                                errorMessage = SEARCH_ERROR_MESSAGE,
                                errorMessageRes = R.string.offline_search_error_search,
                            )
                        }
                    }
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
        val refreshPageSize =
            snapshot.results.size.coerceIn(
                MessageSearchRepository.DEFAULT_SEARCH_PAGE_LIMIT,
                MAX_SILENT_REFRESH_PAGE_LIMIT,
            )
        val outcome =
            runCatching {
                withContext(ioDispatcher) {
                    repository.searchFilteredInboxMessagesWithMetadata(
                        rawQuery = trimmed,
                        filters = activeFilters,
                        pageSize = refreshPageSize,
                        cursorTimestampMillis = null,
                        cursorMessageMetaId = Long.MAX_VALUE,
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

    private fun applyInitialSearchSuccess(found: SearchQueryResults) {
        pendingRetryAction = null
        nextCursorTimestampMillis = found.nextCursorTimestampMillis
        nextCursorMessageMetaId = found.nextCursorMessageMetaId
        val canLoadMore = found.hasMore && found.nextCursorTimestampMillis != null
        val granted = contactsResolver.hasReadContactsPermission()
        _uiState.update {
            it.copy(
                results = found.records,
                categoriesByMetaId = found.categoriesByMetaId,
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
        nextCursorTimestampMillis = null
        nextCursorMessageMetaId = null
        _uiState.update {
            it.copy(
                results = emptyList(),
                categoriesByMetaId = emptyMap(),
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
        private const val MAX_SILENT_REFRESH_PAGE_LIMIT = 1000
        const val SEARCH_ERROR_MESSAGE = "Could not complete offline search. Tap Retry to try again."
        const val DELETE_RECENT_ERROR_MESSAGE = "Could not delete recent search. Tap Retry to try again."
        const val CLEAR_RECENTS_ERROR_MESSAGE = "Could not clear recent searches. Tap Retry to try again."
        const val RESTORE_RECENTS_ERROR_MESSAGE = "Could not restore recent searches. Tap Retry to try again."
        const val HISTORY_TOGGLE_ERROR_MESSAGE = "Could not update search history preference. Tap Retry to try again."
        const val SAVE_PRESET_ERROR_MESSAGE = "Could not save search preset. Tap Retry to try again."
        const val DELETE_PRESET_ERROR_MESSAGE = "Could not delete saved search. Tap Retry to try again."
        const val RESTORE_PRESET_ERROR_MESSAGE = "Could not restore saved search. Tap Retry to try again."
    }
}
