package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1338InlineMetadataAndReplyFocusTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleHeader: TraiHeaderInfo = TraiHeaderParser.parse("AX-HDFCBK-S")

    @Test
    fun messageBubble_singleTapTogglesInlineMetadataAndMoreButtonOpensActions() {
        val outbound = sampleEvaluatedMessage(messageId = "msg-out-meta", body = "See you at 6")
        var openedActionsForId: String? = null
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = sampleHeader,
                            messages = listOf(outbound),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            outboundMetaByMessageId =
                                mapOf(
                                    "msg-out-meta" to
                                        OutboundMessageMeta(
                                            providerUri = "content://sms/99",
                                            status = OutboundMessageStatus.SENT,
                                            simLabel = "SIM 1",
                                            subscriptionId = 1,
                                            deliveryReportStatus = SmsDeliveryReportStatus.DELIVERED,
                                        ),
                                ),
                        ),
                    onSelectMessage = { openedActionsForId = it },
                )
            }
        }
        composeRule.waitForIdle()

        val bubble = composeRule.onNodeWithTag("outbound_sms_bubble_msg-out-meta")
        bubble.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Details collapsed"))
        composeRule.onNodeWithTag("bubble_inline_metadata_msg-out-meta").assertDoesNotExist()

        // Single tap expands inline metadata without opening modal sheet
        bubble.performClick()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()

        assertNull(openedActionsForId)
        bubble.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Details expanded"))
        composeRule.onNodeWithTag("bubble_inline_metadata_msg-out-meta").assertIsDisplayed()
        val inInlineMetadata = hasAnyAncestor(hasTestTag("bubble_inline_metadata_msg-out-meta"))
        composeRule.onNode(hasText("Delivered", substring = true) and inInlineMetadata).assertIsDisplayed()
        composeRule.onNode(hasText("SIM 1", substring = true) and inInlineMetadata).assertIsDisplayed()

        val moreButton = composeRule.onNodeWithTag("bubble_metadata_more_msg-out-meta")
        moreButton
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("More message actions")
            .performClick()
        composeRule.waitForIdle()

        assertEquals("msg-out-meta", openedActionsForId)
        composeRule.onNodeWithTag("bubble_inline_metadata_msg-out-meta").assertDoesNotExist()
    }

    @Test
    fun messageBubble_inlineMetadataWrapsCleanlyAt200PercentFontScale() {
        val outbound = sampleEvaluatedMessage(messageId = "msg-out-200", body = "Checking details at 200%")
        composeRule.setContent {
            val currentDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = currentDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state =
                            ConversationMoveUiState(
                                threadHeader = sampleHeader,
                                messages = listOf(outbound),
                                selectedMessageId = null,
                                activeSheetMode = ActiveSheetMode.NONE,
                                outboundMetaByMessageId =
                                    mapOf(
                                        "msg-out-200" to
                                            OutboundMessageMeta(
                                                providerUri = "content://sms/200",
                                                status = OutboundMessageStatus.SENT,
                                                simLabel = "SIM 2 · Airtel",
                                                subscriptionId = 2,
                                                deliveryReportStatus = SmsDeliveryReportStatus.DELIVERED,
                                            ),
                                    ),
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("outbound_sms_bubble_msg-out-200").performClick()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bubble_inline_metadata_msg-out-200").assertIsDisplayed()
        composeRule
            .onNodeWithTag("bubble_metadata_more_msg-out-200")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun conversationReplyBar_focusesReplyInputAndShowsKeyboardOnQuotedReplyAndFailedEdit() {
        var quotedReply by mutableStateOf<QuotedReplyTarget?>(null)
        var editingFailed by mutableStateOf<EditingFailedMessageTarget?>(null)
        var showKeyboardCount = 0
        val fakeKeyboardController =
            object : SoftwareKeyboardController {
                override fun show() {
                    showKeyboardCount += 1
                }

                override fun hide() = Unit
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides fakeKeyboardController) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state =
                            ConversationMoveUiState(
                                threadHeader = sampleHeader,
                                messages = emptyList(),
                                selectedMessageId = null,
                                activeSheetMode = ActiveSheetMode.NONE,
                                activeQuotedReply = quotedReply,
                                editingFailedMessage = editingFailed,
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, showKeyboardCount)

        quotedReply =
            QuotedReplyTarget(
                messageId = "msg-q-1",
                senderLabel = "AX-HDFCBK-S",
                previewText = "Debit alert",
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_reply_input").assertIsFocused()
        assertEquals(1, showKeyboardCount)

        quotedReply = null
        composeRule.waitForIdle()

        editingFailed =
            EditingFailedMessageTarget(
                messageId = "msg-fail-1",
                providerUri = "content://sms/55",
                originalBody = "Retry me",
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_reply_input").assertIsFocused()
        assertEquals(2, showKeyboardCount)
    }

    @Test
    fun conversationReplyBar_skipsAutoKeyboardPopupWhenTalkBackIsActive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessibilityManager =
            context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val shadowA11y = shadowOf(accessibilityManager)
        shadowA11y.setEnabled(true)
        shadowA11y.setTouchExplorationEnabled(true)
        try {
            var quotedReply by mutableStateOf<QuotedReplyTarget?>(null)
            var showKeyboardCount = 0
            val fakeKeyboardController =
                object : SoftwareKeyboardController {
                    override fun show() {
                        showKeyboardCount += 1
                    }

                    override fun hide() = Unit
                }

            composeRule.setContent {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides fakeKeyboardController) {
                    MySmsTheme {
                        ConversationMoveRuleScreen(
                            state =
                                ConversationMoveUiState(
                                    threadHeader = sampleHeader,
                                    messages = emptyList(),
                                    selectedMessageId = null,
                                    activeSheetMode = ActiveSheetMode.NONE,
                                    activeQuotedReply = quotedReply,
                                ),
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            quotedReply =
                QuotedReplyTarget(
                    messageId = "msg-q-tb",
                    senderLabel = "AX-HDFCBK-S",
                    previewText = "Debit alert",
                )
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("conversation_reply_input").assertIsFocused()
            assertEquals(
                "Auto-keyboard popup must be skipped when TalkBack touch exploration is active",
                0,
                showKeyboardCount,
            )
        } finally {
            shadowA11y.setTouchExplorationEnabled(false)
            shadowA11y.setEnabled(false)
        }
    }

    private fun sampleEvaluatedMessage(
        messageId: String = "msg-sheet-1",
        body: String = "HDFC Bank alert: Rs 1,250 debited.",
    ): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = messageId,
                    sender = "AX-HDFCBK-S",
                    body = body,
                    timestampEpochMs = 1_764_000_000_000L,
                    formattedTime = "10:15 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = messageId,
                    category = SmsCategory.TRANSACTIONS,
                    labels = emptySet(),
                    transactionScore = 0.95,
                    promotionScore = 0.0,
                    confidence = 0.98,
                    traiHeader = sampleHeader,
                    normalizedTemplateHash = "hash-sheet-1",
                    winningRuleId = "trai_service_txn",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = TraiSuffix.S,
                            traiSignalSummary = "TRAI service suffix -S",
                            traiPriorWeight = 0.8,
                            winningRuleId = "trai_service_txn",
                            winningSignalSummary = "Bank debit pattern matched",
                            compactCardSummary = "Transactions",
                            passbookNote = "Included in monthly spend",
                        ),
                ),
            financialTransaction = null,
        )
}
