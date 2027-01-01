package com.mysmsapp.privatesms.feature.offers

import androidx.compose.foundation.lazy.grid.LazyGridScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.lang.reflect.Proxy

class OffersGridContentTypeTest {
    private data class RecordedGridSlot(
        val key: Any?,
        val contentType: Any?,
    )

    @Suppress("UNCHECKED_CAST")
    private fun createRecordingLazyGridScope(slots: MutableList<RecordedGridSlot>): LazyGridScope =
        Proxy.newProxyInstance(
            LazyGridScope::class.java.classLoader,
            arrayOf(LazyGridScope::class.java),
        ) { _, method, args ->
            when (method.name) {
                "item" -> {
                    val key = args?.getOrNull(0)
                    val contentType = args?.getOrNull(2)
                    slots.add(RecordedGridSlot(key = key, contentType = contentType))
                }
                "items" -> {
                    val count = (args?.getOrNull(0) as? Int) ?: 0
                    val keyFn = args?.getOrNull(1) as? ((Int) -> Any)
                    val contentTypeFn = args?.getOrNull(3) as? ((Int) -> Any?)
                    repeat(count) { index ->
                        slots.add(
                            RecordedGridSlot(
                                key = keyFn?.invoke(index),
                                contentType = contentTypeFn?.invoke(index),
                            ),
                        )
                    }
                }
            }
            Unit
        } as LazyGridScope

    private fun sampleOffer(id: String): OfferCardItem =
        OfferCardItem(
            offerId = id,
            sourceSmsId = "sms-$id",
            senderAddress = "AD-SHOP",
            merchantNormalized = "shop",
            merchantDisplayName = "Shop",
            merchantInitial = "S",
            couponCode = "SAVE20",
            discountSummary = "20% off",
            expiryEpochMillis = null,
            expiryLabel = "Expires tonight",
            isExpiringTonight = true,
            isExpiringSoon = true,
            isUsed = false,
            sourceBodyPreview = "Use SAVE20",
            receivedAtEpochMillis = 1_700_000_000_000L,
        )

    @Test
    fun offersGridItems_emitNonNullLayoutMatchedContentTypes() {
        val slots = mutableListOf<RecordedGridSlot>()
        val scope = createRecordingLazyGridScope(slots)
        val featured = sampleOffer("feat-1")
        val offers = listOf(sampleOffer("offer-1"), sampleOffer("offer-2"))

        scope.offersGridItems(
            featuredOffer = featured,
            visibleOffers = offers,
            featuredBannerContent = {},
            sectionHeaderContent = {},
            couponCardContent = { _, _ -> },
        )

        slots.forEach { slot ->
            assertNotNull("Expected non-null contentType for key=${slot.key}", slot.contentType)
        }

        assertEquals(
            listOf(
                RecordedGridSlot("featured_feat-1", OffersGridContentType.FEATURED_EXPIRING_BANNER),
                RecordedGridSlot("section_header", OffersGridContentType.SECTION_HEADER),
                RecordedGridSlot("offer-1", OffersGridContentType.COUPON_CARD),
                RecordedGridSlot("offer-2", OffersGridContentType.COUPON_CARD),
            ),
            slots,
        )
    }

