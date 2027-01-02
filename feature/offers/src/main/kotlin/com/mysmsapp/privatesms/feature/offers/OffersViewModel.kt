package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

enum class OfferFilterTab(
    val label: String,
    @StringRes val labelRes: Int,
) {
    ALL_ACTIVE("All Active", R.string.offers_filter_all_active),
    EXPIRING_SOON("Expiring Soon", R.string.offers_filter_expiring_soon),
    SAVED("Saved", R.string.offers_filter_saved),
    USED("Used", R.string.offers_filter_used),
    EXPIRED("Expired", R.string.offers_filter_expired),
}

data class ExpiredOffersClearedEvent(
    val clearedOfferIds: List<String>,
)

enum class UndoableOfferAction {
    MARKED_USED,
    RESTORED_ACTIVE,
    DISMISSED,
}

sealed interface OffersUiEvent {
    data class ShowStatusUndoSnackbar(
        val offerId: String,
        val action: UndoableOfferAction,
        val previousStatus: String,
    ) : OffersUiEvent

    data class ShowBookmarkRemovedUndoSnackbar(
        val offerId: String,
    ) : OffersUiEvent
}

sealed interface OfferExpiryDisplay {
    data object NoExpiry : OfferExpiryDisplay

    data object Expired : OfferExpiryDisplay

    data object ExpiresTonight : OfferExpiryDisplay

    data class DaysLeft(
        val days: Int,
    ) : OfferExpiryDisplay

    data class OnDate(
        val formattedDate: String,
        val expiryDate: LocalDate? = null,
    ) : OfferExpiryDisplay
}

@Immutable
data class OfferStopSimTarget(
    val subscriptionId: Int?,
    val simLabel: String?,
)

fun parseOfferSourceSmsMessageId(rawSourceSmsId: String?): Long? = OfferShareAndReminderHelper.parseSourceSmsMessageId(rawSourceSmsId)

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
    val category: OfferCategory = OfferCategory.OTHER,
    val isBookmarked: Boolean = false,
    val expiryDisplay: OfferExpiryDisplay? = null,
    val dealUrl: String? = null,
    val isExpired: Boolean = expiryDisplay == OfferExpiryDisplay.Expired,
) {
    val canRestoreToActive: Boolean
        get() = isUsed && !isExpired
}

enum class OffersViewMode(
    @StringRes val labelRes: Int,
) {
    GRID(R.string.offers_view_mode_grid),
    BY_MERCHANT(R.string.offers_view_mode_by_merchant),
}

enum class OfferSortOption(
    @StringRes val labelRes: Int,
) {
    EXPIRING_SOONEST(R.string.offers_sort_expiring_soonest),
    NEWEST_RECEIVED(R.string.offers_sort_newest_received),
    MERCHANT_AZ(R.string.offers_sort_merchant_az),
}

data class OfferMerchantGroup(
    val merchantKey: String,
    val displayName: String,
    val merchantInitial: String,
    val offers: List<OfferCardItem>,
    val isExpanded: Boolean = true,
) {
    val offerCount: Int
        get() = offers.size
}

data class OffersUiState(
    val isLoading: Boolean = true,
    val query: String = "",
    val selectedFilter: OfferFilterTab = OfferFilterTab.ALL_ACTIVE,
    val selectedBrand: String? = null,
    val selectedCategory: OfferCategory? = null,
    val selectedSort: OfferSortOption = OfferSortOption.EXPIRING_SOONEST,
    val availableBrands: List<OfferBrandOption> = emptyList(),
    val availableCategories: List<OfferCategory> = emptyList(),
    val expiringTonightFeatured: OfferCardItem? = null,
    val visibleOffers: List<OfferCardItem> = emptyList(),
    val viewMode: OffersViewMode = OffersViewMode.GRID,
    val collapsedMerchantKeys: Set<String> = emptySet(),
    val merchantGroups: List<OfferMerchantGroup> = emptyList(),
    val activeCount: Int = 0,
    val expiringSoonCount: Int = 0,
    val savedCount: Int = 0,
    val usedCount: Int = 0,
    val expiredCount: Int = 0,
    val autoRemindBookmarkedOffers: Boolean = true,
    val selectedOffer: OfferCardItem? = null,
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
    val canRetryLastMutation: Boolean = false,
    val hasLoadError: Boolean = false,
    val optedOutSendersByKey: Map<String, PromoOptOutRecord> = emptyMap(),
) {
    val canRetryError: Boolean
        get() = canRetryLastMutation || hasLoadError

    val hasActiveFilters: Boolean
        get() = query.isNotBlank() || selectedBrand != null || selectedCategory != null

    val showSecondaryFilters: Boolean
        get() =
            !isLoading &&
                !hasLoadError &&
                (
                    availableBrands.isNotEmpty() ||
                        availableCategories.isNotEmpty() ||
                        visibleOffers.isNotEmpty() ||
                        expiringTonightFeatured != null ||
                        merchantGroups.isNotEmpty()
                )
}

private data class FailedStatusMutation(
    val offerId: String,
    val targetStatus: String,
    val undoAction: UndoableOfferAction? = null,
    val previousStatus: String? = null,
)

private data class FailedBookmarkMutation(
    val offerId: String,
    val targetBookmarked: Boolean? = null,
)

private enum class ReminderSyncAction {
    SCHEDULE,
    CANCEL,
}

private data class FailedReminderSync(
    val action: ReminderSyncAction,
    val offerIds: List<String>,
    val forceActive: Boolean = false,
)

private sealed interface OffersErrorState {
    val message: String

    @get:StringRes
    val messageRes: Int

    data class LoadFailure(
        override val message: String,
        @StringRes override val messageRes: Int = R.string.offers_error_load,
    ) : OffersErrorState

    data class MutationFailure(
        override val message: String,
        val failedMutation: FailedStatusMutation,
        @StringRes override val messageRes: Int = R.string.offers_error_mutation,
    ) : OffersErrorState

    data class BookmarkMutationFailure(
        override val message: String,
        val failedMutation: FailedBookmarkMutation,
        @StringRes override val messageRes: Int = R.string.offers_error_bookmark,
    ) : OffersErrorState

    data class BulkClearFailure(
        override val message: String,
        val scopedOfferIds: List<String>? = null,
        @StringRes override val messageRes: Int = R.string.offers_error_mutation,
    ) : OffersErrorState

    data class BulkRestoreFailure(
        override val message: String,
        val failedOfferIds: List<String>,
        @StringRes override val messageRes: Int = R.string.offers_error_mutation,
    ) : OffersErrorState

    data class ReminderSyncFailure(
        override val message: String,
        val failedSync: FailedReminderSync,
        @StringRes override val messageRes: Int = R.string.offers_error_reminder_sync,
    ) : OffersErrorState
}

