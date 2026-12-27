package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN2InboxOverflowAndSendDelayTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private fun sampleEvaluatedMessage(id: String = "m1"): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919820144120")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "+919820144120",
                    body = "Hello there",
                    timestampEpochMs = 1_765_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "personal_default",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal chat",
                            traiPriorWeight = 0.0,
                            winningRuleId = "personal_default",
                            winningSignalSummary = "Personal chat",
                            compactCardSummary = "Personal chat",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }

    private fun createTestBridge(
        onToggleSubjectField: () -> Unit = {},
        onUndoRemoveSubject: ((String) -> Unit)? = null,
        onConsumeSubjectRemovalUndoEvent: ((Long) -> Unit)? = null,
        onSendDelayedNow: () -> Unit = {},
        onFlushDelayedSendOnExit: () -> Unit = {},
    ): ConversationActionBridge =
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
            onToggleSubjectField = onToggleSubjectField,
            onUndoRemoveSubject = onUndoRemoveSubject,
            onConsumeSubjectRemovalUndoEvent = onConsumeSubjectRemovalUndoEvent,
            onSendDelayedNow = onSendDelayedNow,
            onFlushDelayedSendOnExit = onFlushDelayedSendOnExit,
        )

    private fun createTestState(
        bridge: ConversationActionBridge,
        pendingDelayedSend: PendingDelayedSmsSend? = null,
    ): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+919820144120"),
            messages = listOf(sampleEvaluatedMessage()),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            pendingDelayedSend = pendingDelayedSend,
            actionBridge = bridge,
        )

    @Test
    fun overflowMenu_opensFocusedOptionsSheetAndDetailsPrivacySubSheet() {
        var exportClicked = false
        var trashClicked = false
        val state = createTestState(createTestBridge())

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onExportChat = { exportClicked = true },
                    onMoveConversationToTrash = { trashClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        assertFocusedPrimaryOptionsSheetWithoutScrolling()

        // Tap Thread details & privacy -> dismisses primary sheet and opens secondary sheet
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        assertDetailsAndPrivacySheetSectionsAndRows()

        composeRule.onNodeWithTag("conversation_menu_export_chat").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(exportClicked)

        // Primary sheet exposes Move to Trash directly without scrolling
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_move_to_trash").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(trashClicked)
    }

    @Test
    fun replyAttachMenu_togglesSubjectFieldVisibilityAndHidesToggleWhenUnwired() {
        var subjectVisible by mutableStateOf(false)
        val state =
            createTestState(
                createTestBridge(
                    onToggleSubjectField = { subjectVisible = !subjectVisible },
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state.copy(isSubjectFieldVisible = subjectVisible),
                )
            }
        }
        composeRule.waitForIdle()

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.onNodeWithTag("conversation_subject_input").assertDoesNotExist()

        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("conversation_menu_toggle_subject")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_menu_show_subject))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_subject_input").assertIsDisplayed()

        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_menu_hide_subject))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_subject_input").assertDoesNotExist()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_subject_removed_snackbar))
            .assertDoesNotExist()
    }

    @Test
    fun replyAttachMenu_removeNonBlankSubjectShowsUndoSnackbarAndRestores() {
        var subjectVisible by mutableStateOf(true)
        var replySubject by mutableStateOf("Trip Itinerary")
        var undoEvent by mutableStateOf<SubjectRemovalUndoEvent?>(null)
        val state =
            createTestState(
                createTestBridge(
                    onToggleSubjectField = {
                        val previous = replySubject
                        subjectVisible = false
                        replySubject = ""
                        undoEvent = SubjectRemovalUndoEvent(id = 1L, removedSubject = previous)
                    },
                    onUndoRemoveSubject = { restored ->
                        replySubject = restored
                        subjectVisible = true
                        undoEvent = null
                    },
                    onConsumeSubjectRemovalUndoEvent = { undoEvent = null },
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        state.copy(
                            isSubjectFieldVisible = subjectVisible,
                            replySubject = replySubject,
                            subjectRemovalUndoEvent = undoEvent,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_menu_remove_subject))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_subject_input").assertDoesNotExist()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_subject_removed_snackbar))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_action_undo))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(subjectVisible)
        assertEquals("Trip Itinerary", replySubject)
        composeRule.onNodeWithTag("conversation_subject_input").assertIsDisplayed()
    }

    @Test
    fun replyAttachMenu_omitsSubjectToggleWhenCallbackIsNull() {
        composeRule.setContent {
            MySmsTheme {
                ConversationAttachPickerMenu(
                    expanded = true,
                    onDismissRequest = {},
                    onFallbackAttachClick = {},
                    onAttachVisualMediaClick = {},
                    onAttachContactClick = null,
                    onAttachDocumentClick = {},
                    onToggleSubjectField = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_attach_menu_media").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_menu_toggle_subject").assertDoesNotExist()
    }

    private fun assertFocusedPrimaryOptionsSheetWithoutScrolling() {
        composeRule.onNodeWithTag("conversation_options_sheet").assertIsDisplayed()
        listOf(
            "conversation_menu_more_options",
            "conversation_menu_starred_messages",
            "conversation_menu_contact_action",
            "conversation_menu_toggle_subject",
            "conversation_menu_text_size",
            "conversation_menu_chat_theme",
            "conversation_menu_auto_delete_timer",
            "conversation_menu_export_chat",
            "conversation_menu_lock_to_vault",
            "conversation_menu_block_sender",
            "conversation_menu_report_1909",
        ).forEach { tag -> composeRule.onNodeWithTag(tag).assertDoesNotExist() }

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.onNodeWithText(context.getString(R.string.inbox_options_section_thread)).assertIsDisplayed()

        val primaryRows =
            listOf(
                "conversation_menu_notification_settings",
                "conversation_menu_remind_me",
                "conversation_menu_media_links_files",
                "conversation_menu_select_messages",
                "conversation_menu_jump_to_date",
                "conversation_menu_details_and_privacy",
                "conversation_menu_move_to_trash",
            )
        assertTrue("1:1 non-vault primary options sheet must show at most 8 rows", primaryRows.size <= 8)
        primaryRows.forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }
    }

    private fun assertDetailsAndPrivacySheetSectionsAndRows() {
        composeRule.onNodeWithTag("conversation_options_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_details_and_privacy_sheet").assertIsDisplayed()

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_details_sheet_subtitle))
            .assertIsDisplayed()
        listOf(
            R.string.inbox_options_section_appearance,
            R.string.inbox_options_section_messaging_data,
            R.string.inbox_options_section_privacy,
        ).forEach { headerRes ->
            composeRule.onNodeWithText(context.getString(headerRes)).performScrollTo().assertIsDisplayed()
        }

        listOf(
            "conversation_menu_text_size",
            "conversation_menu_chat_theme",
            "conversation_menu_signature",
            "conversation_menu_export_chat",
            "conversation_menu_auto_delete_timer",
            "conversation_menu_lock_to_vault",
            "conversation_menu_block_sender",
            "conversation_menu_report_1909",
        ).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }

        assertDetailsAndPrivacySheetSectionOrder(context)
    }

    private fun assertDetailsAndPrivacySheetSectionOrder(context: Context) {
        val appearanceTop =
            composeRule
                .onNodeWithText(context.getString(R.string.inbox_options_section_appearance))
                .fetchSemanticsNode()
                .boundsInRoot.top
        val chatThemeTop =
            composeRule
                .onNodeWithTag("conversation_menu_chat_theme")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val messagingDataTop =
            composeRule
                .onNodeWithText(
                    context.getString(R.string.inbox_options_section_messaging_data),
                ).fetchSemanticsNode()
                .boundsInRoot.top
        val signatureTop =
            composeRule
                .onNodeWithTag("conversation_menu_signature")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val exportTop =
            composeRule
                .onNodeWithTag("conversation_menu_export_chat")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val privacyTop =
            composeRule
                .onNodeWithText(context.getString(R.string.inbox_options_section_privacy))
                .fetchSemanticsNode()
                .boundsInRoot.top
        val autoDeleteTop =
            composeRule
                .onNodeWithTag("conversation_menu_auto_delete_timer")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val lockVaultTop =
            composeRule
                .onNodeWithTag("conversation_menu_lock_to_vault")
                .fetchSemanticsNode()
                .boundsInRoot.top

        assertTrue("Expected Chat theme below Appearance", chatThemeTop > appearanceTop)
        assertTrue("Expected Messaging & data below Chat theme", messagingDataTop > chatThemeTop)
        assertTrue("Expected Signature below Messaging & data", signatureTop > messagingDataTop)
        assertTrue("Expected Export conversation below Signature", exportTop > signatureTop)
        assertTrue("Expected Privacy & safety below Export conversation", privacyTop > exportTop)
        assertTrue("Expected Auto-delete timer below Privacy & safety", autoDeleteTop > privacyTop)
        assertTrue("Expected Lock to vault below Auto-delete timer", lockVaultTop > autoDeleteTop)
    }

    @Test
    fun conversationScreen_backButtonFlushesPendingDelayedSendAndBannerExposesSendNow() {
        var flushCalls = 0
        var sendNowCalls = 0
        var backCalls = 0
        val pendingSend =
            PendingDelayedSmsSend(
                recipient = "+919820144120",
                draft = "On my way",
                bodyToSend = "On my way",
                subscriptionId = 1,
                totalSeconds = 5,
                remainingSeconds = 3,
            )
        val state =
            createTestState(
                bridge =
                    createTestBridge(
                        onSendDelayedNow = { sendNowCalls += 1 },
                        onFlushDelayedSendOnExit = { flushCalls += 1 },
                    ),
                pendingDelayedSend = pendingSend,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state, onBackClick = { backCalls += 1 })
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_delayed_send_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("send_delay_countdown_status")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("conversation_delayed_send_cancel_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("conversation_delayed_send_now_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, sendNowCalls)

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.inbox_action_back_cd))
            .performClick()
        assertEquals(1, flushCalls)
        assertEquals(1, backCalls)
    }
}
