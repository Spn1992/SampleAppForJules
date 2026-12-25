package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.assertVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneOffset

@Suppress("TooManyFunctions")
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveJm1InboxLoopFindingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun sampleMessage(
        id: String,
        sender: String = "AX-HDFCBK-S",
        body: String = "Account statement ready for review.",
        timestamp: Long = 1_764_920_040_000L,
        phishingBanner: PhishingBanner? = null,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = timestamp,
                    formattedTime = "10:14 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.TRANSACTIONS,
                    customFolderName = null,
                    labels = emptySet(),
                    transactionScore = 0.9,
                    promotionScore = 0.1,
                    confidence = 0.95,
                    traiHeader = header,
                    phishingBanner = phishingBanner,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "rule-$id",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Service header",
                            traiPriorWeight = 0.5,
                            winningRuleId = "rule-$id",
                            winningSignalSummary = "Categorized automatically",
                            compactCardSummary = "Auto-categorized",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }

    private fun sampleState(
        messages: List<EvaluatedSmsMessage> = listOf(sampleMessage("m1")),
        starredIds: Set<String> = emptySet(),
        activeSheetMode: ActiveSheetMode = ActiveSheetMode.NONE,
        showCustomFolderDialog: Boolean = false,
        customFolders: List<String> = emptyList(),
    ): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse(messages.firstOrNull()?.sms?.sender ?: "AX-HDFCBK-S"),
            messages = messages,
            selectedMessageId = messages.firstOrNull()?.sms?.messageId,
            activeSheetMode = activeSheetMode,
            starredMessageIds = starredIds,
            showCustomFolderDialog = showCustomFolderDialog,
            customFolders = customFolders,
        )

    // Finding 1: Trash undo snackbar uses accessible action timing and supports Undo
    @Test
    fun finding1_trashUndoSnackbarUsesAccessibleDurationAndInvokesUndo() {
        val msg = sampleMessage("m-trash-1", body = "Delete me softly")
        var deletedId: String? = null
        var undoneId: String? = null
        val extendedAccessibilityManager =
            object : AccessibilityManager {
                override fun calculateRecommendedTimeoutMillis(
                    originalTimeoutMillis: Long,
                    containsIcons: Boolean,
                    containsText: Boolean,
                    containsControls: Boolean,
                ): Long = 30_000L
            }
        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides extendedAccessibilityManager) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state = sampleState(messages = listOf(msg), activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR),
                        onDeleteMessage = { deletedId = it.sms.messageId },
                        onUndoDeleteMessage = { undoneId = it.sms.messageId },
                    )
                }
            }
        }
        composeRule.onNodeWithTag("message_action_delete").performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("delete_message_confirm_button").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertEquals("m-trash-1", deletedId)

        // Remains visible well past the 10-second SnackbarDuration.Long window under extended timeout.
        composeRule.mainClock.advanceTimeBy(15_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertEquals("m-trash-1", undoneId)
    }

    @Test
    fun finding1_trashUndoSnackbarUsesLongDurationAndDismissActionUnderDefaultTimeout() {
        val msg = sampleMessage("m-trash-2", body = "Delete me with default timeout")
        var undoneId: String? = null
        val defaultAccessibilityManager =
            object : AccessibilityManager {
                override fun calculateRecommendedTimeoutMillis(
                    originalTimeoutMillis: Long,
                    containsIcons: Boolean,
                    containsText: Boolean,
                    containsControls: Boolean,
                ): Long = originalTimeoutMillis
            }
        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides defaultAccessibilityManager) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state = sampleState(messages = listOf(msg), activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR),
                        onDeleteMessage = {},
                        onUndoDeleteMessage = { undoneId = it.sms.messageId },
                    )
                }
            }
        }
        composeRule.onNodeWithTag("message_action_delete").performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("delete_message_confirm_button").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        // Visible with Dismiss button and Undo action within the Long (10s) window.
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed()

        // Auto-dismisses after the Long (10s) window elapses under default timeout.
        composeRule.mainClock.advanceTimeBy(11_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Undo").assertDoesNotExist()
        assertNull(undoneId)
    }

    // Finding 2: Single-pointer text-size control bar adjusts scale & clamps bounds
    @Test
    fun finding2_singlePointerTextSizeControlBarAdjustsAndResetsScale() {
        assertEquals(CHAT_FONT_SCALE_MAX, stepChatFontScale(CHAT_FONT_SCALE_MAX, CHAT_FONT_SCALE_STEP), 0.001f)
        assertEquals(CHAT_FONT_SCALE_MIN, stepChatFontScale(CHAT_FONT_SCALE_MIN, -CHAT_FONT_SCALE_STEP), 0.001f)
        assertEquals(115, formatChatFontScalePercent(1.15f))

        val scaleUpdates = mutableListOf<Float>()
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleState(),
                    onChatFontScaleChanged = { scaleUpdates += it },
                )
            }
        }
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.onNodeWithTag("conversation_menu_text_size").performClick()
        composeRule.onNodeWithTag("conversation_text_size_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_text_size_increase_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1.15f, scaleUpdates.last(), 0.01f)
        composeRule.onNodeWithTag("conversation_text_size_reset_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1.0f, scaleUpdates.last(), 0.01f)
    }

    // Finding 3: Per-chat starred messages tab opens directly from overflow menu
    @Test
    fun finding3_perChatStarredMessagesTabShowsStarredAndSupportsJumpAndUnstar() {
        val m1 = sampleMessage("m-star-1", body = "First important receipt", timestamp = 1_000L)
        val m2 = sampleMessage("m-star-2", body = "Regular message", timestamp = 2_000L)
        val m3 = sampleMessage("m-star-3", body = "Second starred confirmation", timestamp = 3_000L)
        val state = sampleState(messages = listOf(m1, m2, m3), starredIds = setOf("m-star-1", "m-star-3"))

        val extracted = ThreadGalleryExtractor.extractFromUiState(state)
        assertEquals(listOf("m-star-3", "m-star-1"), extracted.starred.map { it.messageId })

        var unstarredId: String? = null
        var jumpedId: String? = null
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onToggleStarMessage = { unstarredId = it },
                    onJumpToMessageFromGallery = { jumpedId = it },
                )
            }
        }
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_media_links_files").performClick()
        composeRule.onNodeWithTag("thread_gallery_tab_starred").performClick()
        composeRule.onNodeWithTag("thread_gallery_starred_list").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_starred_unstar_0").performClick()
        assertEquals("m-star-3", unstarredId)
        composeRule.onNodeWithTag("thread_gallery_starred_show_in_chat_1").performClick()
        assertEquals("m-star-1", jumpedId)
    }

    // Finding 4: Inline Block and Report Not-Spam on phishing banner & multi-select bar
    @Test
    fun finding4_phishingBannerAndMultiSelectBarExposeBlockAndNotSpamActions() {
        val phishing =
            PhishingBanner(
                ruleId = "phish-rule-1",
                title = "Suspicious promotional alert",
                description = "Banking text arrived on a promotional header.",
            )
        val msg = sampleMessage("m-phish-1", sender = "VM-FAKEBK-P", phishingBanner = phishing)
        var blockClicks = 0
        var notSpamClicks = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleState(messages = listOf(msg)).copy(selectedMessageIds = setOf("m-phish-1")),
                    onBlockSender = { blockClicks += 1 },
                    onReportNotSpam = { notSpamClicks += 1 },
                )
            }
        }
        composeRule.onNodeWithTag("phishing_banner_block_sender_btn").assertIsDisplayed().performClick()
        assertEquals(1, blockClicks)
        composeRule.onNodeWithTag("multiselect_not_spam_btn").assertIsDisplayed().performClick()
        assertEquals(1, notSpamClicks)
        composeRule.onNodeWithTag("phishing_warning_banner").assertDoesNotExist()
    }

    // Finding 5: Chat snooze banner/sheet and Remind-me sheet
    @Test
    fun finding5_chatSnoozeAndRemindMeFlowsWorkEndToEnd() {
        val fixedNow = 1_764_920_000_000L
        assertTrue(computeChatSnoozeUntilEpochMillis(ChatSnoozePreset.ONE_HOUR, fixedNow, ZoneOffset.UTC) > fixedNow)
        assertTrue(computeRemindMeEpochMillis(RemindMePreset.TOMORROW_MORNING, fixedNow, ZoneOffset.UTC) > fixedNow)

        var selectedReminderPreset: RemindMePreset? = null
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleState(),
                    onScheduleRemindMe = { _, request -> selectedReminderPreset = request.preset },
                )
            }
        }
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_snooze_chat").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_menu_notification_settings").performClick()
        composeRule.onNodeWithTag("chat_notif_snooze_action").performClick()
        composeRule.onNodeWithTag("chat_snooze_preset_ONE_HOUR").performClick()
        composeRule.onNodeWithTag("conversation_snooze_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_unsnooze_btn").performClick()
        composeRule.onNodeWithTag("conversation_snooze_banner").assertDoesNotExist()

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_remind_me").performClick()
        composeRule.onNodeWithTag("remind_me_preset_IN_ONE_HOUR").performClick()
        composeRule.waitForIdle()
        assertEquals(RemindMePreset.IN_ONE_HOUR, selectedReminderPreset)
    }

    // Finding 6: Empty spam confirmation and bulk delete in AllMessagesScreen
    @Test
    fun finding6_allMessagesScreenEmptySpamAndBulkDelete() {
        val items =
            listOf(
                PassbookSmsRecord(
                    smsId = "spam-1",
                    senderAddress = "VM-SPAM-P",
                    body = "Win a prize now",
                    timestampEpochMillis = 1_764_920_000_000L,
                    category = "Spam",
                ),
                PassbookSmsRecord(
                    smsId = "spam-2",
                    senderAddress = "VM-JUNK-P",
                    body = "Claim your reward",
                    timestampEpochMillis = 1_764_920_020_000L,
                    category = "Quarantined",
                ),
                PassbookSmsRecord(
                    smsId = "ok-1",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Statement ready",
                    timestampEpochMillis = 1_764_920_050_000L,
                    category = "Transactions",
                ),
            )
        var emptySpamInvoked = false
        var bulkDeletedIds: List<String> = emptyList()
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = items,
                    highlightedSmsId = null,
                    onEmptySpam = { spam ->
                        emptySpamInvoked = true
                        AllMessagesDeleteResult(movedSmsIds = spam.mapTo(HashSet()) { it.smsId })
                    },
                    onBulkDeleteMessages = { selected ->
                        bulkDeletedIds = selected.map { it.smsId }
                        AllMessagesDeleteResult(movedSmsIds = selected.mapTo(HashSet()) { it.smsId })
                    },
                )
            }
        }
        composeRule.onNodeWithTag("spam_cleanup_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_select_btn").performClick()
        composeRule.onNodeWithTag("all_messages_card_spam-1").performClick()
        composeRule.onNodeWithTag("all_messages_bulk_delete_btn").performClick()
        composeRule.onNodeWithTag("all_messages_bulk_delete_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("spam-1"), bulkDeletedIds)

        composeRule.onNodeWithTag("spam_cleanup_empty_btn").performClick()
        composeRule.onNodeWithTag("empty_spam_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(emptySpamInvoked)
        composeRule.onNodeWithTag("spam_cleanup_banner").assertDoesNotExist()
    }

    // Finding 7: Custom folder filtering matches case-insensitively without hiding threads
    @Test
    fun finding7_customFolderFilteringMatchesCaseInsensitivelyAndPreservesThreads() {
        val items =
            listOf(
                PassbookSmsRecord(
                    smsId = "c1",
                    senderAddress = "AX-TRAVEL-S",
                    body = "Boarding pass",
                    timestampEpochMillis = 1_764_920_000_000L,
                    category = "Travel Receipts",
                ),
                PassbookSmsRecord(
                    smsId = "c2",
                    senderAddress = "AX-BANK-S",
                    body = "Debit alert",
                    timestampEpochMillis = 1_764_920_050_000L,
                    category = "Transactions",
                ),
            )
        val filtered = filterMessagesForCustomFolder(items, "  travel receipts ")
        assertEquals(listOf("c1"), filtered.map { it.smsId })
        assertEquals(2, filterMessagesForCustomFolder(items, null).size)
        assertTrue(isSpamOrQuarantinedCategory("Quarantined"))
        assertFalse(isSpamOrQuarantinedCategory("Personal"))
    }

    // Finding 8: CustomFolderPickerOverlay has explicit labels and inline validation errors
    @Test
    fun finding8_customFolderPickerShowsLabelsAndInlineValidationErrors() {
        assertEquals(CustomFolderValidationError.BLANK, validateCustomFolderName("   "))
        assertEquals(CustomFolderValidationError.RESERVED_NAME, validateCustomFolderName("Personal"))
        assertEquals(CustomFolderValidationError.TOO_LONG, validateCustomFolderName("a".repeat(41)))
        assertNull(validateCustomFolderName("Travel Receipts"))

        var savedFolder: String? = null
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        sampleState(
                            showCustomFolderDialog = true,
                            customFolders = listOf("Bills"),
                        ),
                    onSelectCustomFolder = { savedFolder = it },
                )
            }
        }
        val folderInputNode =
            composeRule
                .onNodeWithTag("custom_folder_name_input")
                .fetchSemanticsNode()
        val folderInputText =
            folderInputNode.config[SemanticsProperties.Text].joinToString(" ") { it.text }
        assertTrue(
            "Expected visible label 'New folder name' in accessible name, got '$folderInputText'",
            folderInputText.contains("New folder name"),
        )
        folderInputNode.assertVoiceLabelAndToggleSemantics()
        composeRule.onNodeWithTag("custom_folder_save_button").performClick()
        composeRule.onNodeWithTag("custom_folder_name_error", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("custom_folder_name_input")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        assertNull(savedFolder)

        composeRule.onNodeWithTag("custom_folder_name_input").performTextInput("Personal")
        composeRule.onNodeWithTag("custom_folder_name_error", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("custom_folder_save_button").performClick()
        assertNull(savedFolder)
    }

    @Test
    fun finding8_customFolderPickerAcceptsValidFolderName() {
        var savedFolder: String? = null
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = sampleState(showCustomFolderDialog = true),
                    onSelectCustomFolder = { savedFolder = it },
                )
            }
        }
        composeRule.onNodeWithTag("custom_folder_name_input").performTextInput("  Travel Receipts  ")
        composeRule.onNodeWithTag("custom_folder_save_button").performClick()
        assertNotNull(savedFolder)
        assertEquals("Travel Receipts", savedFolder)
    }
}