private fun OffersErrorState?.isRetryableMutation(): Boolean =
    this is OffersErrorState.MutationFailure ||
        this is OffersErrorState.BookmarkMutationFailure ||
        this is OffersErrorState.BulkClearFailure ||
        this is OffersErrorState.BulkRestoreFailure ||
        this is OffersErrorState.ReminderSyncFailure

private fun resolveScopedExpiredOfferIdsForClear(
    criteria: OffersFilterCriteria,
    currentState: OffersUiState,
    latestMappedSnapshot: MappedOffersSnapshot?,
    mapper: OffersStateMapper,
): List<String>? {
    if (!criteria.hasSecondaryFilters) return null
    val matchesCurrentUiState =
        !currentState.isLoading &&
            currentState.selectedFilter == OfferFilterTab.EXPIRED &&
            currentState.query == criteria.query &&
            currentState.selectedBrand == criteria.selectedBrand &&
            currentState.selectedCategory == criteria.selectedCategory
    if (matchesCurrentUiState) {
        return currentState.visibleOffers.map { it.offerId }
    }
    val snapshot = latestMappedSnapshot ?: return emptyList()
    return mapper.filterSnapshot(snapshot = snapshot, criteria = criteria).visibleOffers.map { it.offerId }
}

private data class OffersReminderCallbacks(
    val scheduleSingle: () -> (suspend (OfferExpiryReminderRequest) -> Unit)?,
    val cancelSingle: () -> (suspend (String) -> Unit)?,
    val scheduleBatch: () -> (suspend (List<OfferExpiryReminderRequest>) -> Unit)?,
    val cancelBatch: () -> (suspend (List<String>) -> Unit)?,
)

