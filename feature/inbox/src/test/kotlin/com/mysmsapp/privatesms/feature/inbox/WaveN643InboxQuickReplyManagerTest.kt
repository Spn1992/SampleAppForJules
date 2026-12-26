package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.database.CustomQuickRepliesStore
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyManagerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.compose.QuickReplyMutationOperation
import com.mysmsapp.privatesms.feature.compose.QuickReplyPersistenceError
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN643InboxQuickReplyManagerTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun conversationStrip_inlineEditReorderAndDraftPreservation() {
        var templates by mutableStateOf(listOf("On my way", "Call you back"))
        var activeDraft by mutableStateOf("Draft in progress")

        setConversationContent(
            templatesProvider = { templates },
            onTemplatesChanged = { templates = it },
            draftProvider = { activeDraft },
            onDraftChanged = { activeDraft = it },
        )

        // Open quick-reply strip and tap Manage chip
        composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("conversation_quick_reply_strip").assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_quick_reply_manage_chip")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        // Verify TalkBack labels and boundary disabling inside sheet
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.moveUpButton(0))
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Move quick reply On my way up")
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.moveDownButton(1))
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Move quick reply Call you back down")
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.moveUpButton(1))
            .assertIsEnabled()
            .assertContentDescriptionEquals("Move quick reply Call you back up")
            .performClick()

        // Edit first template after reorder ("Call you back" -> "Calling soon")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.editButton(0)).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextClearance()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("Calling soon")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()

        // Close sheet and verify live strip update + preserved draft
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DONE_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.SHEET).assertDoesNotExist()
        composeRule.onNodeWithText("Calling soon").assertIsDisplayed()
        assertEquals(listOf("Calling soon", "On my way"), templates)
        assertEquals("Draft in progress", activeDraft)
    }

    private fun setConversationContent(
        templatesProvider: () -> List<String>,
        onTemplatesChanged: (List<String>) -> Unit,
        draftProvider: () -> String,
        onDraftChanged: (String) -> Unit,
    ) {
        composeRule.setContent {
            val templates = templatesProvider()
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+15551234567"),
                            messages = emptyList(),
                            selectedMessageId = null,
                            replyDraft = draftProvider(),
                            quickReplyTemplates = templates,
                            isSmsRoleHeld = true,
                            actionBridge =
                                createTestActionBridge(
                                    onAdd = { raw -> onTemplatesChanged(templates + raw) },
                                    onEdit = { idx, text ->
                                        onTemplatesChanged(
                                            templates.mapIndexed { i, v -> if (i == idx) text else v },
                                        )
                                    },
                                    onDelete = { idx ->
                                        onTemplatesChanged(templates.filterIndexed { i, _ -> i != idx })
                                    },
                                    onReorder = { from, to ->
                                        val res = CustomQuickRepliesStore.validateAndReorder(templates, from, to)
                                        if (res.isSuccess) onTemplatesChanged(res.templates)
                                    },
                                    onReset = { onTemplatesChanged(QuickReplyDefaults.DEFAULT_TEMPLATES) },
                                ),
                        ),
                    onReplyDraftChanged = onDraftChanged,
                )
            }
        }
    }

    @Test
    fun conversationStrip_emptyListRecoveryViaManageChip() {
        var templates by mutableStateOf(emptyList<String>())

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+15551234567"),
                            messages = emptyList(),
                            selectedMessageId = null,
                            quickReplyTemplates = templates,
                            isSmsRoleHeld = true,
                            actionBridge =
                                createTestActionBridge(
                                    onAdd = { raw -> templates = templates + raw },
                                    onEdit = { _, _ -> },
                                    onDelete = {},
                                    onReorder = { _, _ -> },
                                    onReset = { templates = QuickReplyDefaults.DEFAULT_TEMPLATES },
                                ),
                        ),
                )
            }
        }

        // Toggle button and Manage chip remain visible even when template list is empty
        composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("conversation_quick_reply_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_quick_reply_manage_chip").assertIsDisplayed().performClick()

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ADD_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("Recovered reply")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DONE_BUTTON).performClick()

        assertEquals(listOf("Recovered reply"), templates)
        composeRule.onNodeWithTag("conversation_quick_reply_chip_0").assertIsDisplayed()
        composeRule.onNodeWithText("Recovered reply").assertIsDisplayed()
    }

    @Test
    fun conversationStrip_pinsManageChipVisibleWithDefaultsAndTwentyTemplatesWhileScrolled() {
        var templates by mutableStateOf(QuickReplyDefaults.DEFAULT_TEMPLATES)

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+15551234567"),
                            messages = emptyList(),
                            selectedMessageId = null,
                            quickReplyTemplates = templates,
                            isSmsRoleHeld = true,
                            actionBridge = createTestActionBridge({}, { _, _ -> }, {}, { _, _ -> }, {}),
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").performClick()
        composeRule.onNodeWithTag("conversation_quick_reply_manage_chip").assertIsDisplayed()

        templates = (1..QuickReplyDefaults.MAX_TEMPLATES_COUNT).map { "Reply option #$it" }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_quick_reply_chip_19").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_quick_reply_manage_chip").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.SHEET).assertIsDisplayed()
    }

    @Test
    fun conversationInlineManager_surfacesPersistenceErrorWithRetryAndRecovers() {
        var templates by mutableStateOf(listOf("On my way"))
        var errorEvent by mutableStateOf<QuickReplyPersistenceError?>(null)
        var failNext = true

        fun addWithFailure(raw: String) {
            if (failNext) {
                failNext = false
                errorEvent = QuickReplyPersistenceError(id = 1L, operation = QuickReplyMutationOperation.ADD)
            } else {
                errorEvent = null
                templates = templates + raw
            }
        }

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+15551234567"),
                            messages = emptyList(),
                            selectedMessageId = null,
                            quickReplyTemplates = templates,
                            quickReplyErrorEvent = errorEvent,
                            isSmsRoleHeld = true,
                            actionBridge =
                                createRetryActionBridge(
                                    onAdd = ::addWithFailure,
                                    onRetry = { addWithFailure("Retried reply") },
                                    onDismissError = { errorEvent = null },
                                ),
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").performClick()
        composeRule.onNodeWithTag("conversation_quick_reply_manage_chip").performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ADD_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("Retried reply")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()

        assertEquals(listOf("On my way"), templates)
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ERROR_RETRY_BUTTON).performClick()

        assertEquals(listOf("On my way", "Retried reply"), templates)
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ERROR_BANNER).assertDoesNotExist()
    }

    private fun createRetryActionBridge(
        onAdd: (String) -> Unit,
        onRetry: () -> Unit,
        onDismissError: () -> Unit,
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
            onAddQuickReplyTemplate = onAdd,
            onEditQuickReplyTemplate = { _, _ -> },
            onDeleteQuickReplyTemplate = {},
            onReorderQuickReplyTemplate = { _, _ -> },
            onResetQuickReplyTemplates = {},
            onRetryQuickReplyMutation = onRetry,
            onDismissQuickReplyError = onDismissError,
        )

    private fun createTestActionBridge(
        onAdd: (String) -> Unit,
        onEdit: (Int, String) -> Unit,
        onDelete: (Int) -> Unit,
        onReorder: (Int, Int) -> Unit,
        onReset: () -> Unit,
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
            onAddQuickReplyTemplate = onAdd,
            onEditQuickReplyTemplate = onEdit,
            onDeleteQuickReplyTemplate = onDelete,
            onReorderQuickReplyTemplate = onReorder,
            onResetQuickReplyTemplates = onReset,
        )
}
