package com.mysmsapp.privatesms.feature.offers

import android.content.res.Resources
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import java.text.MessageFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal data class OffersFilterInputs(
    val query: String,
    val selectedFilter: OfferFilterTab,
    val selectedOfferId: String?,
    val nowMillis: Long,
    val errorMessage: String?,
    val canRetryLastMutation: Boolean = false,
    val selectedBrand: String? = null,
    val selectedCategory: OfferCategory? = null,
    val selectedSort: OfferSortOption = OfferSortOption.EXPIRING_SOONEST,
    val bookmarkedOfferIds: Set<String> = emptySet(),
    val viewMode: OffersViewMode = OffersViewMode.GRID,
    val collapsedMerchantKeys: Set<String> = emptySet(),
)

internal data class MappedOffersSnapshot(
    val activeItems: List<OfferCardItem>,
    val expiringSoonItems: List<OfferCardItem>,
    val usedItems: List<OfferCardItem>,
    val expiringTonightFeatured: OfferCardItem?,
    val availableBrands: List<OfferBrandOption> = emptyList(),
    val availableCategories: List<OfferCategory> = emptyList(),
    val expiredItems: List<OfferCardItem> = emptyList(),
) {
    val activeCount: Int
        get() = activeItems.size

    val expiringSoonCount: Int
        get() = expiringSoonItems.size

    val usedCount: Int
        get() = usedItems.size

    val expiredCount: Int
        get() = expiredItems.size

    fun findById(offerId: String): OfferCardItem? =
        activeItems.firstOrNull { it.offerId == offerId }
            ?: usedItems.firstOrNull { it.offerId == offerId }
            ?: expiredItems.firstOrNull { it.offerId == offerId }
}

internal data class FilteredOffersSnapshot(
    val snapshot: MappedOffersSnapshot,
    val query: String,
    val selectedFilter: OfferFilterTab,
    val expiringTonightFeatured: OfferCardItem?,
    val visibleOffers: List<OfferCardItem>,
    val selectedBrand: String? = null,
    val selectedCategory: OfferCategory? = null,
    val selectedSort: OfferSortOption = OfferSortOption.EXPIRING_SOONEST,
    val savedCount: Int = 0,
    val availableBrands: List<OfferBrandOption> = snapshot.availableBrands,
    val merchantGroups: List<OfferMerchantGroup> = emptyList(),
)

internal data class OffersFilterCriteria(
    val query: String,
    val selectedFilter: OfferFilterTab,
    val selectedBrand: String? = null,
    val selectedCategory: OfferCategory? = null,
    val selectedSort: OfferSortOption = OfferSortOption.EXPIRING_SOONEST,
    val bookmarkedOfferIds: Set<String> = emptySet(),
) {
    val hasSecondaryFilters: Boolean
        get() = query.isNotBlank() || selectedBrand != null || selectedCategory != null
}

internal interface OffersStateMapper {
    fun mapEntities(
        entities: List<ExtractedOfferEntity>,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): MappedOffersSnapshot

    fun mapEntities(
        entities: List<ExtractedOfferEntity>,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        resources: Resources?,
    ): MappedOffersSnapshot =
        mapEntities(
            entities = entities,
            nowMillis = nowMillis,
            zoneId = zoneId,
            locale = locale,
        )

    fun filterSnapshot(
        snapshot: MappedOffersSnapshot,
        query: String,
        selectedFilter: OfferFilterTab,
    ): FilteredOffersSnapshot

    fun filterSnapshot(
        snapshot: MappedOffersSnapshot,
        criteria: OffersFilterCriteria,
    ): FilteredOffersSnapshot = filterSnapshot(snapshot, criteria.query, criteria.selectedFilter)

    fun resolveSelectedOffer(
        snapshot: MappedOffersSnapshot,
        selectedOfferId: String?,
    ): OfferCardItem?
}

