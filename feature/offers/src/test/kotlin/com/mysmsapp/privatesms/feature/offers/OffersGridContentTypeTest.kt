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
}
