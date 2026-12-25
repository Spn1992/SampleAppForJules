package com.mysmsapp.privatesms.feature.inbox

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveS1InboxImprovementsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `MessageActionBar Select text opens scrollable SelectionContainer sheet and Copy all preserves OTP sensitivity`() {
        val otpMessage =
            sampleMessage(
                id = "otp-1",
                body = "Your verification code is 482913. Reference: INV-9921.",
                labels = setOf(MessageLabel.OTP),
            )
        var copiedBody: String? = null
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                messages = listOf(otpMessage),
                selectedMessageId = otpMessage.sms.messageId,
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onCopyMessage = { copiedBody = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_action_select_text").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("select_text_bottom_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithTag("select_text_sheet_title")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag("select_text_body").assertIsDisplayed()
        composeRule
            .onNodeWithTag("select_text_copy_all_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(otpMessage.sms.body, copiedBody)
        val clipboard =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        assertEquals(otpMessage.sms.body, clip?.getItemAt(0)?.text?.toString())
        assertTrue(
            "OTP body copied from Select text sheet must set EXTRA_IS_SENSITIVE",
            clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
        )
    }

    @Test
    fun `MessageActionsBottomSheetContent shows Select text for non-blank body and opens Select text sheet`() {
        val message = sampleMessage(id = "msg-1", body = "Booking code PNR-88412 for flight AI-202.")
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = listOf(message),
                selectedMessageId = message.sms.messageId,
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTIONS,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_action_select_text").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("select_text_bottom_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithTag("select_text_body")
            .assertIsDisplayed()
            .assertTextEquals(message.sms.body)
    }

    @Test
    fun `Select text is hidden for blank MMS messages in both MessageActionBar and MessageActionsBottomSheetContent`() {
        val blankMms = sampleMessage(id = "mms:42", body = "   ")
        var sheetMode by mutableStateOf(ActiveSheetMode.MESSAGE_ACTION_BAR)

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919820144120"),
                            messages = listOf(blankMms),
                            selectedMessageId = blankMms.sms.messageId,
                            activeSheetMode = sheetMode,
                        ),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_select_text").assertDoesNotExist()

        sheetMode = ActiveSheetMode.MESSAGE_ACTIONS
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_select_text").assertDoesNotExist()
    }

    @Test
    fun `MessageDetailsFormatter populates bodyText for non-blank body and MessageDetailsBottomSheetContent renders selectable body`() {
        val sms = sampleMessage(id = "sms-details-1", body = "Order #99214 arrives tomorrow.")
        val blankMms = sampleMessage(id = "mms:99", body = "")

        val populatedDetails = MessageDetailsFormatter.build(sms)
        val blankDetails = MessageDetailsFormatter.build(blankMms)

        assertEquals(sms.sms.body, populatedDetails.bodyText)
        assertNull(blankDetails.bodyText)

        var details by mutableStateOf(populatedDetails)
        composeRule.setContent {
            MySmsTheme {
                MessageDetailsBottomSheetContent(details = details)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_details_body_section").assertIsDisplayed()
        composeRule
            .onNodeWithTag("message_details_selectable_body")
            .assertIsDisplayed()
            .assertTextEquals(sms.sms.body)

        details = blankDetails
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_details_body_section").assertDoesNotExist()
    }

    @Test
    fun `ConversationMoveRuleScreen BackHandler dismisses text size control bar when open`() {
        val msg = sampleMessage(id = "m1", body = "Hello there")
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = listOf(msg),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_text_size").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_text_size_bar").assertIsDisplayed()

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_text_size_bar").assertDoesNotExist()
        assertFalse(composeRule.activity.isFinishing)
    }

    private fun sampleMessage(
        id: String,
        body: String,
        labels: Set<MessageLabel> = emptySet(),
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919820144120")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "+919820144120",
                    body = body,
                    timestampEpochMs = 1_710_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = labels,
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.99,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "personal_default",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = TraiSuffix.NONE,
                            traiSignalSummary = "Personal",
                            traiPriorWeight = 0.0,
                            winningRuleId = "personal_default",
                            winningSignalSummary = "Personal",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