private class OffersReminderCoordinator(
    private val callbacks: OffersReminderCallbacks,
    private val isAutoRemindEnabled: () -> Boolean,
    private val clockMillis: () -> Long,
    private val resolveOfferCard: suspend (offerId: String, nowMillis: Long) -> OfferCardItem?,
    private val resolveOfferCardsBatch: suspend (offerIds: List<String>, nowMillis: Long) -> Map<String, OfferCardItem>,
) {
    suspend fun scheduleIfEligible(
        offerId: String,
        forceActive: Boolean = false,
    ): Boolean {
        val scheduler = callbacks.scheduleSingle() ?: return true
        if (!isAutoRemindEnabled()) return true
        val nowMillis = clockMillis()
        val candidateOffer =
            resolveOfferCard(offerId, nowMillis)
                ?.let { offer -> if (forceActive) offer.copy(isUsed = false) else offer }
                ?: return true
        val request =
            OfferShareAndReminderHelper.buildAutoBookmarkExpiryReminderRequest(
                offer = candidateOffer,
                autoRemindEnabled = isAutoRemindEnabled(),
                nowEpochMillis = nowMillis,
            ) ?: return true
        return runCatching {
            scheduler(request)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.isSuccess
    }

    suspend fun cancelSafely(offerId: String): Boolean {
        val canceller = callbacks.cancelSingle() ?: return true
        val reminderId = OfferShareAndReminderHelper.deterministicReminderUuid(offerId)
        return runCatching {
            canceller(reminderId)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.isSuccess
    }

    suspend fun runBatch(
        action: ReminderSyncAction,
        offerIds: List<String>,
        forceActive: Boolean = false,
    ): List<String> {
        val distinctIds = offerIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        return when (action) {
            ReminderSyncAction.SCHEDULE -> runScheduleBatch(distinctIds, forceActive)
            ReminderSyncAction.CANCEL -> runCancelBatch(distinctIds)
        }
    }

    private suspend fun runScheduleBatch(
        distinctIds: List<String>,
        forceActive: Boolean,
    ): List<String> {
        val batchScheduler = callbacks.scheduleBatch()
        val singleScheduler = callbacks.scheduleSingle()
        if (batchScheduler == null && singleScheduler == null) return emptyList()
        if (!isAutoRemindEnabled()) return emptyList()

        val nowMillis = clockMillis()
        val cardsById = resolveOfferCardsBatch(distinctIds, nowMillis)
        val eligibleEntries =
            distinctIds.mapNotNull { offerId ->
                val candidateOffer =
                    cardsById[offerId]
                        ?.let { offer -> if (forceActive) offer.copy(isUsed = false) else offer }
                        ?: return@mapNotNull null
                val request =
                    OfferShareAndReminderHelper.buildAutoBookmarkExpiryReminderRequest(
                        offer = candidateOffer,
                        autoRemindEnabled = isAutoRemindEnabled(),
                        nowEpochMillis = nowMillis,
                    ) ?: return@mapNotNull null
                offerId to request
            }
        if (eligibleEntries.isEmpty()) return emptyList()

        if (batchScheduler != null) {
            return runCatching {
                batchScheduler(eligibleEntries.map { it.second })
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.fold(
                onSuccess = { emptyList() },
                onFailure = { eligibleEntries.map { it.first } },
            )
        }

        val failedIds = ArrayList<String>()
        val scheduler = checkNotNull(singleScheduler)
        for ((offerId, request) in eligibleEntries) {
            val succeeded =
                runCatching {
                    scheduler(request)
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.isSuccess
            if (!succeeded) {
                failedIds.add(offerId)
            }
        }
        return failedIds
    }

    private suspend fun runCancelBatch(distinctIds: List<String>): List<String> {
        val batchCanceller = callbacks.cancelBatch()
        if (batchCanceller != null) {
            val reminderIds = distinctIds.map { OfferShareAndReminderHelper.deterministicReminderUuid(it) }
            return runCatching {
                batchCanceller(reminderIds)
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.fold(
                onSuccess = { emptyList() },
                onFailure = { distinctIds },
            )
        }

        val failedIds = ArrayList<String>()
        for (offerId in distinctIds) {
            if (!cancelSafely(offerId)) {
                failedIds.add(offerId)
            }
        }
        return failedIds
    }
}

private sealed interface OffersStreamState {
    data object Loading : OffersStreamState

    data class Loaded(
        val entities: List<ExtractedOfferEntity>,
    ) : OffersStreamState

    data object Failed : OffersStreamState
}

private sealed interface MappedOffersStreamState {
    data object Loading : MappedOffersStreamState

    data class Loaded(
        val snapshot: MappedOffersSnapshot,
    ) : MappedOffersStreamState

    data object Failed : MappedOffersStreamState
}

private sealed interface FilteredOffersStreamState {
    data class Loading(
        val query: String,
        val selectedFilter: OfferFilterTab,
        val selectedBrand: String?,
        val selectedCategory: OfferCategory?,
        val selectedSort: OfferSortOption,
        val viewMode: OffersViewMode,
    ) : FilteredOffersStreamState

    data class Loaded(
        val filtered: FilteredOffersSnapshot,
        val bookmarkedOfferIds: Set<String>,
        val viewMode: OffersViewMode,
    ) : FilteredOffersStreamState

    data class Failed(
        val query: String,
        val selectedFilter: OfferFilterTab,
        val selectedBrand: String?,
        val selectedCategory: OfferCategory?,
        val selectedSort: OfferSortOption,
        val viewMode: OffersViewMode,
    ) : FilteredOffersStreamState
}

private data class OffersPresentationState(
    val collapsedMerchantKeys: Set<String> = emptySet(),
    val selectedOfferId: String? = null,
)

private fun buildOffersUiState(
    filteredState: FilteredOffersStreamState,
    presentationState: OffersPresentationState,
    errorState: OffersErrorState?,
    autoRemindEnabled: Boolean,
    mapper: OffersStateMapper,
): OffersUiState {
    val errorMessage = errorState?.message
    val errorMessageRes = errorState?.messageRes
    val canRetryLastMutation = errorState.isRetryableMutation()
    return when (filteredState) {
        is FilteredOffersStreamState.Loading ->
            OffersUiState(
                isLoading = true,
                query = filteredState.query,
                selectedFilter = filteredState.selectedFilter,
                selectedBrand = filteredState.selectedBrand,
                selectedCategory = filteredState.selectedCategory,
                selectedSort = filteredState.selectedSort,
                viewMode = filteredState.viewMode,
                collapsedMerchantKeys = presentationState.collapsedMerchantKeys,
                autoRemindBookmarkedOffers = autoRemindEnabled,
                errorMessage = errorMessage,
                errorMessageRes = errorMessageRes,
                canRetryLastMutation = canRetryLastMutation,
                hasLoadError = false,
            )

        is FilteredOffersStreamState.Failed ->
            OffersUiState(
                isLoading = false,
                query = filteredState.query,
                selectedFilter = filteredState.selectedFilter,
                selectedBrand = filteredState.selectedBrand,
                selectedCategory = filteredState.selectedCategory,
                selectedSort = filteredState.selectedSort,
                viewMode = filteredState.viewMode,
                collapsedMerchantKeys = presentationState.collapsedMerchantKeys,
                autoRemindBookmarkedOffers = autoRemindEnabled,
                errorMessage = errorMessage,
                errorMessageRes = errorMessageRes,
                canRetryLastMutation = canRetryLastMutation,
                hasLoadError = true,
            )

        is FilteredOffersStreamState.Loaded ->
            buildLoadedOffersUiState(
                filteredState = filteredState,
                presentationState = presentationState,
                errorState = errorState,
                autoRemindEnabled = autoRemindEnabled,
                mapper = mapper,
            )
    }
}

private fun buildLoadedOffersUiState(
    filteredState: FilteredOffersStreamState.Loaded,
    presentationState: OffersPresentationState,
    errorState: OffersErrorState?,
    autoRemindEnabled: Boolean,
    mapper: OffersStateMapper,
): OffersUiState {
    val filtered = filteredState.filtered
    val selectedOffer =
        mapper.resolveSelectedOffer(filtered.snapshot, presentationState.selectedOfferId)?.let { offer ->
            if (offer.offerId in filteredState.bookmarkedOfferIds) {
                offer.copy(isBookmarked = true)
            } else {
                offer
            }
        }
    val canRetryLastMutation = errorState.isRetryableMutation()
    val merchantGroups =
        if (filteredState.viewMode == OffersViewMode.BY_MERCHANT) {
            OffersUiStateMapper.applyCollapsedMerchantKeys(
                filtered.merchantGroups,
                presentationState.collapsedMerchantKeys,
            )
        } else {
            emptyList()
        }
    return OffersUiState(
        isLoading = false,
        query = filtered.query,
        selectedFilter = filtered.selectedFilter,
        selectedBrand = filtered.selectedBrand,
        selectedCategory = filtered.selectedCategory,
        selectedSort = filtered.selectedSort,
        availableBrands = filtered.availableBrands,
        availableCategories = filtered.snapshot.availableCategories,
        expiringTonightFeatured = filtered.expiringTonightFeatured,
        visibleOffers = filtered.visibleOffers,
        viewMode = filteredState.viewMode,
        collapsedMerchantKeys = presentationState.collapsedMerchantKeys,
        merchantGroups = merchantGroups,
        activeCount = filtered.snapshot.activeCount,
        expiringSoonCount = filtered.snapshot.expiringSoonCount,
        savedCount = filtered.savedCount,
        usedCount = filtered.snapshot.usedCount,
        expiredCount = filtered.snapshot.expiredCount,
        autoRemindBookmarkedOffers = autoRemindEnabled,
        selectedOffer = selectedOffer,
        errorMessage = errorState?.message,
        errorMessageRes = errorState?.messageRes,
        canRetryLastMutation = canRetryLastMutation,
        hasLoadError = false,
    )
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
@Suppress("TooManyFunctions", "LargeClass")
class OffersViewModel
    @Suppress("LongParameterList")
    internal constructor(
        private val extractedOfferDao: ExtractedOfferDao,
        private val clockMillis: () -> Long = { System.currentTimeMillis() },
        private val zoneId: () -> ZoneId = { ZoneId.systemDefault() },
        private val clockRefreshIntervalMillis: Long? = null,
        private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
        private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        private val mapper: OffersStateMapper = OffersUiStateMapper,
        private val bookmarkStore: OfferBookmarkStore = InMemoryOfferBookmarkStore(),
        private val resources: Resources? = null,
        initialAutoRemindBookmarkedOffers: Boolean = true,
        private val loadAutoRemindBookmarkedOffers: (() -> Boolean)? = null,
        private val persistAutoRemindBookmarkedOffers: (Boolean) -> Unit = {},
        initialViewMode: OffersViewMode = OffersViewMode.GRID,
        private val loadViewMode: (() -> OffersViewMode)? = null,
        private val persistViewMode: (OffersViewMode) -> Unit = {},
        onScheduleExpiryReminder: (suspend (OfferExpiryReminderRequest) -> Unit)? = null,
        onCancelExpiryReminder: (suspend (reminderId: String) -> Unit)? = null,
        onScheduleExpiryRemindersBatch: (suspend (List<OfferExpiryReminderRequest>) -> Unit)? = null,
        onCancelExpiryRemindersBatch: (suspend (reminderIds: List<String>) -> Unit)? = null,
        private val promoOptOutStore: PromoOptOutStore? = null,
        private val vaultMembershipResolver: VaultMembershipResolver? = null,
    ) : ViewModel() {
        internal constructor(
            extractedOfferDao: ExtractedOfferDao,
            bookmarkStore: OfferBookmarkStore,
            context: Context,
        ) : this(
            extractedOfferDao = extractedOfferDao,
            clockMillis = { System.currentTimeMillis() },
            zoneId = { ZoneId.systemDefault() },
            clockRefreshIntervalMillis = null,
            computationDispatcher = Dispatchers.Default,
            ioDispatcher = Dispatchers.IO,
            mapper = OffersUiStateMapper,
            bookmarkStore = bookmarkStore,
            resources = context.resources,
            initialAutoRemindBookmarkedOffers = true,
            loadAutoRemindBookmarkedOffers = { readAutoRemindPreference(context) },
            persistAutoRemindBookmarkedOffers = { enabled -> writeAutoRemindPreference(context, enabled) },
            initialViewMode = OffersViewMode.GRID,
            loadViewMode = { readViewModePreference(context) },
            persistViewMode = { viewMode -> writeViewModePreference(context, viewMode) },
            promoOptOutStore = null,
        )

        @Inject
        constructor(
            extractedOfferDao: ExtractedOfferDao,
            bookmarkStore: OfferBookmarkStore,
            promoOptOutStore: PromoOptOutStore,
            vaultMembershipResolver: VaultMembershipResolver,
            @ApplicationContext context: Context,
        ) : this(
            extractedOfferDao = extractedOfferDao,
            clockMillis = { System.currentTimeMillis() },
            zoneId = { ZoneId.systemDefault() },
            clockRefreshIntervalMillis = null,
            computationDispatcher = Dispatchers.Default,
            ioDispatcher = Dispatchers.IO,
            mapper = OffersUiStateMapper,
            bookmarkStore = bookmarkStore,
            resources = context.resources,
            initialAutoRemindBookmarkedOffers = true,
            loadAutoRemindBookmarkedOffers = { readAutoRemindPreference(context) },
            persistAutoRemindBookmarkedOffers = { enabled -> writeAutoRemindPreference(context, enabled) },
            initialViewMode = OffersViewMode.GRID,
            loadViewMode = { readViewModePreference(context) },
            persistViewMode = { viewMode -> writeViewModePreference(context, viewMode) },
            promoOptOutStore = promoOptOutStore,
            vaultMembershipResolver = vaultMembershipResolver,
        )

        private val queryFlow = MutableStateFlow("")
        private val selectedFilterFlow = MutableStateFlow(OfferFilterTab.ALL_ACTIVE)
        private val selectedBrandFlow = MutableStateFlow<String?>(null)
        private val selectedCategoryFlow = MutableStateFlow<OfferCategory?>(null)
        private val selectedSortFlow = MutableStateFlow(OfferSortOption.EXPIRING_SOONEST)
        private val selectedOfferIdFlow = MutableStateFlow<String?>(null)
        private val viewModeFlow = MutableStateFlow(initialViewMode)
        private val viewModeLock = Any()
        private var hasLocalViewModeOverride: Boolean = false
        private val collapsedMerchantKeysFlow = MutableStateFlow<Set<String>>(emptySet())
        private val clockTickFlow = MutableStateFlow(clockMillis())
        private val errorFlow = MutableStateFlow<OffersErrorState?>(null)
        private val loadRetryTrigger = MutableStateFlow(0)
        private val autoRemindBookmarkedOffersFlow = MutableStateFlow(initialAutoRemindBookmarkedOffers)
        private val autoRemindLock = Any()
        private var hasLocalAutoRemindOverride: Boolean = false
        private val eventsChannel = Channel<OffersUiEvent>(Channel.BUFFERED)
        private val expiredClearEventsChannel = Channel<ExpiredOffersClearedEvent>(Channel.BUFFERED)

        init {
            if (loadAutoRemindBookmarkedOffers != null) {
                viewModelScope.launch(ioDispatcher) {
                    val savedValue =
                        runCatching { loadAutoRemindBookmarkedOffers() }
                            .onFailure { throwable ->
                                if (throwable is CancellationException) throw throwable
                            }.getOrDefault(true)
                    synchronized(autoRemindLock) {
                        if (!hasLocalAutoRemindOverride) {
                            autoRemindBookmarkedOffersFlow.value = savedValue
                        }
                    }
                }
            }
            if (loadViewMode != null) {
                viewModelScope.launch(ioDispatcher) {
                    val savedViewMode =
                        runCatching { loadViewMode() }
                            .onFailure { throwable ->
                                if (throwable is CancellationException) throw throwable
                            }.getOrDefault(OffersViewMode.GRID)
                    synchronized(viewModeLock) {
                        if (!hasLocalViewModeOverride) {
                            viewModeFlow.value = savedViewMode
                        }
                    }
                }
            }
        }

        @Volatile
        private var scheduleExpiryReminderCallback: (suspend (OfferExpiryReminderRequest) -> Unit)? =
            onScheduleExpiryReminder

        @Volatile
        private var cancelExpiryReminderCallback: (suspend (reminderId: String) -> Unit)? =
            onCancelExpiryReminder

        @Volatile
        private var scheduleExpiryRemindersBatchCallback: (suspend (List<OfferExpiryReminderRequest>) -> Unit)? =
            onScheduleExpiryRemindersBatch

        @Volatile
        private var cancelExpiryRemindersBatchCallback: (suspend (reminderIds: List<String>) -> Unit)? =
            onCancelExpiryRemindersBatch

        @Volatile
        private var latestStatusByOfferId: Map<String, String> = emptyMap()

        @Volatile
        private var latestExpiryByOfferId: Map<String, Long?> = emptyMap()

        @Volatile
        private var latestCardItemsById: Map<String, OfferCardItem> = emptyMap()

        @Volatile
        private var latestMappedSnapshot: MappedOffersSnapshot? = null

        @Volatile
        private var isStreamFailed: Boolean = false

        private var reminderSyncJob: Job? = null

        val events: Flow<OffersUiEvent> = eventsChannel.receiveAsFlow()
        val expiredClearEvents: Flow<ExpiredOffersClearedEvent> = expiredClearEventsChannel.receiveAsFlow()

        private fun observeVaultSnapshotOrFailClosed(): Flow<VaultMembershipSnapshot?> {
            val resolver = vaultMembershipResolver ?: return flowOf(VaultMembershipSnapshot.EMPTY)
            return resolver
                .observeSnapshot()
                .map<VaultMembershipSnapshot, VaultMembershipSnapshot?> { it }
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    emit(null)
                }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        private val offersStreamFlow: Flow<OffersStreamState> =
            loadRetryTrigger
                .flatMapLatest {
                    flow {
                        isStreamFailed = false
                        emit(OffersStreamState.Loading)
                        emitAll(
                            combine(
                                extractedOfferDao.observeVisibleOffers(nowMillis = clockMillis()),
                                observeVaultSnapshotOrFailClosed(),
                            ) { entities, vaultSnapshot ->
                                if (vaultSnapshot == null) {
                                    emptyList()
                                } else if (vaultSnapshot.isEmpty || entities.isEmpty()) {
                                    entities
                                } else {
                                    entities.filterNot { offer ->
                                        vaultSnapshot.isVaulted(
                                            threadId = offer.sourceThreadId,
                                            normalizedSenderKey = offer.normalizedSenderKey,
                                            senderAddress = offer.senderAddress,
                                        )
                                    }
                                }
                            }.distinctUntilChanged()
                                .map<List<ExtractedOfferEntity>, OffersStreamState> { entities ->
                                    isStreamFailed = false
                                    val (statusesById, expiriesById) =
                                        withContext(computationDispatcher) {
                                            entities.associate { it.offerId to it.status } to
                                                entities.associate { it.offerId to it.expiryEpochMillis }
                                        }
                                    latestStatusByOfferId = statusesById
                                    latestExpiryByOfferId = expiriesById
                                    errorFlow.update { current ->
                                        if (current is OffersErrorState.LoadFailure) null else current
                                    }
                                    OffersStreamState.Loaded(entities)
                                },
                        )
                    }.catch { throwable ->
                        if (throwable is CancellationException) throw throwable
                        isStreamFailed = true
                        errorFlow.value =
                            OffersErrorState.LoadFailure(
                                message = resources?.getString(R.string.offers_error_load) ?: LOAD_ERROR_MESSAGE,
                            )
                        emit(OffersStreamState.Failed)
                    }
                }.shareIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(),
                    replay = 1,
                )

        @OptIn(ExperimentalCoroutinesApi::class)
        private val clockRefreshTickerFlow: Flow<Long> =
            combine(
                offersStreamFlow,
                clockTickFlow,
            ) { streamState, currentClockMillis ->
                streamState to currentClockMillis
            }.flatMapLatest { (streamState, currentClockMillis) ->
                flow {
                    val maxIntervalMillis = clockRefreshIntervalMillis
                    if (maxIntervalMillis == Long.MAX_VALUE) return@flow
                    val entities = (streamState as? OffersStreamState.Loaded)?.entities ?: return@flow
                    while (true) {
                        val delayMillis =
                            computeNextClockRefreshDelayMillis(
                                entities = entities,
                                baselineClockMillis = currentClockMillis,
                                maxIntervalMillis = maxIntervalMillis,
                            ) ?: return@flow
                        delay(delayMillis)
                        val refreshedNowMillis = clockMillis()
                        if (refreshedNowMillis != clockTickFlow.value) {
                            clockTickFlow.value = refreshedNowMillis
                        } else if (maxIntervalMillis == null) {
                            return@flow
                        }
                    }
                }
            }

        private suspend fun computeNextClockRefreshDelayMillis(
            entities: List<ExtractedOfferEntity>,
            baselineClockMillis: Long,
            maxIntervalMillis: Long?,
        ): Long? {
            val nowMillis = maxOf(baselineClockMillis, clockMillis())
            val nextBoundaryMillis =
                withContext(computationDispatcher) {
                    OffersUiStateMapper.nextClockBoundaryMillis(
                        entities = entities,
                        nowMillis = nowMillis,
                        zoneId = zoneId(),
                    )
                } ?: return null
            val boundaryDelayMillis = (nextBoundaryMillis - nowMillis).coerceAtLeast(1L)
            return if (maxIntervalMillis != null) {
                minOf(boundaryDelayMillis, maxIntervalMillis.coerceAtLeast(1L))
            } else {
                boundaryDelayMillis
            }
        }

        private val activeClockFlow: Flow<Long> =
            merge(clockTickFlow, clockRefreshTickerFlow).distinctUntilChanged()

        private val mappedOffersFlow: Flow<MappedOffersStreamState> =
            combine(
                offersStreamFlow,
                activeClockFlow,
            ) { streamState, nowMillis ->
                when (streamState) {
                    OffersStreamState.Loading -> MappedOffersStreamState.Loading
                    OffersStreamState.Failed -> MappedOffersStreamState.Failed
                    is OffersStreamState.Loaded -> {
                        val snapshot =
                            withContext(computationDispatcher) {
                                mapper.mapEntities(
                                    entities = streamState.entities,
                                    nowMillis = nowMillis,
                                    zoneId = zoneId(),
                                    resources = resources,
                                )
                            }
                        latestMappedSnapshot = snapshot
                        latestCardItemsById =
                            buildMap {
                                snapshot.activeItems.forEach { put(it.offerId, it) }
                                snapshot.usedItems.forEach { put(it.offerId, it) }
                                snapshot.expiredItems.forEach { put(it.offerId, it) }
                            }
                        MappedOffersStreamState.Loaded(snapshot = snapshot)
                    }
                }
            }.distinctUntilChanged()

        private val filterCriteriaFlow: Flow<OffersFilterCriteria> =
            combine(
                combine(
                    queryFlow,
                    selectedFilterFlow,
                    selectedBrandFlow,
                    selectedCategoryFlow,
                    selectedSortFlow,
                ) { query, selectedFilter, selectedBrand, selectedCategory, selectedSort ->
                    OffersFilterCriteria(
                        query = query,
                        selectedFilter = selectedFilter,
                        selectedBrand = selectedBrand,
                        selectedCategory = selectedCategory,
                        selectedSort = selectedSort,
                    )
                },
                bookmarkStore.bookmarkedOfferIds,
                viewModeFlow,
            ) { criteria, bookmarkedIds, viewMode ->
                criteria.copy(
                    bookmarkedOfferIds = bookmarkedIds,
                    includeMerchantGroups = viewMode == OffersViewMode.BY_MERCHANT,
                )
            }.distinctUntilChanged()

        private val filteredOffersFlow: Flow<FilteredOffersStreamState> =
            combine(
                mappedOffersFlow,
                filterCriteriaFlow,
            ) { mappedState, criteria ->
                val viewMode = if (criteria.includeMerchantGroups) OffersViewMode.BY_MERCHANT else OffersViewMode.GRID
                when (mappedState) {
                    MappedOffersStreamState.Loading ->
                        FilteredOffersStreamState.Loading(
                            query = criteria.query,
                            selectedFilter = criteria.selectedFilter,
                            selectedBrand = criteria.selectedBrand,
                            selectedCategory = criteria.selectedCategory,
                            selectedSort = criteria.selectedSort,
                            viewMode = viewMode,
                        )

                    MappedOffersStreamState.Failed ->
                        FilteredOffersStreamState.Failed(
                            query = criteria.query,
                            selectedFilter = criteria.selectedFilter,
                            selectedBrand = criteria.selectedBrand,
                            selectedCategory = criteria.selectedCategory,
                            selectedSort = criteria.selectedSort,
                            viewMode = viewMode,
                        )

                    is MappedOffersStreamState.Loaded ->
                        FilteredOffersStreamState.Loaded(
                            filtered =
                                withContext(computationDispatcher) {
                                    mapper.filterSnapshot(
                                        snapshot = mappedState.snapshot,
                                        criteria = criteria,
                                    )
                                },
                            bookmarkedOfferIds = criteria.bookmarkedOfferIds,
                            viewMode = viewMode,
                        )
                }
            }.distinctUntilChanged()

        private val localOptOutsFlow = MutableStateFlow<Map<String, PromoOptOutRecord>>(emptyMap())

        private val optedOutSendersFlow: Flow<Map<String, PromoOptOutRecord>> =
            promoOptOutStore?.observeAllOptOuts() ?: localOptOutsFlow

        private val presentationStateFlow: Flow<OffersPresentationState> =
            combine(
                collapsedMerchantKeysFlow,
                selectedOfferIdFlow,
            ) { collapsedMerchantKeys, selectedOfferId ->
                OffersPresentationState(
                    collapsedMerchantKeys = collapsedMerchantKeys,
                    selectedOfferId = selectedOfferId,
                )
            }.distinctUntilChanged()

        val uiState: StateFlow<OffersUiState> =
            combine(
                filteredOffersFlow,
                presentationStateFlow,
                errorFlow,
                autoRemindBookmarkedOffersFlow,
                optedOutSendersFlow,
            ) { filteredState, presentationState, errorState, autoRemindEnabled, optedOutSenders ->
                buildOffersUiState(
                    filteredState = filteredState,
                    presentationState = presentationState,
                    errorState = errorState,
                    autoRemindEnabled = autoRemindEnabled,
                    mapper = mapper,
                ).copy(optedOutSendersByKey = optedOutSenders)
            }.distinctUntilChanged()
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                    initialValue = OffersUiState(isLoading = true),
                )

        suspend fun recordPromoOptOut(
            senderAddress: String,
            mode: PromoOptOutMode,
        ): Boolean {
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
            if (normalizedKey.isEmpty()) return false
            val nowMillis = clockMillis()
            val store = promoOptOutStore
            if (store == null) {
                localOptOutsFlow.update { current ->
                    current +
                        (
                            normalizedKey to
                                PromoOptOutRecord(
                                    normalizedSenderKey = normalizedKey,
                                    rawSender = senderAddress.trim(),
                                    mode = mode,
                                    optedOutAtEpochMillis = nowMillis,
                                )
                        )
                }
                return true
            }
            return withContext(ioDispatcher) {
                runCatching {
                    store.recordOptOut(
                        senderAddress = senderAddress,
                        mode = mode,
                        nowMillis = nowMillis,
                    )
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.isSuccess
            }
        }

        suspend fun undoPromoOptOut(senderAddress: String): Boolean {
            val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
            if (normalizedKey.isEmpty()) return false
            val store = promoOptOutStore
            if (store == null) {
                localOptOutsFlow.update { current -> current - normalizedKey }
                return true
            }
            return withContext(ioDispatcher) {
                runCatching {
                    store.clearOptOut(senderAddress)
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.isSuccess
            }
        }

        fun onQueryChange(query: String) {
            queryFlow.value = query
        }

        fun onSelectFilter(filter: OfferFilterTab) {
            selectedFilterFlow.value = filter
        }

        fun onSelectBrand(brandNormalizedKey: String?) {
            selectedBrandFlow.update { current ->
                if (brandNormalizedKey != null && current == brandNormalizedKey) null else brandNormalizedKey
            }
        }

        fun onSelectCategory(category: OfferCategory?) {
            selectedCategoryFlow.update { current ->
                if (category != null && current == category) null else category
            }
        }

        fun onSelectSort(option: OfferSortOption) {
            selectedSortFlow.value = option
        }

        fun onClearFilters() {
            queryFlow.value = ""
            selectedBrandFlow.value = null
            selectedCategoryFlow.value = null
        }

        fun onSelectViewMode(viewMode: OffersViewMode) {
            synchronized(viewModeLock) {
                hasLocalViewModeOverride = true
                viewModeFlow.value = viewMode
            }
            viewModelScope.launch(ioDispatcher) {
                runCatching { persistViewMode(viewMode) }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }
            }
        }

        fun onToggleMerchantGroup(merchantKey: String) {
            if (merchantKey.isBlank()) return
            collapsedMerchantKeysFlow.update { current ->
                if (merchantKey in current) current - merchantKey else current + merchantKey
            }
        }

        fun attachReminderBridge(
            onScheduleExpiryReminder: (suspend (OfferExpiryReminderRequest) -> Unit)?,
            onCancelExpiryReminder: (suspend (reminderId: String) -> Unit)?,
            onScheduleExpiryRemindersBatch: (suspend (List<OfferExpiryReminderRequest>) -> Unit)? = null,
            onCancelExpiryRemindersBatch: (suspend (reminderIds: List<String>) -> Unit)? = null,
        ) {
            scheduleExpiryReminderCallback = onScheduleExpiryReminder
            cancelExpiryReminderCallback = onCancelExpiryReminder
            scheduleExpiryRemindersBatchCallback = onScheduleExpiryRemindersBatch
            cancelExpiryRemindersBatchCallback = onCancelExpiryRemindersBatch
        }

        fun setAutoRemindBookmarkedOffers(enabled: Boolean) {
            synchronized(autoRemindLock) {
                hasLocalAutoRemindOverride = true
                autoRemindBookmarkedOffersFlow.value = enabled
            }
            viewModelScope.launch(ioDispatcher) {
                runCatching { persistAutoRemindBookmarkedOffers(enabled) }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }
            }
            val bookmarkedIds = bookmarkStore.bookmarkedOfferIds.value.toList()
            reconcileBookmarkedOfferReminders(
                action = if (enabled) ReminderSyncAction.SCHEDULE else ReminderSyncAction.CANCEL,
                offerIds = bookmarkedIds,
            )
        }

        fun toggleBookmark(offerId: String) {
            viewModelScope.launch {
                runCatching {
                    bookmarkStore.toggleBookmark(offerId)
                }.onSuccess { nowBookmarked ->
                    errorFlow.value = null
                    if (nowBookmarked) {
                        scheduleAutoReminderIfEligible(offerId = offerId)
                    } else {
                        cancelReminderSafely(offerId = offerId)
                        eventsChannel.trySend(
                            OffersUiEvent.ShowBookmarkRemovedUndoSnackbar(offerId = offerId),
                        )
                    }
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    errorFlow.value =
                        OffersErrorState.BookmarkMutationFailure(
                            message = resources?.getString(R.string.offers_error_bookmark) ?: BOOKMARK_ERROR_MESSAGE,
                            failedMutation = FailedBookmarkMutation(offerId = offerId),
                        )
                }
            }
        }

        fun undoBookmarkRemoval(offerId: String) {
            setOfferBookmarked(offerId = offerId, bookmarked = true)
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
            val nowMillis = clockMillis()
            val expiryEpochMillis = latestExpiryByOfferId[offerId]
            if (expiryEpochMillis != null && expiryEpochMillis <= nowMillis) {
                clockTickFlow.value = nowMillis
                return
            }
            val previousStatus = latestStatusByOfferId[offerId] ?: ExtractedOfferStatus.USED
            updateOfferStatus(
                offerId = offerId,
                targetStatus = ExtractedOfferStatus.ACTIVE,
                undoAction = UndoableOfferAction.RESTORED_ACTIVE,
                previousStatus = previousStatus,
            )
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

        fun clearExpiredOffers() {
            executeClearExpiredOffers(scopedOfferIdsOverride = null)
        }

        private fun executeClearExpiredOffers(scopedOfferIdsOverride: List<String>?) {
            val targetScopedIds = scopedOfferIdsOverride ?: resolveScopedExpiredOfferIds()
            if (targetScopedIds != null && targetScopedIds.isEmpty()) return
            viewModelScope.launch {
                val nowMillis = clockMillis()
                runCatching {
                    if (targetScopedIds != null) {
                        extractedOfferDao.dismissExpiredActiveOffersByIds(
                            offerIds = targetScopedIds,
                            nowMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        )
                    } else {
                        extractedOfferDao.dismissExpiredActiveOffersReturningIds(
                            nowMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        )
                    }
                }.onSuccess { clearedIds ->
                    errorFlow.value = null
                    if (clearedIds.isNotEmpty()) {
                        if (selectedOfferIdFlow.value in clearedIds) {
                            selectedOfferIdFlow.value = null
                        }
                        val failedCancelIds =
                            reminderCoordinator.runBatch(
                                action = ReminderSyncAction.CANCEL,
                                offerIds = clearedIds,
                            )
                        if (failedCancelIds.isNotEmpty()) {
                            reportReminderSyncFailure(
                                FailedReminderSync(
                                    action = ReminderSyncAction.CANCEL,
                                    offerIds = failedCancelIds,
                                ),
                            )
                        }
                        expiredClearEventsChannel.trySend(
                            ExpiredOffersClearedEvent(clearedOfferIds = clearedIds),
                        )
                    }
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    errorFlow.value =
                        OffersErrorState.BulkClearFailure(
                            message = resources?.getString(R.string.offers_error_mutation) ?: MUTATION_ERROR_MESSAGE,
                            scopedOfferIds = targetScopedIds,
                        )
                }
            }
        }

        private fun resolveScopedExpiredOfferIds(): List<String>? =
            resolveScopedExpiredOfferIdsForClear(
                criteria =
                    OffersFilterCriteria(
                        query = queryFlow.value,
                        selectedFilter = OfferFilterTab.EXPIRED,
                        selectedBrand = selectedBrandFlow.value,
                        selectedCategory = selectedCategoryFlow.value,
                        selectedSort = selectedSortFlow.value,
                        bookmarkedOfferIds = bookmarkStore.bookmarkedOfferIds.value,
                        includeMerchantGroups = false,
                        includeAvailableBrands = false,
                    ),
                currentState = uiState.value,
                latestMappedSnapshot = latestMappedSnapshot,
                mapper = mapper,
            )

        fun undoClearExpiredOffers(offerIds: List<String>) {
            if (offerIds.isEmpty()) return
            viewModelScope.launch {
                runCatching {
                    extractedOfferDao.restoreDismissedOffers(
                        offerIds = offerIds,
                        updatedAtEpochMillis = clockMillis(),
                    )
                }.onSuccess {
                    errorFlow.value = null
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    errorFlow.value =
                        OffersErrorState.BulkRestoreFailure(
                            message = resources?.getString(R.string.offers_error_mutation) ?: MUTATION_ERROR_MESSAGE,
                            failedOfferIds = offerIds,
                        )
                }
            }
        }

        fun clearError() {
            errorFlow.value = null
        }

        fun retryError() {
            when (val currentError = errorFlow.value) {
                is OffersErrorState.LoadFailure -> {
                    errorFlow.value = null
                    isStreamFailed = false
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

                is OffersErrorState.BookmarkMutationFailure -> {
                    val pending = currentError.failedMutation
                    if (pending.targetBookmarked == null) {
                        toggleBookmark(pending.offerId)
                    } else {
                        setOfferBookmarked(
                            offerId = pending.offerId,
                            bookmarked = pending.targetBookmarked,
                        )
                    }
                }

                is OffersErrorState.BulkClearFailure -> executeClearExpiredOffers(currentError.scopedOfferIds)

                is OffersErrorState.BulkRestoreFailure -> undoClearExpiredOffers(currentError.failedOfferIds)

                is OffersErrorState.ReminderSyncFailure ->
                    reconcileBookmarkedOfferReminders(
                        action = currentError.failedSync.action,
                        offerIds = currentError.failedSync.offerIds,
                        forceActive = currentError.failedSync.forceActive,
                    )

                null -> {
                    if (isStreamFailed) {
                        isStreamFailed = false
                        loadRetryTrigger.value += 1
                    }
                }
            }
        }

        private fun setOfferBookmarked(
            offerId: String,
            bookmarked: Boolean,
        ) {
            viewModelScope.launch {
                runCatching {
                    bookmarkStore.setBookmarked(offerId = offerId, bookmarked = bookmarked)
                }.onSuccess {
                    errorFlow.value = null
                    if (bookmarked) {
                        scheduleAutoReminderIfEligible(offerId = offerId)
                    } else {
                        cancelReminderSafely(offerId = offerId)
                    }
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    errorFlow.value =
                        OffersErrorState.BookmarkMutationFailure(
                            message = resources?.getString(R.string.offers_error_bookmark) ?: BOOKMARK_ERROR_MESSAGE,
                            failedMutation =
                                FailedBookmarkMutation(
                                    offerId = offerId,
                                    targetBookmarked = bookmarked,
                                ),
                        )
                }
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
                    when (targetStatus) {
                        ExtractedOfferStatus.USED,
                        ExtractedOfferStatus.DISMISSED,
                        -> cancelReminderSafely(offerId = offerId)

                        ExtractedOfferStatus.ACTIVE -> {
                            if (offerId in bookmarkStore.bookmarkedOfferIds.value) {
                                scheduleAutoReminderIfEligible(offerId = offerId, forceActive = true)
                            }
                        }
                    }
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
                            message = resources?.getString(R.string.offers_error_mutation) ?: MUTATION_ERROR_MESSAGE,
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

        private val reminderCoordinator by lazy {
            OffersReminderCoordinator(
                callbacks =
                    OffersReminderCallbacks(
                        scheduleSingle = { scheduleExpiryReminderCallback },
                        cancelSingle = { cancelExpiryReminderCallback },
                        scheduleBatch = { scheduleExpiryRemindersBatchCallback },
                        cancelBatch = { cancelExpiryRemindersBatchCallback },
                    ),
                isAutoRemindEnabled = { autoRemindBookmarkedOffersFlow.value },
                clockMillis = clockMillis,
                resolveOfferCard = { offerId, nowMillis ->
                    latestCardItemsById[offerId]
                        ?: runCatching { extractedOfferDao.getById(offerId) }
                            .onFailure { throwable ->
                                if (throwable is CancellationException) throw throwable
                            }.getOrNull()
                            ?.let { entity ->
                                mapper
                                    .mapEntities(
                                        entities = listOf(entity),
                                        nowMillis = nowMillis,
                                        zoneId = zoneId(),
                                        resources = resources,
                                    ).findById(offerId)
                            }
                },
                resolveOfferCardsBatch = { offerIds, nowMillis ->
                    resolveOfferCardsInBatch(offerIds = offerIds, nowMillis = nowMillis)
                },
            )
        }

        private suspend fun resolveOfferCardsInBatch(
            offerIds: List<String>,
            nowMillis: Long,
        ): Map<String, OfferCardItem> {
            val distinctIds = offerIds.distinct()
            if (distinctIds.isEmpty()) return emptyMap()
            val resolved = HashMap<String, OfferCardItem>(distinctIds.size)
            val missingIds = ArrayList<String>()
            val cachedSnapshot = latestCardItemsById
            for (offerId in distinctIds) {
                val card = cachedSnapshot[offerId]
                if (card != null) {
                    resolved[offerId] = card
                } else {
                    missingIds.add(offerId)
                }
            }
            if (missingIds.isEmpty()) return resolved

            val fetchedEntities =
                runCatching { extractedOfferDao.getByIds(missingIds) }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }.getOrDefault(emptyList())
            if (fetchedEntities.isEmpty()) return resolved

            val mapped =
                mapper.mapEntities(
                    entities = fetchedEntities,
                    nowMillis = nowMillis,
                    zoneId = zoneId(),
                    resources = resources,
                )
            for (entity in fetchedEntities) {
                mapped.findById(entity.offerId)?.let { card ->
                    resolved[entity.offerId] = card
                }
            }
            return resolved
        }

        private fun reconcileBookmarkedOfferReminders(
            action: ReminderSyncAction,
            offerIds: List<String>,
            forceActive: Boolean = false,
        ) {
            reminderSyncJob?.cancel()
            reminderSyncJob =
                viewModelScope.launch {
                    val failedIds = reminderCoordinator.runBatch(action, offerIds, forceActive)
                    if (failedIds.isNotEmpty()) {
                        reportReminderSyncFailure(FailedReminderSync(action, failedIds, forceActive))
                    } else {
                        clearReminderSyncFailure()
                    }
                }
        }

        private suspend fun scheduleAutoReminderIfEligible(
            offerId: String,
            forceActive: Boolean = false,
            reportFailure: Boolean = true,
        ): Boolean {
            val succeeded = reminderCoordinator.scheduleIfEligible(offerId, forceActive)
            if (reportFailure) {
                if (succeeded) {
                    clearReminderSyncFailure()
                } else {
                    reportReminderSyncFailure(
                        FailedReminderSync(ReminderSyncAction.SCHEDULE, listOf(offerId), forceActive),
                    )
                }
            }
            return succeeded
        }

        private suspend fun cancelReminderSafely(
            offerId: String,
            reportFailure: Boolean = true,
        ): Boolean {
            val succeeded = reminderCoordinator.cancelSafely(offerId)
            if (reportFailure) {
                if (succeeded) {
                    clearReminderSyncFailure()
                } else {
                    reportReminderSyncFailure(
                        FailedReminderSync(ReminderSyncAction.CANCEL, listOf(offerId)),
                    )
                }
            }
            return succeeded
        }

        private fun reportReminderSyncFailure(failedSync: FailedReminderSync) {
            errorFlow.value =
                OffersErrorState.ReminderSyncFailure(
                    message = resources?.getString(R.string.offers_error_reminder_sync) ?: REMINDER_SYNC_ERROR_MESSAGE,
                    failedSync = failedSync,
                )
        }

        private fun clearReminderSyncFailure() {
            errorFlow.update { current ->
                if (current is OffersErrorState.ReminderSyncFailure) null else current
            }
        }

        companion object {
            const val EXPIRING_TONIGHT_WINDOW_MILLIS = OffersUiStateMapper.EXPIRING_TONIGHT_WINDOW_MILLIS
            const val EXPIRING_SOON_WINDOW_MILLIS = OffersUiStateMapper.EXPIRING_SOON_WINDOW_MILLIS
            private const val STOP_TIMEOUT_MILLIS = 5_000L
            private const val LOAD_ERROR_MESSAGE = "Unable to load saved offers right now."
            private const val MUTATION_ERROR_MESSAGE = "Could not update offer status."
            private const val BOOKMARK_ERROR_MESSAGE = "Could not update saved offer."
            private const val REMINDER_SYNC_ERROR_MESSAGE = "Could not sync pre-expiry alerts for saved offers."
            internal const val OFFERS_PREFS_NAME = "private_sms_offers_prefs"
            internal const val KEY_AUTO_REMIND_BOOKMARKED_OFFERS = "auto_remind_bookmarked_offers"
            internal const val KEY_OFFERS_VIEW_MODE = "offers_view_mode"

            internal fun readAutoRemindPreference(context: Context): Boolean =
                runCatching {
                    context
                        .getSharedPreferences(OFFERS_PREFS_NAME, Context.MODE_PRIVATE)
                        .getBoolean(KEY_AUTO_REMIND_BOOKMARKED_OFFERS, true)
                }.getOrDefault(true)

            internal fun writeAutoRemindPreference(
                context: Context,
                enabled: Boolean,
            ) {
                runCatching {
                    context
                        .getSharedPreferences(OFFERS_PREFS_NAME, Context.MODE_PRIVATE)
                        .edit {
                            putBoolean(KEY_AUTO_REMIND_BOOKMARKED_OFFERS, enabled)
                        }
                }
            }

            internal fun readViewModePreference(context: Context): OffersViewMode =
                runCatching {
                    val storedName =
                        context
                            .getSharedPreferences(OFFERS_PREFS_NAME, Context.MODE_PRIVATE)
                            .getString(KEY_OFFERS_VIEW_MODE, null)
                    storedName?.let { name -> OffersViewMode.entries.firstOrNull { it.name == name } }
                        ?: OffersViewMode.GRID
                }.getOrDefault(OffersViewMode.GRID)

            internal fun writeViewModePreference(
                context: Context,
                viewMode: OffersViewMode,
            ) {
                runCatching {
                    context
                        .getSharedPreferences(OFFERS_PREFS_NAME, Context.MODE_PRIVATE)
                        .edit {
                            putString(KEY_OFFERS_VIEW_MODE, viewMode.name)
                        }
                }
            }
        }
    }
