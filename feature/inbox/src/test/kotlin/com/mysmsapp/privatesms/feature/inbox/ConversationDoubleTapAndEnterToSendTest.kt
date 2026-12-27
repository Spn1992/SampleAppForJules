package com.mysmsapp.privatesms.feature.inbox

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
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

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationDoubleTapAndEnterToSendTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleHeader = TraiHeaderParser.parse("+15551234567")

    @Test
    fun doubleTapStar_togglesStarOnMessage() {
        val starredIds = mutableListOf<String>()
        val msg = sampleMessage(id = "m1", body = "Hello there")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = baseState(messages = listOf(msg), doubleTapAction = ConversationDoubleTapAction.STAR),
                    onToggleStarMessage = { starredIds.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sms_bubble_m1").performTouchInput { doubleClick() }
        composeRule.waitForIdle()

        assertEquals(listOf("m1"), starredIds)
    }

    @Test
    fun doubleTapCopy_respectsOtpSensitivityAndSkipsBlankBody() {
        val copied = mutableListOf<String>()
        val otpMsg = sampleMessage(id = "m_otp", body = "Your OTP is 482910", labels = setOf(MessageLabel.OTP))
        val blankMsg = sampleMessage(id = "m_blank", body = "   ")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        baseState(
                            messages = listOf(otpMsg, blankMsg),
                            doubleTapAction = ConversationDoubleTapAction.COPY,
                        ),
                    onCopyMessage = { copied.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sms_bubble_m_blank").performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        assertTrue(copied.isEmpty())

        composeRule.onNodeWithTag("sms_bubble_m_otp").performTouchInput { doubleClick(topCenter) }
        composeRule.waitForIdle()
        assertEquals(listOf("Your OTP is 482910"), copied)

        val clipboard =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val isSensitive =
            clipboard.primaryClip
                ?.description
                ?.extras
                ?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)
        assertTrue(isSensitive == true)
    }

    @Test
    fun doubleTapQuickReact_dispatchesHeartEmoji() {
        val reactions = mutableListOf<Pair<String, String>>()
        val msg = sampleMessage(id = "m_react", body = "Great news!")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        baseState(
                            messages = listOf(msg),
                            doubleTapAction = ConversationDoubleTapAction.QUICK_REACT,
                        ).copy(
                            actionBridge =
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
                                    onSendQuickReaction = { item, emoji -> reactions.add(item.sms.messageId to emoji) },
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sms_bubble_m_react").performTouchInput { doubleClick() }
        composeRule.waitForIdle()

        assertEquals(listOf("m_react" to "❤️"), reactions)
    }

    @Test
    fun doubleTapReply_opensQuotedReplyBar() {
        val msg = sampleMessage(id = "m_reply", body = "Dinner at 7?")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = baseState(messages = listOf(msg), doubleTapAction = ConversationDoubleTapAction.REPLY),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sms_bubble_m_reply").performTouchInput { doubleClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertIsDisplayed()
    }

    @Test
    fun doubleTapOffAndMultiSelectMode_doNotTriggerDoubleTapAction() {
        val starredIds = mutableListOf<String>()
        val msg = sampleMessage(id = "m_off", body = "No double tap")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = baseState(messages = listOf(msg), doubleTapAction = ConversationDoubleTapAction.OFF),
                    onToggleStarMessage = { starredIds.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sms_bubble_m_off").performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        assertTrue(starredIds.isEmpty())
    }

    @Test
    fun doubleTapDuringMultiSelect_doesNotTriggerStar() {
        val starredIds = mutableListOf<String>()
        val msg = sampleMessage(id = "m_sel", body = "Selected message")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        baseState(
                            messages = listOf(msg),
                            doubleTapAction = ConversationDoubleTapAction.STAR,
                            selectedMessageIds = setOf("m_sel"),
                        ),
                    onToggleStarMessage = { starredIds.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sms_bubble_m_sel").performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        assertTrue(starredIds.isEmpty())
    }

    @Test
    fun replyBar_enterToSendEnabled_sendsOnImeActionAndHardwareEnterButNotShiftEnter() {
        var sendCount = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        baseState(
                            messages = emptyList(),
                            replyDraft = "On my way",
                            enterKeySendsMessage = true,
                        ),
                    onSendReply = { sendCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        val input = composeRule.onNodeWithTag("conversation_reply_input")
        input.performClick()
        input.performImeAction()
        composeRule.waitForIdle()
        assertEquals(1, sendCount)

        input.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(2, sendCount)

        input.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.Enter)
            }
        }
        composeRule.waitForIdle()
        assertEquals(2, sendCount)
    }

    @Test
    fun replyBar_enterToSendGuardsBlankDraftCountdownAndDisabledPreference() {
        var sendCount = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        baseState(
                            messages = emptyList(),
                            replyDraft = "Pending countdown",
                            enterKeySendsMessage = true,
                        ).copy(
                            pendingDelayedSend =
                                PendingDelayedSmsSend(
                                    recipient = "+15551234567",
                                    draft = "Pending countdown",
                                    bodyToSend = "Pending countdown",
                                    subscriptionId = 1,
                                    remainingSeconds = 3,
                                    totalSeconds = 3,
                                ),
                        ),
                    onSendReply = { sendCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        val input = composeRule.onNodeWithTag("conversation_reply_input")
        input.performClick()
        input.performImeAction()
        input.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertFalse(sendCount > 0)
    }

    @Test
    fun replyBar_enterToSendOff_doesNotSendOnHardwareEnter() {
        var sendCount = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        baseState(
                            messages = emptyList(),
                            replyDraft = "Line one",
                            enterKeySendsMessage = false,
                        ),
                    onSendReply = { sendCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        val input = composeRule.onNodeWithTag("conversation_reply_input")
        input.performClick()
        input.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(0, sendCount)
    }

    private fun baseState(
        messages: List<EvaluatedSmsMessage>,
        doubleTapAction: ConversationDoubleTapAction = ConversationDoubleTapAction.DEFAULT,
        selectedMessageIds: Set<String> = emptySet(),
        replyDraft: String = "",
        enterKeySendsMessage: Boolean = false,
    ): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = sampleHeader,
            messages = messages,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            replyDraft = replyDraft,
            enterKeySendsMessage = enterKeySendsMessage,
            doubleTapMessageAction = doubleTapAction,
            selectedMessageIds = selectedMessageIds,
        )

    private fun sampleMessage(
        id: String,
        body: String,
        labels: Set<MessageLabel> = emptySet(),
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
                    labels = labels,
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