@Suppress("TooManyFunctions")
internal object OffersUiStateMapper : OffersStateMapper {
    const val EXPIRING_TONIGHT_WINDOW_MILLIS = 24L * 60L * 60L * 1000L
    const val EXPIRING_SOON_WINDOW_MILLIS = 72L * 60L * 60L * 1000L
    private const val DAYS_LEFT_THRESHOLD = 5L
    private const val EXPIRY_DATE_PATTERN = "d MMM"
    private const val FALLBACK_DAYS_LEFT_PATTERN = "{0,choice,0#{0} days left|1#1 day left|1<{0} days left}"
    private val expiryDateFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()

    fun map(
        entities: List<ExtractedOfferEntity>,
        inputs: OffersFilterInputs,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        resources: Resources? = null,
    ): OffersUiState {
        val snapshot =
            mapEntities(
                entities = entities,
                nowMillis = inputs.nowMillis,
                zoneId = zoneId,
                locale = locale,
                resources = resources,
            )
        val filtered =
            filterSnapshot(
                snapshot = snapshot,
                criteria =
                    OffersFilterCriteria(
                        query = inputs.query,
                        selectedFilter = inputs.selectedFilter,
                        selectedBrand = inputs.selectedBrand,
                        selectedCategory = inputs.selectedCategory,
                        selectedSort = inputs.selectedSort,
                        bookmarkedOfferIds = inputs.bookmarkedOfferIds,
                    ),
            )
        val selectedOffer =
            resolveSelectedOffer(snapshot, inputs.selectedOfferId)?.withBookmarkState(inputs.bookmarkedOfferIds)
        return OffersUiState(
            isLoading = false,
            query = filtered.query,
            selectedFilter = filtered.selectedFilter,
            selectedBrand = filtered.selectedBrand,
            selectedCategory = filtered.selectedCategory,
            selectedSort = filtered.selectedSort,
            availableBrands = filtered.availableBrands,
            availableCategories = snapshot.availableCategories,
            expiringTonightFeatured = filtered.expiringTonightFeatured,
            visibleOffers = filtered.visibleOffers,
            viewMode = inputs.viewMode,
            collapsedMerchantKeys = inputs.collapsedMerchantKeys,
            merchantGroups = applyCollapsedMerchantKeys(filtered.merchantGroups, inputs.collapsedMerchantKeys),
            activeCount = snapshot.activeCount,
            expiringSoonCount = snapshot.expiringSoonCount,
            savedCount = filtered.savedCount,
            usedCount = snapshot.usedCount,
            expiredCount = snapshot.expiredCount,
            selectedOffer = selectedOffer,
            errorMessage = inputs.errorMessage,
            canRetryLastMutation = inputs.canRetryLastMutation,
            hasLoadError = false,
        )
    }

    override fun mapEntities(
        entities: List<ExtractedOfferEntity>,
        nowMillis: Long,
        zoneId: ZoneId,
        locale: Locale,
    ): MappedOffersSnapshot =
        mapEntities(
            entities = entities,
            nowMillis = nowMillis,
            zoneId = zoneId,
            locale = locale,
            resources = null,
        )

    override fun mapEntities(
        entities: List<ExtractedOfferEntity>,
        nowMillis: Long,
        zoneId: ZoneId,
        locale: Locale,
        resources: Resources?,
    ): MappedOffersSnapshot {
        val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val activeItems = ArrayList<OfferCardItem>()
        val expiringSoonItems = ArrayList<OfferCardItem>()
        val usedItems = ArrayList<OfferCardItem>()
        val expiredItems = ArrayList<OfferCardItem>()
        var expiringTonightFeatured: OfferCardItem? = null
        val brandsByKey = LinkedHashMap<String, OfferBrandOption>()
        val categoriesPresent = LinkedHashSet<OfferCategory>()

        for (entity in entities) {
            if (entity.status == ExtractedOfferStatus.USED) {
                val item =
                    entity.toCardItem(
                        nowMillis = nowMillis,
                        nowDate = nowDate,
                        zoneId = zoneId,
                        locale = locale,
                        resources = resources,
                    )
                usedItems.add(item)
                recordOfferMetadata(item, brandsByKey, categoriesPresent)
                continue
            }
            if (entity.status != ExtractedOfferStatus.ACTIVE) continue
            val item =
                entity.toCardItem(
                    nowMillis = nowMillis,
                    nowDate = nowDate,
                    zoneId = zoneId,
                    locale = locale,
                    resources = resources,
                )
            if (!isLiveActiveOffer(entity, nowMillis)) {
                expiredItems.add(item)
                continue
            }
            activeItems.add(item)
            recordOfferMetadata(item, brandsByKey, categoriesPresent)
            if (item.isExpiringSoon) expiringSoonItems.add(item)
            if (expiringTonightFeatured == null && item.isExpiringTonight) expiringTonightFeatured = item
        }

        return MappedOffersSnapshot(
            activeItems = activeItems,
            expiringSoonItems = expiringSoonItems,
            usedItems = usedItems,
            expiringTonightFeatured = expiringTonightFeatured,
            availableBrands = sortBrandOptions(brandsByKey.values, locale),
            availableCategories = OfferCategory.entries.filter { it in categoriesPresent },
            expiredItems = expiredItems,
        )
    }

