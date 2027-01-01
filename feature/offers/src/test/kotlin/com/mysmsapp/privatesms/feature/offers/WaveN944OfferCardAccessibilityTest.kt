package com.mysmsapp.privatesms.feature.offers

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN944OfferCardAccessibilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun offerCardButtons_exposeLabelFirstMerchantContextForActiveAndRestorableUsedOffers() {
        val activeOffer = sampleOffer(offerId = "offer-active", merchant = "Myntra", isUsed = false)
        val usedOffer = sampleOffer(offerId = "offer-used", merchant = "Zomato", isUsed = true)

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(activeOffer, usedOffer),
                            activeCount = 1,
                            usedCount = 1,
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
            .onNodeWithTag(OffersTestTags.markUsedButton("offer-active"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Mark Used")
            .assertContentDescriptionEquals("Mark Used, Myntra")
        composeRule.onNodeWithTag(OffersTestTags.viewSmsButton("offer-active")).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.shareButton("offer-active")).assertDoesNotExist()
        assertCardOverflowActions(offerId = "offer-active", merchant = "Myntra")

        composeRule
            .onNodeWithTag(OffersTestTags.markUsedButton("offer-used"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Restore")
            .assertContentDescriptionEquals("Restore, Zomato")
        assertCardOverflowActions(offerId = "offer-used", merchant = "Zomato")

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    private fun assertCardOverflowActions(
        offerId: String,
        merchant: String,
    ) {
        composeRule
            .onNodeWithTag(OffersTestTags.moreActionsButton(offerId))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("More actions for $merchant offer")
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(OffersTestTags.viewSmsButton(offerId))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("View SMS")
            .assertContentDescriptionEquals("View SMS, $merchant")
        composeRule
            .onNodeWithTag(OffersTestTags.shareButton(offerId))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Share")
            .assertContentDescriptionEquals("Share, $merchant")
            .performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun offerCardButtons_omitContentDescriptionOverrideWhenMerchantNameBlank() {
        val blankMerchantOffer = sampleOffer(offerId = "offer-blank", merchant = "   ", isUsed = false)

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(blankMerchantOffer),
                            activeCount = 1,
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

        val markUsedNode = composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-blank")).fetchSemanticsNode()
        assertNull(markUsedNode.config.getOrNull(SemanticsProperties.ContentDescription))
        composeRule
            .onNodeWithTag(OffersTestTags.moreActionsButton("offer-blank"))
            .assertIsDisplayed()
            .assertContentDescriptionEquals("More actions")
            .performClick()
        composeRule.waitForIdle()

        val viewSmsNode = composeRule.onNodeWithTag(OffersTestTags.viewSmsButton("offer-blank")).fetchSemanticsNode()
        val shareNode = composeRule.onNodeWithTag(OffersTestTags.shareButton("offer-blank")).fetchSemanticsNode()
        assertNull(viewSmsNode.config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(shareNode.config.getOrNull(SemanticsProperties.ContentDescription))

        composeRule
            .onAllNodes(isRoot())
            .fetchSemanticsNodes()
            .forEach { it.assertSubtreeVoiceLabelAndToggleSemantics() }
    }

    private fun sampleOffer(
        offerId: String,
        merchant: String,
        isUsed: Boolean,
    ): OfferCardItem =
        OfferCardItem(
            offerId = offerId,
            sourceSmsId = "sms-$offerId",
            senderAddress = "VM-OFFER-P",
            merchantNormalized = merchant.trim().lowercase(),
            merchantDisplayName = merchant,
            merchantInitial = merchant.trim().firstOrNull()?.uppercase() ?: "?",
            couponCode = "SAVE20",
            discountSummary = "Flat 20% off",
            expiryEpochMillis = 1_764_950_000_000L,
            expiryLabel = "Expires in 2 days",
            isExpiringTonight = false,
            isExpiringSoon = true,
            isUsed = isUsed,
            sourceBodyPreview = "Use SAVE20 to get 20% off.",
            receivedAtEpochMillis = 1_764_928_800_000L,
        )
}
