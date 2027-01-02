package com.mysmsapp.privatesms.feature.offers

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1367OffersCardOverflowAndTieredSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun couponGridCard_footerRendersSingleRow_andOverflowMenuTriggersViewSmsAndShare() {
        val swiggy = sampleOffer(offerId = "offer-swiggy", merchant = "Swiggy", couponCode = "SWIGGY150")
        val zomato = sampleOffer(offerId = "offer-zomato", merchant = "Zomato", couponCode = "ZOMATO100")
        var openedSmsId: String? = null
        var sharedOfferId: String? = null
        var capturedView: View? = null

        composeRule.setContent {
            MySmsTheme {
                capturedView = LocalView.current
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(swiggy, zomato),
                            activeCount = 2,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { smsId, _ -> openedSmsId = smsId },
                    onShareOffer = { offer -> sharedOfferId = offer.offerId },
                )
            }
        }
        composeRule.waitForIdle()

        val markBounds = composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-swiggy")).getUnclippedBoundsInRoot()
        val moreNode = composeRule.onNodeWithTag(OffersTestTags.moreActionsButton("offer-swiggy"))
        moreNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        val moreBounds = moreNode.getUnclippedBoundsInRoot()

        assertTrue("Expected single-row footer without wrapping", abs(markBounds.top.value - moreBounds.top.value) < 24f)
        assertTrue("Expected Mark Used to sit left of More button", markBounds.right <= moreBounds.left + 1.dp)

        capturedView?.let { captureViewPng(it, "/tmp/offers_grid_n1367.png") }

        moreNode.performClick()
        composeRule.waitForIdle()
        moreNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag(OffersTestTags.viewSmsButton("offer-swiggy")).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("sms-offer-swiggy", openedSmsId)
        moreNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

        moreNode.performClick()
        composeRule.waitForIdle()
        moreNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag(OffersTestTags.shareButton("offer-swiggy")).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("offer-swiggy", sharedOfferId)
        moreNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi")
    fun couponGridCard_reflowsFooterCleanlyAt200PercentFontScaleOn320dpWidth() {
        val offer = sampleOffer(offerId = "offer-scale", merchant = "Myntra", couponCode = "MYNTRA20")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        OffersScreen(
                            state =
                                OffersUiState(
                                    isLoading = false,
                                    visibleOffers = listOf(offer),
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
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OffersTestTags.COUPONS_GRID)
            .performScrollToNode(hasTestTag(OffersTestTags.markUsedButton("offer-scale")))
        composeRule.waitForIdle()

        val markNode = composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-scale"))
        val moreNode = composeRule.onNodeWithTag(OffersTestTags.moreActionsButton("offer-scale"))

        markNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        moreNode.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        assertTrue(markBoundsWithin(markNode.getUnclippedBoundsInRoot().right.value, 320f))
        assertTrue(markBoundsWithin(moreNode.getUnclippedBoundsInRoot().right.value, 320f))
    }

    @Test
    fun offerDetailSheet_rendersThreeTiersWithDividerAndErrorStyledDestructiveActions() {
        val offer = sampleOffer(offerId = "offer-tiered", merchant = "Swiggy", couponCode = "SWIGGY150")
        var scheme: ColorScheme? = null

        composeRule.setContent {
            MySmsTheme {
                scheme = MaterialTheme.colorScheme
                OfferDetailSheet(
                    offer = offer,
                    onDismissSheet = {},
                    onCopyCode = {},
                    onOpenSourceSms = {},
                    onToggleUsed = {},
                    onDismissOffer = {},
                    canScheduleReminder = true,
                )
            }
        }
        composeRule.waitForIdle()

        assertTieredSheetOrdering()

        val dialogDecorView = requireNotNull(ShadowDialog.getLatestDialog()?.window?.decorView)
        val bitmap = captureViewPng(dialogDecorView, "/tmp/offers_detail_sheet_n1367.png")
        val errorArgb = requireNotNull(scheme).error.toArgb()
        assertTrue(
            "Expected Dismiss button to render with error color border/text",
            nodeContainsColor(bitmap, "offer_sheet_dismiss", errorArgb),
        )
        assertTrue(
            "Expected Unsubscribe button to render with error color border/text",
            nodeContainsColor(bitmap, OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON, errorArgb),
        )
    }

    private fun assertTieredSheetOrdering() {
        val openDealBounds = buttonBounds(OffersTestTags.SHEET_OPEN_DEAL_BUTTON)
        val viewSmsBounds = buttonBounds("offer_sheet_view_source_sms")
        val remindBounds = buttonBounds(OffersTestTags.SHEET_REMIND_BUTTON)
        val shareBounds = buttonBounds(OffersTestTags.SHEET_SHARE_BUTTON)
        val markBounds = buttonBounds("offer_sheet_mark_used")
        val dividerBounds = composeRule.onNodeWithTag(OffersTestTags.SHEET_DESTRUCTIVE_DIVIDER).getUnclippedBoundsInRoot()
        val unsubBounds = buttonBounds(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON)
        val dismissBounds = buttonBounds("offer_sheet_dismiss")

        assertTrue(openDealBounds.bottom <= viewSmsBounds.top + 1.dp)
        assertTrue(viewSmsBounds.bottom <= remindBounds.top + 1.dp)
        assertTrue(remindBounds.bottom <= shareBounds.top + 1.dp)
        assertTrue(shareBounds.bottom <= dividerBounds.top + 1.dp)
        assertTrue(markBounds.bottom <= dividerBounds.top + 1.dp)
        assertTrue(dividerBounds.bottom <= unsubBounds.top + 1.dp)
        assertTrue(dividerBounds.bottom <= dismissBounds.top + 1.dp)
    }

    private fun buttonBounds(tag: String) =
        composeRule
            .onNodeWithTag(tag)
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi")
    fun offerDetailSheet_withoutDealUrl_keepsTieredActionsAccessibleAt200PercentFontScale() {
        val offer = sampleOffer(offerId = "offer-no-deal", merchant = "Zomato", couponCode = "ZOMATO50", dealUrl = null)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    OfferDetailSheet(
                        offer = offer,
                        onDismissSheet = {},
                        onCopyCode = {},
                        onOpenSourceSms = {},
                        onToggleUsed = {},
                        onDismissOffer = {},
                        canScheduleReminder = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON).assertDoesNotExist()
        composeRule
            .onNodeWithTag("offer_sheet_view_source_sms")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(OffersTestTags.SHEET_SHARE_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_DESTRUCTIVE_DIVIDER).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON,
            ).performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("offer_sheet_dismiss")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    private fun markBoundsWithin(
        actualRight: Float,
        maxRight: Float,
    ): Boolean = actualRight <= maxRight

    private fun captureViewPng(
        view: View,
        outputPath: String,
    ): Bitmap {
        val width = view.width.coerceAtLeast(1)
        val height = view.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        view.draw(canvas)
        FileOutputStream(File(outputPath)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return bitmap
    }

    private fun nodeContainsColor(
        bitmap: Bitmap,
        testTag: String,
        targetArgb: Int,
    ): Boolean {
        val rect = composeRule.onNodeWithTag(testTag).fetchSemanticsNode().boundsInWindow
        val left = rect.left.toInt().coerceIn(0, bitmap.width - 1)
        val right = rect.right.toInt().coerceIn(left, bitmap.width - 1)
        val top = rect.top.toInt().coerceIn(0, bitmap.height - 1)
        val bottom = rect.bottom.toInt().coerceIn(top, bitmap.height - 1)
        val targetR = (targetArgb shr 16) and 0xFF
        val targetG = (targetArgb shr 8) and 0xFF
        val targetB = targetArgb and 0xFF
        for (y in top..bottom step 2) {
            for (x in left..right step 2) {
                val pixel = bitmap.getPixel(x, y)
                val dr = abs(((pixel shr 16) and 0xFF) - targetR)
                val dg = abs(((pixel shr 8) and 0xFF) - targetG)
                val db = abs((pixel and 0xFF) - targetB)
                if (dr <= 18 && dg <= 18 && db <= 18) {
                    return true
                }
            }
        }
        return false
    }

    private fun sampleOffer(
        offerId: String,
        merchant: String,
        couponCode: String,
        dealUrl: String? = "https://www.swiggy.com/deals/150",
    ): OfferCardItem =
        OfferCardItem(
            offerId = offerId,
            sourceSmsId = "sms-$offerId",
            senderAddress = "VM-${merchant.uppercase()}-P",
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            merchantInitial = merchant.first().uppercase(),
            couponCode = couponCode,
            discountSummary = "Flat ₹150 OFF",
            expiryEpochMillis = 1_765_950_000_000L,
            expiryLabel = "2 days left",
            isExpiringTonight = false,
            isExpiringSoon = true,
            isUsed = false,
            sourceBodyPreview = "Use $couponCode on $merchant.",
            receivedAtEpochMillis = 1_765_900_000_000L,
            dealUrl = dealUrl,
        )
}
