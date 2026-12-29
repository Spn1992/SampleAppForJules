package com.mysmsapp.privatesms.feature.offers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PromoReenableDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.component.PromoUnsubscribeDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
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
class WaveN1076OfferStopErrorRecoveryTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val nowMillis = 1_766_000_000_000L

    private fun sampleOffer(): OfferCardItem =
        OfferCardItem(
            offerId = "offer-1",
            sourceSmsId = "sms:101",
            senderAddress = "56161",
            merchantNormalized = "DEALS CLUB",
            merchantDisplayName = "Deals Club",
            merchantInitial = "D",
            couponCode = "SAVE20",
            discountSummary = "20% OFF",
            expiryEpochMillis = nowMillis + 86_400_000L,
            expiryLabel = "1 day left",
            isExpiringTonight = false,
            isExpiringSoon = false,
            isUsed = false,
            sourceBodyPreview = "Use SAVE20 for 20% off",
            receivedAtEpochMillis = nowMillis - 3_600_000L,
            category = OfferCategory.SHOPPING,
        )

    private fun renderOffersScreen(
        offer: OfferCardItem,
        optedOutMapProvider: () -> Map<String, PromoOptOutRecord>,
        onSendStopSms: suspend (String, String, Int?) -> PromoStopSendResult,
        onRecordPromoOptOut: suspend (String, PromoOptOutMode) -> Boolean,
        onUndoPromoOptOut: (suspend (String) -> Boolean)? = null,
    ) {
        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(offer),
                            activeCount = 1,
                            selectedOffer = offer,
                            optedOutSendersByKey = optedOutMapProvider(),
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
                    onSendStopSms = onSendStopSms,
                    onRecordPromoOptOut = onRecordPromoOptOut,
                    onUndoPromoOptOut = onUndoPromoOptOut,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun recordOptOutEntry(
        current: Map<String, PromoOptOutRecord>,
        sender: String,
        mode: PromoOptOutMode,
    ): Map<String, PromoOptOutRecord> {
        val key = PromoOptOutClassifier.normalizeSenderKey(sender)
        return current +
            (key to PromoOptOutRecord(key, sender, mode, nowMillis))
    }

    @Test
    fun typedFailureReason_showsSpecificBanner_andInlineRetrySucceeds() {
        val offer = sampleOffer()
        var sendAttempts = 0
        var optedOutMap by mutableStateOf<Map<String, PromoOptOutRecord>>(emptyMap())

        renderOffersScreen(
            offer = offer,
            optedOutMapProvider = { optedOutMap },
            onSendStopSms = { _, _, _ ->
                sendAttempts += 1
                if (sendAttempts == 1) {
                    PromoStopSendResult.Failed(PromoStopSendFailureReason.INACTIVE_SIM)
                } else {
                    PromoStopSendResult.Sent
                }
            },
            onRecordPromoOptOut = { sender, mode ->
                optedOutMap = recordOptOutEntry(optedOutMap, sender, mode)
                true
            },
        )

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("selected SIM is unavailable", substring = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_RETRY_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_MUTE_LOCALLY_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Tap inline Retry -> succeeds on second attempt
        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_RETRY_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(2, sendAttempts)
        composeRule.onAllNodesWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertCountEquals(0)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertIsDisplayed()
        assertEquals(
            PromoOptOutMode.STOP_SMS_SENT,
            optedOutMap[PromoOptOutClassifier.normalizeSenderKey("56161")]?.mode,
        )
    }

    @Test
    fun typedFailureReason_inlineMuteLocallyInstead_recordsLocalMuteWithoutSendingSms() {
        val offer = sampleOffer()
        var sendAttempts = 0
        var optedOutMap by mutableStateOf<Map<String, PromoOptOutRecord>>(emptyMap())

        renderOffersScreen(
            offer = offer,
            optedOutMapProvider = { optedOutMap },
            onSendStopSms = { _, _, _ ->
                sendAttempts += 1
                PromoStopSendResult.Failed(PromoStopSendFailureReason.SHORT_CODE_RESTRICTED)
            },
            onRecordPromoOptOut = { sender, mode ->
                optedOutMap = recordOptOutEntry(optedOutMap, sender, mode)
                true
            },
        )

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("short code", substring = true).assertIsDisplayed()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_MUTE_LOCALLY_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(1, sendAttempts)
        composeRule.onAllNodesWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertCountEquals(0)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertIsDisplayed()
        assertEquals(
            PromoOptOutMode.LOCAL_PROMO_MUTE,
            optedOutMap[PromoOptOutClassifier.normalizeSenderKey("56161")]?.mode,
        )
    }

    @Test
    fun stopSmsSent_storageWriteFailure_showsErrorWithoutSnackbar_andRetryDoesNotResendStopSms() {
        val offer = sampleOffer()
        var sendAttempts = 0
        var recordAttempts = 0
        var optedOutMap by mutableStateOf<Map<String, PromoOptOutRecord>>(emptyMap())

        renderOffersScreen(
            offer = offer,
            optedOutMapProvider = { optedOutMap },
            onSendStopSms = { _, _, _ ->
                sendAttempts += 1
                PromoStopSendResult.Sent
            },
            onRecordPromoOptOut = { sender, mode ->
                recordAttempts += 1
                if (recordAttempts == 1) {
                    false
                } else {
                    optedOutMap = recordOptOutEntry(optedOutMap, sender, mode)
                    true
                }
            },
        )

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(1, sendAttempts)
        assertEquals(1, recordAttempts)
        composeRule.onAllNodesWithText("STOP sent and promotions muted locally.").assertCountEquals(0)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("without resending STOP", substring = true).assertIsDisplayed()
        composeRule.onAllNodesWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_MUTE_LOCALLY_BUTTON).assertCountEquals(0)

        // Retry only persists local opt-out; MUST NOT resend carrier STOP SMS
        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_RETRY_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(1, sendAttempts)
        assertEquals(2, recordAttempts)
        composeRule.onAllNodesWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertCountEquals(0)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("STOP sent and promotions muted locally.").assertIsDisplayed()
    }

    @Test
    fun localMute_storageWriteFailure_showsErrorWithoutSnackbar_andRetryPersists() {
        val offer = sampleOffer()
        var recordAttempts = 0
        var optedOutMap by mutableStateOf<Map<String, PromoOptOutRecord>>(emptyMap())

        renderOffersScreen(
            offer = offer,
            optedOutMapProvider = { optedOutMap },
            onSendStopSms = { _, _, _ -> PromoStopSendResult.Sent },
            onRecordPromoOptOut = { sender, mode ->
                recordAttempts += 1
                if (recordAttempts == 1) {
                    false
                } else {
                    optedOutMap = recordOptOutEntry(optedOutMap, sender, mode)
                    true
                }
            },
        )

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_LOCAL_MUTE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(1, recordAttempts)
        composeRule.onAllNodesWithText("Future promotions muted locally.").assertCountEquals(0)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertIsDisplayed()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_RETRY_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(2, recordAttempts)
        composeRule.onAllNodesWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertCountEquals(0)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Future promotions muted locally.").assertIsDisplayed()
    }

    @Test
    fun reenableAlerts_storageClearFailure_showsErrorWithoutSnackbar_andRetryClears() {
        val offer = sampleOffer()
        val key = PromoOptOutClassifier.normalizeSenderKey("56161")
        var undoAttempts = 0
        var optedOutMap by mutableStateOf(
            mapOf(
                key to PromoOptOutRecord(key, "56161", PromoOptOutMode.STOP_SMS_SENT, nowMillis),
            ),
        )

        renderOffersScreen(
            offer = offer,
            optedOutMapProvider = { optedOutMap },
            onSendStopSms = { _, _, _ -> PromoStopSendResult.Sent },
            onRecordPromoOptOut = { _, _ -> true },
            onUndoPromoOptOut = { sender ->
                undoAttempts += 1
                if (undoAttempts == 1) {
                    false
                } else {
                    optedOutMap = optedOutMap - PromoOptOutClassifier.normalizeSenderKey(sender)
                    true
                }
            },
        )

        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPT_OUT_UNDO_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(1, undoAttempts)
        composeRule.onAllNodesWithText("Promotional opt-out removed.").assertCountEquals(0)
        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertIsDisplayed()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_RETRY_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(2, undoAttempts)
        composeRule.onAllNodesWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR).assertCountEquals(0)
        composeRule.onAllNodesWithTag(OffersTestTags.SHEET_OPTED_OUT_BANNER).assertCountEquals(0)
        composeRule.onNodeWithText("Promotional opt-out removed.").assertIsDisplayed()
    }
}