    override fun filterSnapshot(
        snapshot: MappedOffersSnapshot,
        query: String,
        selectedFilter: OfferFilterTab,
    ): FilteredOffersSnapshot =
        filterSnapshot(
            snapshot = snapshot,
            criteria = OffersFilterCriteria(query = query, selectedFilter = selectedFilter),
        )

    override fun filterSnapshot(
        snapshot: MappedOffersSnapshot,
        criteria: OffersFilterCriteria,
    ): FilteredOffersSnapshot {
        val locale = Locale.getDefault()
        val savedCount = countSavedOffers(snapshot, criteria.bookmarkedOfferIds)
        val baseForFilter = resolveBaseOffers(snapshot, criteria.selectedFilter, criteria.bookmarkedOfferIds)
        val availableBrands =
            computeAvailableBrands(
                baseOffers = baseForFilter,
                criteria = criteria,
                fallbackBrands = snapshot.availableBrands,
                locale = locale,
            )
        val filtered =
            applySecondaryFilters(baseForFilter, criteria)
                .withBookmarkStates(criteria.bookmarkedOfferIds)
        val sorted = sortOffers(filtered, criteria.selectedSort, locale)
        val featuredBanner = resolveFeaturedBanner(snapshot, criteria)
        val gridOffers =
            if (featuredBanner != null) {
                sorted.filterNot { it.offerId == featuredBanner.offerId }
            } else {
                sorted
            }
        val merchantGroups =
            groupOffersByMerchant(
                offers = sorted,
                locale = locale,
                selectedSort = criteria.selectedSort,
            )
        return FilteredOffersSnapshot(
            snapshot = snapshot,
            query = criteria.query,
            selectedFilter = criteria.selectedFilter,
            expiringTonightFeatured = featuredBanner,
            visibleOffers = gridOffers,
            selectedBrand = criteria.selectedBrand,
            selectedCategory = criteria.selectedCategory,
            selectedSort = criteria.selectedSort,
            savedCount = savedCount,
            availableBrands = availableBrands,
            merchantGroups = merchantGroups,
        )
    }

    internal fun sortOffers(
        offers: List<OfferCardItem>,
        selectedSort: OfferSortOption,
        locale: Locale = Locale.getDefault(),
    ): List<OfferCardItem> {
        if (offers.size <= 1) return offers
        val comparator =
            when (selectedSort) {
                OfferSortOption.EXPIRING_SOONEST ->
                    compareBy<OfferCardItem, Long?>(nullsLast()) { it.expiryEpochMillis }
                        .thenByDescending { it.receivedAtEpochMillis }
                        .thenBy { it.merchantDisplayName.lowercase(locale) }
                        .thenBy { it.offerId }

                OfferSortOption.NEWEST_RECEIVED ->
                    compareByDescending<OfferCardItem> { it.receivedAtEpochMillis }
                        .thenBy(nullsLast()) { it.expiryEpochMillis }
                        .thenBy { it.merchantDisplayName.lowercase(locale) }
                        .thenBy { it.offerId }

                OfferSortOption.MERCHANT_AZ ->
                    compareBy<OfferCardItem> { it.merchantDisplayName.lowercase(locale) }
                        .thenBy(nullsLast()) { it.expiryEpochMillis }
                        .thenByDescending { it.receivedAtEpochMillis }
                        .thenBy { it.offerId }
            }
        return offers.sortedWith(comparator)
    }

