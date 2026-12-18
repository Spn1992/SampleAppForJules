package com.mysmsapp.privatesms.feature.search

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import dagger.hilt.android.lifecycle.HiltViewModel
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
    val isDualSimAvailable: Boolean = true,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
)

@HiltViewModel
@Suppress("TooManyFunctions")
class OfflineSearchViewModel(
    private val repository: MessageSearchRepository,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
) : ViewModel() {
    @Inject
    constructor(
        repository: MessageSearchRepository,
        activeSimProvider: ActiveSimProvider,
    ) : this(
        repository = repository,
        activeSimProvider = activeSimProvider,
        ioDispatcher = Dispatchers.IO,
        debounceMillis = DEFAULT_DEBOUNCE_MILLIS,
    )

    private val _uiState =
        MutableStateFlow(
            OfflineSearchUiState(
                isDualSimAvailable = computeDualSimAvailability(),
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
        val trimmed = _uiState.value.query.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.recordRecentQuery(trimmed)
                }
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

    fun cycleDateRange() {
        pendingRetryAction = null
        val entries = SearchDateRange.entries
        _uiState.update { current ->
            val nextIdx = (entries.indexOf(current.filters.dateRange) + 1) % entries.size
            current.copy(filters = current.filters.copy(dateRange = entries[nextIdx]))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun cycleSimFilter() {
        if (!_uiState.value.isDualSimAvailable) return
        pendingRetryAction = null
        val entries = SearchSimFilter.entries
        _uiState.update { current ->
            val nextIdx = (entries.indexOf(current.filters.simFilter) + 1) % entries.size
            current.copy(filters = current.filters.copy(simFilter = entries[nextIdx]))
        }
        scheduleSearch(debounce = false, recordRecent = false)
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

    fun cycleMediaFilter() {
        pendingRetryAction = null
        val entries = SearchMediaFilter.entries
        _uiState.update { current ->
            val nextIdx = (entries.indexOf(current.filters.mediaFilter) + 1) % entries.size
            current.copy(filters = current.filters.copy(mediaFilter = entries[nextIdx]))
        }
        scheduleSearch(debounce = false, recordRecent = false)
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
                            val found =
                                repository.searchFilteredInboxMessagesWithMetadata(
                                    rawQuery = trimmed,
                                    filters = activeFilters,
                                )
                            if (recordRecent && trimmed.isNotEmpty()) {
                                repository.recordRecentQuery(trimmed)
                            }
                            found
                        }
                    }
                outcome
                    .onSuccess { found ->
                        pendingRetryAction = null
                        _uiState.update {
                            it.copy(
                                results = found.records,
                                categoriesByMetaId = found.categoriesByMetaId,
                                isLoading = false,
                                errorMessage = null,
                                errorMessageRes = null,
                            )
                        }
                    }.onFailure {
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
