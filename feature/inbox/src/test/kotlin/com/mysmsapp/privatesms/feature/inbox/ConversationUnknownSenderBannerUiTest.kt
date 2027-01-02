package com.mysmsapp.privatesms.feature.inbox

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationUnknownSenderBannerUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun shouldShowUnknownSenderSafetyBanner_returnsTrueOnlyWhenAllGatesPass() {
        assertTrue(evaluateBannerGate())
        assertFalse(evaluateBannerGate(hasReadContactsPermission = false))
        assertFalse(evaluateBannerGate(canDirectPhoneAction = false))
        assertFalse(evaluateBannerGate(isSavedContact = true))
        assertFalse(evaluateBannerGate(hasPhishingBanner = true))
        assertFalse(evaluateBannerGate(isSpamThread = true))
        assertFalse(evaluateBannerGate(isVaultOwnedThread = true))
        assertFalse(evaluateBannerGate(isMarkedNotSpam = true))
        assertFalse(evaluateBannerGate(isDismissed = true))
        assertFalse(evaluateBannerGate(hasInboundMessage = false))
    }

    @Suppress("LongParameterList")
    private fun evaluateBannerGate(
        hasReadContactsPermission: Boolean = true,
        canDirectPhoneAction: Boolean = true,
        isSavedContact: Boolean = false,
        hasPhishingBanner: Boolean = false,
        isSpamThread: Boolean = false,
        isVaultOwnedThread: Boolean = false,
        isMarkedNotSpam: Boolean = false,
        isDismissed: Boolean = false,
        hasInboundMessage: Boolean = true,
    ): Boolean =
        shouldShowUnknownSenderSafetyBanner(
            hasReadContactsPermission = hasReadContactsPermission,
            canDirectPhoneAction = canDirectPhoneAction,
            isSavedContact = isSavedContact,
            hasPhishingBanner = hasPhishingBanner,
            isSpamThread = isSpamThread,
            isVaultOwnedThread = isVaultOwnedThread,
            isMarkedNotSpam = isMarkedNotSpam,
            isDismissed = isDismissed,
            hasInboundMessage = hasInboundMessage,
        )

    @Test
    fun unknownSenderSafetyBanner_enforces48dpTargets_talkBackSemantics_andCallbacks() {
        var addClicks = 0
        var blockClicks = 0
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme {
                UnknownSenderSafetyBanner(
                    onAddToContacts = { addClicks += 1 },
                    onBlockSender = { blockClicks += 1 },
                    onDismiss = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_TAG)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_TEXT_TAG)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        assertAccessibleActionButton(UNKNOWN_SENDER_SAFETY_BANNER_ADD_CONTACT_TAG).performClick()
        assertAccessibleActionButton(UNKNOWN_SENDER_SAFETY_BANNER_BLOCK_TAG).performClick()
        val dismissNode = assertAccessibleActionButton(UNKNOWN_SENDER_SAFETY_BANNER_DISMISS_TAG)
        val dismissCd =
            dismissNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertEquals("Dismiss unknown sender notice", dismissCd)
        dismissNode.performClick()

        assertEquals(1, addClicks)
        assertEquals(1, blockClicks)
        assertEquals(1, dismissClicks)
    }

    private fun assertAccessibleActionButton(tag: String) =
        composeRule
            .onNodeWithTag(tag)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

    @Test
    fun unknownSenderSafetyBanner_at320dpAnd200PercentFontScale_wrapsWithoutClipping() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        UnknownSenderSafetyBanner(
                            onAddToContacts = {},
                            onBlockSender = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val bannerBounds =
            composeRule
                .onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_TAG)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val addBounds =
            composeRule
                .onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_ADD_CONTACT_TAG)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val blockBounds =
            composeRule
                .onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_BLOCK_TAG)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val dismissBounds =
            composeRule
                .onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_DISMISS_TAG)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()

        assertTrue("Add button clipped past banner right edge: $addBounds vs $bannerBounds", addBounds.right <= bannerBounds.right)
        assertTrue("Block button clipped past banner right edge: $blockBounds vs $bannerBounds", blockBounds.right <= bannerBounds.right)
        assertTrue(
            "Dismiss button clipped past banner right edge: $dismissBounds vs $bannerBounds",
            dismissBounds.right <= bannerBounds.right,
        )
    }

    @Test
    fun conversationMoveRuleScreen_showsBannerForEligibleUnknownNumber_andWiresCallbacks() {
        val addedContacts = mutableListOf<Pair<String, String?>>()
        var blockClicks = 0
        val state = buildConversationState(rawSender = "+919876543210")

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onBackClick = {},
                    onOpenOrAddContact = { number, lookupKey -> addedContacts += number to lookupKey },
                    onBlockSender = { blockClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Sender isn't in your contacts", substring = true).assertIsDisplayed()

        if (System.getenv("CAPTURE_UNKNOWN_SENDER_BANNER_SCREENSHOT") == "true" ||
            System.getProperty("captureUnknownSenderBannerScreenshot") == "true"
        ) {
            val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
            FileOutputStream(File("/tmp/unknown_sender_safety_banner.png")).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }

        composeRule.onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_ADD_CONTACT_TAG).performClick()
        composeRule.onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_BLOCK_TAG).performClick()

        assertEquals(listOf("+919876543210" to null), addedContacts)
        assertEquals(1, blockClicks)
    }

    @Test
    fun conversationMoveRuleScreen_dismissPersistsAcrossStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        val state = buildConversationState(rawSender = "+919876543210")

        restorationTester.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_DISMISS_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_TAG).assertDoesNotExist()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_TAG).assertDoesNotExist()
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerForSavedContact() {
        val state =
            buildConversationState(
                rawSender = "+919876543210",
                contactDisplayName = "Ananya Sharma",
                contactLookupKey = "lookup-ananya",
            )
        assertBannerHidden(state)
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerForTraiHeader() {
        val state = buildConversationState(rawSender = "VM-HDFCBK-T")
        assertBannerHidden(state)
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerForShortCode() {
        val state = buildConversationState(rawSender = "1909")
        assertBannerHidden(state)
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerForGroupMms() {
        val state =
            buildConversationState(
                rawSender = "+919876543210",
                isGroupMmsThread = true,
            )
        assertBannerHidden(state)
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerWhenPhishingBannerActive() {
        val phishing =
            PhishingBanner(
                ruleId = "phish-rule-1",
                title = "Suspicious message",
                description = "Possible phishing link detected.",
            )
        val state =
            buildConversationState(
                rawSender = "+919876543210",
                phishingBanner = phishing,
            )
        assertBannerHidden(state)
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerForSpamThread() {
        val state =
            buildConversationState(
                rawSender = "+919876543210",
                isSpamThread = true,
            )
        assertBannerHidden(state)
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerForVaultOwnedThread() {
        val state =
            buildConversationState(
                rawSender = "+919876543210",
                isVaultOwnedThread = true,
            )
        assertBannerHidden(state)
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerWhenMarkedNotSpam() {
        val state =
            buildConversationState(
                rawSender = "+919876543210",
                isMarkedNotSpam = true,
            )
        assertBannerHidden(state)
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerForOutboundOnlyThread() {
        val state =
            buildConversationState(
                rawSender = "+919876543210",
                outboundOnly = true,
            )
        assertBannerHidden(state)
    }

    @Test
    fun conversationMoveRuleScreen_hidesBannerWhenContactsPermissionDenied() {
        val state =
            buildConversationState(
                rawSender = "+919876543210",
                hasReadContactsPermission = false,
            )
        assertBannerHidden(state)
    }

    private fun assertBannerHidden(state: ConversationMoveUiState) {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UNKNOWN_SENDER_SAFETY_BANNER_TAG).assertDoesNotExist()
    }

    @Suppress("LongParameterList")
    private fun buildConversationState(
        rawSender: String,
        contactDisplayName: String? = null,
        contactLookupKey: String? = null,
        hasReadContactsPermission: Boolean = true,
        isGroupMmsThread: Boolean = false,
        isSpamThread: Boolean = false,
        isVaultOwnedThread: Boolean = false,
        isMarkedNotSpam: Boolean = false,
        phishingBanner: PhishingBanner? = null,
        outboundOnly: Boolean = false,
    ): ConversationMoveUiState {
        val messageId = "sms:101"
        val header = TraiHeaderParser.parse(rawSender)
        val message = buildSampleMessage(messageId, rawSender, header, isSpamThread, phishingBanner)
        val outboundMeta =
            if (outboundOnly) {
                mapOf(
                    messageId to
                        OutboundMessageMeta(
                            providerUri = "content://sms/101",
                            status = OutboundMessageStatus.SENT,
                            simLabel = "SIM 1",
                        ),
                )
            } else {
                emptyMap()
            }
        return ConversationMoveUiState(
            threadHeader = header,
            contactDisplayName = contactDisplayName,
            contactLookupKey = contactLookupKey,
            hasReadContactsPermission = hasReadContactsPermission,
            messages = listOf(message),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            outboundMetaByMessageId = outboundMeta,
            hasInboundMessagesInHistory = !outboundOnly,
            isGroupMmsThread = isGroupMmsThread,
            isSpamThread = isSpamThread,
            isVaultOwnedThread = isVaultOwnedThread,
            isMarkedNotSpam = isMarkedNotSpam,
        )
    }

    private fun buildSampleMessage(
        messageId: String,
        rawSender: String,
        header: com.mysmsapp.privatesms.core.model.TraiHeaderInfo,
        isSpamThread: Boolean,
        phishingBanner: PhishingBanner?,
    ): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = messageId,
                    sender = rawSender,
                    body = "Hi, is this still available?",
                    timestampEpochMs = 1_766_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = messageId,
                    category = if (isSpamThread) SmsCategory.SPAM else SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.9,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-sms-101",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal sender",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                    phishingBanner = phishingBanner,
                ),
            financialTransaction = null,
        )
}