    internal fun groupOffersByMerchant(
        offers: List<OfferCardItem>,
        collapsedMerchantKeys: Set<String> = emptySet(),
        locale: Locale = Locale.getDefault(),
        selectedSort: OfferSortOption = OfferSortOption.EXPIRING_SOONEST,
    ): List<OfferMerchantGroup> {
        if (offers.isEmpty()) return emptyList()
        val sortedOffers = sortOffers(offers, selectedSort, locale)
        val grouped = LinkedHashMap<String, MutableList<OfferCardItem>>()
        for (offer in sortedOffers) {
            val key = resolveMerchantGroupKey(offer, locale)
            grouped.getOrPut(key) { ArrayList() }.add(offer)
        }
        val groupComparator =
            when (selectedSort) {
                OfferSortOption.MERCHANT_AZ ->
                    compareBy<OfferMerchantGroup> { it.displayName.lowercase(locale) }
                        .thenBy { it.merchantKey }

                OfferSortOption.EXPIRING_SOONEST,
                OfferSortOption.NEWEST_RECEIVED,
                ->
                    compareByDescending<OfferMerchantGroup> { it.offerCount }
                        .thenBy { it.displayName.lowercase(locale) }
                        .thenBy { it.merchantKey }
            }
        return grouped.entries
            .map { (merchantKey, groupOffers) ->
                val representative = groupOffers.first()
                OfferMerchantGroup(
                    merchantKey = merchantKey,
                    displayName = representative.merchantDisplayName,
                    merchantInitial = representative.merchantInitial,
                    offers = groupOffers,
                    isExpanded = merchantKey !in collapsedMerchantKeys,
                )
            }.sortedWith(groupComparator)
    }

    internal fun applyCollapsedMerchantKeys(
        groups: List<OfferMerchantGroup>,
        collapsedMerchantKeys: Set<String>,
    ): List<OfferMerchantGroup> =
        if (groups.isEmpty()) {
            groups
        } else {
            groups.map { group ->
                val shouldBeExpanded = group.merchantKey !in collapsedMerchantKeys
                if (group.isExpanded == shouldBeExpanded) group else group.copy(isExpanded = shouldBeExpanded)
            }
        }

    private fun sortBrandOptions(
        brands: Collection<OfferBrandOption>,
        locale: Locale,
    ): List<OfferBrandOption> =
        brands.sortedWith(
            compareByDescending<OfferBrandOption> { it.offerCount }
                .thenBy { it.displayName.lowercase(locale) }
                .thenBy { it.normalizedKey },
        )

    private fun computeAvailableBrands(
        baseOffers: List<OfferCardItem>,
        criteria: OffersFilterCriteria,
        fallbackBrands: List<OfferBrandOption>,
        locale: Locale,
    ): List<OfferBrandOption> {
        val trimmedQuery = criteria.query.trim()
        val brandsByKey = LinkedHashMap<String, OfferBrandOption>()
        for (item in baseOffers) {
            if (item.merchantNormalized.isBlank()) continue
            if (criteria.selectedCategory != null && item.category != criteria.selectedCategory) continue
            if (trimmedQuery.isNotEmpty() && !item.matchesQuery(trimmedQuery)) continue
            val existing = brandsByKey[item.merchantNormalized]
            brandsByKey[item.merchantNormalized] =
                if (existing == null) {
                    OfferBrandOption(
                        normalizedKey = item.merchantNormalized,
                        displayName = item.merchantDisplayName,
                        offerCount = 1,
                    )
                } else {
                    existing.copy(offerCount = existing.offerCount + 1)
                }
        }
        val selectedBrandKey = criteria.selectedBrand
        if (selectedBrandKey != null && selectedBrandKey !in brandsByKey) {
            val fallback = fallbackBrands.firstOrNull { it.normalizedKey == selectedBrandKey }
            if (fallback != null) {
                brandsByKey[selectedBrandKey] = fallback.copy(offerCount = 0)
            }
        }
        return sortBrandOptions(brandsByKey.values, locale)
    }

