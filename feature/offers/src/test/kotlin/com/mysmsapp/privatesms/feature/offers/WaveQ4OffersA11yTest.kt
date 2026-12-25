package com.mysmsapp.privatesms.feature.offers

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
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
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(OffersTestTags.ERROR_BANNER)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            ).assertIsDisplayed()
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

    @Test
    fun couponGridCard_defaultFontScale_decouplesCardBodyAndBookmarkAsSemanticSiblings() {
        assertCouponGridCardSiblingSemantics(fontScale = 1.0f)
    }

    @Test
    fun couponGridCard_largeFontScale_decouplesCardBodyAndBookmarkAsSemanticSiblings() {
        assertCouponGridCardSiblingSemantics(fontScale = 1.5f)
    }

    private fun assertCouponGridCardSiblingSemantics(fontScale: Float) {
        val sampleOffer = sampleSiblingOffer()
        val selectedOfferIds = mutableListOf<String>()
        val bookmarkedOfferIds = mutableListOf<String>()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                MySmsTheme {
                    OffersScreen(
                        state =
                            OffersUiState(
                                isLoading = false,
                                visibleOffers = listOf(sampleOffer),
                                activeCount = 1,
                            ),
                        onBackClick = {},
                        onQueryChange = {},
                        onSelectFilter = {},
                        onSelectOffer = { id -> id?.let(selectedOfferIds::add) },
                        onCopyCode = {},
                        onMarkAsUsed = {},
                        onMarkAsActive = {},
                        onDismissOffer = {},
                        onOpenSourceSms = { _, _ -> },
                        onToggleBookmark = { id -> bookmarkedOfferIds += id },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())
        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())

        val cardNode = composeRule.onNodeWithTag(OffersTestTags.couponCard(sampleOffer.offerId))
        val bookmarkNode = composeRule.onNodeWithTag(OffersTestTags.bookmarkButton(sampleOffer.offerId))

        cardNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        bookmarkNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        cardNode.performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(sampleOffer.offerId), selectedOfferIds)
        assertEquals(emptyList<String>(), bookmarkedOfferIds)

        bookmarkNode.performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(sampleOffer.offerId), selectedOfferIds)
        assertEquals(listOf(sampleOffer.offerId), bookmarkedOfferIds)
    }

    private fun sampleSiblingOffer(): OfferCardItem =
        OfferCardItem(
            offerId = "offer-sibling-1",
            sourceSmsId = "sms-sibling-1",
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

    private fun assertNoNestedInteractiveNodes(root: SemanticsNode) {
        fun SemanticsNode.isInteractive(): Boolean = SemanticsActions.OnClick in config || SemanticsProperties.ToggleableState in config

        fun walk(
            node: SemanticsNode,
            interactiveAncestor: SemanticsNode?,
        ) {
            val currentIsInteractive = node.isInteractive()
            if (currentIsInteractive && interactiveAncestor != null) {
                fail(
                    "Nested interactive semantics node ${node.config} found inside ancestor ${interactiveAncestor.config}",
                )
            }
            val nextAncestor = if (currentIsInteractive) node else interactiveAncestor
            node.children.forEach { child -> walk(child, nextAncestor) }
        }

        walk(root, interactiveAncestor = null)
    }
}
