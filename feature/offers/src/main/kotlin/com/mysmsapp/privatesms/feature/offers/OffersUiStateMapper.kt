package com.mysmsapp.privatesms.feature.offers

import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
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
    val bookmarkedOfferIds: Set<String> = emptySet(),
)

internal data class MappedOffersSnapshot(
    val activeItems: List<OfferCardItem>,
    val expiringSoonItems: List<OfferCardItem>,
    val usedItems: List<OfferCardItem>,
    val expiringTonightFeatured: OfferCardItem?,
    val availableBrands: List<OfferBrandOption> = emptyList(),
    val availableCategories: List<OfferCategory> = emptyList(),
) {
    val activeCount: Int
        get() = activeItems.size

    val expiringSoonCount: Int
        get() = expiringSoonItems.size

    val usedCount: Int
        get() = usedItems.size

    fun findById(offerId: String): OfferCardItem? =
        activeItems.firstOrNull { it.offerId == offerId }
            ?: usedItems.firstOrNull { it.offerId == offerId }
}

internal data class FilteredOffersSnapshot(
    val snapshot: MappedOffersSnapshot,
    val query: String,
    val selectedFilter: OfferFilterTab,
    val expiringTonightFeatured: OfferCardItem?,
    val visibleOffers: List<OfferCardItem>,
    val selectedBrand: String? = null,
    val selectedCategory: OfferCategory? = null,
    val savedCount: Int = 0,
)

internal data class OffersFilterCriteria(
    val query: String,
    val selectedFilter: OfferFilterTab,
    val selectedBrand: String? = null,
    val selectedCategory: OfferCategory? = null,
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
    private val expiryDateFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()

    fun map(
        entities: List<ExtractedOfferEntity>,
        inputs: OffersFilterInputs,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): OffersUiState {
        val snapshot =
            mapEntities(
                entities = entities,
                nowMillis = inputs.nowMillis,
                zoneId = zoneId,
                locale = locale,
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
            availableBrands = snapshot.availableBrands,
            availableCategories = snapshot.availableCategories,
            expiringTonightFeatured = filtered.expiringTonightFeatured,
            visibleOffers = filtered.visibleOffers,
            activeCount = snapshot.activeCount,
            expiringSoonCount = snapshot.expiringSoonCount,
            savedCount = filtered.savedCount,
            usedCount = snapshot.usedCount,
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
    ): MappedOffersSnapshot {
        val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val activeItems = ArrayList<OfferCardItem>()
        val expiringSoonItems = ArrayList<OfferCardItem>()
        val usedItems = ArrayList<OfferCardItem>()
        var expiringTonightFeatured: OfferCardItem? = null
        val brandsByKey = LinkedHashMap<String, OfferBrandOption>()
        val categoriesPresent = LinkedHashSet<OfferCategory>()

        for (entity in entities) {
            if (entity.status == ExtractedOfferStatus.USED) {
                val item = entity.toCardItem(nowMillis = nowMillis, nowDate = nowDate, zoneId = zoneId, locale = locale)
                usedItems.add(item)
                recordOfferMetadata(item, brandsByKey, categoriesPresent)
                continue
            }
            if (!isLiveActiveOffer(entity, nowMillis)) continue
            val item = entity.toCardItem(nowMillis = nowMillis, nowDate = nowDate, zoneId = zoneId, locale = locale)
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
            availableBrands = brandsByKey.values.sortedBy { it.displayName.lowercase(locale) },
            availableCategories = OfferCategory.entries.filter { it in categoriesPresent },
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
        val savedCount = countSavedOffers(snapshot, criteria.bookmarkedOfferIds)
        val baseForFilter = resolveBaseOffers(snapshot, criteria.selectedFilter, criteria.bookmarkedOfferIds)
        val filtered =
            applySecondaryFilters(baseForFilter, criteria)
                .withBookmarkStates(criteria.bookmarkedOfferIds)
        val featuredBanner = resolveFeaturedBanner(snapshot, criteria)
        val gridOffers =
            if (featuredBanner != null) {
                filtered.filterNot { it.offerId == featuredBanner.offerId }
            } else {
                filtered
            }
        return FilteredOffersSnapshot(
            snapshot = snapshot,
            query = criteria.query,
            selectedFilter = criteria.selectedFilter,
            expiringTonightFeatured = featuredBanner,
            visibleOffers = gridOffers,
            selectedBrand = criteria.selectedBrand,
            selectedCategory = criteria.selectedCategory,
            savedCount = savedCount,
        )
    }

    override fun resolveSelectedOffer(
        snapshot: MappedOffersSnapshot,
        selectedOfferId: String?,
    ): OfferCardItem? = selectedOfferId?.let { snapshot.findById(it) }

    internal fun expiryDateFormatter(locale: Locale): DateTimeFormatter =
        expiryDateFormatters.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofPattern(EXPIRY_DATE_PATTERN, targetLocale)
        }

    internal fun isExpiringTonight(
        expiryEpochMillis: Long?,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (expiryEpochMillis == null || expiryEpochMillis <= nowMillis) return false
        val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val expiryDate = Instant.ofEpochMilli(expiryEpochMillis).atZone(zoneId).toLocalDate()
        return ChronoUnit.DAYS.between(nowDate, expiryDate) <= 0L
    }

    internal fun formatExpiryLabel(
        expiryEpochMillis: Long?,
        nowMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (expiryEpochMillis == null) return "No expiry"
        if (expiryEpochMillis <= nowMillis) return "Expired"
        val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val expiryDate = Instant.ofEpochMilli(expiryEpochMillis).atZone(zoneId).toLocalDate()
        return formatFutureExpiryLabel(nowDate = nowDate, expiryDate = expiryDate, locale = locale)
    }

    private fun formatFutureExpiryLabel(
        nowDate: LocalDate,
        expiryDate: LocalDate,
        locale: Locale,
    ): String {
        val dayDiff = ChronoUnit.DAYS.between(nowDate, expiryDate)
        return when {
            dayDiff <= 0L -> "Expires tonight"
            dayDiff == 1L -> "1 day left"
            dayDiff <= DAYS_LEFT_THRESHOLD -> "$dayDiff days left"
            else -> "Expires ${expiryDate.format(expiryDateFormatter(locale))}"
        }
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun ExtractedOfferEntity.toCardItem(
        nowMillis: Long,
        nowDate: LocalDate,
        zoneId: ZoneId,
        locale: Locale,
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
        val expiryLabel =
            when (expiryDisplay) {
                OfferExpiryDisplay.NoExpiry -> "No expiry"
                OfferExpiryDisplay.Expired -> "Expired"
                OfferExpiryDisplay.ExpiresTonight -> "Expires tonight"
                is OfferExpiryDisplay.DaysLeft ->
                    if (expiryDisplay.days == 1) "1 day left" else "${expiryDisplay.days} days left"
                is OfferExpiryDisplay.OnDate -> "Expires ${expiryDisplay.formattedDate}"
            }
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
            else -> OfferExpiryDisplay.OnDate(expiryDate.format(expiryDateFormatter(locale)))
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
    if (item.merchantNormalized.isNotBlank() && item.merchantNormalized !in brandsByKey) {
        brandsByKey[item.merchantNormalized] =
            OfferBrandOption(
                normalizedKey = item.merchantNormalized,
                displayName = item.merchantDisplayName,
            )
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
