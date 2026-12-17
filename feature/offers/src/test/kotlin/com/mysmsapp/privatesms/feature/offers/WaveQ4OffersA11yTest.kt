package com.mysmsapp.privatesms.feature.offers

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveQ4OffersA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun offersScreen_exposesHeadingOnTopBar_persistentSearchLabel_andAssertiveErrorBanner() {
        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            errorMessage = "Unable to refresh offers right now.",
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

        composeRule
            .onNodeWithText("Offers")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Search offers")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.ERROR_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }

    @Test
    fun offersScreen_loadingState_exposesPoliteLiveRegionPlaceholder() {
        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state = OffersUiState(isLoading = true),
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

        composeRule
            .onNodeWithText("Loading offers...")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun offerDetailSheet_exposesHeadingSemanticsOnMerchantAndOriginalSmsTitles() {
        val sampleOffer =
            OfferCardItem(
                offerId = "offer-1",
                sourceSmsId = "sms-1",
                senderAddress = "VM-SWIGGY-P",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                merchantInitial = "S",
                couponCode = "SWIGGY150",
                discountSummary = "Flat ₹150 off",
                expiryEpochMillis = 1_764_950_000_000L,
                expiryLabel = "Expires tonight",
                isExpiringTonight = true,
                isExpiringSoon = true,
                isUsed = false,
                sourceBodyPreview = "Use code SWIGGY150 for Rs.150 off.",
                receivedAtEpochMillis = 1_764_928_800_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                OfferDetailSheet(
                    offer = sampleOffer,
                    onDismissSheet = {},
                    onCopyCode = {},
                    onOpenSourceSms = {},
                    onToggleUsed = {},
                    onDismissOffer = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Swiggy")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Original SMS")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }
}
