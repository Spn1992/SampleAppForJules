package com.mysmsapp.privatesms.feature.offers

import android.Manifest
import android.app.Application
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OfferShareAndExpiryReminderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val anchorNowMillis = 1_765_886_400_000L // 2026-12-16T12:00:00Z

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    fun formatShareOfferText_includesMerchantDiscountCodeAndExpiry_withoutRawSmsMetadata() {
        val offer =
            sampleOffer(
                offerId = "offer-swiggy",
                merchantDisplayName = "Swiggy",
                discountSummary = "Flat Rs.150 OFF",
                couponCode = "SWIGGY150",
                expiryEpochMillis = anchorNowMillis + 3 * OfferShareAndReminderHelper.TWENTY_FOUR_HOURS_MILLIS,
                expiryLabel = "3 days left",
            )

        val formatted = OfferShareAndReminderHelper.formatShareOfferText(offer)

        assertTrue(formatted.contains("Swiggy — Flat Rs.150 OFF"))
        assertTrue(formatted.contains("Code: SWIGGY150"))
        assertTrue(formatted.contains("3 days left"))
        assertFalse(formatted.contains(offer.senderAddress))
        assertFalse(formatted.contains(offer.sourceSmsId))
        assertFalse(formatted.contains(offer.sourceBodyPreview))
    }

    @Test
    fun formatShareOfferText_omitsCodeLineWhenCouponCodeIsNull() {
        val offer =
            sampleOffer(
                offerId = "offer-no-code",
                merchantDisplayName = "Myntra",
                discountSummary = "20% OFF",
                couponCode = null,
                expiryEpochMillis = null,
                expiryLabel = "No expiry",
            )

        val formatted = OfferShareAndReminderHelper.formatShareOfferText(offer)

        assertEquals("Myntra — 20% OFF\nNo expiry", formatted)
        assertFalse(formatted.contains("Code:"))
    }

    @Test
    fun createShareOfferIntent_buildsPlainTextChooserIntent() {
        val offer =
            sampleOffer(
                offerId = "offer-zomato",
                merchantDisplayName = "Zomato",
                discountSummary = "Rs.125 OFF",
                couponCode = "ZOMATO125",
                expiryEpochMillis = anchorNowMillis + 48 * 3_600_000L,
                expiryLabel = "2 days left",
            )

        val chooserIntent =
            OfferShareAndReminderHelper.createShareOfferIntent(
                offer = offer,
                chooserTitle = "Share Offer",
            )

        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        assertEquals("Share Offer", chooserIntent.getCharSequenceExtra(Intent.EXTRA_TITLE))
        @Suppress("DEPRECATION")
        val targetIntent = chooserIntent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(targetIntent)
        assertEquals(Intent.ACTION_SEND, targetIntent!!.action)
        assertEquals("text/plain", targetIntent.type)
        assertEquals("Zomato — Rs.125 OFF", targetIntent.getStringExtra(Intent.EXTRA_SUBJECT))
        val shareText = targetIntent.getStringExtra(Intent.EXTRA_TEXT)
        assertNotNull(shareText)
        assertTrue(shareText!!.contains("ZOMATO125"))
        assertTrue(shareText.contains("2 days left"))
    }

    @Test
    fun computeExpiryReminderTriggerMillis_handles24h_2h_15m_clamped_andExpiredFallbacks() {
        val expiry48h = anchorNowMillis + 48L * 3_600_000L
        assertEquals(
            expiry48h - OfferShareAndReminderHelper.TWENTY_FOUR_HOURS_MILLIS,
            OfferShareAndReminderHelper.computeExpiryReminderTriggerMillis(expiry48h, anchorNowMillis),
        )

        val expiry10h = anchorNowMillis + 10L * 3_600_000L
        assertEquals(
            expiry10h - OfferShareAndReminderHelper.TWO_HOURS_MILLIS,
            OfferShareAndReminderHelper.computeExpiryReminderTriggerMillis(expiry10h, anchorNowMillis),
        )

        val expiry90m = anchorNowMillis + 90L * 60_000L
        assertEquals(
            anchorNowMillis + OfferShareAndReminderHelper.FIFTEEN_MINUTES_MILLIS,
            OfferShareAndReminderHelper.computeExpiryReminderTriggerMillis(expiry90m, anchorNowMillis),
        )

        val expiry10m = anchorNowMillis + 10L * 60_000L
        assertEquals(
            expiry10m,
            OfferShareAndReminderHelper.computeExpiryReminderTriggerMillis(expiry10m, anchorNowMillis),
        )

        assertNull(OfferShareAndReminderHelper.computeExpiryReminderTriggerMillis(anchorNowMillis, anchorNowMillis))
        assertNull(OfferShareAndReminderHelper.computeExpiryReminderTriggerMillis(anchorNowMillis - 1_000L, anchorNowMillis))
    }

    @Test
    fun buildExpiryReminderRequest_isDeterministicPerOfferId_andRejectsIneligibleOffers() {
        val activeOffer =
            sampleOffer(
                offerId = "offer-det-1",
                merchantDisplayName = "Swiggy",
                discountSummary = "Flat Rs.150 OFF",
                couponCode = "SWIGGY150",
                expiryEpochMillis = anchorNowMillis + 72L * 3_600_000L,
                expiryLabel = "3 days left",
            )
        val otherOffer = activeOffer.copy(offerId = "offer-det-2")

        val req1 = OfferShareAndReminderHelper.buildExpiryReminderRequest(activeOffer, anchorNowMillis)
        val req2 = OfferShareAndReminderHelper.buildExpiryReminderRequest(activeOffer, anchorNowMillis)
        val reqOther = OfferShareAndReminderHelper.buildExpiryReminderRequest(otherOffer, anchorNowMillis)

        assertNotNull(req1)
        assertEquals(req1, req2)
        // Must be valid RFC 4122 UUIDs accepted by DirectBootScheduleCoordinator.scheduleReminder
        assertEquals(req1!!.reminderId, UUID.fromString(req1.reminderId).toString().lowercase())
        assertEquals(req1.scheduleId, UUID.fromString(req1.scheduleId).toString().lowercase())
        assertNotEquals(req1.reminderId, reqOther!!.reminderId)
        assertNotEquals(req1.scheduleId, reqOther.scheduleId)
        assertEquals("Swiggy", req1.providerName)
        assertEquals("SWIGGY150", req1.referenceCode)

        // Null expiry, expired, and USED offers are rejected
        assertNull(OfferShareAndReminderHelper.buildExpiryReminderRequest(activeOffer.copy(expiryEpochMillis = null), anchorNowMillis))
        assertNull(
            OfferShareAndReminderHelper.buildExpiryReminderRequest(
                activeOffer.copy(expiryEpochMillis = anchorNowMillis - 60_000L),
                anchorNowMillis,
            ),
        )
        assertNull(OfferShareAndReminderHelper.buildExpiryReminderRequest(activeOffer.copy(isUsed = true), anchorNowMillis))
    }

    @Test
    fun couponCardAndDetailSheet_shareButtonsMeet48dpAndLaunchSystemShareChooser() {
        val offer =
            sampleOffer(
                offerId = "offer-share-ui",
                merchantDisplayName = "Swiggy",
                discountSummary = "Flat Rs.150 OFF",
                couponCode = "SWIGGY150",
                expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                expiryLabel = "2 days left",
            )
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.clearNextStartedActivities()

        var selectedOffer by mutableStateOf<OfferCardItem?>(offer)
        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(offer),
                            activeCount = 1,
                            selectedOffer = selectedOffer,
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
                    onScheduleExpiryReminder = {},
                    nowEpochMillisProvider = { anchorNowMillis },
                )
            }
        }

        val sheetShareNode = composeRule.onNodeWithTag(OffersTestTags.SHEET_SHARE_BUTTON)
        sheetShareNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Share Swiggy offer")
        sheetShareNode.performClick()

        val startedFromSheet = shadowApp.nextStartedActivity
        assertNotNull("Expected chooser intent from detail sheet share button", startedFromSheet)
        assertEquals(Intent.ACTION_CHOOSER, startedFromSheet.action)

        selectedOffer = null
        composeRule.waitForIdle()

        assertCardOverflowShareLaunchesChooser(offerId = offer.offerId, merchant = "Swiggy", shadowApp = shadowApp)
    }

    private fun assertCardOverflowShareLaunchesChooser(
        offerId: String,
        merchant: String,
        shadowApp: org.robolectric.shadows.ShadowApplication,
    ) {
        composeRule
            .onNodeWithTag(OffersTestTags.moreActionsButton(offerId))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assertContentDescriptionEquals("More actions for $merchant offer")
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OffersTestTags.shareButton(offerId))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Share, $merchant")
            .performClick()

        val startedFromCard = shadowApp.nextStartedActivity
        assertNotNull("Expected chooser intent from coupon card overflow share action", startedFromCard)
        assertEquals(Intent.ACTION_CHOOSER, startedFromCard.action)
    }

    @Test
    fun detailSheet_remindBeforeExpiry_schedulesWithDeterministicId_showsSnackbar_andShowsInlineErrorOnFailure() {
        val offer =
            sampleOffer(
                offerId = "offer-remind-ui",
                merchantDisplayName = "Zomato",
                discountSummary = "Rs.125 OFF",
                couponCode = "ZOMATO125",
                expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                expiryLabel = "2 days left",
            )
        val recordedRequests = mutableListOf<OfferExpiryReminderRequest>()
        var shouldFail = false

        composeRule.setContent {
            MySmsTheme {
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
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                    onScheduleExpiryReminder = { req ->
                        if (shouldFail) {
                            throw IllegalStateException("Alarm scheduler unavailable")
                        }
                        recordedRequests.add(req)
                    },
                    nowEpochMillisProvider = { anchorNowMillis },
                )
            }
        }

        val remindNode = assertRemindButtonAccessibleName(expectedCd = "Remind before expiry for Zomato offer")

        // Tap twice -> same deterministic reminderId & scheduleId
        remindNode.performClick()
        composeRule.waitForIdle()
        remindNode.performClick()
        composeRule.waitForIdle()

        assertEquals(2, recordedRequests.size)
        assertEquals(recordedRequests[0].reminderId, recordedRequests[1].reminderId)
        assertEquals(recordedRequests[0].scheduleId, recordedRequests[1].scheduleId)
        composeRule.onNodeWithText("Reminder set for Zomato offer").assertIsDisplayed()

        // Failure shows inline error inside the sheet
        shouldFail = true
        remindNode.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_ERROR).assertIsDisplayed()
    }

    private fun assertRemindButtonAccessibleName(expectedCd: String) =
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_BUTTON).also { remindNode ->
            val visibleLabel =
                ApplicationProvider
                    .getApplicationContext<Application>()
                    .getString(R.string.offers_detail_remind_before_expiry)
            remindNode
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionEquals(expectedCd)
            val actualRemindCd =
                remindNode
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.ContentDescription]
                    .single()
            assertTrue(
                "Expected contentDescription '$actualRemindCd' to contain visible label '$visibleLabel'",
                actualRemindCd.contains(visibleLabel),
            )
        }

    @Test
    fun detailSheet_remindBeforeExpiry_rendersInlineConfirmationBannerInsideSheet_andClearsOnError() {
        val offer =
            sampleOffer(
                offerId = "offer-remind-inline",
                merchantDisplayName = "Swiggy",
                discountSummary = "Flat Rs.150 OFF",
                couponCode = "SWIGGY150",
                expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                expiryLabel = "2 days left",
            )
        var shouldFail = false

        composeRule.setContent {
            MySmsTheme {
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
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                    onScheduleExpiryReminder = {
                        if (shouldFail) throw IllegalStateException("Scheduler unavailable")
                    },
                    nowEpochMillisProvider = { anchorNowMillis },
                )
            }
        }

        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_SUCCESS).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_SUCCESS).assertIsDisplayed()
        composeRule.onNodeWithText("Reminder set for Swiggy offer").assertIsDisplayed()

        shouldFail = true
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_SUCCESS).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_ERROR).assertIsDisplayed()
    }

    @Test
    fun detailSheet_hidesRemindBeforeExpiry_forNullExpiryExpiredOrUsedOffers() {
        val nullExpiryOffer =
            sampleOffer(
                offerId = "offer-null",
                merchantDisplayName = "Amazon",
                discountSummary = "10% Cashback",
                couponCode = null,
                expiryEpochMillis = null,
                expiryLabel = "No expiry",
            )
        val usedOffer =
            sampleOffer(
                offerId = "offer-used",
                merchantDisplayName = "Flipkart",
                discountSummary = "Rs.200 OFF",
                couponCode = "FLIP200",
                expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                expiryLabel = "2 days left",
            ).copy(isUsed = true)

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(nullExpiryOffer, usedOffer),
                            activeCount = 1,
                            usedCount = 1,
                            selectedOffer = nullExpiryOffer,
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
                    onScheduleExpiryReminder = {},
                    nowEpochMillisProvider = { anchorNowMillis },
                )
            }
        }

        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_SHARE_BUTTON).assertIsDisplayed()
    }

    @Test
    fun detailSheet_remindBeforeExpiry_showsProgressIndicatorAndBusyLabelWhileScheduling() {
        val offer =
            sampleOffer(
                offerId = "offer-remind-busy",
                merchantDisplayName = "Swiggy",
                discountSummary = "Flat Rs.150 OFF",
                couponCode = "SWIGGY150",
                expiryEpochMillis = anchorNowMillis + 48L * 3_600_000L,
                expiryLabel = "2 days left",
            )
        val schedulingGate = CompletableDeferred<Unit>()

        composeRule.setContent {
            MySmsTheme {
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
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                    onScheduleExpiryReminder = { schedulingGate.await() },
                    nowEpochMillisProvider = { anchorNowMillis },
                )
            }
        }

        val remindButton = composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_BUTTON)
        remindButton.assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_PROGRESS, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Remind before expiry", useUnmergedTree = true).assertIsDisplayed()

        // Tap Remind -> button disables and displays progress indicator + busy label while suspended
        remindButton.performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodes(hasTestTag(OffersTestTags.SHEET_REMIND_PROGRESS), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        remindButton.assertIsNotEnabled()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_PROGRESS, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Scheduling reminder…", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Remind before expiry", useUnmergedTree = true).assertDoesNotExist()

        // Complete scheduling -> button re-enables with idle label and success banner
        schedulingGate.complete(Unit)
        composeRule.waitForIdle()

        remindButton.assertIsEnabled()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMIND_PROGRESS, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Remind before expiry", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_REMINDER_SUCCESS).assertIsDisplayed()
    }

    @Suppress("LongParameterList")
    private fun sampleOffer(
        offerId: String,
        merchantDisplayName: String,
        discountSummary: String,
        couponCode: String?,
        expiryEpochMillis: Long?,
        expiryLabel: String,
    ): OfferCardItem =
        OfferCardItem(
            offerId = offerId,
            sourceSmsId = "sms:$offerId",
            senderAddress = "VM-PROMO-P",
            merchantNormalized = merchantDisplayName.lowercase(),
            merchantDisplayName = merchantDisplayName,
            merchantInitial = merchantDisplayName.first().uppercase(),
            couponCode = couponCode,
            discountSummary = discountSummary,
            expiryEpochMillis = expiryEpochMillis,
            expiryLabel = expiryLabel,
            isExpiringTonight = false,
            isExpiringSoon = false,
            isUsed = false,
            sourceBodyPreview = "Private raw SMS body for $merchantDisplayName",
            receivedAtEpochMillis = anchorNowMillis - 3_600_000L,
        )
}
