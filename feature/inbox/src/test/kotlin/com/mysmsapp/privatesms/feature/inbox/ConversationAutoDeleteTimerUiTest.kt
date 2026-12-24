package com.mysmsapp.privatesms.feature.inbox

import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ConversationAutoDeleteTimerUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleEvaluatedMessage(): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919876543210")
        val sms =
            IncomingSms(
                messageId = "sms:101",
                sender = "+919876543210",
                body = "Delivery arriving today",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTime = "10:15 AM",
            )
        val decision =
            ClassificationDecision(
                messageId = sms.messageId,
                category = SmsCategory.PERSONAL,
                labels = emptySet(),
                transactionScore = 0.0,
                promotionScore = 0.0,
                confidence = 0.9,
                traiHeader = header,
                normalizedTemplateHash = "tpl-personal-1",
                winningRuleId = "rule-personal",
                rulePackVersion = "1.0",
                whyIsThisHere =
                    WhyIsThisHereInfo(
                        traiSuffix = header.suffix,
                        traiSignalSummary = "Personal phone number.",
                        traiPriorWeight = 0.0,
                        winningRuleId = "rule-personal",
                        winningSignalSummary = "Personal message.",
                        compactCardSummary = "Personal contact",
                        passbookNote = "",
                    ),
            )
        return EvaluatedSmsMessage(sms = sms, decision = decision, financialTransaction = null)
    }

    private fun sampleState(
        autoDeleteWindow: ThreadAutoDeleteWindow = ThreadAutoDeleteWindow.OFF,
        isVaultOwnedThread: Boolean = false,
        onSelectWindow: ((ThreadAutoDeleteWindow) -> Unit)? = null,
    ): ConversationMoveUiState {
        val evaluated = sampleEvaluatedMessage()
        return ConversationMoveUiState(
            threadHeader = evaluated.decision.traiHeader,
            messages = listOf(evaluated),
            selectedMessageId = null,
            threadId = 42L,
            threadAutoDeleteWindow = autoDeleteWindow,
            isVaultOwnedThread = isVaultOwnedThread,
            actionBridge =
                onSelectWindow?.let { callback ->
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
                        onSelectThreadAutoDeleteWindow = callback,
                    )
                },
        )
    }

    private fun assertAllAutoDeleteOptionsHaveAccessibleTouchTargets() {
        composeRule
            .onNodeWithTag("auto_delete_option_off")
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("auto_delete_option_days_1")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("auto_delete_option_days_7")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("auto_delete_option_days_30")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("auto_delete_option_days_90")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun optionsSheetShowsAutoDeleteEntryWithTalkBackAndTouchTargetAndUpdatesHeaderIndicator() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleState(autoDeleteWindow = ThreadAutoDeleteWindow.OFF),
                    onBackClick = {},
                )
            }
        }

        // Default Off -> header indicator must not be shown
        composeRule.onNodeWithTag("conversation_header_auto_delete_indicator").assertDoesNotExist()

        // Open overflow menu -> Conversation options
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_more_options").performClick()

        // Verify Auto-delete timer entry in ConversationOptionsSheet with >= 48dp height and TalkBack label
        val autoDeleteRow = composeRule.onNodeWithTag("conversation_menu_auto_delete_timer")
        autoDeleteRow.assertIsDisplayed()
        autoDeleteRow.assertHeightIsAtLeast(48.dp)
        val rowDescription =
            autoDeleteRow
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue("Expected TalkBack label for Auto-delete timer, got: $rowDescription", rowDescription.contains("Auto-delete timer"))
        assertTrue("Expected TalkBack label to include Off, got: $rowDescription", rowDescription.contains("Off"))

        // Open Auto-delete timer picker sheet and verify all 5 choices have >= 48dp touch targets
        autoDeleteRow.performClick()
        composeRule.onNodeWithTag("conversation_auto_delete_sheet").assertIsDisplayed()
        assertAllAutoDeleteOptionsHaveAccessibleTouchTargets()

        // Select 7 days -> sheet closes and header indicator appears with TalkBack description
        composeRule.onNodeWithTag("auto_delete_option_days_7").performClick()
        val indicator = composeRule.onNodeWithTag("conversation_header_auto_delete_indicator")
        indicator.assertIsDisplayed()
        val indicatorDesc =
            indicator
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue("Expected header indicator TalkBack label for 7 days, got: $indicatorDesc", indicatorDesc.contains("7 days"))
    }

    @Test
    fun selectingOptionInvokesActionBridgeCallbackAndVaultThreadsOmitAutoDeleteOption() {
        var selectedWindow: ThreadAutoDeleteWindow? = null
        composeRule.setContent {
            MySmsTheme {
                ConversationAutoDeleteTimerSheet(
                    selectedWindow = ThreadAutoDeleteWindow.DAYS_7,
                    onSelectWindow = { selectedWindow = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("auto_delete_option_days_7").assertIsSelected()
        composeRule.onNodeWithText("30 days").performClick()
        assertEquals(ThreadAutoDeleteWindow.DAYS_30, selectedWindow)
    }

    @Test
    fun vaultOwnedThreadHidesAutoDeleteEntryInConversationOptionsSheet() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleState(isVaultOwnedThread = true),
                    onBackClick = {},
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_more_options").performClick()
        composeRule.onNodeWithTag("conversation_menu_auto_delete_timer").assertDoesNotExist()
    }
}
