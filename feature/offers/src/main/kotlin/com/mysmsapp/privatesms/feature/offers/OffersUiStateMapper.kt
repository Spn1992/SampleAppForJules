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
)

internal data class MappedOffersSnapshot(
    val activeItems: List<OfferCardItem>,
    val expiringSoonItems: List<OfferCardItem>,
    val usedItems: List<OfferCardItem>,
    val expiringTonightFeatured: OfferCardItem?,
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
)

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

    fun resolveSelectedOffer(
        snapshot: MappedOffersSnapshot,
        selectedOfferId: String?,
    ): OfferCardItem?
}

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
                query = inputs.query,
                selectedFilter = inputs.selectedFilter,
            )
        return OffersUiState(
            isLoading = false,
            query = filtered.query,
            selectedFilter = filtered.selectedFilter,
            expiringTonightFeatured = filtered.expiringTonightFeatured,
            visibleOffers = filtered.visibleOffers,
            activeCount = snapshot.activeCount,
            expiringSoonCount = snapshot.expiringSoonCount,
            usedCount = snapshot.usedCount,
            selectedOffer = resolveSelectedOffer(snapshot, inputs.selectedOfferId),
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

        for (entity in entities) {
            if (entity.status == ExtractedOfferStatus.USED) {
                usedItems.add(entity.toCardItem(nowMillis = nowMillis, nowDate = nowDate, zoneId = zoneId, locale = locale))
                continue
            }
            if (entity.status != ExtractedOfferStatus.ACTIVE) continue
            val expiry = entity.expiryEpochMillis
            if (expiry != null && expiry <= nowMillis) continue
            val item = entity.toCardItem(nowMillis = nowMillis, nowDate = nowDate, zoneId = zoneId, locale = locale)
            activeItems.add(item)
            if (item.isExpiringSoon) expiringSoonItems.add(item)
            if (expiringTonightFeatured == null && item.isExpiringTonight) expiringTonightFeatured = item
        }

        return MappedOffersSnapshot(
            activeItems = activeItems,
            expiringSoonItems = expiringSoonItems,
            usedItems = usedItems,
            expiringTonightFeatured = expiringTonightFeatured,
        )
    }

    override fun filterSnapshot(
        snapshot: MappedOffersSnapshot,
        query: String,
        selectedFilter: OfferFilterTab,
    ): FilteredOffersSnapshot {
        val baseForFilter =
            when (selectedFilter) {
                OfferFilterTab.ALL_ACTIVE -> snapshot.activeItems
                OfferFilterTab.EXPIRING_SOON -> snapshot.expiringSoonItems
                OfferFilterTab.USED -> snapshot.usedItems
            }

        val trimmedQuery = query.trim()
        val filtered =
            if (trimmedQuery.isEmpty()) {
                baseForFilter
            } else {
                baseForFilter.filter { item -> item.matchesQuery(trimmedQuery) }
            }

        val featuredBanner =
            if (selectedFilter != OfferFilterTab.USED && trimmedQuery.isEmpty()) {
                snapshot.expiringTonightFeatured
            } else {
                null
            }

        val gridOffers =
            if (featuredBanner != null) {
                filtered.filterNot { it.offerId == featuredBanner.offerId }
            } else {
                filtered
            }

        return FilteredOffersSnapshot(
            snapshot = snapshot,
            query = query,
            selectedFilter = selectedFilter,
            expiringTonightFeatured = featuredBanner,
            visibleOffers = gridOffers,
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
        val expiryLabel =
            when {
                expiry == null -> "No expiry"
                expiryDate == null -> "Expired"
                else -> formatFutureExpiryLabel(nowDate = nowDate, expiryDate = expiryDate, locale = locale)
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
        )
    }

    private fun OfferCardItem.matchesQuery(query: String): Boolean =
        merchantDisplayName.contains(query, ignoreCase = true) ||
            merchantNormalized.contains(query, ignoreCase = true) ||
            (couponCode != null && couponCode.contains(query, ignoreCase = true)) ||
            discountSummary.contains(query, ignoreCase = true)
}
