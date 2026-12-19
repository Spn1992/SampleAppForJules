package com.mysmsapp.privatesms.feature.search

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class OfflineSearchUiState(
    val query: String = "",
    val results: List<MessageMetaRecord> = emptyList(),
    val categoriesByMetaId: Map<Long, SmsCategory> = emptyMap(),
    val filters: SearchFilterCriteria = SearchFilterCriteria(),
    val recentQueries: List<String> = emptyList(),
    val isSearchHistoryEnabled: Boolean = true,
    val savedSearches: List<SavedSearchPreset> = emptyList(),
    val isDualSimAvailable: Boolean = true,
    val isContactsPermissionGranted: Boolean = false,
    val isContactsPermissionPermanentlyDenied: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
)

@HiltViewModel
@Suppress("TooManyFunctions", "LongParameterList")
class OfflineSearchViewModel(
    private val repository: MessageSearchRepository,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val savedSearchStore: SearchPreferencesAndSavedSearchStore = SearchPreferencesAndSavedSearchStore(),
) : ViewModel() {
    @Inject
    constructor(
        repository: MessageSearchRepository,
        activeSimProvider: ActiveSimProvider,
        contactsResolver: ContactsResolver,
        savedSearchStore: SearchPreferencesAndSavedSearchStore,
    ) : this(
        repository = repository,
        activeSimProvider = activeSimProvider,
        ioDispatcher = Dispatchers.IO,
        debounceMillis = DEFAULT_DEBOUNCE_MILLIS,
        contactsResolver = contactsResolver,
        savedSearchStore = savedSearchStore,
    )

    private val _uiState =
        MutableStateFlow(
            OfflineSearchUiState(
                isDualSimAvailable = computeDualSimAvailability(),
                isContactsPermissionGranted = contactsResolver.hasReadContactsPermission(),
            ),
        )
    val uiState: StateFlow<OfflineSearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private var pendingRetryAction: (() -> Unit)? = null

    init {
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
        _uiState.update { it.copy(isSearchHistoryEnabled = enabled) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    savedSearchStore.setSearchHistoryEnabled(enabled)
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        }
    }

    fun toggleSearchHistoryEnabled() {
        setSearchHistoryEnabled(!_uiState.value.isSearchHistoryEnabled)
    }

    fun saveCurrentSearch(name: String? = null) {
        val snapshot = _uiState.value
        val trimmed = snapshot.query.trim()
        if (trimmed.isEmpty() && !snapshot.filters.hasActiveFilters) return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    savedSearchStore.saveSearch(
                        name = name,
                        query = trimmed,
                        filters = snapshot.filters,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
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
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    savedSearchStore.deleteSavedSearch(presetId)
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        }
    }

    fun clearQuery() {
        searchJob?.cancel()
        pendingRetryAction = null
        val hasFilters = _uiState.value.filters.hasActiveFilters
        if (hasFilters) {
            _uiState.update { it.copy(query = "", errorMessage = null, errorMessageRes = null) }
            scheduleSearch(debounce = false, recordRecent = false)
        } else {
            _uiState.update {
                it.copy(
                    query = "",
                    results = emptyList(),
                    categoriesByMetaId = emptyMap(),
                    isLoading = false,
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
            }.onFailure {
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
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.clearRecentQueries()
                }
            }.onSuccess {
                pendingRetryAction = null
                _uiState.update { it.copy(errorMessage = null, errorMessageRes = null) }
            }.onFailure {
                pendingRetryAction = { clearAllRecentQueries() }
                _uiState.update {
                    it.copy(
                        errorMessage = CLEAR_RECENTS_ERROR_MESSAGE,
                        errorMessageRes = R.string.offline_search_error_clear_recents,
                    )
                }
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

    fun toggleAttachmentsOnly() {
        pendingRetryAction = null
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(attachmentsOnly = !current.filters.attachmentsOnly))
        }
        scheduleSearch(debounce = false, recordRecent = false)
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

    fun cycleSenderTypeFilter() {
        val entries = SearchSenderTypeFilter.entries
        val nextIdx = (entries.indexOf(_uiState.value.filters.senderTypeFilter) + 1) % entries.size
        setSenderTypeFilter(entries[nextIdx])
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

    private fun scheduleSearch(
        debounce: Boolean,
        recordRecent: Boolean,
    ) {
        searchJob?.cancel()
        val snapshot = _uiState.value
        val trimmed = snapshot.query.trim()
        if (trimmed.isEmpty() && !snapshot.filters.hasActiveFilters) {
            clearSearchResults()
            return
        }

        _uiState.update { it.copy(isLoading = true, errorMessage = null, errorMessageRes = null) }
        searchJob =
            viewModelScope.launch {
                if (debounce && debounceMillis > 0L) {
                    delay(debounceMillis)
                }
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
                    .onSuccess { found ->
                        pendingRetryAction = null
                        val granted = contactsResolver.hasReadContactsPermission()
                        _uiState.update {
                            it.copy(
                                results = found.records,
                                categoriesByMetaId = found.categoriesByMetaId,
                                isContactsPermissionGranted = granted,
                                isContactsPermissionPermanentlyDenied = !granted && it.isContactsPermissionPermanentlyDenied,
                                isLoading = false,
                                errorMessage = null,
                                errorMessageRes = null,
                            )
                        }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        pendingRetryAction = null
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = SEARCH_ERROR_MESSAGE,
                                errorMessageRes = R.string.offline_search_error_search,
                            )
                        }
                    }
            }
    }

    private fun clearSearchResults() {
        _uiState.update {
            it.copy(
                results = emptyList(),
                categoriesByMetaId = emptyMap(),
                isLoading = false,
                errorMessage = null,
                errorMessageRes = null,
            )
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MILLIS = 250L
        const val SEARCH_ERROR_MESSAGE = "Could not complete offline search. Tap Retry to try again."
        const val DELETE_RECENT_ERROR_MESSAGE = "Could not delete recent search. Tap Retry to try again."
        const val CLEAR_RECENTS_ERROR_MESSAGE = "Could not clear recent searches. Tap Retry to try again."
    }
}
