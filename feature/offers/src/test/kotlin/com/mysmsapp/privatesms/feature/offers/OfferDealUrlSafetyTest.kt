package com.mysmsapp.privatesms.feature.offers

import android.app.Application
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OfferDealUrlSafetyTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val anchorNowMillis = 1_765_886_400_000L

    @Test
    fun assessDealUrl_cleanHttpsMerchantUrls_returnCleanAssessmentAndDecodedDisplayUrl() {
        val swiggy = OfferDealLinkHelper.assessDealUrl("https://www.swiggy.com/deals/flat%20150?code=SAVE150")
        assertNotNull(swiggy)
        requireNotNull(swiggy)
        assertEquals("https://www.swiggy.com/deals/flat%20150?code=SAVE150", swiggy.normalizedUrl)
        assertEquals("https://www.swiggy.com/deals/flat 150?code=SAVE150", swiggy.displayUrl)
        assertEquals("www.swiggy.com", swiggy.destinationHost)
        assertTrue(swiggy.riskSignals.isEmpty())
        assertEquals(OfferDealUrlRiskLevel.CLEAN, swiggy.riskLevel)
        assertFalse(swiggy.isHighRisk)
        assertFalse(swiggy.hasWarnings)

        val wwwUrl = OfferDealLinkHelper.assessDealUrl("www.zomato.com/gold")
        assertNotNull(wwwUrl)
        requireNotNull(wwwUrl)
        assertEquals("https://www.zomato.com/gold", wwwUrl.normalizedUrl)
        assertEquals("www.zomato.com", wwwUrl.destinationHost)
        assertEquals(OfferDealUrlRiskLevel.CLEAN, wwwUrl.riskLevel)

        val atInPathAndQuery =
            OfferDealLinkHelper.assessDealUrl("https://example.com/profile/@alice?email=a@b.com")
        assertNotNull(atInPathAndQuery)
        requireNotNull(atInPathAndQuery)
        assertEquals("example.com", atInPathAndQuery.destinationHost)
        assertTrue(atInPathAndQuery.riskSignals.isEmpty())

        val similarNotShortener = OfferDealLinkHelper.assessDealUrl("https://notbit.ly/offers")
        assertNotNull(similarNotShortener)
        requireNotNull(similarNotShortener)
        assertTrue(similarNotShortener.riskSignals.isEmpty())

        val apkOnlyInQuery = OfferDealLinkHelper.assessDealUrl("https://deals.example.com/help?file=test.apk")
        assertNotNull(apkOnlyInQuery)
        requireNotNull(apkOnlyInQuery)
        assertTrue(apkOnlyInQuery.riskSignals.isEmpty())
    }

    @Test
    fun assessDealUrl_rejectsMalformedAndNonHttpUrls() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val rejectedInputs =
            listOf(
                null,
                "",
                "   ",
                "javascript:alert(1)",
                "intent://scan/#Intent;scheme=zxing;end",
                "file:///etc/passwd",
                "tel:+919820144120",
                "sms:1909",
                "ftp://deals.example.com/sale",
                "https://localhost/admin",
                "https://example.com/path#|",
                "https://bad host.com/deal",
                "https://user@/path",
                "https://",
                "https://.com/deal",
                "https://a..b.com/deal",
                "https://[::1/bad",
                "https://deals.example.com/100%off",
            )

        for (candidate in rejectedInputs) {
            assertNull("Expected assessDealUrl to reject '$candidate'", OfferDealLinkHelper.assessDealUrl(candidate))
            assertNull(
                "Expected normalizeSafeDealUrl to reject '$candidate'",
                OfferDealLinkHelper.normalizeSafeDealUrl(candidate),
            )
            if (candidate != null) {
                assertNull(
                    "Expected createDealUrlIntent to reject '$candidate'",
                    OfferDealLinkHelper.createDealUrlIntent(context, candidate),
                )
                assertFalse(
                    "Expected launchDealUrlIntent to reject '$candidate'",
                    OfferDealLinkHelper.launchDealUrlIntent(context, candidate),
                )
            }
        }
    }

    @Test
    fun assessDealUrl_detectsAllSevenRiskSignalsAndExtractsTrueDestinationHost() {
        val insecureHttp = requireNotNull(OfferDealLinkHelper.assessDealUrl("http://deals.myntra.com/sale"))
        assertEquals("deals.myntra.com", insecureHttp.destinationHost)
        assertEquals(listOf(OfferDealUrlRiskSignal.INSECURE_HTTP), insecureHttp.riskSignals)
        assertEquals(OfferDealUrlRiskLevel.MEDIUM, insecureHttp.riskLevel)
        assertFalse(insecureHttp.isHighRisk)

        val shortener = requireNotNull(OfferDealLinkHelper.assessDealUrl("https://bit.ly/3xyz"))
        assertEquals("bit.ly", shortener.destinationHost)
        assertEquals(listOf(OfferDealUrlRiskSignal.URL_SHORTENER), shortener.riskSignals)
        assertEquals(OfferDealUrlRiskLevel.MEDIUM, shortener.riskLevel)

        val wwwUpperShortener = requireNotNull(OfferDealLinkHelper.assessDealUrl("HTTPS://WWW.BIT.LY/test"))
        assertEquals("www.bit.ly", wwwUpperShortener.destinationHost)
        assertTrue(OfferDealUrlRiskSignal.URL_SHORTENER in wwwUpperShortener.riskSignals)

        val subdomainShortener = requireNotNull(OfferDealLinkHelper.assessDealUrl("https://go.tinyurl.com/promo"))
        assertTrue(OfferDealUrlRiskSignal.URL_SHORTENER in subdomainShortener.riskSignals)

        val userinfoSpoof = requireNotNull(OfferDealLinkHelper.assessDealUrl("https://sbi.co.in@evil.example/kyc"))
        assertEquals("evil.example", userinfoSpoof.destinationHost)
        assertEquals(listOf(OfferDealUrlRiskSignal.USERINFO_SPOOF), userinfoSpoof.riskSignals)
        assertEquals(OfferDealUrlRiskLevel.HIGH, userinfoSpoof.riskLevel)
        assertTrue(userinfoSpoof.isHighRisk)

        val ipv4 = requireNotNull(OfferDealLinkHelper.assessDealUrl("https://192.168.1.5:8443/promo"))
        assertEquals("192.168.1.5", ipv4.destinationHost)
        assertEquals(listOf(OfferDealUrlRiskSignal.IP_HOST), ipv4.riskSignals)
        assertEquals(OfferDealUrlRiskLevel.HIGH, ipv4.riskLevel)

        val ipv6 = requireNotNull(OfferDealLinkHelper.assessDealUrl("https://[::1]/app.apk"))
        assertEquals("[::1]", ipv6.destinationHost)
        assertTrue(OfferDealUrlRiskSignal.IP_HOST in ipv6.riskSignals)
        assertTrue(OfferDealUrlRiskSignal.APK_DOWNLOAD in ipv6.riskSignals)
        assertEquals(OfferDealUrlRiskLevel.HIGH, ipv6.riskLevel)

        val punycode = requireNotNull(OfferDealLinkHelper.assessDealUrl("https://xn--pple-43d.com/login"))
        assertEquals("xn--pple-43d.com", punycode.destinationHost)
        assertEquals(listOf(OfferDealUrlRiskSignal.PUNYCODE_HOST), punycode.riskSignals)
        assertEquals(OfferDealUrlRiskLevel.HIGH, punycode.riskLevel)

        val homoglyph = requireNotNull(OfferDealLinkHelper.assessDealUrl("https://\u0430\u0440\u0440\u04CF\u0435.com/login"))
        assertEquals("\u0430\u0440\u0440\u04CF\u0435.com", homoglyph.destinationHost)
        assertEquals(listOf(OfferDealUrlRiskSignal.HOMOGLYPH_HOST), homoglyph.riskSignals)
        assertEquals(OfferDealUrlRiskLevel.HIGH, homoglyph.riskLevel)

        val apkDownload =
            requireNotNull(OfferDealLinkHelper.assessDealUrl("https://deals.example.com/OfferApp.APK?dl=1#top"))
        assertEquals("deals.example.com", apkDownload.destinationHost)
        assertEquals(listOf(OfferDealUrlRiskSignal.APK_DOWNLOAD), apkDownload.riskSignals)
        assertEquals(OfferDealUrlRiskLevel.HIGH, apkDownload.riskLevel)

        val combined =
            requireNotNull(OfferDealLinkHelper.assessDealUrl("http://amazon.in@192.168.1.5/update.apk"))
        assertEquals("192.168.1.5", combined.destinationHost)
        assertEquals(OfferDealUrlRiskLevel.HIGH, combined.riskLevel)
        assertEquals(
            listOf(
                OfferDealUrlRiskSignal.INSECURE_HTTP,
                OfferDealUrlRiskSignal.USERINFO_SPOOF,
                OfferDealUrlRiskSignal.IP_HOST,
                OfferDealUrlRiskSignal.APK_DOWNLOAD,
            ),
            combined.riskSignals,
        )
    }

    @Test
    fun confirmationDialog_cleanHttpsLink_showsDestinationHostWithoutRiskWarnings() {
        val assessment = requireNotNull(OfferDealLinkHelper.assessDealUrl("https://www.swiggy.com/deals/flat-150"))
        var opened = false
        var copiedAndOpened = false
        var dismissed = false

        composeRule.setContent {
            MySmsTheme {
                OfferDealLinkConfirmationDialog(
                    assessment = assessment,
                    couponCode = "SWIGGY150",
                    onOpenLink = { opened = true },
                    onCopyCodeAndOpen = { copiedAndOpened = true },
                    onDismiss = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Open external link?").assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DESTINATION_HOST).assertIsDisplayed()
        composeRule.onNodeWithText("Actual destination").assertIsDisplayed()
        composeRule.onNodeWithText("www.swiggy.com").assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_URL).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_RISK_SIGNALS).assertDoesNotExist()
        composeRule.onNodeWithText("Copy code & open").assertIsDisplayed()
        composeRule.onNodeWithText("Open only").assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_CANCEL).assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_OPEN).performClick()
        assertTrue(copiedAndOpened)
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_OPEN_ONLY).performClick()
        assertTrue(opened)
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_CANCEL).performClick()
        assertTrue(dismissed)
    }

    @Test
    fun confirmationDialog_mediumRiskHttpShortener_showsCautionTitleAndWarningChips() {
        val assessment = requireNotNull(OfferDealLinkHelper.assessDealUrl("http://bit.ly/deal-50"))

        composeRule.setContent {
            MySmsTheme {
                OfferDealLinkConfirmationDialog(
                    assessment = assessment,
                    couponCode = "SAVE50",
                    onOpenLink = {},
                    onCopyCodeAndOpen = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Review link before opening").assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DESTINATION_HOST).assertIsDisplayed()
        composeRule.onNodeWithText("bit.ly").assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_RISK_SIGNALS).assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.dealLinkRiskChip(OfferDealUrlRiskSignal.INSECURE_HTTP))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.dealLinkRiskChip(OfferDealUrlRiskSignal.URL_SHORTENER))
            .assertIsDisplayed()
        composeRule.onNodeWithText("Not HTTPS (http://)").assertIsDisplayed()
        composeRule.onNodeWithText("Shortened URL").assertIsDisplayed()
        composeRule.onNodeWithText("Copy code & open").assertIsDisplayed()
    }

    @Test
    fun confirmationDialog_highRiskSpoofedApkLink_showsWarningHeadingHostAndRiskChips() {
        val spoofedUrl = "https://sbi.co.in@evil.example/update.apk"
        val offer =
            sampleOffer(
                offerId = "offer-high-risk",
                merchantDisplayName = "PromoDeals",
                couponCode = "BONUS50",
                sourceBodyPreview = "Claim bonus at $spoofedUrl",
                dealUrl = spoofedUrl,
            )
        val shadowApp = Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>())
        shadowApp.clearNextStartedActivities()

        setDetailSheetContent(offer = offer)

        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON).performClick()
        composeRule.waitForIdle()

        assertNull("High-risk link must never auto-open", shadowApp.nextStartedActivity)
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Warning: suspicious link").assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DESTINATION_HOST).assertIsDisplayed()
        composeRule.onNodeWithText("evil.example").assertIsDisplayed()
        composeRule.onNodeWithText(spoofedUrl).assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.dealLinkRiskChip(OfferDealUrlRiskSignal.USERINFO_SPOOF))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.dealLinkRiskChip(OfferDealUrlRiskSignal.APK_DOWNLOAD))
            .assertIsDisplayed()
        composeRule.onNodeWithText("Deceptive @ link prefix").assertIsDisplayed()
        composeRule.onNodeWithText("Android app download (.apk)").assertIsDisplayed()
        composeRule.onNodeWithText("Copy code & open anyway").assertIsDisplayed()
        composeRule.onNodeWithText("Open anyway").assertIsDisplayed()

        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_CANCEL).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertDoesNotExist()
        assertNull(shadowApp.nextStartedActivity)
    }

    @Test
    fun confirmationDialog_punycodeAndHomoglyphSignals_renderAllBadges() {
        val punycode = requireNotNull(OfferDealLinkHelper.assessDealUrl("https://xn--pple-43d.com/deal"))
        composeRule.setContent {
            MySmsTheme {
                OfferDealLinkConfirmationDialog(
                    assessment = punycode,
                    couponCode = null,
                    onOpenLink = {},
                    onCopyCodeAndOpen = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText("Warning: suspicious link").assertIsDisplayed()
        composeRule.onNodeWithText("xn--pple-43d.com").assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.dealLinkRiskChip(OfferDealUrlRiskSignal.PUNYCODE_HOST))
            .assertIsDisplayed()
        composeRule.onNodeWithText("Internationalized domain (xn--)").assertIsDisplayed()
        composeRule.onNodeWithText("Open anyway").assertIsDisplayed()
    }

    @Test
    fun detailSheet_inlinePreviewLink_routesThroughRiskConfirmationDialogBeforeLaunching() {
        val inlineRiskyUrl = "http://bit.ly/promo-offer"
        val offer =
            sampleOffer(
                offerId = "offer-inline-risk",
                merchantDisplayName = "MegaStore",
                couponCode = "MEGA20",
                sourceBodyPreview = inlineRiskyUrl,
                dealUrl = null,
            )
        val shadowApp = Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>())
        shadowApp.clearNextStartedActivities()

        setDetailSheetContent(offer = offer)

        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_ORIGINAL_SMS_BODY).performClick()
        composeRule.waitForIdle()

        assertNull("Inline preview link must never auto-open", shadowApp.nextStartedActivity)
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Review link before opening").assertIsDisplayed()
        composeRule.onNodeWithText("bit.ly").assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.dealLinkRiskChip(OfferDealUrlRiskSignal.INSECURE_HTTP))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.dealLinkRiskChip(OfferDealUrlRiskSignal.URL_SHORTENER))
            .assertIsDisplayed()

        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_OPEN_ONLY).performClick()
        composeRule.waitForIdle()

        val launchedIntent = shadowApp.nextStartedActivity
        assertNotNull(launchedIntent)
        assertEquals(Intent.ACTION_VIEW, launchedIntent.action)
        assertEquals(inlineRiskyUrl, launchedIntent.dataString)
    }

    @Test
    fun detailSheet_malformedDealUrl_isRejectedBeforeOpeningDialogOrIntent() {
        val offer =
            sampleOffer(
                offerId = "offer-malformed-url",
                merchantDisplayName = "BadPromo",
                couponCode = null,
                sourceBodyPreview = "Tap to claim",
                dealUrl = "javascript:alert(1)",
            )
        val shadowApp = Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>())
        shadowApp.clearNextStartedActivities()

        setDetailSheetContent(offer = offer)

        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertDoesNotExist()
        assertNull(shadowApp.nextStartedActivity)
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