    private fun resolveMerchantGroupKey(
        offer: OfferCardItem,
        locale: Locale,
    ): String =
        offer.merchantNormalized
            .trim()
            .ifBlank { offer.merchantDisplayName.trim().lowercase(locale) }
            .ifBlank { offer.offerId }

    override fun resolveSelectedOffer(
        snapshot: MappedOffersSnapshot,
        selectedOfferId: String?,
    ): OfferCardItem? = selectedOfferId?.let { snapshot.findById(it) }

    internal fun nextClockBoundaryMillis(
        entities: List<ExtractedOfferEntity>,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        var earliestBoundary: Long = Long.MAX_VALUE
        var hasFutureExpiry = false

        for (entity in entities) {
            if (entity.status != ExtractedOfferStatus.ACTIVE && entity.status != ExtractedOfferStatus.USED) {
                continue
            }
            val expiry = entity.expiryEpochMillis ?: continue
            if (expiry <= nowMillis) continue

            hasFutureExpiry = true
            earliestBoundary = minOf(earliestBoundary, expiry)

            val expiringSoonEntry = expiry - EXPIRING_SOON_WINDOW_MILLIS
            if (expiringSoonEntry > nowMillis) {
                earliestBoundary = minOf(earliestBoundary, expiringSoonEntry)
            }
        }

        if (!hasFutureExpiry) return null

        val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val nextMidnightMillis =
            nowDate
                .plusDays(1)
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()
        if (nextMidnightMillis > nowMillis) {
            earliestBoundary = minOf(earliestBoundary, nextMidnightMillis)
        }

        return earliestBoundary.takeIf { it != Long.MAX_VALUE }
    }

