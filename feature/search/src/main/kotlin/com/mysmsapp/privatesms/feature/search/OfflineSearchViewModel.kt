package com.mysmsapp.privatesms.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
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
    val filters: SearchFilterCriteria = SearchFilterCriteria(),
    val recentQueries: List<String> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

@HiltViewModel
@Suppress("TooManyFunctions")
class OfflineSearchViewModel(
    private val repository: MessageSearchRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
) : ViewModel() {
    @Inject
    constructor(
        repository: MessageSearchRepository,
    ) : this(
        repository = repository,
        ioDispatcher = Dispatchers.IO,
        debounceMillis = DEFAULT_DEBOUNCE_MILLIS,
    )

    private val _uiState = MutableStateFlow(OfflineSearchUiState())
    val uiState: StateFlow<OfflineSearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            repository.observeRecentQueries().collect { recents ->
                _uiState.update { it.copy(recentQueries = recents) }
            }
        }
    }

    fun onQueryChange(newQuery: String) {
        _uiState.update { it.copy(query = newQuery, errorMessage = null) }
        scheduleSearch(debounce = true, recordRecent = true)
    }

    fun clearQuery() {
        searchJob?.cancel()
        _uiState.update {
            it.copy(
                query = "",
                results = emptyList(),
                isLoading = false,
                errorMessage = null,
            )
        }
    }

    fun selectRecentQuery(recentQuery: String) {
        _uiState.update { it.copy(query = recentQuery, errorMessage = null) }
        scheduleSearch(debounce = false, recordRecent = true)
    }

    fun deleteRecentQuery(recentQuery: String) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.deleteRecentQuery(recentQuery)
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
            }
        }
    }

    fun toggleCategoryFilter(category: SmsCategory) {
        _uiState.update { current ->
            val next = if (current.filters.category == category) null else category
            current.copy(filters = current.filters.copy(category = next))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun cycleDateRange() {
        val entries = SearchDateRange.entries
        _uiState.update { current ->
            val nextIdx = (entries.indexOf(current.filters.dateRange) + 1) % entries.size
            current.copy(filters = current.filters.copy(dateRange = entries[nextIdx]))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun cycleSimFilter() {
        val entries = SearchSimFilter.entries
        _uiState.update { current ->
            val nextIdx = (entries.indexOf(current.filters.simFilter) + 1) % entries.size
            current.copy(filters = current.filters.copy(simFilter = entries[nextIdx]))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun toggleAttachmentsOnly() {
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(attachmentsOnly = !current.filters.attachmentsOnly))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun toggleAmountOnly() {
        _uiState.update { current ->
            current.copy(filters = current.filters.copy(amountOnly = !current.filters.amountOnly))
        }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun clearFilters() {
        _uiState.update { it.copy(filters = SearchFilterCriteria()) }
        scheduleSearch(debounce = false, recordRecent = false)
    }

    fun retrySearch() {
        scheduleSearch(debounce = false, recordRecent = false)
    }

    private fun scheduleSearch(
        debounce: Boolean,
        recordRecent: Boolean,
    ) {
        searchJob?.cancel()
        val snapshot = _uiState.value
        val trimmed = snapshot.query.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(results = emptyList(), isLoading = false, errorMessage = null) }
            return
        }

        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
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
                                repository.searchFilteredInboxMessages(
                                    rawQuery = trimmed,
                                    filters = activeFilters,
                                )
                            if (recordRecent) {
                                repository.recordRecentQuery(trimmed)
                            }
                            found
                        }
                    }
                outcome
                    .onSuccess { found ->
                        _uiState.update {
                            it.copy(
                                results = found,
                                isLoading = false,
                                errorMessage = null,
                            )
                        }
                    }.onFailure {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = "Could not complete offline search. Tap Retry to try again.",
                            )
                        }
                    }
            }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MILLIS = 250L
    }
}
