package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.designsystem.component.RetryDismissErrorBanner
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class OffersLocalizationAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w320dp-h960dp-xhdpi")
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

        renderOffersAt200PercentOn320dp(
            OffersUiState(
                isLoading = false,
                expiringTonightFeatured = featured,
                visibleOffers = listOf(featured),
            ),
        )

        composeRule.onNodeWithTag("offers_expiring_tonight_banner").assertIsDisplayed()
        composeRule.onAllNodesWithText("SWIGGY150").onFirst().assertIsDisplayed()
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
                        RetryDismissErrorBanner(
                            message = "Unable to load saved offers right now.",
                            canRetry = true,
                            onRetry = {},
                            onDismiss = {},
                            retryLabel = stringResource(R.string.offers_error_retry),
                            dismissLabel = stringResource(R.string.offers_error_dismiss),
                            bannerTestTag = OffersTestTags.ERROR_BANNER,
                            retryButtonTestTag = OffersTestTags.ERROR_RETRY_BUTTON,
                            dismissButtonTestTag = OffersTestTags.ERROR_DISMISS_BUTTON,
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
    fun offersTopBar_rendersFullTitleAndSubtitleWithoutTruncationAt200PercentFontScaleOn320dpWidth() {
        val longTitle = "Promotional Offers & Coupons"
        val subtitle = "Offline · Mined from Promotions SMS"

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        OffersTopBar(
                            onBackClick = {},
                            title = longTitle,
                            subtitle = subtitle,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val topBarBounds = composeRule.onNodeWithTag(OffersTestTags.TOP_BAR).assertIsDisplayed().getUnclippedBoundsInRoot()
        val backButtonNode = composeRule.onNodeWithTag(OffersTestTags.BACK_BUTTON)
        backButtonNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val backBounds = backButtonNode.getUnclippedBoundsInRoot()

        val titleNode =
            composeRule
                .onNodeWithText(longTitle)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val subtitleNode =
            composeRule
                .onNodeWithText(subtitle)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))

        val titleLayout = titleNode.fetchTextLayoutResult()
        val subtitleLayout = subtitleNode.fetchTextLayoutResult()

        assertTrue("Expected multi-line title at 200% font scale on 320dp width", titleLayout.lineCount > 1)
        assertFalse("Expected title not to overflow visually", titleLayout.hasVisualOverflow)
        assertFalse("Expected title not to ellipsize", (0 until titleLayout.lineCount).any { titleLayout.isLineEllipsized(it) })

        assertTrue("Expected multi-line subtitle at 200% font scale on 320dp width", subtitleLayout.lineCount > 1)
        assertFalse("Expected subtitle not to overflow visually", subtitleLayout.hasVisualOverflow)
        assertFalse("Expected subtitle not to ellipsize", (0 until subtitleLayout.lineCount).any { subtitleLayout.isLineEllipsized(it) })

        val titleBounds = titleNode.getUnclippedBoundsInRoot()
        val subtitleBounds = subtitleNode.getUnclippedBoundsInRoot()
        assertTrue("Title clipped past top bar right edge", titleBounds.right <= topBarBounds.right)
        assertTrue("Subtitle clipped past top bar right edge", subtitleBounds.right <= topBarBounds.right)
        assertTrue("Title overlaps back button", titleBounds.left >= backBounds.right)
        assertTrue("Subtitle overlaps back button", subtitleBounds.left >= backBounds.right)
    }

    @Test
    fun offersScreen_topBarSubtitleWrapsCleanlyAt200PercentFontScaleOn320dpWidth() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val title = resources.getString(R.string.offers_title)
        val subtitle = resources.getString(R.string.offers_subtitle)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        OffersScreen(
                            state = OffersUiState(isLoading = false),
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

        val topBarBounds = composeRule.onNodeWithTag(OffersTestTags.TOP_BAR).assertIsDisplayed().getUnclippedBoundsInRoot()
        val titleNode =
            composeRule
                .onNodeWithText(title)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val subtitleNode = composeRule.onNodeWithText(subtitle).assertIsDisplayed()

        val titleLayout = titleNode.fetchTextLayoutResult()
        val subtitleLayout = subtitleNode.fetchTextLayoutResult()

        assertEquals("Expected all Offers title characters to be laid out", title.length, titleLayout.getLineEnd(titleLayout.lineCount - 1))
        assertFalse("Expected Offers title not to overflow vertically", titleLayout.didOverflowHeight)
        assertFalse("Expected Offers title not to ellipsize", (0 until titleLayout.lineCount).any { titleLayout.isLineEllipsized(it) })
        assertTrue("Expected Offers subtitle to wrap onto multiple lines", subtitleLayout.lineCount > 1)
        assertEquals(
            "Expected all Offers subtitle characters to be laid out",
            subtitle.length,
            subtitleLayout.getLineEnd(subtitleLayout.lineCount - 1),
        )
        assertFalse("Expected Offers subtitle not to overflow visually", subtitleLayout.hasVisualOverflow)
        assertFalse(
            "Expected Offers subtitle not to ellipsize",
            (0 until subtitleLayout.lineCount).any { subtitleLayout.isLineEllipsized(it) },
        )
        assertTrue(titleNode.getUnclippedBoundsInRoot().right <= topBarBounds.right)
        assertTrue(subtitleNode.getUnclippedBoundsInRoot().right <= topBarBounds.right)
    }

    @Test
    @Config(qualifiers = "w320dp-h960dp-xhdpi")
    fun couponGridCard_wrapsMerchantExpiryDiscountAndCodeWithoutTruncationAt200PercentFontScaleOn320dpWidth() {
        val offer =
            OfferCardItem(
                offerId = "offer-card-reflow",
                sourceSmsId = "sms:42",
                senderAddress = "VM-INSTAMART",
                merchantNormalized = "swiggy instamart",
                merchantDisplayName = "Swiggy Instamart Express",
                merchantInitial = "S",
                couponCode = "FESTIVE2026SAVE150",
                discountSummary = "Flat ₹150 off on grocery orders above ₹499 today",
                expiryEpochMillis = 1_770_000_000_000L,
                expiryLabel = "Expires tonight",
                expiryDisplay = OfferExpiryDisplay.ExpiresTonight,
                isExpiringTonight = true,
                isExpiringSoon = true,
                isUsed = false,
                sourceBodyPreview = "Flat Rs.150 off on Swiggy Instamart Express. Use FESTIVE2026SAVE150.",
                receivedAtEpochMillis = 1_769_990_000_000L,
            )

        renderOffersAt200PercentOn320dp(OffersUiState(isLoading = false, visibleOffers = listOf(offer)))
        assertUnmergedTextsDoNotTruncate(
            listOf(
                "merchant" to offer.merchantDisplayName,
                "expiry" to "Expires tonight",
                "discount" to offer.discountSummary,
                "couponCode" to offer.couponCode!!,
            ),
        )

        composeRule
            .onNodeWithTag(OffersTestTags.bookmarkButton(offer.offerId))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(OffersTestTags.copyPill(offer.offerId))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w320dp-h960dp-xhdpi")
    fun expiringTonightBanner_wrapsAllFieldsWithoutTruncationAt200PercentFontScaleOn320dpWidth() {
        val featured =
            OfferCardItem(
                offerId = "offer-banner-reflow",
                sourceSmsId = "sms:99",
                senderAddress = "VM-SUPERMARKET",
                merchantNormalized = "freshmart superstore",
                merchantDisplayName = "FreshMart Neighborhood Superstore",
                merchantInitial = "F",
                couponCode = "MEGAWEEKEND2026",
                discountSummary = "Get 25% instant savings up to ₹500 on fresh produce and pantry staples",
                expiryEpochMillis = 1_770_000_000_000L,
                expiryLabel = "Expires tonight",
                expiryDisplay = OfferExpiryDisplay.ExpiresTonight,
                isExpiringTonight = true,
                isExpiringSoon = true,
                isUsed = false,
                sourceBodyPreview = "Use MEGAWEEKEND2026 at checkout.",
                receivedAtEpochMillis = 1_769_990_000_000L,
            )

        renderOffersAt200PercentOn320dp(
            OffersUiState(
                isLoading = false,
                expiringTonightFeatured = featured,
                visibleOffers = emptyList(),
            ),
        )
        assertUnmergedTextsDoNotTruncate(
            listOf(
                "bannerMerchant" to featured.merchantDisplayName,
                "bannerExpiry" to "Expires tonight",
                "bannerDiscount" to featured.discountSummary,
                "bannerCode" to featured.couponCode!!,
            ),
        )
    }

    @Test
    @Config(qualifiers = "w320dp-h960dp-xhdpi")
    fun offersFilterRows_wrapWithoutHorizontalScrollAxisRangeAt200PercentFontScaleOn320dpWidth() {
        renderOffersAt200PercentOn320dp(
            OffersUiState(
                isLoading = false,
                expiredCount = 2,
                availableBrands =
                    listOf(
                        OfferBrandOption(normalizedKey = "swiggy", displayName = "Swiggy"),
                        OfferBrandOption(normalizedKey = "zomato", displayName = "Zomato"),
                    ),
                availableCategories = OfferCategory.entries.toList(),
            ),
        )

        composeRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
            .assertCountEquals(0)

        val screenRight =
            composeRule
                .onNodeWithTag(OffersTestTags.SCREEN)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
                .right
        listOf(
            OffersTestTags.FILTER_ALL_ACTIVE,
            OffersTestTags.FILTER_EXPIRING_SOON,
            OffersTestTags.FILTER_SAVED,
            OffersTestTags.FILTER_USED,
            OffersTestTags.FILTER_EXPIRED,
            OffersTestTags.SECONDARY_FILTERS_TOGGLE,
            OffersTestTags.SORT_CHIP,
        ).forEach { tag ->
            val bounds = composeRule.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("Expected chip '$tag' not to clip past 320dp right edge", bounds.right <= screenRight)
        }

        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).performClick()
        composeRule.waitForIdle()

        composeRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
            .assertCountEquals(0)

        listOf(
            OffersTestTags.SORT_CHIP,
            OffersTestTags.BRAND_FILTER_CHIP,
            OffersTestTags.categoryFilterChip(OfferCategory.FOOD_AND_DINING),
            OffersTestTags.categoryFilterChip(OfferCategory.TRAVEL),
        ).forEach { tag ->
            val bounds = composeRule.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("Expected expanded chip '$tag' not to clip past 320dp right edge", bounds.right <= screenRight)
        }
    }

    private fun renderOffersAt200PercentOn320dp(state: OffersUiState) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).height(960.dp)) {
                        OffersScreen(
                            state = state,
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
    }

    private fun assertUnmergedTextsDoNotTruncate(labeledTexts: List<Pair<String, String>>) {
        val gridBounds = composeRule.onNodeWithTag(OffersTestTags.COUPONS_GRID).assertIsDisplayed().getUnclippedBoundsInRoot()
        labeledTexts.forEach { (label, expectedText) ->
            val node = composeRule.onNodeWithText(expectedText, useUnmergedTree = true).assertIsDisplayed()
            val layout = node.fetchTextLayoutResult()
            assertEquals(
                "Expected all $label characters to be laid out at 200% font scale",
                expectedText.length,
                layout.getLineEnd(layout.lineCount - 1),
            )
            assertFalse("Expected $label not to overflow vertically at 200% font scale", layout.didOverflowHeight)
            assertFalse(
                "Expected $label not to ellipsize at 200% font scale",
                (0 until layout.lineCount).any { layout.isLineEllipsized(it) },
            )
            assertTrue("Expected $label not to clip past right edge", node.getUnclippedBoundsInRoot().right <= gridBounds.right)
        }
    }

    private fun SemanticsNodeInteraction.fetchTextLayoutResult(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        assertTrue("Expected GetTextLayoutResult semantics action to succeed", action?.invoke(results) == true)
        assertTrue("Expected non-empty TextLayoutResult list", results.isNotEmpty())
        return results.first()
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
    }

    @Test
    fun shareOfferText_andFilterTabs_useAndroidStringResources() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val shared =
            OfferShareAndReminderHelper.formatShareOfferText(
                merchantDisplayName = "Swiggy",
                discountSummary = "Flat ₹150 off",
                couponCode = "SWIGGY150",
                expiryLabel = "No expiry date",
                resources = resources,
            )
        assertTrue(shared.contains(resources.getString(R.string.offers_share_code_line, "SWIGGY150")))
        OfferFilterTab.entries.forEach { tab ->
            assertTrue(resources.getString(tab.labelRes).isNotBlank())
        }
    }

    @Test
    @Config(qualifiers = "fr-rFR")
    fun resolveOfferExpiryLabel_formatsOnDateUsingComposeLocalLocale() {
        val date = LocalDate.of(2026, 3, 25)
        val offer =
            OfferCardItem(
                offerId = "offer-date-1",
                sourceSmsId = "sms:11",
                senderAddress = "AD-TEST",
                merchantNormalized = "test",
                merchantDisplayName = "Test",
                merchantInitial = "T",
                couponCode = "CODE25",
                discountSummary = "20% off",
                expiryEpochMillis = Instant.parse("2026-03-25T12:00:00Z").toEpochMilli(),
                expiryLabel = "Expires 25 Mar",
                expiryDisplay = OfferExpiryDisplay.OnDate(formattedDate = "25 Mar", expiryDate = date),
                isExpiringTonight = false,
                isExpiringSoon = false,
                isUsed = false,
                sourceBodyPreview = "Use CODE25",
                receivedAtEpochMillis = 1_769_990_000_000L,
            )

        var resolvedFr = ""
        composeRule.setContent {
            MySmsTheme {
                resolvedFr = resolveOfferExpiryLabel(offer)
            }
        }
        composeRule.waitForIdle()

        val expectedDateFr = OffersUiStateMapper.formatExpiryDate(date, Locale.FRANCE)
        assertTrue(
            "Expected Compose LocalLocale (fr-FR) formatted date '$expectedDateFr' in '$resolvedFr'",
            resolvedFr.contains(expectedDateFr),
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
