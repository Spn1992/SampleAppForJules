package com.mysmsapp.privatesms.feature.offers

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
