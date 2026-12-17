package com.mysmsapp.privatesms.feature.offers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId
import javax.inject.Inject

enum class OfferFilterTab(
    val label: String,
) {
    ALL_ACTIVE("All Active"),
    EXPIRING_SOON("Expiring Soon"),
    USED("Used"),
}

enum class UndoableOfferAction {
    MARKED_USED,
    DISMISSED,
}

sealed interface OffersUiEvent {
    data class ShowStatusUndoSnackbar(
        val offerId: String,
        val action: UndoableOfferAction,
        val previousStatus: String,
    ) : OffersUiEvent
}

data class OfferCardItem(
    val offerId: String,
    val sourceSmsId: String,
    val senderAddress: String,
    val merchantNormalized: String,
    val merchantDisplayName: String,
    val merchantInitial: String,
    val couponCode: String?,
    val discountSummary: String,
    val expiryEpochMillis: Long?,
    val expiryLabel: String,
    val isExpiringTonight: Boolean,
    val isExpiringSoon: Boolean,
    val isUsed: Boolean,
    val sourceBodyPreview: String,
    val receivedAtEpochMillis: Long,
)

data class OffersUiState(
    val isLoading: Boolean = true,
    val query: String = "",
    val selectedFilter: OfferFilterTab = OfferFilterTab.ALL_ACTIVE,
    val expiringTonightFeatured: OfferCardItem? = null,
    val visibleOffers: List<OfferCardItem> = emptyList(),
    val activeCount: Int = 0,
    val expiringSoonCount: Int = 0,
    val usedCount: Int = 0,
    val selectedOffer: OfferCardItem? = null,
    val errorMessage: String? = null,
    val canRetryLastMutation: Boolean = false,
    val hasLoadError: Boolean = false,
) {
    val canRetryError: Boolean
        get() = canRetryLastMutation || hasLoadError
}

/**
 * Offline ViewModel for `:feature:offers`.
 *
 * Observes `extracted_offers` from SQLCipher, automatically hides expired offers from active views
 * without mutating underlying promotional SMS, supports keyword search and 72-hour Expiring Soon
 * filtering, and persists `USED` and `DISMISSED` transitions.
 *
 * Privacy guardrail: NEVER logs message bodies or coupon codes.
 */
