package com.mysmsapp.privatesms.feature.offers

import android.app.Application
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OfferDealLinksTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val anchorNowMillis = 1_765_886_400_000L

    @Test
    fun dealLinkHelper_extractsValidHttpHttpsAndWwwUrls_andRejectsUnsafeSchemes() {
        assertEquals(
            "https://www.swiggy.com/offers?code=SAVE150",
            OfferDealLinkHelper.extractFirstDealUrl(
                "Flat Rs.150 off! Order now at https://www.swiggy.com/offers?code=SAVE150.",
            ),
        )
        assertEquals(
            "http://deals.myntra.com/sale",
            OfferDealLinkHelper.extractFirstDealUrl("Shop at (http://deals.myntra.com/sale)!"),
        )
        assertEquals(
            "https://www.zomato.com/gold",
            OfferDealLinkHelper.extractFirstDealUrl("Visit www.zomato.com/gold, valid tonight."),
        )

        assertNull(OfferDealLinkHelper.normalizeSafeDealUrl("javascript:alert(1)"))
        assertNull(OfferDealLinkHelper.normalizeSafeDealUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertNull(OfferDealLinkHelper.normalizeSafeDealUrl("file:///etc/passwd"))
        assertNull(OfferDealLinkHelper.normalizeSafeDealUrl("tel:+919820144120"))
        assertNull(OfferDealLinkHelper.normalizeSafeDealUrl("sms:1909"))
        assertNull(OfferDealLinkHelper.normalizeSafeDealUrl("https://localhost/admin"))
        assertNull(OfferDealLinkHelper.extractFirstDealUrl("Use code SAVE20 on your next order"))
    }

    @Test
    fun dealLinkHelper_prefersPersistedDealUrl_andFallsBackToSourceBodyPreview() {
        assertEquals(
            "https://persisted.example.com/deal",
            OfferDealLinkHelper.resolveDealUrl(
                persistedDealUrl = "https://persisted.example.com/deal",
                sourceBodyPreview = "Visit https://fallback.example.com/other",
            ),
        )
        assertEquals(
            "https://fallback.example.com/other",
            OfferDealLinkHelper.resolveDealUrl(
                persistedDealUrl = null,
                sourceBodyPreview = "Visit https://fallback.example.com/other today!",
            ),
        )
        assertEquals(
            "https://fallback.example.com/other",
            OfferDealLinkHelper.resolveDealUrl(
                persistedDealUrl = "javascript:alert(1)",
                sourceBodyPreview = "Visit https://fallback.example.com/other today!",
            ),
        )
    }

    @Test
    fun mapper_populatesDealUrlFromPersistedColumnOrFallbackPreview() {
        val persistedEntity =
            sampleEntity(
                offerId = "offer-persisted",
                sourceBodyPreview = "Flat 20% off with MYNTRA20",
                dealUrl = "https://www.myntra.com/sale",
            )
        val fallbackEntity =
            sampleEntity(
                offerId = "offer-fallback",
                sourceBodyPreview = "Flat Rs.150 off! Tap https://swiggy.com/deals/150 to claim.",
                dealUrl = null,
            )

        val state =
            OffersUiStateMapper.map(
                entities = listOf(persistedEntity, fallbackEntity),
                inputs = OffersFilterInputs("", OfferFilterTab.ALL_ACTIVE, null, anchorNowMillis, null),
                zoneId = ZoneOffset.UTC,
                locale = Locale.US,
            )

        val byId = state.visibleOffers.associateBy { it.offerId }
        assertEquals("https://www.myntra.com/sale", byId["offer-persisted"]?.dealUrl)
        assertEquals("https://swiggy.com/deals/150", byId["offer-fallback"]?.dealUrl)
    }

    @Test
    fun detailSheet_withDealUrlAndCouponCode_confirmsFullUrlBeforeOpening_andSupportsCopyAndOpen() {
        val dealUrl = "https://www.swiggy.com/deals/flat-150"
        val offer =
            sampleOffer(
                offerId = "offer-deal-copy",
                merchantDisplayName = "Swiggy",
                couponCode = "SWIGGY150",
                sourceBodyPreview = "Use SWIGGY150 at $dealUrl before midnight.",
                dealUrl = dealUrl,
            )
        val copiedCodes = mutableListOf<String>()
        val shadowApp = Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>())
        shadowApp.clearNextStartedActivities()

        setDetailSheetContent(offer = offer, onCopyCode = { copiedCodes.add(it) })

        val openDealButton = composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON)
        openDealButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Copy code & open deal").assertIsDisplayed()
        assertOpenDealButtonLabelInName(
            expectedVisibleLabel = "Copy code & open deal",
            expectedMerchant = "Swiggy",
        )

        // Tapping opens confirmation dialog and MUST NOT auto-launch ACTION_VIEW
        openDealButton.performClick()
        composeRule.waitForIdle()
        assertNull("Link must never auto-open before confirmation", shadowApp.nextStartedActivity)
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_URL).assertIsDisplayed()
        composeRule.onNodeWithText(dealUrl).assertIsDisplayed()

        // Cancel dismisses dialog without launching or copying
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_CANCEL).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertDoesNotExist()
        assertNull(shadowApp.nextStartedActivity)
        assertEquals(emptyList<String>(), copiedCodes)

        // Confirm "Copy code & open" copies coupon code and launches ACTION_VIEW
        openDealButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_OPEN).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("SWIGGY150"), copiedCodes)
        val launchedIntent = shadowApp.nextStartedActivity
        assertNotNull("Expected ACTION_VIEW intent after user confirmation", launchedIntent)
        assertEquals(Intent.ACTION_VIEW, launchedIntent.action)
        assertEquals(dealUrl, launchedIntent.dataString)
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertDoesNotExist()

        // Open only launches ACTION_VIEW without copying code again
        openDealButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_OPEN_ONLY).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("SWIGGY150"), copiedCodes)
        val openOnlyIntent = shadowApp.nextStartedActivity
        assertNotNull(openOnlyIntent)
        assertEquals(Intent.ACTION_VIEW, openOnlyIntent.action)
        assertEquals(dealUrl, openOnlyIntent.dataString)
    }

    @Test
    fun detailSheet_withDealUrlWithoutCouponCode_showsOpenDealLink_andConfirmsBeforeLaunching() {
        val dealUrl = "https://www.amazon.in/great-indian-sale"
        val offer =
            sampleOffer(
                offerId = "offer-deal-no-code",
                merchantDisplayName = "Amazon",
                couponCode = null,
                sourceBodyPreview = "Big savings at $dealUrl",
                dealUrl = dealUrl,
            )
        val shadowApp = Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>())
        shadowApp.clearNextStartedActivities()

        setDetailSheetContent(offer = offer)

        val openDealButton = composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON)
        openDealButton.assertIsDisplayed()
        composeRule.onNodeWithText("Open deal link").assertIsDisplayed()
        assertOpenDealButtonLabelInName(
            expectedVisibleLabel = "Open deal link",
            expectedMerchant = "Amazon",
        )

        openDealButton.performClick()
        composeRule.waitForIdle()

        assertNull(shadowApp.nextStartedActivity)
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_OPEN_ONLY).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_OPEN).performClick()
        composeRule.waitForIdle()

        val launchedIntent = shadowApp.nextStartedActivity
        assertNotNull(launchedIntent)
        assertEquals(Intent.ACTION_VIEW, launchedIntent.action)
        assertEquals(dealUrl, launchedIntent.dataString)
    }

    @Test
    fun detailSheet_withoutDealUrl_hidesOpenDealButton() {
        val offer =
            sampleOffer(
                offerId = "offer-no-link",
                merchantDisplayName = "Zomato",
                couponCode = "ZOMATO125",
                sourceBodyPreview = "Use ZOMATO125 on your next food order.",
                dealUrl = null,
            )

        setDetailSheetContent(offer = offer)

        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON).assertDoesNotExist()
    }

    private fun assertOpenDealButtonLabelInName(
        expectedVisibleLabel: String,
        expectedMerchant: String,
    ) {
        val accessibleName =
            composeRule
                .onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON)
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue(
            "Accessible name '$accessibleName' must start with visible label '$expectedVisibleLabel' (WCAG 2.5.3)",
            accessibleName.startsWith(expectedVisibleLabel),
        )
        assertTrue(
            "Accessible name '$accessibleName' must contain merchant name '$expectedMerchant'",
            accessibleName.contains(expectedMerchant),
        )
    }

    private fun setDetailSheetContent(
        offer: OfferCardItem,
        onCopyCode: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    OffersScreen(
                        state =
                            OffersUiState(
                                isLoading = false,
                                visibleOffers = listOf(offer),
                                activeCount = 1,
                                selectedOffer = offer,
                            ),
                        onBackClick = {},
                        onQueryChange = {},
                        onSelectFilter = {},
                        onSelectOffer = {},
                        onCopyCode = onCopyCode,
                        onMarkAsUsed = {},
                        onMarkAsActive = {},
                        onDismissOffer = {},
                        onOpenSourceSms = { _, _ -> },
                        nowEpochMillisProvider = { anchorNowMillis },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun sampleEntity(
        offerId: String,
        sourceBodyPreview: String,
        dealUrl: String?,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = "sms:$offerId",
            senderAddress = "VM-PROMO-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            couponCode = "SAVE150",
            discountSummary = "Flat Rs.150 OFF",
            expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
            confidence = 0.96f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = sourceBodyPreview,
            receivedAtEpochMillis = anchorNowMillis - 3_600_000L,
            createdAtEpochMillis = anchorNowMillis,
            updatedAtEpochMillis = anchorNowMillis,
            dealUrl = dealUrl,
        )

    private fun sampleOffer(
        offerId: String,
        merchantDisplayName: String,
        couponCode: String?,
        sourceBodyPreview: String,
        dealUrl: String?,
    ): OfferCardItem =
        OfferCardItem(
            offerId = offerId,
            sourceSmsId = "sms:$offerId",
            senderAddress = "VM-PROMO-P",
            merchantNormalized = merchantDisplayName.lowercase(Locale.US),
            merchantDisplayName = merchantDisplayName,
            merchantInitial = merchantDisplayName.first().uppercase(),
            couponCode = couponCode,
            discountSummary = "Flat Rs.150 OFF",
            expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
            expiryLabel = "2 days left",
            isExpiringTonight = false,
            isExpiringSoon = true,
            isUsed = false,
            sourceBodyPreview = sourceBodyPreview,
            receivedAtEpochMillis = anchorNowMillis - 3_600_000L,
            dealUrl = dealUrl,
        )
}
