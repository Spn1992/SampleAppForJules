package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationDoubleTapAccessibilityAndFeedbackTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleHeader = TraiHeaderParser.parse("+15551234567")

    @Test
    fun bubbleCustomActions_exposesAndInvokesConfiguredDoubleTapAction() {
        val starredIds = mutableListOf<String>()
        val msg = sampleMessage(id = "m_a11y", body = "Accessible message")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = baseState(messages = listOf(msg), doubleTapAction = ConversationDoubleTapAction.STAR),
                    onToggleStarMessage = { starredIds.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        val node = composeRule.onNodeWithTag("sms_bubble_m_a11y").fetchSemanticsNode()
        val actions = node.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        val starAction = actions.firstOrNull { it.label == "Star message" }
        assertNotNull("Expected 'Star message' custom accessibility action", starAction)

        composeRule.runOnIdle {
            assertTrue(starAction!!.action())
        }
        assertEquals(listOf("m_a11y"), starredIds)
    }

    @Test
    fun bubbleCustomActions_omitsDoubleTapActionWhenOffOrInSelectionMode() {
        val msgOff = sampleMessage(id = "m_off", body = "Default off")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = baseState(messages = listOf(msgOff), doubleTapAction = ConversationDoubleTapAction.OFF),
                )
            }
        }
        composeRule.waitForIdle()

        val offActions =
            composeRule
                .onNodeWithTag("sms_bubble_m_off")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .map { it.label }
        assertFalse(offActions.contains("Star message"))
        assertFalse(offActions.contains("Copy message"))
        assertFalse(offActions.contains("Quick react"))
    }

    @Test
    fun bubbleCustomActions_omitsDoubleTapActionDuringSelectionMode() {
        val msgSel = sampleMessage(id = "m_sel", body = "Selected message")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        baseState(
                            messages = listOf(msgSel),
                            doubleTapAction = ConversationDoubleTapAction.COPY,
                            selectedMessageIds = setOf("m_sel"),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val selActions =
            composeRule
                .onNodeWithTag("sms_bubble_m_sel")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .map { it.label }
        assertFalse(selActions.contains("Copy message"))
    }

    @Test
    fun doubleTapCopyOnBlankBody_showsTransientFeedbackWithoutCopying() {
        val copied = mutableListOf<String>()
        val feedbackMessages = mutableListOf<String>()
        val blankMsg = sampleMessage(id = "m_blank", body = "   ")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = baseState(messages = listOf(blankMsg), doubleTapAction = ConversationDoubleTapAction.COPY),
                    onCopyMessage = { copied.add(it) },
                    onShowActionFeedback = { feedbackMessages.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sms_bubble_m_blank").performTouchInput { doubleClick() }
        composeRule.waitForIdle()

        assertTrue(copied.isEmpty())
        assertEquals(listOf("No text to copy in this message"), feedbackMessages)
    }

    @Test
    fun doubleTapQuickReactWithoutDefaultSmsRole_doesNotSendAndShowsFeedback() {
        val reactions = mutableListOf<Pair<String, String>>()
        val feedbackMessages = mutableListOf<String>()
        val msg = sampleMessage(id = "m_role", body = "Hello")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        baseState(
                            messages = listOf(msg),
                            doubleTapAction = ConversationDoubleTapAction.QUICK_REACT,
                            isSmsRoleHeld = false,
                        ).copy(actionBridge = quickReactBridge { item, emoji -> reactions.add(item.sms.messageId to emoji) }),
                    onShowActionFeedback = { feedbackMessages.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sms_bubble_m_role").performTouchInput { doubleClick() }
        composeRule.waitForIdle()

        assertTrue(reactions.isEmpty())
        assertEquals(listOf("Set as default SMS app to send quick reactions"), feedbackMessages)
    }

    @Test
    fun doubleTapQuickReactWhileSendingInFlight_doesNotSendAndShowsFeedback() {
        val reactions = mutableListOf<Pair<String, String>>()
        val feedbackMessages = mutableListOf<String>()
        val msg = sampleMessage(id = "m_busy", body = "Hello")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        baseState(
                            messages = listOf(msg),
                            doubleTapAction = ConversationDoubleTapAction.QUICK_REACT,
                            isSendingReply = true,
                        ).copy(actionBridge = quickReactBridge { item, emoji -> reactions.add(item.sms.messageId to emoji) }),
                    onShowActionFeedback = { feedbackMessages.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sms_bubble_m_busy").performTouchInput { doubleClick() }
        composeRule.waitForIdle()

        assertTrue(reactions.isEmpty())
        assertEquals(listOf("Wait for the current message to finish sending"), feedbackMessages)
    }

    private fun quickReactBridge(onReact: (EvaluatedSmsMessage, String) -> Unit): ConversationActionBridge =
        ConversationActionBridge(
            onToggleMuteChat = {},
            onSelectNotificationMode = {},
            onSnoozeChat = {},
            onClearChatSnooze = {},
            onScheduleRemindMe = { _, _ -> },
            onReportNotSpam = {},
            onEmptySpam = {},
            onSetCustomScheduleEpochMillis = {},
            onEditScheduledMessage = { _, _, _ -> },
            onSendScheduledMessageNow = {},
            onCancelScheduledMessage = {},
            onSelectChatThemeColor = {},
            onSendQuickReaction = onReact,
        )

    private fun baseState(
        messages: List<EvaluatedSmsMessage>,
        doubleTapAction: ConversationDoubleTapAction = ConversationDoubleTapAction.DEFAULT,
        selectedMessageIds: Set<String> = emptySet(),
        isSmsRoleHeld: Boolean = true,
        isSendingReply: Boolean = false,
    ): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = sampleHeader,
            messages = messages,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            doubleTapMessageAction = doubleTapAction,
            selectedMessageIds = selectedMessageIds,
            isSmsRoleHeld = isSmsRoleHeld,
            isSendingReply = isSendingReply,
        )

    private fun sampleMessage(
        id: String,
        body: String,
    ): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "+15551234567",
                    body = body,
                    timestampEpochMs = 1_700_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    customFolderName = null,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.9,
                    traiHeader = sampleHeader,
                    phishingBanner = null,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "rule-$id",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = sampleHeader.suffix,
                            traiSignalSummary = "Personal",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-$id",
                            winningSignalSummary = "Personal",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
}
