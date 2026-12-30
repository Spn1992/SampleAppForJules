package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.component.PromoReenableDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.component.PromoUnsubscribeDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN868OfferUnsubscribeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var promoOptOutStore: PromoOptOutStore
    private val nowMillis = 1_766_000_000_000L

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        promoOptOutStore = PromoOptOutStore(database.appMetadataDao())
        runBlocking {
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:10",
                        senderAddress = "VM-SWIGGY-P",
                        previewBody = "Flat Rs.150 OFF on Swiggy orders. Use SWIGGY150.",
                        timestampEpochMillis = nowMillis - 3_600_000L,
                        simSlot = 0,
                        category = "PROMOTIONS",
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:11",
                        senderAddress = "56161",
                        previewBody = "Flat 25% OFF today! Use DEAL25. Reply STOP to unsubscribe.",
                        timestampEpochMillis = nowMillis - 1_800_000L,
                        simSlot = 0,
                        category = "PROMOTIONS",
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    ),
                ),
            )
            database.extractedOfferDao().upsertAll(
                listOf(
                    ExtractedOfferEntity(
                        offerId = "offer-swiggy",
                        sourceSmsId = "sms:10",
                        senderAddress = "VM-SWIGGY-P",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        couponCode = "SWIGGY150",
                        discountSummary = "Flat Rs.150 OFF",
                        expiryEpochMillis = nowMillis + 86_400_000L,
                        confidence = 0.99f,
                        status = ExtractedOfferStatus.ACTIVE,
                        sourceBodyPreview = "Flat Rs.150 OFF on Swiggy orders. Use SWIGGY150.",
                        receivedAtEpochMillis = nowMillis - 3_600_000L,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                    ExtractedOfferEntity(
                        offerId = "offer-shortcode",
                        sourceSmsId = "sms:11",
                        senderAddress = "56161",
                        merchantNormalized = "deals",
                        merchantDisplayName = "Deals Club",
                        couponCode = "DEAL25",
                        discountSummary = "Flat 25% OFF",
                        expiryEpochMillis = nowMillis + 86_400_000L,
                        confidence = 0.99f,
                        status = ExtractedOfferStatus.ACTIVE,
                        sourceBodyPreview = "Flat 25% OFF today! Use DEAL25. Reply STOP to unsubscribe.",
                        receivedAtEpochMillis = nowMillis - 1_800_000L,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                ),
            )
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun sampleOfferCard(
        offerId: String,
        senderAddress: String,
        merchantDisplayName: String,
        sourceSmsId: String = "sms:10",
    ): OfferCardItem =
        OfferCardItem(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = senderAddress,
            merchantNormalized = merchantDisplayName.uppercase(),
            merchantDisplayName = merchantDisplayName,
            merchantInitial = merchantDisplayName.first().uppercaseChar().toString(),
            couponCode = "SAVE150",
            discountSummary = "Flat Rs.150 OFF",
            expiryEpochMillis = nowMillis + 86_400_000L,
            expiryLabel = "1 day left",
            isExpiringTonight = false,
            isExpiringSoon = false,
            isUsed = false,
            sourceBodyPreview = "Flat Rs.150 OFF. Reply STOP to unsubscribe.",
            receivedAtEpochMillis = nowMillis - 3_600_000L,
            category = OfferCategory.OTHER,
        )

    @Test
    @Suppress("LongMethod")
    fun offerDetailSheet_oneWayAlphanumericSender_mutesLocallyWithoutSendingSms_andSupportsUndo() {
        val offer = sampleOfferCard("offer-swiggy", "VM-SWIGGY-P", "Swiggy")
        var stopSmsSent = 0
        var optedOutMap by mutableStateOf<Map<String, PromoOptOutRecord>>(emptyMap())

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(offer),
                            activeCount = 1,
                            selectedOffer = offer,
                            optedOutSendersByKey = optedOutMap,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectBrand = {},
                    onSelectCategory = {},
                    onClearFilters = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onOpenSourceSms = { _, _ -> },
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onToggleBookmark = {},
                    isSmsRoleHeld = true,
                    activeSimLabel = "SIM 1 · Airtel",
                    onSendStopSms = { _, _, _ ->
                        stopSmsSent += 1
                        PromoStopSendResult.Sent
                    },
                    onRecordPromoOptOut = { sender, mode ->
                        val key = PromoOptOutClassifier.normalizeSenderKey(sender)
                        optedOutMap =
                            optedOutMap +
                            (
                                key to
                                    PromoOptOutRecord(
                                        normalizedSenderKey = key,
                                        rawSender = sender,
                                        mode = mode,
                                        optedOutAtEpochMillis = nowMillis,
                                    )
                            )
                        true
                    },
                    onUndoPromoOptOut = { sender ->
                        optedOutMap = optedOutMap - PromoOptOutClassifier.normalizeSenderKey(sender)
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Tap Unsubscribe on OfferDetailSecondaryActionsRow
        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // One-way TRAI -P sender must not offer Send STOP; must offer local promo mute
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onAllNodesWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON).assertCountEquals(0)
        composeRule
            .onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_LOCAL_MUTE_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(0, stopSmsSent)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BADGE).assertIsDisplayed()

        // Re-enable alerts opens confirmation dialog before clearing opt-out state
        composeRule
            .onNodeWithTag(OffersTestTags.SHEET_OPT_OUT_UNDO_BUTTON)
            .assertIsDisplayed()
            .assertTextContains("Re-enable alerts", substring = true)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertCountEquals(0)
    }

    @Test
    @Suppress("LongMethod")
    fun offerDetailSheet_replyCapableSender_confirmsStopSms_andPersistsViaOffersViewModelWithoutDeletingOffers() {
        val offer = sampleOfferCard("offer-shortcode", "56161", "Deals Club")
        val dispatchedStopTargets = mutableListOf<String>()
        var optedOutMap by mutableStateOf<Map<String, PromoOptOutRecord>>(emptyMap())

        val viewModel =
            OffersViewModel(
                extractedOfferDao = database.extractedOfferDao(),
                clockMillis = { nowMillis },
                promoOptOutStore = promoOptOutStore,
            )

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(offer),
                            activeCount = 1,
                            selectedOffer = offer,
                            optedOutSendersByKey = optedOutMap,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectBrand = {},
                    onSelectCategory = {},
                    onClearFilters = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onOpenSourceSms = { _, _ -> },
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onToggleBookmark = {},
                    isSmsRoleHeld = true,
                    activeSimLabel = "SIM 1 · Airtel",
                    onSendStopSms = { target, _, _ ->
                        dispatchedStopTargets.add(target)
                        PromoStopSendResult.Sent
                    },
                    onRecordPromoOptOut = { sender, mode ->
                        val persisted = viewModel.recordPromoOptOut(sender, mode)
                        if (persisted) {
                            val key = PromoOptOutClassifier.normalizeSenderKey(sender)
                            optedOutMap =
                                optedOutMap +
                                (
                                    key to
                                        PromoOptOutRecord(
                                            normalizedSenderKey = key,
                                            rawSender = sender,
                                            mode = mode,
                                            optedOutAtEpochMillis = nowMillis,
                                        )
                                )
                        }
                        persisted
                    },
                    onUndoPromoOptOut = { sender ->
                        val cleared = viewModel.undoPromoOptOut(sender)
                        if (cleared) {
                            optedOutMap = optedOutMap - PromoOptOutClassifier.normalizeSenderKey(sender)
                        }
                        cleared
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Tap Unsubscribe -> confirmation dialog shows STOP text & SIM slot; zero SMS sent before confirmation
        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(0, dispatchedStopTargets.size)

        composeRule
            .onNodeWithTag(PromoUnsubscribeDialogTestTags.STOP_PREVIEW)
            .assertIsDisplayed()
            .assertTextContains(PromoOptOutClassifier.STOP_SMS_TEXT, substring = true)
        composeRule
            .onNodeWithTag(PromoUnsubscribeDialogTestTags.SIM_SLOT_ROW)
            .assertIsDisplayed()
            .assertTextContains("SIM 1", substring = true)

        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            optedOutMap.containsKey(PromoOptOutClassifier.normalizeSenderKey("56161"))
        }
        composeRule.waitForIdle()

        assertEquals(listOf("56161"), dispatchedStopTargets)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BADGE).assertIsDisplayed()

        runBlocking {
            var persisted = promoOptOutStore.getOptOut("56161")
            var attempts = 0
            while (persisted == null && attempts < 20) {
                delay(25)
                persisted = promoOptOutStore.getOptOut("56161")
                attempts += 1
            }
            assertNotNull(persisted)
            assertEquals(PromoOptOutMode.STOP_SMS_SENT, persisted!!.mode)
            // Zero offers or SMS deleted
            assertEquals(2, database.extractedOfferDao().getAllOffersSnapshot().size)

            // Undo clears persisted opt-out
            viewModel.undoPromoOptOut("56161")
            attempts = 0
            while (promoOptOutStore.getOptOut("56161") != null && attempts < 20) {
                delay(25)
                attempts += 1
            }
            assertNull(promoOptOutStore.getOptOut("56161"))
        }
    }

    @Test
    @Suppress("LongMethod")
    fun offerDetailSheet_secondarySimOffer_displaysResolvedSim2Label_andDispatchesResolvedSubscriptionId() {
        val sim1Offer =
            sampleOfferCard(
                offerId = "offer-sim1",
                senderAddress = "56160",
                merchantDisplayName = "Primary Deals",
                sourceSmsId = "sms:10",
            )
        val sim2Offer =
            sampleOfferCard(
                offerId = "offer-sim2",
                senderAddress = "56161",
                merchantDisplayName = "Deals Club",
                sourceSmsId = "sms:11",
            )
        val dispatchedRequests = mutableListOf<Triple<String, String, Int?>>()
        var selectedOffer by mutableStateOf(sim1Offer)

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(sim1Offer, sim2Offer),
                            activeCount = 2,
                            selectedOffer = selectedOffer,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectBrand = {},
                    onSelectCategory = {},
                    onClearFilters = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onOpenSourceSms = { _, _ -> },
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onToggleBookmark = {},
                    isSmsRoleHeld = true,
                    activeSimLabel = "SIM 1 · Airtel",
                    resolveOfferStopSim = { sourceSmsId ->
                        when (sourceSmsId) {
                            "sms:11" -> OfferStopSimTarget(subscriptionId = 2, simLabel = "SIM 2 · Jio")
                            else -> OfferStopSimTarget(subscriptionId = 1, simLabel = "SIM 1 · Airtel")
                        }
                    },
                    onSendStopSms = { sender, sourceSmsId, subscriptionId ->
                        dispatchedRequests.add(Triple(sender, sourceSmsId, subscriptionId))
                        PromoStopSendResult.Sent
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Switch selected offer to SIM 2 offer and confirm resolved SIM 2 label is shown (no stale SIM 1 label)
        composeRule.runOnIdle {
            selectedOffer = sim2Offer
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PromoUnsubscribeDialogTestTags.SIM_SLOT_ROW)
            .assertIsDisplayed()
            .assertTextContains("SIM 2 · Jio", substring = true)

        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Triple("56161", "sms:11", 2)), dispatchedRequests)
    }

    @Test
    @Suppress("LongMethod")
    fun offerDetailSheet_stopSmsSent_reenableAlertsOpensConfirmationDialog_andOnlyClearsOnConfirm() {
        val offer = sampleOfferCard("offer-shortcode", "56161", "Deals Club", sourceSmsId = "sms:11")
        val key = PromoOptOutClassifier.normalizeSenderKey("56161")
        var optedOutMap by mutableStateOf(
            mapOf(
                key to
                    PromoOptOutRecord(
                        normalizedSenderKey = key,
                        rawSender = "56161",
                        mode = PromoOptOutMode.STOP_SMS_SENT,
                        optedOutAtEpochMillis = nowMillis,
                    ),
            ),
        )
        var undoCalls = 0

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(offer),
                            activeCount = 1,
                            selectedOffer = offer,
                            optedOutSendersByKey = optedOutMap,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectBrand = {},
                    onSelectCategory = {},
                    onClearFilters = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onOpenSourceSms = { _, _ -> },
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onToggleBookmark = {},
                    onRecordPromoOptOut = { _, _ -> true },
                    onUndoPromoOptOut = { sender ->
                        undoCalls += 1
                        optedOutMap = optedOutMap - PromoOptOutClassifier.normalizeSenderKey(sender)
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OffersTestTags.SHEET_OPT_OUT_UNDO_BUTTON)
            .assertIsDisplayed()
            .assertTextContains("Re-enable alerts", substring = true)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PromoReenableDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.BODY)
            .assertIsDisplayed()
            .assertTextContains("does not revoke the carrier STOP SMS", substring = true)
        assertEquals(0, undoCalls)

        // Cancel preserves opt-out state
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(PromoReenableDialogTestTags.DIALOG).assertCountEquals(0)
        assertEquals(0, undoCalls)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertIsDisplayed()

        // Confirm clears opt-out and shows snackbar
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPT_OUT_UNDO_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(1, undoCalls)
        composeRule.onAllNodesWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertCountEquals(0)
        composeRule.onNodeWithText("Promotional opt-out removed.").assertIsDisplayed()
    }

    @Test
    fun offerDetailSheet_optedOutBannerFlowRow_wrapsCleanlyAtLargeFontWithoutClipping() {
        val offer = sampleOfferCard("offer-shortcode", "56161", "Deals Club", sourceSmsId = "sms:11")
        val key = PromoOptOutClassifier.normalizeSenderKey("56161")
        val record =
            PromoOptOutRecord(
                normalizedSenderKey = key,
                rawSender = "56161",
                mode = PromoOptOutMode.STOP_SMS_SENT,
                optedOutAtEpochMillis = nowMillis,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    OfferDetailSheet(
                        offer = offer,
                        onDismissSheet = {},
                        onCopyCode = {},
                        onOpenSourceSms = {},
                        onToggleUsed = {},
                        onDismissOffer = {},
                        optOutRecord = record,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val bannerBounds = composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).getUnclippedBoundsInRoot()
        val badgeBounds = composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BADGE).getUnclippedBoundsInRoot()
        val undoBounds =
            composeRule
                .onNodeWithTag(OffersTestTags.SHEET_OPT_OUT_UNDO_BUTTON)
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()

        assertTrue(
            "Expected badge bounds ($badgeBounds) to stay within banner bounds ($bannerBounds)",
            badgeBounds.left >= bannerBounds.left && badgeBounds.right <= bannerBounds.right,
        )
        assertTrue(
            "Expected Re-enable alerts bounds ($undoBounds) to stay within banner bounds ($bannerBounds)",
            undoBounds.left >= bannerBounds.left && undoBounds.right <= bannerBounds.right,
        )
        assertTrue(
            "Expected Opted Out badge ($badgeBounds) and Re-enable alerts ($undoBounds) not to overlap",
            undoBounds.left >= badgeBounds.right || undoBounds.top >= badgeBounds.bottom,
        )
    }
}
