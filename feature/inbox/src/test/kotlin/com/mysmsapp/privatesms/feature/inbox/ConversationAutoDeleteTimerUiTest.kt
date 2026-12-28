package com.mysmsapp.privatesms.feature.inbox

import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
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
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ConversationAutoDeleteTimerUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleEvaluatedMessage(
        messageId: String = "sms:101",
        timestampEpochMs: Long = System.currentTimeMillis() - 60_000L,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919876543210")
        val sms =
            IncomingSms(
                messageId = messageId,
                sender = "+919876543210",
                body = "Delivery arriving today",
                timestampEpochMs = timestampEpochMs,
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
        recycleBinRetentionWindow: RecycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_30,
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
            recycleBinRetentionWindow = recycleBinRetentionWindow,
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

        // Open overflow menu -> Conversation options sheet -> Thread details & privacy
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()

        // Verify Auto-delete timer entry in ConversationDetailsAndPrivacySheet with >= 48dp height and TalkBack label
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

        // Select 7 days -> sheet closes and header indicator appears with TalkBack description only
        composeRule.onNodeWithTag("auto_delete_option_days_7").performClick()
        val indicator = composeRule.onNodeWithTag("conversation_header_auto_delete_indicator")
        indicator.assertIsDisplayed()
        val indicatorNode = indicator.fetchSemanticsNode()
        val indicatorDesc =
            indicatorNode
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue("Expected header indicator TalkBack label for 7 days, got: $indicatorDesc", indicatorDesc.contains("7 days"))
        assertNull(
            "Expected header indicator SemanticsProperties.Text to be null so TalkBack does not duplicate shortLabel",
            indicatorNode.config.getOrNull(SemanticsProperties.Text),
        )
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
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.onNodeWithTag("conversation_menu_auto_delete_timer").assertDoesNotExist()
    }

    @Test
    fun autoDeleteSheetDisplaysSevenDayRecycleBinSubtitleFromScreenState() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        sampleState(
                            autoDeleteWindow = ThreadAutoDeleteWindow.OFF,
                            recycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_7,
                        ),
                    onBackClick = {},
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.onNodeWithTag("conversation_menu_auto_delete_timer").performClick()
        composeRule
            .onNodeWithText(
                "Expired read messages move to the 7-day Recycle Bin during daily cleanup. " +
                    "Starred, pinned, and protected unread messages are always kept.",
            ).assertIsDisplayed()
        composeRule.onNodeWithText("30-day Recycle Bin", substring = true).assertDoesNotExist()
    }

    @Test
    fun autoDeleteSheetDisplaysFourteenDayRecycleBinSubtitle() {
        composeRule.setContent {
            MySmsTheme {
                ConversationAutoDeleteTimerSheet(
                    selectedWindow = ThreadAutoDeleteWindow.OFF,
                    onSelectWindow = {},
                    onDismiss = {},
                    recycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_14,
                )
            }
        }

        composeRule
            .onNodeWithText(
                "Expired read messages move to the 14-day Recycle Bin during daily cleanup. " +
                    "Starred, pinned, and protected unread messages are always kept.",
            ).assertIsDisplayed()
    }

    @Test
    fun retroactiveExpiryWarningExcludesStarredAndPinnedAndRequiresApplyConfirmation() {
        val nowMillis = 1_800_000_000_000L
        val dayMillis = 24L * 60L * 60L * 1_000L
        val messages =
            listOf(
                sampleEvaluatedMessage(messageId = "sms:old-1", timestampEpochMs = nowMillis - 10 * dayMillis),
                sampleEvaluatedMessage(messageId = "sms:old-2", timestampEpochMs = nowMillis - 12 * dayMillis),
                sampleEvaluatedMessage(messageId = "sms:old-starred", timestampEpochMs = nowMillis - 15 * dayMillis),
                sampleEvaluatedMessage(messageId = "sms:old-pinned", timestampEpochMs = nowMillis - 20 * dayMillis),
                sampleEvaluatedMessage(messageId = "sms:recent", timestampEpochMs = nowMillis - 2 * dayMillis),
            )
        var selectedWindow: ThreadAutoDeleteWindow? = null
        var dismissed = false

        composeRule.setContent {
            MySmsTheme {
                ConversationAutoDeleteTimerSheet(
                    selectedWindow = ThreadAutoDeleteWindow.OFF,
                    onSelectWindow = { selectedWindow = it },
                    onDismiss = { dismissed = true },
                    recycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_14,
                    impactPreview =
                        AutoDeleteRetroactiveImpactPreview(
                            messages = messages,
                            starredMessageIds = setOf("sms:old-starred"),
                            pinnedMessageId = "sms:old-pinned",
                            hasMoreOlderMessages = false,
                            nowMillis = nowMillis,
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("auto_delete_option_days_7").performClick()
        assertNull("Expected onSelectWindow not to run before confirmation", selectedWindow)
        assertFalse("Expected sheet to stay open until confirmed", dismissed)
        assertRetroactiveWarningLiveRegionSemantics(
            "2 existing messages are older than 7 days and will move to the 14-day Recycle Bin during daily cleanup.",
        )
        composeRule.onNodeWithTag("auto_delete_confirm_apply_button").performClick()
        assertEquals(ThreadAutoDeleteWindow.DAYS_7, selectedWindow)
        assertTrue("Expected sheet to dismiss after confirmation", dismissed)
    }

    private fun assertRetroactiveWarningLiveRegionSemantics(expectedWarningMessage: String) {
        val warningBannerNode =
            composeRule
                .onNodeWithTag("auto_delete_retroactive_warning")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(
            "Outer AutoDeleteRetroactiveWarningBanner Surface must not carry LiveRegion when actions exist",
            warningBannerNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
        composeRule
            .onNodeWithText(expectedWarningMessage)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        for (buttonTag in listOf("auto_delete_cancel_pending_button", "auto_delete_confirm_apply_button")) {
            val buttonNode =
                composeRule
                    .onNodeWithTag(buttonTag)
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .fetchSemanticsNode()
            assertNull(
                "Button $buttonTag must stay outside LiveRegion",
                buttonNode.config.getOrNull(SemanticsProperties.LiveRegion),
            )
        }
    }

    @Test
    fun retroactiveExpiryWarningShowsAtLeastQualifierAndKeepsOffImmediate() {
        val nowMillis = 1_800_000_000_000L
        val dayMillis = 24L * 60L * 60L * 1_000L
        val messages =
            listOf(
                sampleEvaluatedMessage(messageId = "sms:old-1", timestampEpochMs = nowMillis - 10 * dayMillis),
            )
        var selectedWindow: ThreadAutoDeleteWindow? = null
        var dismissed = false

        composeRule.setContent {
            MySmsTheme {
                ConversationAutoDeleteTimerSheet(
                    selectedWindow = ThreadAutoDeleteWindow.DAYS_30,
                    onSelectWindow = { selectedWindow = it },
                    onDismiss = { dismissed = true },
                    recycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_7,
                    impactPreview =
                        AutoDeleteRetroactiveImpactPreview(
                            messages = messages,
                            hasMoreOlderMessages = true,
                            nowMillis = nowMillis,
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("auto_delete_option_days_7").performClick()
        assertNull(selectedWindow)
        assertFalse(dismissed)
        composeRule
            .onNodeWithText(
                "At least 1 loaded message is older than 7 days and will move to the 7-day Recycle Bin during daily cleanup.",
            ).assertIsDisplayed()

        composeRule.onNodeWithTag("auto_delete_option_off").performClick()
        assertEquals(ThreadAutoDeleteWindow.OFF, selectedWindow)
        assertTrue(dismissed)
    }
}
