package com.mysmsapp.privatesms.feature.offers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class OfferFilterTab(
    val label: String,
) {
    ALL_ACTIVE("All Active"),
    EXPIRING_SOON("Expiring Soon"),
    USED("Used"),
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
)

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
class OffersViewModel(
    private val extractedOfferDao: ExtractedOfferDao,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {
    @Inject
    constructor(extractedOfferDao: ExtractedOfferDao) : this(
        extractedOfferDao = extractedOfferDao,
        clockMillis = { System.currentTimeMillis() },
    )

    private data class FailedStatusMutation(
        val offerId: String,
        val targetStatus: String,
    )

    private data class OffersErrorState(
        val message: String,
        val failedMutation: FailedStatusMutation? = null,
    )

    private val queryFlow = MutableStateFlow("")
    private val selectedFilterFlow = MutableStateFlow(OfferFilterTab.ALL_ACTIVE)
    private val selectedOfferIdFlow = MutableStateFlow<String?>(null)
    private val clockTickFlow = MutableStateFlow(clockMillis())
    private val errorFlow = MutableStateFlow<OffersErrorState?>(null)

    private val filterInputsFlow =
        combine(
            queryFlow,
            selectedFilterFlow,
            selectedOfferIdFlow,
            clockTickFlow,
            errorFlow,
        ) { query, selectedFilter, selectedOfferId, nowMillis, errorState ->
            OffersFilterInputs(
                query = query,
                selectedFilter = selectedFilter,
                selectedOfferId = selectedOfferId,
                nowMillis = nowMillis,
                errorMessage = errorState?.message,
                canRetryLastMutation = errorState?.failedMutation != null,
            )
        }

    val uiState: StateFlow<OffersUiState> =
        combine(
            extractedOfferDao
                .observeAllOffers()
                .catch {
                    errorFlow.value =
                        OffersErrorState(
                            message = "Unable to load saved offers right now.",
                        )
                    emit(emptyList())
                },
            filterInputsFlow,
        ) { entities, inputs ->
            OffersUiStateMapper.map(
                entities = entities,
                inputs = inputs,
            )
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
        updateOfferStatus(offerId, ExtractedOfferStatus.USED)
    }

    fun markAsActive(offerId: String) {
        updateOfferStatus(offerId, ExtractedOfferStatus.ACTIVE)
    }

    fun dismissOffer(offerId: String) {
        if (selectedOfferIdFlow.value == offerId) {
            selectedOfferIdFlow.value = null
        }
        updateOfferStatus(offerId, ExtractedOfferStatus.DISMISSED)
    }

    fun clearError() {
        errorFlow.value = null
    }

    fun retryLastFailedMutation() {
        val pending = errorFlow.value?.failedMutation ?: return
        updateOfferStatus(pending.offerId, pending.targetStatus)
    }

    private fun updateOfferStatus(
        offerId: String,
        targetStatus: String,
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
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                errorFlow.value =
                    OffersErrorState(
                        message = "Could not update offer status.",
                        failedMutation =
                            FailedStatusMutation(
                                offerId = offerId,
                                targetStatus = targetStatus,
                            ),
                    )
            }
        }
    }

    companion object {
        const val EXPIRING_TONIGHT_WINDOW_MILLIS = OffersUiStateMapper.EXPIRING_TONIGHT_WINDOW_MILLIS
        const val EXPIRING_SOON_WINDOW_MILLIS = OffersUiStateMapper.EXPIRING_SOON_WINDOW_MILLIS
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        internal fun formatExpiryLabel(
            expiryEpochMillis: Long?,
            nowMillis: Long,
        ): String = OffersUiStateMapper.formatExpiryLabel(expiryEpochMillis, nowMillis)
    }
}