    internal fun expiryDateFormatter(locale: Locale): DateTimeFormatter =
        expiryDateFormatters.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofPattern(EXPIRY_DATE_PATTERN, targetLocale)
        }

    internal fun resolveExpiryLabel(
        expiryDisplay: OfferExpiryDisplay,
        resources: Resources? = null,
        locale: Locale = Locale.getDefault(),
    ): String =
        if (resources != null) {
            resolveExpiryLabelWithResources(expiryDisplay, resources, locale)
        } else {
            resolveExpiryLabelFallback(expiryDisplay, locale)
        }

    private fun resolveExpiryLabelWithResources(
        expiryDisplay: OfferExpiryDisplay,
        resources: Resources,
        locale: Locale,
    ): String =
        when (expiryDisplay) {
            OfferExpiryDisplay.NoExpiry -> resources.getString(R.string.offers_expiry_none)
            OfferExpiryDisplay.Expired -> resources.getString(R.string.offers_expiry_expired)
            OfferExpiryDisplay.ExpiresTonight -> resources.getString(R.string.offers_expiry_tonight)
            is OfferExpiryDisplay.DaysLeft ->
                resources.getQuantityString(R.plurals.offers_expiry_days_left, expiryDisplay.days, expiryDisplay.days)
            is OfferExpiryDisplay.OnDate ->
                resources.getString(R.string.offers_expiry_on_date, resolveOnDateFormatted(expiryDisplay, locale))
        }

    private fun resolveExpiryLabelFallback(
        expiryDisplay: OfferExpiryDisplay,
        locale: Locale,
    ): String =
        when (expiryDisplay) {
            OfferExpiryDisplay.NoExpiry -> "No expiry"
            OfferExpiryDisplay.Expired -> "Expired"
            OfferExpiryDisplay.ExpiresTonight -> "Expires tonight"
            is OfferExpiryDisplay.DaysLeft ->
                MessageFormat(FALLBACK_DAYS_LEFT_PATTERN, locale).format(arrayOf(expiryDisplay.days))
            is OfferExpiryDisplay.OnDate -> "Expires ${resolveOnDateFormatted(expiryDisplay, locale)}"
        }

    private fun resolveOnDateFormatted(
        expiryDisplay: OfferExpiryDisplay.OnDate,
        locale: Locale,
    ): String = expiryDisplay.expiryDate?.let { formatExpiryDate(it, locale) } ?: expiryDisplay.formattedDate

    internal fun formatExpiryDate(
        expiryDate: LocalDate,
        locale: Locale,
    ): String = expiryDate.format(expiryDateFormatter(locale))

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun ExtractedOfferEntity.toCardItem(
        nowMillis: Long,
        nowDate: LocalDate,
        zoneId: ZoneId,
        locale: Locale,
        resources: Resources?,
    ): OfferCardItem {
        val expiry = expiryEpochMillis
        val remainingMillis = expiry?.minus(nowMillis)
        val expiryDate =
            if (expiry != null && expiry > nowMillis) {
                Instant.ofEpochMilli(expiry).atZone(zoneId).toLocalDate()
            } else {
                null
            }
        val isExpiringTonight = expiryDate != null && ChronoUnit.DAYS.between(nowDate, expiryDate) <= 0L
        val expiryDisplay =
            when {
                expiry == null -> OfferExpiryDisplay.NoExpiry
                expiryDate == null -> OfferExpiryDisplay.Expired
                else -> buildFutureExpiryDisplay(nowDate = nowDate, expiryDate = expiryDate, locale = locale)
            }
        val expiryLabel = resolveExpiryLabel(expiryDisplay = expiryDisplay, resources = resources, locale = locale)
        val isExpiringSoon =
            remainingMillis != null &&
                remainingMillis > 0L &&
                remainingMillis <= EXPIRING_SOON_WINDOW_MILLIS
        val initial =
            merchantDisplayName
                .trim()
                .firstOrNull { it.isLetterOrDigit() }
                ?.uppercaseChar()
                ?.toString()
                ?: "O"
        return OfferCardItem(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = senderAddress,
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            merchantInitial = initial,
            couponCode = couponCode,
            discountSummary = discountSummary,
            expiryEpochMillis = expiry,
            expiryLabel = expiryLabel,
            isExpiringTonight = isExpiringTonight,
            isExpiringSoon = isExpiringSoon,
            isUsed = status == ExtractedOfferStatus.USED,
            sourceBodyPreview = sourceBodyPreview,
            receivedAtEpochMillis = receivedAtEpochMillis,
            category =
                OfferCategoryClassifier.classify(
                    merchantNormalized = merchantNormalized,
                    merchantDisplayName = merchantDisplayName,
                    discountSummary = discountSummary,
                    sourceBodyPreview = sourceBodyPreview,
                ),
            isBookmarked = false,
            expiryDisplay = expiryDisplay,
            dealUrl =
                OfferDealLinkHelper.resolveDealUrl(
                    persistedDealUrl = dealUrl,
                    sourceBodyPreview = sourceBodyPreview,
                ),
            isExpired = expiry != null && expiry <= nowMillis,
        )
    }

    private fun buildFutureExpiryDisplay(
        nowDate: LocalDate,
        expiryDate: LocalDate,
        locale: Locale,
    ): OfferExpiryDisplay {
        val dayDiff = ChronoUnit.DAYS.between(nowDate, expiryDate)
        return when {
            dayDiff <= 0L -> OfferExpiryDisplay.ExpiresTonight
            dayDiff <= DAYS_LEFT_THRESHOLD -> OfferExpiryDisplay.DaysLeft(dayDiff.toInt())
            else ->
                OfferExpiryDisplay.OnDate(
                    formattedDate = formatExpiryDate(expiryDate, locale),
                    expiryDate = expiryDate,
                )
        }
    }
}

