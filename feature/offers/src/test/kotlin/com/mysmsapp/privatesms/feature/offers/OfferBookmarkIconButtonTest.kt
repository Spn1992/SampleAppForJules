package com.mysmsapp.privatesms.feature.offers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OfferBookmarkIconButtonTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun offerBookmarkIconButton_updatesContentDescriptionPreservesTouchTargetAndHandlesClicks() {
        var isBookmarked by mutableStateOf(false)
        var toggleCount = 0

        composeRule.setContent {
            MySmsTheme {
                OfferBookmarkIconButton(
                    isBookmarked = isBookmarked,
                    merchantDisplayName = "Swiggy",
                    onToggleBookmark = {
                        toggleCount++
                        isBookmarked = !isBookmarked
                    },
                    modifier = Modifier.testTag(STANDALONE_BOOKMARK_TAG),
                )
            }
        }
        composeRule.waitForIdle()

        val buttonNode = composeRule.onNodeWithTag(STANDALONE_BOOKMARK_TAG)
        buttonNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("Bookmark Swiggy offer")

        buttonNode.performClick()
        composeRule.waitForIdle()

        assertEquals(1, toggleCount)
        buttonNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Remove Swiggy offer bookmark")

        buttonNode.performClick()
        composeRule.waitForIdle()

        assertEquals(2, toggleCount)
        buttonNode.assertContentDescriptionEquals("Bookmark Swiggy offer")
    }

    @Test
    fun offerBookmarkIconButton_withCustomIconSize_preservesMinimumTouchTarget() {
        var clicked = false

        composeRule.setContent {
            MySmsTheme {
                OfferBookmarkIconButton(
                    isBookmarked = true,
                    merchantDisplayName = "Zomato",
                    onToggleBookmark = { clicked = true },
                    modifier = Modifier.testTag(STANDALONE_BOOKMARK_TAG),
                    iconSize = 20.dp,
                )
            }
        }
        composeRule.waitForIdle()

        val buttonNode = composeRule.onNodeWithTag(STANDALONE_BOOKMARK_TAG)
        buttonNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("Remove Zomato offer bookmark")

        buttonNode.performClick()
        composeRule.waitForIdle()

        assertEquals(true, clicked)
    }

    @Test
    fun offerDetailSheet_bookmarkButton_exposesTalkBackDescriptionsTouchTargetAndClickHandling() {
        var isBookmarked by mutableStateOf(false)
        var toggleCount = 0

        composeRule.setContent {
            MySmsTheme {
                OfferDetailSheet(
                    offer = sampleOffer(isBookmarked = isBookmarked),
                    onDismissSheet = {},
                    onCopyCode = {},
                    onOpenSourceSms = {},
                    onToggleUsed = {},
                    onDismissOffer = {},
                    onToggleBookmark = {
                        toggleCount++
                        isBookmarked = !isBookmarked
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val sheetBookmarkNode = composeRule.onNodeWithTag(OffersTestTags.SHEET_BOOKMARK_BUTTON)
        sheetBookmarkNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("Bookmark Swiggy offer")

        sheetBookmarkNode.performClick()
        composeRule.waitForIdle()

        assertEquals(1, toggleCount)
        sheetBookmarkNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Remove Swiggy offer bookmark")
    }

    private fun sampleOffer(isBookmarked: Boolean): OfferCardItem =
        OfferCardItem(
            offerId = "offer-bookmark-1",
            sourceSmsId = "sms-bookmark-1",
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
            isBookmarked = isBookmarked,
            sourceBodyPreview = "Use code SWIGGY150 for Rs.150 off.",
            receivedAtEpochMillis = 1_764_928_800_000L,
        )

    private companion object {
        const val STANDALONE_BOOKMARK_TAG = "test_offer_bookmark_button"
    }
}
