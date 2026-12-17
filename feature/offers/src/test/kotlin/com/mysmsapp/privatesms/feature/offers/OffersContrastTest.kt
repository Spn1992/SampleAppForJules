package com.mysmsapp.privatesms.feature.offers

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OffersContrastTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleFeaturedOffer =
        OfferCardItem(
            offerId = "offer-swiggy",
            sourceSmsId = "sms:1",
            senderAddress = "VM-SWIGGY-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            merchantInitial = "S",
            couponCode = "SWIGGY150",
            discountSummary = "Flat ₹150 off",
            expiryEpochMillis = 1_770_000_000_000L,
            expiryLabel = "Expires tonight",
            isExpiringTonight = true,
            isExpiringSoon = true,
            isUsed = false,
            sourceBodyPreview = "Flat Rs.150 off on Swiggy. Use SWIGGY150.",
            receivedAtEpochMillis = 1_769_990_000_000L,
        )

    private val sampleCardOffer =
        OfferCardItem(
            offerId = "offer-myntra",
            sourceSmsId = "sms:2",
            senderAddress = "AD-MYNTRA-P",
            merchantNormalized = "myntra",
            merchantDisplayName = "Myntra",
            merchantInitial = "M",
            couponCode = "MYNTRA20",
            discountSummary = "20% off up to ₹400",
            expiryEpochMillis = 1_770_200_000_000L,
            expiryLabel = "Expires in 2 days",
            isExpiringTonight = false,
            isExpiringSoon = true,
            isUsed = false,
            sourceBodyPreview = "20% off on Myntra. Use MYNTRA20.",
            receivedAtEpochMillis = 1_769_990_000_000L,
        )

    @Test
    fun expiringTonightBanner_andCouponBorders_meetWcagAAInLightTheme() {
        verifyOffersContrastForTheme(ThemePreference.LIGHT)
    }

    @Test
    fun expiringTonightBanner_andCouponBorders_meetWcagAAInDarkTheme() {
        verifyOffersContrastForTheme(ThemePreference.DARK)
    }

    @Test
    fun expiringTonightBanner_andCouponBorders_meetWcagAAInAmoledTheme() {
        verifyOffersContrastForTheme(ThemePreference.AMOLED)
    }

    private fun verifyOffersContrastForTheme(preference: ThemePreference) {
        var scheme: ColorScheme? = null
        var extended: PrivateSmsExtendedColors? = null

        composeRule.setContent {
            MySmsTheme(themePreference = preference) {
                scheme = MaterialTheme.colorScheme
                extended = LocalPrivateSmsExtendedColors.current
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            expiringTonightFeatured = sampleFeaturedOffer,
                            visibleOffers = listOf(sampleCardOffer),
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.EXPIRING_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.couponCard(sampleCardOffer.offerId)).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.copyPill(sampleCardOffer.offerId)).assertIsDisplayed()

        val colors = requireNotNull(scheme)
        val ext = requireNotNull(extended)
        assertExpiringBannerContrast(preference, colors, ext)
        assertCouponCardAndPillContrast(preference, colors)
    }

    private fun assertExpiringBannerContrast(
        preference: ThemePreference,
        colors: ColorScheme,
        ext: PrivateSmsExtendedColors,
    ) {
        assertContrastAtLeast(
            label = "$preference ExpiringTonightBanner onTertiaryContainer on tertiaryContainer",
            foreground = colors.onTertiaryContainer,
            background = colors.tertiaryContainer,
            minRatio = 4.5,
        )
        assertContrastAtLeast(
            label = "$preference ExpiringTonightBanner tertiary border vs tertiaryContainer",
            foreground = colors.tertiary,
            background = colors.tertiaryContainer,
            minRatio = 3.0,
        )
        assertContrastAtLeast(
            label = "$preference ExpiringTonightBanner expiry badge onTertiary on tertiary",
            foreground = colors.onTertiary,
            background = colors.tertiary,
            minRatio = 4.5,
        )
        assertContrastAtLeast(
            label = "$preference ExpiringTonightBanner CTA button vs tertiaryContainer",
            foreground = ext.primaryAction.container,
            background = colors.tertiaryContainer,
            minRatio = 3.0,
        )
        assertContrastAtLeast(
            label = "$preference ExpiringTonightBanner CTA text on CTA container",
            foreground = ext.primaryAction.content,
            background = ext.primaryAction.container,
            minRatio = 4.5,
        )
    }

    private fun assertCouponCardAndPillContrast(
        preference: ThemePreference,
        colors: ColorScheme,
    ) {
        val pillBg = colors.secondaryContainer.copy(alpha = 0.45f).compositeOver(colors.surfaceContainerLowest)
        assertContrastAtLeast(
            label = "$preference DashedCouponCodePill primary border vs pill background",
            foreground = colors.primary,
            background = pillBg,
            minRatio = 3.0,
        )
        assertContrastAtLeast(
            label = "$preference DashedCouponCodePill primary border vs card surface",
            foreground = colors.primary,
            background = colors.surfaceContainerLowest,
            minRatio = 3.0,
        )
        assertContrastAtLeast(
            label = "$preference DashedCouponCodePill code text vs pill background",
            foreground = colors.primary,
            background = pillBg,
            minRatio = 4.5,
        )
        assertContrastAtLeast(
            label = "$preference outline border vs surfaceContainerLowest",
            foreground = colors.outline,
            background = colors.surfaceContainerLowest,
            minRatio = 3.0,
        )
        assertContrastAtLeast(
            label = "$preference outline border vs surface",
            foreground = colors.outline,
            background = colors.surface,
            minRatio = 3.0,
        )
    }

    private fun assertContrastAtLeast(
        label: String,
        foreground: Color,
        background: Color,
        minRatio: Double,
    ) {
        val ratio = contrastRatio(foreground, background)
        assertTrue("$label contrast was ${"%.2f".format(ratio)}, expected >= $minRatio", ratio >= minRatio)
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = foreground.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }
}