@HiltViewModel
@Suppress("TooManyFunctions")
class OffersViewModel(
    private val extractedOfferDao: ExtractedOfferDao,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val zoneId: () -> ZoneId = { ZoneId.systemDefault() },
    private val clockRefreshIntervalMillis: Long = DEFAULT_CLOCK_REFRESH_INTERVAL_MILLIS,
) : ViewModel() {
    @Inject
    constructor(extractedOfferDao: ExtractedOfferDao) : this(
        extractedOfferDao = extractedOfferDao,
        clockMillis = { System.currentTimeMillis() },
        zoneId = { ZoneId.systemDefault() },
        clockRefreshIntervalMillis = DEFAULT_CLOCK_REFRESH_INTERVAL_MILLIS,
    )

    private data class FailedStatusMutation(
        val offerId: String,
        val targetStatus: String,
        val undoAction: UndoableOfferAction? = null,
        val previousStatus: String? = null,
    )

    private sealed interface OffersErrorState {
        val message: String

        data class LoadFailure(
            override val message: String,
        ) : OffersErrorState

        data class MutationFailure(
            override val message: String,
            val failedMutation: FailedStatusMutation,
        ) : OffersErrorState
    }

    private sealed interface OffersStreamState {
        data object Loading : OffersStreamState

        data class Loaded(
            val entities: List<ExtractedOfferEntity>,
        ) : OffersStreamState

        data object Failed : OffersStreamState
    }

    private val queryFlow = MutableStateFlow("")
    private val selectedFilterFlow = MutableStateFlow(OfferFilterTab.ALL_ACTIVE)
    private val selectedOfferIdFlow = MutableStateFlow<String?>(null)
    private val clockTickFlow = MutableStateFlow(clockMillis())
    private val errorFlow = MutableStateFlow<OffersErrorState?>(null)
    private val loadRetryTrigger = MutableStateFlow(0)
    private val eventsChannel = Channel<OffersUiEvent>(Channel.BUFFERED)

    @Volatile
    private var latestStatusByOfferId: Map<String, String> = emptyMap()

    val events: Flow<OffersUiEvent> = eventsChannel.receiveAsFlow()

    private val clockRefreshTickerFlow: Flow<Long> =
        flow {
            while (true) {
                delay(clockRefreshIntervalMillis)
                clockTickFlow.value = clockMillis()
            }
        }

    private val activeClockFlow: Flow<Long> = merge(clockTickFlow, clockRefreshTickerFlow)

    private val filterInputsFlow =
        combine(
            queryFlow,
            selectedFilterFlow,
            selectedOfferIdFlow,
            activeClockFlow,
            errorFlow,
        ) { query, selectedFilter, selectedOfferId, nowMillis, errorState ->
            OffersFilterInputs(
                query = query,
                selectedFilter = selectedFilter,
                selectedOfferId = selectedOfferId,
                nowMillis = nowMillis,
                errorMessage = errorState?.message,
                canRetryLastMutation = errorState is OffersErrorState.MutationFailure,
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val offersStreamFlow: Flow<OffersStreamState> =
        loadRetryTrigger.flatMapLatest {
            flow {
                emit(OffersStreamState.Loading)
                emitAll(
                    extractedOfferDao
                        .observeAllOffers()
                        .map<List<ExtractedOfferEntity>, OffersStreamState> { entities ->
                            latestStatusByOfferId = entities.associate { it.offerId to it.status }
                            if (errorFlow.value is OffersErrorState.LoadFailure) {
                                errorFlow.value = null
                            }
                            OffersStreamState.Loaded(entities)
                        },
                )
            }.catch { throwable ->
                if (throwable is CancellationException) throw throwable
                errorFlow.value = OffersErrorState.LoadFailure(message = LOAD_ERROR_MESSAGE)
                emit(OffersStreamState.Failed)
            }
        }

    val uiState: StateFlow<OffersUiState> =
        combine(
            offersStreamFlow,
            filterInputsFlow,
        ) { streamState, inputs ->
            when (streamState) {
                OffersStreamState.Loading ->
                    OffersUiState(
                        isLoading = true,
                        query = inputs.query,
                        selectedFilter = inputs.selectedFilter,
                        errorMessage = inputs.errorMessage,
                        canRetryLastMutation = inputs.canRetryLastMutation,
                        hasLoadError = false,
                    )

                OffersStreamState.Failed ->
                    OffersUiState(
                        isLoading = false,
                        query = inputs.query,
                        selectedFilter = inputs.selectedFilter,
                        errorMessage = inputs.errorMessage,
                        canRetryLastMutation = inputs.canRetryLastMutation,
                        hasLoadError = true,
                    )

                is OffersStreamState.Loaded ->
                    OffersUiStateMapper.map(
                        entities = streamState.entities,
                        inputs = inputs,
                        zoneId = zoneId(),
                    )
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = OffersUiState(isLoading = true),
        )

    fun onQueryChange(query: String) {
        queryFlow.value = query
    }

    fun onSelectFilter(filter: OfferFilterTab) {
        selectedFilterFlow.value = filter
        clockTickFlow.value = clockMillis()
    }

    fun onSelectOffer(offerId: String?) {
        selectedOfferIdFlow.value = offerId
    }

    fun onRefreshClock() {
        clockTickFlow.value = clockMillis()
    }

    fun markAsUsed(offerId: String) {
        val previousStatus = latestStatusByOfferId[offerId] ?: ExtractedOfferStatus.ACTIVE
        updateOfferStatus(
            offerId = offerId,
            targetStatus = ExtractedOfferStatus.USED,
            undoAction = UndoableOfferAction.MARKED_USED,
            previousStatus = previousStatus,
        )
    }

    fun markAsActive(offerId: String) {
        updateOfferStatus(offerId = offerId, targetStatus = ExtractedOfferStatus.ACTIVE)
    }

    fun dismissOffer(offerId: String) {
        val previousStatus = latestStatusByOfferId[offerId] ?: ExtractedOfferStatus.ACTIVE
        if (selectedOfferIdFlow.value == offerId) {
            selectedOfferIdFlow.value = null
        }
        updateOfferStatus(
            offerId = offerId,
            targetStatus = ExtractedOfferStatus.DISMISSED,
            undoAction = UndoableOfferAction.DISMISSED,
            previousStatus = previousStatus,
        )
    }

    fun undoStatusChange(
        offerId: String,
        previousStatus: String,
    ) {
        updateOfferStatus(offerId = offerId, targetStatus = previousStatus)
    }

    fun clearError() {
        errorFlow.value = null
    }

    fun retryError() {
        when (val currentError = errorFlow.value) {
            is OffersErrorState.LoadFailure -> {
                errorFlow.value = null
                loadRetryTrigger.value += 1
            }

            is OffersErrorState.MutationFailure -> {
                val pending = currentError.failedMutation
                updateOfferStatus(
                    offerId = pending.offerId,
                    targetStatus = pending.targetStatus,
                    undoAction = pending.undoAction,
                    previousStatus = pending.previousStatus,
                )
            }

            null -> Unit
        }
    }

    private fun updateOfferStatus(
        offerId: String,
        targetStatus: String,
        undoAction: UndoableOfferAction? = null,
        previousStatus: String? = null,
    ) {
        viewModelScope.launch {
            runCatching {
                extractedOfferDao.updateStatus(
                    offerId = offerId,
                    status = targetStatus,
                    updatedAtEpochMillis = clockMillis(),
                )
            }.onSuccess {
                errorFlow.value = null
                if (undoAction != null && previousStatus != null) {
                    eventsChannel.trySend(
                        OffersUiEvent.ShowStatusUndoSnackbar(
                            offerId = offerId,
                            action = undoAction,
                            previousStatus = previousStatus,
                        ),
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                errorFlow.value =
                    OffersErrorState.MutationFailure(
                        message = MUTATION_ERROR_MESSAGE,
                        failedMutation =
                            FailedStatusMutation(
                                offerId = offerId,
                                targetStatus = targetStatus,
                                undoAction = undoAction,
                                previousStatus = previousStatus,
                            ),
                    )
            }
        }
    }

    companion object {
        const val EXPIRING_TONIGHT_WINDOW_MILLIS = OffersUiStateMapper.EXPIRING_TONIGHT_WINDOW_MILLIS
        const val EXPIRING_SOON_WINDOW_MILLIS = OffersUiStateMapper.EXPIRING_SOON_WINDOW_MILLIS
        const val DEFAULT_CLOCK_REFRESH_INTERVAL_MILLIS = 60_000L
        private const val STOP_TIMEOUT_MILLIS = 5_000L
        private const val LOAD_ERROR_MESSAGE = "Unable to load saved offers right now."
        private const val MUTATION_ERROR_MESSAGE = "Could not update offer status."
    }
}
