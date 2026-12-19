package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OffersLocalizationAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun expiringTonightBanner_stacksCleanlyAt200PercentFontScaleOn320dpWidth() {
        val featured =
            OfferCardItem(
                offerId = "offer-1",
                sourceSmsId = "sms:1",
                senderAddress = "VM-SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                merchantInitial = "S",
                couponCode = "SWIGGY150",
                discountSummary = "Flat ₹150 off on orders above ₹499",
                expiryEpochMillis = 1_770_000_000_000L,
                expiryLabel = "Expires tonight",
                expiryDisplay = OfferExpiryDisplay.ExpiresTonight,
                isExpiringTonight = true,
                isExpiringSoon = true,
                isUsed = false,
                sourceBodyPreview = "Flat Rs.150 off on Swiggy. Use SWIGGY150.",
                receivedAtEpochMillis = 1_769_990_000_000L,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        OffersScreen(
                            state =
                                OffersUiState(
                                    isLoading = false,
                                    expiringTonightFeatured = featured,
                                    visibleOffers = listOf(featured),
                                ),
                            onBackClick = {},
                            onQueryChange = {},
                            onSelectFilter = {},
                            onCopyCode = {},
                            onSelectOffer = {},
                            onMarkAsUsed = {},
                            onMarkAsActive = {},
                            onDismissOffer = {},
                            onOpenSourceSms = { _, _ -> },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("offers_expiring_tonight_banner").assertIsDisplayed()
        composeRule.onNodeWithText("SWIGGY150").assertIsDisplayed()
    }

    @Test
    fun resolveOfferExpiryLabel_usesPluralResourceForDaysLeft() {
        val oneDayOffer =
            OfferCardItem(
                offerId = "offer-1d",
                sourceSmsId = "sms:1",
                senderAddress = "AD-TEST",
                merchantNormalized = "test",
                merchantDisplayName = "Test",
                merchantInitial = "T",
                couponCode = "TEST1",
                discountSummary = "10% off",
                expiryEpochMillis = 1_770_000_000_000L,
                expiryLabel = "fallback",
                expiryDisplay = OfferExpiryDisplay.DaysLeft(1),
                isExpiringTonight = false,
                isExpiringSoon = true,
                isUsed = false,
                sourceBodyPreview = "Use TEST1",
                receivedAtEpochMillis = 1_769_990_000_000L,
            )
        val threeDaysOffer = oneDayOffer.copy(offerId = "offer-3d", expiryDisplay = OfferExpiryDisplay.DaysLeft(3))

        var oneDayResolved = ""
        var threeDaysResolved = ""
        composeRule.setContent {
            MySmsTheme {
                oneDayResolved = resolveOfferExpiryLabel(oneDayOffer)
                threeDaysResolved = resolveOfferExpiryLabel(threeDaysOffer)
            }
        }
        composeRule.waitForIdle()

        assertEquals("1 day left", oneDayResolved)
        assertEquals("3 days left", threeDaysResolved)
        assertTrue(oneDayResolved != threeDaysResolved)
    }

    @Test
    fun offersErrorBanner_flowsRetryAndDismissCleanlyAt200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(240.dp)) {
                        OffersErrorBanner(
                            message = "Unable to load saved offers right now.",
                            canRetry = true,
                            onRetry = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        val bannerNode = composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertIsDisplayed()
        val retryNode = composeRule.onNodeWithTag(OffersTestTags.ERROR_RETRY_BUTTON).assertIsDisplayed()
        val dismissNode = composeRule.onNodeWithTag(OffersTestTags.ERROR_DISMISS_BUTTON).assertIsDisplayed()

        val bannerBounds = bannerNode.getUnclippedBoundsInRoot()
        val retryBounds = retryNode.getUnclippedBoundsInRoot()
        val dismissBounds = dismissNode.getUnclippedBoundsInRoot()

        assertTrue(retryBounds.right <= bannerBounds.right)
        assertTrue(dismissBounds.right <= bannerBounds.right)
    }

    @Test
    fun mapper_usesAndroidPluralResourceForSingularAndPluralDaysLeft() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val nowMillis = Instant.parse("2026-03-01T10:00:00Z").toEpochMilli()
        val oneDayExpiryMillis = Instant.parse("2026-03-02T18:00:00Z").toEpochMilli()
        val threeDaysExpiryMillis = Instant.parse("2026-03-04T18:00:00Z").toEpochMilli()

        val entities =
            listOf(
                sampleOfferEntity("offer-1d", "sms:1", "OneBrand", oneDayExpiryMillis, nowMillis - 10_000L),
                sampleOfferEntity("offer-3d", "sms:2", "ThreeBrand", threeDaysExpiryMillis, nowMillis - 5_000L),
            )

        val state =
            OffersUiStateMapper.map(
                entities = entities,
                inputs = OffersFilterInputs("", OfferFilterTab.ALL_ACTIVE, null, nowMillis, null),
                zoneId = ZoneOffset.UTC,
                locale = Locale.US,
                resources = resources,
            )

        val oneDayItem = state.visibleOffers.first { it.offerId == "offer-1d" }
        val threeDaysItem = state.visibleOffers.first { it.offerId == "offer-3d" }
        assertEquals(OfferExpiryDisplay.DaysLeft(1), oneDayItem.expiryDisplay)
        assertEquals(OfferExpiryDisplay.DaysLeft(3), threeDaysItem.expiryDisplay)
        assertEquals("1 day left", oneDayItem.expiryLabel)
        assertEquals("3 days left", threeDaysItem.expiryLabel)
        assertEquals(
            "1 day left",
            OffersUiStateMapper.formatExpiryLabel(oneDayExpiryMillis, nowMillis, Locale.US, ZoneOffset.UTC, resources),
        )
        assertEquals(
            "3 days left",
            OffersUiStateMapper.formatExpiryLabel(threeDaysExpiryMillis, nowMillis, Locale.US, ZoneOffset.UTC, resources),
        )
    }

    private fun sampleOfferEntity(
        offerId: String,
        sourceSmsId: String,
        merchantDisplayName: String,
        expiryEpochMillis: Long,
        timestampMillis: Long,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "AD-${merchantDisplayName.uppercase(Locale.US)}",
            merchantNormalized = merchantDisplayName.lowercase(Locale.US),
            merchantDisplayName = merchantDisplayName,
            couponCode = "CODE1",
            discountSummary = "10% off",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.9f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "Use CODE1",
            receivedAtEpochMillis = timestampMillis,
            createdAtEpochMillis = timestampMillis,
            updatedAtEpochMillis = timestampMillis,
        )
}
