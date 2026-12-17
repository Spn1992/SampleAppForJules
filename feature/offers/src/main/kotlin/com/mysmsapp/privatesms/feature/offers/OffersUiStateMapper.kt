package com.mysmsapp.privatesms.feature.offers

import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal data class OffersFilterInputs(
    val query: String,
    val selectedFilter: OfferFilterTab,
    val selectedOfferId: String?,
    val nowMillis: Long,
    val errorMessage: String?,
    val canRetryLastMutation: Boolean = false,
)

internal object OffersUiStateMapper {
    const val EXPIRING_TONIGHT_WINDOW_MILLIS = 24L * 60L * 60L * 1000L
    const val EXPIRING_SOON_WINDOW_MILLIS = 72L * 60L * 60L * 1000L
    private const val DAYS_LEFT_THRESHOLD = 5L

    fun map(
        entities: List<ExtractedOfferEntity>,
        inputs: OffersFilterInputs,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): OffersUiState {
        val nowMillis = inputs.nowMillis
        val nonDismissed = entities.filter { it.status != ExtractedOfferStatus.DISMISSED }
        val activeItems =
            nonDismissed
                .filter { entity ->
                    val expiry = entity.expiryEpochMillis
                    entity.status == ExtractedOfferStatus.ACTIVE &&
                        (expiry == null || expiry > nowMillis)
                }.map { it.toCardItem(nowMillis = nowMillis, zoneId = zoneId, locale = locale) }
        val expiringSoonItems = activeItems.filter { it.isExpiringSoon }
        val usedItems =
            nonDismissed
                .filter { it.status == ExtractedOfferStatus.USED }
                .map { it.toCardItem(nowMillis = nowMillis, zoneId = zoneId, locale = locale) }

        val baseForFilter =
            when (inputs.selectedFilter) {
                OfferFilterTab.ALL_ACTIVE -> activeItems
                OfferFilterTab.EXPIRING_SOON -> expiringSoonItems
                OfferFilterTab.USED -> usedItems
            }

        val trimmedQuery = inputs.query.trim()
        val filtered =
            if (trimmedQuery.isEmpty()) {
                baseForFilter
            } else {
                baseForFilter.filter { item -> item.matchesQuery(trimmedQuery) }
            }

        val featuredBanner =
            if (inputs.selectedFilter != OfferFilterTab.USED && trimmedQuery.isEmpty()) {
                activeItems.firstOrNull { it.isExpiringTonight }
            } else {
                null
            }

        val gridOffers =
            if (featuredBanner != null) {
                filtered.filterNot { it.offerId == featuredBanner.offerId }
            } else {
                filtered
            }

        val allVisibleLookup = (activeItems + usedItems).associateBy { it.offerId }
        val selectedOffer = inputs.selectedOfferId?.let { allVisibleLookup[it] }

        return OffersUiState(
            isLoading = false,
            query = inputs.query,
            selectedFilter = inputs.selectedFilter,
            expiringTonightFeatured = featuredBanner,
            visibleOffers = gridOffers,
            activeCount = activeItems.size,
            expiringSoonCount = expiringSoonItems.size,
            usedCount = usedItems.size,
            selectedOffer = selectedOffer,
            errorMessage = inputs.errorMessage,
            canRetryLastMutation = inputs.canRetryLastMutation,
            hasLoadError = false,
        )
    }

    internal fun isExpiringTonight(
        expiryEpochMillis: Long?,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (expiryEpochMillis == null || expiryEpochMillis <= nowMillis) return false
        return localDayDifference(expiryEpochMillis, nowMillis, zoneId) <= 0L
    }

    internal fun formatExpiryLabel(
        expiryEpochMillis: Long?,
        nowMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (expiryEpochMillis == null) return "No expiry"
        if (expiryEpochMillis <= nowMillis) return "Expired"
        val dayDiff = localDayDifference(expiryEpochMillis, nowMillis, zoneId)
        return when {
            dayDiff <= 0L -> "Expires tonight"
            dayDiff == 1L -> "1 day left"
            dayDiff <= DAYS_LEFT_THRESHOLD -> "$dayDiff days left"
            else -> {
                val expiryDate = Instant.ofEpochMilli(expiryEpochMillis).atZone(zoneId).toLocalDate()
                "Expires ${expiryDate.format(DateTimeFormatter.ofPattern("d MMM", locale))}"
            }
        }
    }

    private fun localDayDifference(
        expiryEpochMillis: Long,
        nowMillis: Long,
        zoneId: ZoneId,
    ): Long {
        val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val expiryDate = Instant.ofEpochMilli(expiryEpochMillis).atZone(zoneId).toLocalDate()
        return ChronoUnit.DAYS.between(nowDate, expiryDate)
    }

    private fun ExtractedOfferEntity.toCardItem(
        nowMillis: Long,
        zoneId: ZoneId,
        locale: Locale,
    ): OfferCardItem {
        val expiry = expiryEpochMillis
        val remainingMillis = expiry?.minus(nowMillis)
        val isExpiringTonight = isExpiringTonight(expiry, nowMillis, zoneId)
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
            expiryLabel = formatExpiryLabel(expiry, nowMillis, locale, zoneId),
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