private fun isLiveActiveOffer(
    entity: ExtractedOfferEntity,
    nowMillis: Long,
): Boolean {
    if (entity.status != ExtractedOfferStatus.ACTIVE) return false
    val expiry = entity.expiryEpochMillis
    return expiry == null || expiry > nowMillis
}

private fun recordOfferMetadata(
    item: OfferCardItem,
    brandsByKey: MutableMap<String, OfferBrandOption>,
    categoriesPresent: MutableSet<OfferCategory>,
) {
    if (item.merchantNormalized.isNotBlank()) {
        val existing = brandsByKey[item.merchantNormalized]
        brandsByKey[item.merchantNormalized] =
            if (existing == null) {
                OfferBrandOption(
                    normalizedKey = item.merchantNormalized,
                    displayName = item.merchantDisplayName,
                    offerCount = 1,
                )
            } else {
                existing.copy(offerCount = existing.offerCount + 1)
            }
    }
    categoriesPresent.add(item.category)
}

private fun countSavedOffers(
    snapshot: MappedOffersSnapshot,
    bookmarkedOfferIds: Set<String>,
): Int {
    if (bookmarkedOfferIds.isEmpty()) return 0
    return snapshot.activeItems.count { it.offerId in bookmarkedOfferIds } +
        snapshot.usedItems.count { it.offerId in bookmarkedOfferIds }
}

private fun resolveBaseOffers(
    snapshot: MappedOffersSnapshot,
    selectedFilter: OfferFilterTab,
    bookmarkedOfferIds: Set<String>,
): List<OfferCardItem> =
    when (selectedFilter) {
        OfferFilterTab.ALL_ACTIVE -> snapshot.activeItems
        OfferFilterTab.EXPIRING_SOON -> snapshot.expiringSoonItems
        OfferFilterTab.SAVED ->
            if (bookmarkedOfferIds.isEmpty()) {
                emptyList()
            } else {
                snapshot.activeItems.filter { it.offerId in bookmarkedOfferIds } +
                    snapshot.usedItems.filter { it.offerId in bookmarkedOfferIds }
            }
        OfferFilterTab.USED -> snapshot.usedItems
        OfferFilterTab.EXPIRED -> snapshot.expiredItems
    }

private fun applySecondaryFilters(
    items: List<OfferCardItem>,
    criteria: OffersFilterCriteria,
): List<OfferCardItem> {
    val trimmedQuery = criteria.query.trim()
    if (!criteria.hasSecondaryFilters) return items
    return items.filter { item ->
        (criteria.selectedBrand == null || item.merchantNormalized == criteria.selectedBrand) &&
            (criteria.selectedCategory == null || item.category == criteria.selectedCategory) &&
            (trimmedQuery.isEmpty() || item.matchesQuery(trimmedQuery))
    }
}

private fun resolveFeaturedBanner(
    snapshot: MappedOffersSnapshot,
    criteria: OffersFilterCriteria,
): OfferCardItem? {
    val showBanner =
        criteria.selectedFilter != OfferFilterTab.USED &&
            criteria.selectedFilter != OfferFilterTab.SAVED &&
            criteria.selectedFilter != OfferFilterTab.EXPIRED &&
            !criteria.hasSecondaryFilters
    if (!showBanner) return null
    return snapshot.expiringTonightFeatured?.withBookmarkState(criteria.bookmarkedOfferIds)
}

private fun OfferCardItem.withBookmarkState(bookmarkedOfferIds: Set<String>): OfferCardItem =
    if (offerId in bookmarkedOfferIds) copy(isBookmarked = true) else this

private fun List<OfferCardItem>.withBookmarkStates(bookmarkedOfferIds: Set<String>): List<OfferCardItem> =
    if (bookmarkedOfferIds.isEmpty()) this else map { it.withBookmarkState(bookmarkedOfferIds) }

private fun OfferCardItem.matchesQuery(query: String): Boolean =
    merchantDisplayName.contains(query, ignoreCase = true) ||
        merchantNormalized.contains(query, ignoreCase = true) ||
        (couponCode != null && couponCode.contains(query, ignoreCase = true)) ||
        discountSummary.contains(query, ignoreCase = true)