    @Test
    fun offersGridItems_byMerchantEmitsMerchantHeadersAndOnlyExpandedCards() {
        val slots = mutableListOf<RecordedGridSlot>()
        val scope = createRecordingLazyGridScope(slots)
        val offer1 = sampleOffer("offer-1")
        val offer2 = sampleOffer("offer-2")
        val offer3 = sampleOffer("offer-3")
        val groups =
            listOf(
                OfferMerchantGroup(
                    merchantKey = "swiggy",
                    displayName = "Swiggy",
                    merchantInitial = "S",
                    offers = listOf(offer1, offer2),
                    isExpanded = true,
                ),
                OfferMerchantGroup(
                    merchantKey = "amazon",
                    displayName = "Amazon",
                    merchantInitial = "A",
                    offers = listOf(offer3),
                    isExpanded = false,
                ),
            )

        scope.offersGridItems(
            featuredOffer = null,
            visibleOffers = listOf(offer1, offer2, offer3),
            viewMode = OffersViewMode.BY_MERCHANT,
            merchantGroups = groups,
            featuredBannerContent = {},
            sectionHeaderContent = {},
            merchantHeaderContent = { _, _ -> },
            couponCardContent = { _, _ -> },
        )

        assertEquals(
            listOf(
                RecordedGridSlot("section_header", OffersGridContentType.SECTION_HEADER),
                RecordedGridSlot("merchant_header_swiggy", OffersGridContentType.MERCHANT_HEADER),
                RecordedGridSlot("offer-1", OffersGridContentType.COUPON_CARD),
                RecordedGridSlot("offer-2", OffersGridContentType.COUPON_CARD),
                RecordedGridSlot("merchant_header_amazon", OffersGridContentType.MERCHANT_HEADER),
            ),
            slots,
        )
    }

    @Test
    fun offersGridItems_byMerchantHidesFeaturedBannerWhenFeaturedOfferIsPresent() {
        val slots = mutableListOf<RecordedGridSlot>()
        val scope = createRecordingLazyGridScope(slots)
        val featured = sampleOffer("feat-1")
        val offer2 = sampleOffer("offer-2")
        val groups =
            listOf(
                OfferMerchantGroup(
                    merchantKey = "shop",
                    displayName = "Shop",
                    merchantInitial = "S",
                    offers = listOf(featured, offer2),
                    isExpanded = true,
                ),
            )

        scope.offersGridItems(
            featuredOffer = featured,
            visibleOffers = listOf(offer2),
            viewMode = OffersViewMode.BY_MERCHANT,
            merchantGroups = groups,
            featuredBannerContent = {},
            sectionHeaderContent = {},
            merchantHeaderContent = { _, _ -> },
            couponCardContent = { _, _ -> },
        )

        assertEquals(
            listOf(
                RecordedGridSlot("section_header", OffersGridContentType.SECTION_HEADER),
                RecordedGridSlot("merchant_header_shop", OffersGridContentType.MERCHANT_HEADER),
                RecordedGridSlot("feat-1", OffersGridContentType.COUPON_CARD),
                RecordedGridSlot("offer-2", OffersGridContentType.COUPON_CARD),
            ),
            slots,
        )
    }

    @Test
    fun offersGridItems_emitsScrollableHeaderSlotsBeforeFeaturedAndSectionHeader() {
        val slots = mutableListOf<RecordedGridSlot>()
        val scope = createRecordingLazyGridScope(slots)
        val featured = sampleOffer("feat-1")
        val offer1 = sampleOffer("offer-1")

        scope.offersGridItems(
            featuredOffer = featured,
            visibleOffers = listOf(offer1),
            searchHeaderContent = {},
            primaryFiltersContent = {},
            secondaryFiltersContent = {},
            errorBannerContent = {},
            featuredBannerContent = {},
            sectionHeaderContent = {},
            couponCardContent = { _, _ -> },
        )

        slots.forEach { slot ->
            assertNotNull("Expected non-null contentType for key=${slot.key}", slot.contentType)
        }

        assertEquals(
            listOf(
                RecordedGridSlot("search_bar", OffersGridContentType.SEARCH_BAR),
                RecordedGridSlot("primary_filters", OffersGridContentType.PRIMARY_FILTERS),
                RecordedGridSlot("secondary_filters", OffersGridContentType.SECONDARY_FILTERS),
                RecordedGridSlot("error_banner", OffersGridContentType.ERROR_BANNER),
                RecordedGridSlot("featured_feat-1", OffersGridContentType.FEATURED_EXPIRING_BANNER),
                RecordedGridSlot("section_header", OffersGridContentType.SECTION_HEADER),
                RecordedGridSlot("offer-1", OffersGridContentType.COUPON_CARD),
            ),
            slots,
        )
    }
}
