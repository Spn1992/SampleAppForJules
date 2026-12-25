package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ConversationActionsAndCustomFolderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleOtpMessage(): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("AX-HDFCBK-S")
        val sms =
            IncomingSms(
                messageId = "sms-otp-1",
                sender = "AX-HDFCBK-S",
                body = "Use OTP 482913 to authorize your INR 2,499 UPI payment. Do not share with anyone.",
                timestampEpochMs = 1_710_000_000_000L,
                formattedTime = "10:15 AM",
            )
        val decision =
            ClassificationDecision(
                messageId = sms.messageId,
                category = SmsCategory.TRANSACTIONS,
                labels = setOf(MessageLabel.OTP),
                transactionScore = 0.95,
                promotionScore = 0.05,
                confidence = 0.95,
                traiHeader = header,
                normalizedTemplateHash = "tpl-otp-1",
                winningRuleId = "rule-otp-anchor",
                rulePackVersion = "1.0",
                whyIsThisHere =
                    WhyIsThisHereInfo(
                        traiSuffix = header.suffix,
                        traiSignalSummary = "Header AX-HDFCBK-S indicates a service message.",
                        traiPriorWeight = 0.6,
                        winningRuleId = "rule-otp-anchor",
                        winningSignalSummary = "OTP verification anchor detected.",
                        compactCardSummary = "TRAI -S header with OTP anchor",
                        passbookNote = "OTP excluded from passbook ledger.",
                    ),
            )
        return EvaluatedSmsMessage(
            sms = sms,
            decision = decision,
            financialTransaction = null,
        )
    }

    @Test
    fun messageActionsSheet_showsOtpCopyAndActions_andCapturesScreenshot() {
        var copiedOtp: String? = null
        var copiedBody: String? = null
        var moveClicked = false
        var blockClicked = false
        var reportClicked = false
        var trashClicked = false

        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                messages = listOf(sampleOtpMessage()),
                selectedMessageId = "sms-otp-1",
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTIONS,
                selectedCustomFolderName = "Bank Alerts",
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onCopyOtp = { copiedOtp = it },
                    onCopyMessage = { copiedBody = it },
                    onOpenMoveAndSetRuleFromActions = { moveClicked = true },
                    onBlockSender = { blockClicked = true },
                    onReportSpam1909 = { reportClicked = true },
                    onMoveConversationToTrash = { trashClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag("message_actions_bottom_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("message_actions_otp_badge").assertIsDisplayed()
        composeRule.onNodeWithText("OTP 482913").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_copy_otp").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_copy_message").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_move_and_set_rule").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_block_sender").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_report_1909").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_move_to_trash").assertIsDisplayed()

        composeRule.onRoot().captureRoboImage("src/test/screenshots/message_actions_sheet.png")

        composeRule.onNodeWithTag("message_action_copy_otp").performClick()
        assertEquals("482913", copiedOtp)

        composeRule.onNodeWithTag("message_action_copy_message").performClick()
        assertTrue(copiedBody.orEmpty().contains("482913"))

        composeRule.onNodeWithTag("message_action_move_and_set_rule").performClick()
        assertTrue(moveClicked)

        composeRule.onNodeWithTag("message_action_block_sender").performClick()
        assertTrue(blockClicked)

        composeRule.onNodeWithTag("message_action_report_1909").performClick()
        assertTrue(reportClicked)

        composeRule.onNodeWithTag("message_action_move_to_trash").performClick()
        assertTrue(trashClicked)
    }

    @Test
    fun customFolderOverlay_createsNamedFolder_andUpdatesMoveCta() {
        var selectedFolder: String? = null
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                messages = listOf(sampleOtpMessage()),
                selectedMessageId = "sms-otp-1",
                activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
                selectedDestination = SmsCategory.CUSTOM_FOLDER,
                selectedScope = RuleScope.SIMILAR_MESSAGES,
                customFolders = listOf("Bills", "Travel"),
                selectedCustomFolderName = "Tax Receipts",
                showCustomFolderDialog = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onSelectCustomFolder = { selectedFolder = it },
                )
            }
        }

        composeRule.onNodeWithTag("custom_folder_picker_card").assertIsDisplayed()
        composeRule.onNodeWithTag("custom_folder_option_Bills").assertIsDisplayed()
        composeRule.onNodeWithTag("custom_folder_name_input").performTextInput("Receipts")
        composeRule.onNodeWithTag("custom_folder_save_button").performClick()
        assertEquals("Receipts", selectedFolder)
        composeRule.onNodeWithText("Move to Tax Receipts").assertIsDisplayed()
    }

    @Test
    fun overflowMenu_exposesBlockSenderAndReport1909() {
        var blocked = false
        var reported = false
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("VM-SPAMCO-P"),
                messages = listOf(sampleOtpMessage()),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onBlockSender = { blocked = true },
                    onReportSpam1909 = { reported = true },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.onNodeWithTag("conversation_menu_block_sender").assertIsDisplayed().performClick()
        assertTrue(blocked)

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.onNodeWithTag("conversation_menu_report_1909").assertIsDisplayed().performClick()
        assertTrue(reported)
    }

    @Test
    fun allMessagesScreen_clickingCardInvokesNavigationCallback() {
        var clickedSmsId: String? = null
        val records =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-42",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Your account was debited by INR 500.",
                    timestampEpochMillis = 1_710_000_000_000L,
                    category = "Transactions",
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = records,
                    highlightedSmsId = null,
                    onMessageClick = { clickedSmsId = it.smsId },
                )
            }
        }

        composeRule.onNodeWithTag("all_messages_card_sms-42").assertIsDisplayed().performClick()
        assertEquals("sms-42", clickedSmsId)
    }
}
